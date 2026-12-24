package cn.campus.workflow;

import static cn.campus.workflow.Model.*;
import static cn.campus.workflow.WorkflowRepository.*;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Stages an intent in the transaction already holding the application or repair row lock. */
@Service
class RestrictionCommands {
  private final WorkflowRepository repo;
  private final Clock clock;

  RestrictionCommands(WorkflowRepository repo, Clock clock) {
    this.repo = repo;
    this.clock = clock;
  }

  Mutation stage(
      String type,
      long id,
      Map<String, Object> row,
      boolean active,
      User user,
      String requestId,
      String action,
      String target) {
    long version = number(row, "source_version") + 1;
    OffsetDateTime start =
        type.equals("M2")
            ? time(row, "start_time")
            : active ? null : time(row, "restriction_start");
    OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    if (start == null) start = now;
    OffsetDateTime end = type.equals("M2") ? time(row, "end_time") : null;
    repo.jdbc()
        .update(
            "UPDATE "
                + repo.table(type)
                + " SET status='PROCESSING',pending_action=?,source_version=?,last_error=NULL WHERE"
                + " id=?",
            action,
            version,
            id);
    if (type.equals("M3"))
      repo.jdbc().update("UPDATE repair_orders SET restriction_start=? WHERE id=?", start, id);
    long intent =
        repo.intent(
            type,
            id,
            version,
            active,
            number(row, "classroom_id"),
            (Long) row.get("seat_id"),
            start,
            end,
            user,
            requestId,
            action,
            string(row, "status"),
            target,
            now);
    return new Mutation(type, id, intent);
  }
}
