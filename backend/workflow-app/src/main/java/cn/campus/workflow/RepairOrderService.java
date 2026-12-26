package cn.campus.workflow;

import static cn.campus.workflow.Model.*;
import static cn.campus.workflow.WorkflowRepository.*;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
class RepairOrderService {
  private final WorkflowRepository repo;
  private final ResourceClient resource;
  private final WorkflowWrites writes;
  private final RestrictionCommands restrictions;
  private final Clock clock;
  private final RepairTimeoutPolicy repairTimeout;

  RepairOrderService(
      WorkflowRepository repo,
      ResourceClient resource,
      WorkflowWrites writes,
      RestrictionCommands restrictions,
      Clock clock,
      RepairTimeoutPolicy repairTimeout) {
    this.repo = repo;
    this.resource = resource;
    this.writes = writes;
    this.restrictions = restrictions;
    this.clock = clock;
    this.repairTimeout = repairTimeout;
  }

  List<RepairView> repairs(User user, int page, int pageSize) {
    return repo.repairs(user, pageSize, Rules.pageOffset(page, pageSize));
  }

  List<RepairHistory> repairHistory(User user, long id) {
    return repo.repairHistory(user, id);
  }

  Result createRepair(User user, String key, RepairInput input, String requestId) {
    if (!user.has("STUDENT")) throw ApiException.forbidden();
    Result replay = writes.replay(user, "M3:create", key, input);
    if (replay != null) return replay;
    if (input.classroomId() == null || input.classroomId() <= 0) throw ApiException.bad("请选择教室");
    Classroom room = resource.classroom(input.classroomId(), requestId);
    Rules.classroomAccess(user, room);
    String description = Rules.text(input.description(), 2000, true);
    String seatLabel =
        input.seatId() == null
            ? null
            : resource.repairSeats(room.id(), requestId).stream()
                .filter(seat -> seat.id() == input.seatId())
                .findFirst()
                .orElseThrow(() -> ApiException.bad("请选择该教室的有效座位"))
                .label();
    OffsetDateTime createdAt = OffsetDateTime.now(clock);
    return writes.write(
        user,
        "M3:create",
        key,
        input,
        requestId,
        true,
        () -> {
          long id =
              repo.jdbc()
                  .queryForObject(
                      """
                      INSERT INTO repair_orders(classroom_id,classroom_name,seat_id,seat_label,reporter_id,reporter_name,description,status,created_at,repair_deadline)
                      VALUES(?,?,?,?,?,?,?,'REPORTED',?,?) RETURNING id
                      """,
                      Long.class,
                      room.id(),
                      room.name(),
                      input.seatId(),
                      seatLabel,
                      user.id(),
                      user.displayName(),
                      description,
                      createdAt,
                      repairTimeout.deadline(createdAt));
          repo.audit(user, "M3", id, "CREATE", requestId);
          return new Mutation("M3", id, null);
        });
  }

  Result assign(User user, long id, String key, AssignmentInput input, String requestId) {
    Rules.admin(user);
    // Preserve fingerprints persisted by the original one-field assignment request.
    Object signatureInput =
        input.reason() == null && input.expectedTechnicianId() == null
            ? java.util.Collections.singletonMap("technicianId", input.technicianId())
            : input;
    Result replay = writes.replay(user, "M3:" + id + ":assign", key, signatureInput);
    if (replay != null) return replay;
    if (input.technicianId() == null) throw ApiException.bad("请选择维修人员");
    User technician =
        resource.users(requestId).stream()
            .filter(u -> u.id() == input.technicianId() && u.has("TECHNICIAN"))
            .findFirst()
            .orElseThrow(() -> ApiException.bad("指定用户没有维修人员资格"));
    return writes.write(
        user,
        "M3:" + id + ":assign",
        key,
        signatureInput,
        requestId,
        false,
        () -> {
          var row = repo.locked("M3", id);
          String current = string(row, "status");
          if (!current.equals("REPORTED") && !current.equals("ASSIGNED"))
            throw ApiException.conflict("只可分派待派单或已派单工单");
          Long previous = row.get("technician_id") == null ? null : number(row, "technician_id");
          boolean reassign = current.equals("ASSIGNED");
          String reason = Rules.text(input.reason(), 1000, reassign);
          if (reassign && !java.util.Objects.equals(previous, input.expectedTechnicianId()))
            throw ApiException.conflict("维修人员已更新，请刷新后重新改派");
          if (reassign && java.util.Objects.equals(previous, technician.id()))
            throw ApiException.bad("请选择不同的维修人员");
          repo.jdbc()
              .update(
                  "UPDATE repair_orders SET"
                      + " status='ASSIGNED',technician_id=?,technician_name=?,last_error=NULL WHERE"
                      + " id=?",
                  technician.id(),
                  technician.displayName(),
                  id);
          String action = reassign ? "REASSIGN" : "ASSIGN";
          repo.audit(user, "M3", id, action, requestId);
          repo.repairHistory(
              user,
              id,
              action,
              previous,
              technician.id(),
              reason,
              requestId,
              OffsetDateTime.now(clock));
          return new Mutation("M3", id, null);
        });
  }

