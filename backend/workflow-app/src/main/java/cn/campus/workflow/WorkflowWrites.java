package cn.campus.workflow;

import static cn.campus.workflow.Model.*;
import static cn.campus.workflow.WorkflowRepository.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Commits a workflow mutation with its request key, then dispatches and records the response. */
@Service
class WorkflowWrites {
  private final WorkflowRepository repo;
  private final OutboxProcessor outbox;
  private final TransactionTemplate tx;
  private final ObjectMapper json;

  WorkflowWrites(
      WorkflowRepository repo, OutboxProcessor outbox, TransactionTemplate tx, ObjectMapper json) {
    this.repo = repo;
    this.outbox = outbox;
    this.tx = tx;
    this.json = json;
  }

  private record WriteState(String type, long id, Long outboxId, Result replay) {}

  Result replay(User user, String action, String key, Object input) {
    if (key == null || key.isBlank()) return null;
    if (key.length() > 128) throw ApiException.bad("Idempotency-Key 最多128字符");
    var rows =
        repo.jdbc()
            .queryForList(
                "SELECT signature,response_json,response_status FROM idempotency_results WHERE"
                    + " actor_id=? AND action=? AND request_key=?",
                user.id(),
                action,
                key);
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    if (!digest(json.writeValueAsString(input)).equals(string(row, "signature")))
      throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "相同请求键不能用于不同内容");
    return row.get("response_json") == null
        ? null
        : new Result(
            ((Number) row.get("response_status")).intValue(), string(row, "response_json"));
  }

  Result write(
      User user,
      String action,
      String suppliedKey,
      Object input,
      String requestId,
      boolean creation,
      Supplier<Mutation> operation) {
    String key =
        suppliedKey == null || suppliedKey.isBlank() ? UUID.randomUUID().toString() : suppliedKey;
    if (key.length() > 128) throw ApiException.bad("Idempotency-Key 最多128字符");
    String signature = digest(json.writeValueAsString(input));
    WriteState state =
        tx.execute(
            status -> {
              lock(user.id(), action, key);
              var existing =
                  repo.jdbc()
                      .queryForList(
                          "SELECT * FROM idempotency_results WHERE actor_id=? AND action=? AND"
                              + " request_key=?",
                          user.id(),
                          action,
                          key);
              if (!existing.isEmpty()) {
                var row = existing.getFirst();
                if (!signature.equals(string(row, "signature")))
                  throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "相同请求键不能用于不同内容");
                Result replay =
                    row.get("response_json") == null
                        ? null
                        : new Result(
                            ((Number) row.get("response_status")).intValue(),
                            string(row, "response_json"));
                return new WriteState(
                    string(row, "source_type"),
                    number(row, "source_id"),
                    row.get("outbox_id") == null ? null : number(row, "outbox_id"),
                    replay);
              }
              Mutation mutation = operation.get();
              repo.jdbc()
                  .update(
                      """
                      INSERT INTO idempotency_results(actor_id,action,request_key,signature,source_type,source_id,outbox_id)
                      VALUES(?,?,?,?,?,?,?)
                      """,
                      user.id(),
                      action,
                      key,
                      signature,
                      mutation.type(),
                      mutation.id(),
                      mutation.outboxId());
              return new WriteState(mutation.type(), mutation.id(), mutation.outboxId(), null);
            });
    if (state.replay() != null) return state.replay();
    if (state.outboxId() != null) outbox.process(state.outboxId());
    return tx.execute(
        status -> {
          lock(user.id(), action, key);
          var row =
              repo.jdbc()
                  .queryForMap(
                      "SELECT * FROM idempotency_results WHERE actor_id=? AND action=? AND"
                          + " request_key=?",
                      user.id(),
                      action,
                      key);
          if (row.get("response_json") != null)
            return new Result(
                ((Number) row.get("response_status")).intValue(), string(row, "response_json"));
          int httpStatus = creation ? 201 : 200;
          Object body = repo.view(state.type(), state.id());
          if (state.outboxId() != null) {
            var intent =
                repo.jdbc().queryForMap("SELECT * FROM outbox WHERE id=?", state.outboxId());
            if (string(intent, "status").equals("REJECTED")) {
              boolean sentForCoordination =
                  body instanceof ApplicationView application
                      && application.totalSteps() == 2
                      && "ROOM_OCCUPIED".equals(string(intent, "error_code"));
              if (!sentForCoordination) {
                httpStatus = ((Number) intent.get("error_status")).intValue();
                body =
                    new Model.Error(
                        string(intent, "error_code"), string(intent, "last_error"), requestId);
              }
            } else if (!string(intent, "status").equals("DONE")) httpStatus = 202;
          }
          String response = json.writeValueAsString(body);
          repo.jdbc()
              .update(
                  "UPDATE idempotency_results SET response_json=?,response_status=? WHERE"
                      + " actor_id=? AND action=? AND request_key=?",
                  response,
                  httpStatus,
                  user.id(),
                  action,
                  key);
          return new Result(httpStatus, response);
        });
  }

  private void lock(long actor, String action, String key) {
    repo.jdbc()
        .queryForObject(
            "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
            Object.class,
            actor + ":" + action + ":" + key);
  }

  private static String digest(String body) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
