package cn.campus.workflow;

import static cn.campus.workflow.Model.*;
import static cn.campus.workflow.WorkflowRepository.*;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class OutboxProcessor {
  private static final Logger LOG = LoggerFactory.getLogger(OutboxProcessor.class);
  static final long DEFAULT_BACKOFF_BASE_MS = 5_000L;
  static final long MAX_BACKOFF_MS = 300_000L;
  private final WorkflowRepository repo;
  private final TransactionTemplate tx;
  private final ResourceClient resource;
  private final Clock clock;
  private final long retryDelayMs;

  OutboxProcessor(
      WorkflowRepository repo, TransactionTemplate tx, ResourceClient resource, Clock clock) {
    this(repo, tx, resource, clock, DEFAULT_BACKOFF_BASE_MS);
  }

  @Autowired
  OutboxProcessor(
      WorkflowRepository repo,
      TransactionTemplate tx,
      ResourceClient resource,
      Clock clock,
      @Value("${workflow.retry-delay-ms:5000}") long retryDelayMs) {
    this.repo = repo;
    this.tx = tx;
    this.resource = resource;
    this.clock = clock;
    this.retryDelayMs = Math.min(Math.max(100L, retryDelayMs), DEFAULT_BACKOFF_BASE_MS);
  }

  static Duration backoffDelay(long baseDelayMs, int attempts) {
    long base = Math.min(Math.max(100L, baseDelayMs), MAX_BACKOFF_MS);
    int shift = Math.min(Math.max(attempts - 1, 0), 6);
    long millis = Math.min(base << shift, MAX_BACKOFF_MS);
    return Duration.ofMillis(millis);
  }

  @Scheduled(
      fixedDelayString = "${workflow.retry-delay-ms:5000}",
      initialDelayString = "${workflow.retry-delay-ms:5000}")
  void retry() {
    OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    var ids =
        repo.jdbc()
            .queryForList(
                """
                SELECT id FROM outbox WHERE (status='PENDING' AND due_at<=?)
                    OR (status='SENDING' AND lease_until<?) ORDER BY due_at, id LIMIT 100
                """,
                Long.class,
                now,
                now);
    for (long id : ids) {
      try {
        process(id);
      } catch (RuntimeException e) {
        LOG.error("Outbox retry failure id={}", id, e);
      }
    }
  }

  void process(long id) {
    Intent intent =
        tx.execute(
            status -> {
              OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
              var rows =
                  repo.jdbc()
                      .queryForList(
                          """
                          SELECT * FROM outbox WHERE id=? AND (status='PENDING' OR
                            (status='SENDING' AND lease_until<?)) FOR UPDATE SKIP LOCKED
                          """,
                          id,
                          now);
              if (rows.isEmpty()) return null;
              var row = rows.getFirst();
              String token = UUID.randomUUID().toString();
              int nextAttempts = ((Number) row.get("attempts")).intValue() + 1;
              repo.jdbc()
                  .update(
                      "UPDATE outbox SET"
                          + " status='SENDING',attempt_token=?::uuid,lease_until=?,attempts=?"
                          + " WHERE id=?",
                      token,
                      now.plusSeconds(10),
                      nextAttempts,
                      id);
              return new Intent(
                  id,
                  string(row, "source_type"),
                  number(row, "source_id"),
                  number(row, "version"),
                  (Boolean) row.get("active"),
                  number(row, "classroom_id"),
                  (Long) row.get("seat_id"),
                  time(row, "start_time"),
                  time(row, "end_time"),
                  number(row, "actor_id"),
                  string(row, "request_id"),
                  string(row, "action"),
                  string(row, "previous_status"),
                  string(row, "target_status"),
                  token,
                  nextAttempts);
            });
    if (intent == null) return;
    // This call is deliberately outside both local transactions. A lost response is retried with
    // the same version.
    try {
      RestrictionAck ack = resource.restriction(intent);
      if (ack.version() != intent.version() || ack.active() != intent.active())
        throw new ApiException(409, "STALE_RESTRICTION", "资源限制版本发生冲突，请刷新后重试");
      finish(intent, null);
    } catch (ApiException e) {
      finish(intent, e);
    }
  }

  private void finish(Intent intent, ApiException suppliedError) {
    tx.executeWithoutResult(
        status -> {
          ApiException error = suppliedError;
          // All paths lock the business record before an intent: expiry/withdrawal uses this order
          // too.
          var business = repo.locked(intent.type(), intent.sourceId());
          var rows =
              repo.jdbc()
                  .queryForList(
                      "SELECT id FROM outbox WHERE id=? AND status='SENDING' AND"
                          + " attempt_token=?::uuid FOR UPDATE",
                      intent.id(),
                      intent.attemptToken());
          if (rows.isEmpty()) return;
          if (number(business, "source_version") != intent.version()
              || !"PROCESSING".equals(string(business, "status"))
              || !intent.action().equals(string(business, "pending_action"))) {
            repo.jdbc()
                .update(
                    "UPDATE outbox SET status='SUPERSEDED',lease_until=NULL WHERE id=?",
                    intent.id());
            return;
          }
          String table = repo.table(intent.type());
          boolean approvalExpired =
              intent.type().equals("M2")
                  && intent.action().equals("APPROVE")
                  && !time(business, "approval_deadline").toInstant().isAfter(clock.instant());
          if (approvalExpired && error == null) error = ApiException.conflict("审批期限已到，等待解除资源占用");
          boolean multiStepApproval =
              intent.type().equals("M2")
                  && intent.action().equals("APPROVE")
                  && number(business, "total_steps") == 2;
          boolean needsCoordination =
              multiStepApproval
                  && error != null
                  && error.status == 409
                  && "ROOM_OCCUPIED".equals(error.code);
          boolean m2Retry =
              intent.type().equals("M2")
                  && (intent.action().equals("EXPIRE")
                      || intent.action().equals("WITHDRAW")
                      || (multiStepApproval
                          && error != null
                          && error.status == 409
                          && !needsCoordination));
          if (error != null && (error.status >= 500 || m2Retry || approvalExpired)) {
            Duration delay = backoffDelay(retryDelayMs, intent.attempts());
            repo.jdbc()
                .update(
                    "UPDATE outbox SET"
                        + " status='PENDING',due_at=?,lease_until=NULL,last_error=?,error_code=?,error_status=?"
                        + " WHERE id=?",
                    OffsetDateTime.ofInstant(clock.instant().plus(delay), ZoneOffset.UTC),
                    limit(error.getMessage()),
                    error.code,
                    error.status,
                    intent.id());
            repo.jdbc()
                .update(
                    "UPDATE "
                        + table
                        + " SET last_error=? WHERE id=? AND source_version=? AND"
                        + " status='PROCESSING'",
                    limit(error.getMessage()),
                    intent.sourceId(),
                    intent.version());
            if (intent.attempts() >= 5)
              LOG.warn(
                  "Outbox persistent retry id={} source={}/{} version={} action={} attempts={}"
                      + " status={} nextDelayMs={}",
                  intent.id(),
                  intent.type(),
                  intent.sourceId(),
                  intent.version(),
                  intent.action(),
                  intent.attempts(),
                  error.status,
                  delay.toMillis());
            return;
          }
          String target = error == null ? intent.targetStatus() : intent.previousStatus();
          int changed =
              repo.jdbc()
                  .update(
                      "UPDATE "
                          + table
                          + " SET status=?,pending_action=NULL,last_error=? WHERE id=? AND"
                          + " source_version=? AND status='PROCESSING' AND pending_action=?",
                      target,
                      error == null ? null : limit(error.getMessage()),
                      intent.sourceId(),
                      intent.version(),
                      intent.action());
          if (changed != 1)
            throw new IllegalStateException("Outbox no longer matches its business record");
          repo.jdbc()
              .update(
                  "UPDATE outbox SET"
                      + " status=?,lease_until=NULL,last_error=?,error_code=?,error_status=? WHERE"
                      + " id=?",
                  error == null ? "DONE" : "REJECTED",
                  error == null ? null : limit(error.getMessage()),
                  error == null ? null : error.code,
                  error == null ? null : error.status,
                  intent.id());
          if (multiStepApproval && (error == null || needsCoordination)) {
            long revision = number(business, "revision") + 1;
            repo.jdbc()
                .update(
                    "UPDATE classroom_applications SET current_step=2,revision=? WHERE id=?",
                    revision,
                    intent.sourceId());
            repo.history(
                intent.sourceId(),
                2,
                revision,
                needsCoordination ? "RESOURCE_CONFLICT" : "RESOURCE_CONFIRMED",
                null,
                needsCoordination ? limit(error.getMessage()) : "教室占用已确认",
                intent.requestId(),
                OffsetDateTime.now(clock));
          }
          if (error == null)
            repo.audit(
                intent.actorId(),
                intent.type(),
                intent.sourceId(),
                intent.action(),
                intent.requestId());
          LOG.info(
              "Restriction result requestId={} source={}/{} version={} result={}",
              intent.requestId(),
              intent.type(),
              intent.sourceId(),
              intent.version(),
              error == null ? "DONE" : "REJECTED");
        });
  }

  private static String limit(String message) {
    if (message == null) return "";
    return message.substring(0, Math.min(1000, message.length()));
  }
}