  Result repairAction(
      User user, long id, String action, String key, Object input, String requestId) {
    if (action.equals("accept") || action.equals("return")) Rules.admin(user);
    if ((action.equals("start") || action.equals("complete")) && !user.has("TECHNICIAN"))
      throw ApiException.forbidden();
    String requestAction = "M3:" + id + ":" + action;
    Object signatureInput = input == null ? Map.of() : input;
    Result replay = writes.replay(user, requestAction, key, signatureInput);
    if (replay != null) return replay;
    String note =
        input instanceof CompletionInput completion
            ? Rules.text(completion.note(), 2000, true)
            : null;
    String comment =
        input instanceof CommentInput c
            ? Rules.text(c.comment(), 1000, action.equals("return"))
            : null;
    if (action.equals("return") && comment == null) throw ApiException.bad("请填写返修原因");
    return writes.write(
        user,
        requestAction,
        key,
        signatureInput,
        requestId,
        false,
        () -> {
          var row = repo.locked("M3", id);
          String current = string(row, "status");
          if (action.equals("start") || action.equals("complete")) {
            Object technician = row.get("technician_id");
            if (technician == null
                || ((Number) technician).longValue() != user.id()) throw ApiException.forbidden();
          }
          switch (action) {
            case "start" -> {
              Rules.require(current, "ASSIGNED");
              return restrictions.stage("M3", id, row, true, user, requestId, "START", "IN_PROGRESS");
            }
            case "complete" -> {
              Rules.require(current, "IN_PROGRESS");
              repo.jdbc()
                  .update(
                      "UPDATE repair_orders SET status='AWAITING_ACCEPTANCE',note=?,last_error=NULL"
                          + " WHERE id=?",
                      note,
                      id);
              repo.audit(user, "M3", id, "COMPLETE", requestId);
              return new Mutation("M3", id, null);
            }
            case "accept" -> {
              Rules.require(current, "AWAITING_ACCEPTANCE");
              repo.jdbc().update("UPDATE repair_orders SET comment=? WHERE id=?", comment, id);
              return restrictions.stage("M3", id, row, false, user, requestId, "ACCEPT", "ACCEPTED");
            }
            case "return" -> {
              Rules.require(current, "AWAITING_ACCEPTANCE");
              repo.jdbc()
                  .update(
                      "UPDATE repair_orders SET status='IN_PROGRESS',comment=?,last_error=NULL"
                          + " WHERE id=?",
                      comment,
                      id);
              repo.audit(user, "M3", id, "RETURN", requestId);
              Long technician =
                  row.get("technician_id") == null ? null : number(row, "technician_id");
              repo.repairHistory(
                  user,
                  id,
                  "RETURN",
                  technician,
                  technician,
                  comment,
                  requestId,
                  OffsetDateTime.now(clock));
              return new Mutation("M3", id, null);
            }
            default -> throw ApiException.bad("未知工单操作");
          }
        });
  }
}
