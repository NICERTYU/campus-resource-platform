package cn.campus.workflow;

import static cn.campus.workflow.Model.*;
import static cn.campus.workflow.WorkflowRepository.*;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class WorkflowService {
  private final WorkflowRepository repo;
  private final ResourceClient resource;
  private final WorkflowWrites writes;
  private final RestrictionCommands restrictions;
  private final Clock clock;
  private final OutboxProcessor outbox;
  private final TransactionTemplate tx;
  private final ApprovalPolicy approval;

  WorkflowService(
      WorkflowRepository repo,
      ResourceClient resource,
      WorkflowWrites writes,
      RestrictionCommands restrictions,
      Clock clock,
      OutboxProcessor outbox,
      TransactionTemplate tx,
      ApprovalPolicy approval) {
    this.repo = repo;
    this.resource = resource;
    this.writes = writes;
    this.restrictions = restrictions;
    this.clock = clock;
    this.outbox = outbox;
    this.tx = tx;
    this.approval = approval;
  }

  List<ApplicationView> applications(User user) {
    return applications(user, 1, 50);
  }

  List<ApplicationView> applications(User user, int page, int pageSize) {
    return repo.applications(user, pageSize, Rules.pageOffset(page, pageSize));
  }

  Result createApplication(User user, String key, ApplicationInput input, String requestId) {
    if (!user.has("APPLICANT") && !user.has("ADMIN")) throw ApiException.forbidden();
    Result replay = writes.replay(user, "M2:create", key, input);
    if (replay != null) return replay;
    if (input.classroomId() == null || input.classroomId() <= 0) throw ApiException.bad("请选择教室");
    Classroom room = resource.classroom(input.classroomId(), requestId);
    Rules.classroomAccess(user, room);
    Rules.applicationTime(input.startTime(), input.endTime(), room, clock);
    String purpose = Rules.text(input.purpose(), 1000, true);
    return writes.write(
        user,
        "M2:create",
        key,
        input,
        requestId,
        true,
        () -> {
          long id =
              repo.jdbc()
                  .queryForObject(
                      """
                      INSERT INTO classroom_applications(classroom_id,classroom_name,applicant_id,applicant_name,
                        start_time,end_time,purpose,status,total_steps,applicant_department,approval_deadline)
                        VALUES(?,?,?,?,?,?,?,'PENDING',?,?,?) RETURNING id
                      """,
                      Long.class,
                      room.id(),
                      room.name(),
                      user.id(),
                      user.displayName(),
                      input.startTime(),
                      input.endTime(),
                      purpose,
                      approval.steps,
                      user.department(),
                      approval.deadline(OffsetDateTime.now(clock), input.startTime()));
          repo.audit(user, "M2", id, "CREATE", requestId);
          repo.history(id, 1, 0, "CREATE", user, null, requestId, OffsetDateTime.now(clock));
          return new Mutation("M2", id, null);
        });
  }

  Result applicationAction(
      User user, long id, String action, String key, ReviewInput input, String requestId) {
    if (!action.equals("withdraw")) Rules.admin(user);
    Result replay =
        writes.replay(user, "M2:" + id + ":" + action, key, input == null ? Map.of() : input);
    if (replay != null) return replay;
    String comment = Rules.text(input == null ? null : input.comment(), 1000, false);
    return writes.write(
        user,
        "M2:" + id + ":" + action,
        key,
        input == null ? Map.of() : input,
        requestId,
        false,
        () -> {
          var row = repo.locked("M2", id);
          String current = string(row, "status");
          if (action.equals("withdraw")
              && !user.has("ADMIN")
              && number(row, "applicant_id") != user.id()) throw ApiException.forbidden();
          if (!action.equals("withdraw")) {
            checkRevision(row, input == null ? null : input.revision());
            if (!approval.allowed(
                user,
                (int) number(row, "current_step"),
                (int) number(row, "total_steps"),
                string(row, "applicant_department"))) throw ApiException.forbidden();
            Rules.require(current, "PENDING");
            if (!time(row, "approval_deadline").toInstant().isAfter(clock.instant()))
              throw ApiException.conflict("申请已到审批截止时间，请刷新查看撤销结果");
          }
          switch (action) {
            case "reject" -> {
              if (number(row, "total_steps") > 1) Rules.text(comment, 1000, true);
              recordReview(row, id, user, "REJECT", comment, requestId);
              repo.jdbc()
                  .update(
                      "UPDATE classroom_applications SET"
                          + " status='REJECTED',comment=?,last_error=NULL WHERE id=?",
                      comment,
                      id);
              repo.audit(user, "M2", id, "REJECT", requestId);
              return new Mutation("M2", id, null);
            }
            case "refer" -> {
              if (number(row, "total_steps") != 2 || number(row, "current_step") != 1)
                throw ApiException.conflict("只有院系初审可以转资源协调");
              Rules.text(comment, 1000, true);
              recordReview(row, id, user, "REFER", comment, requestId);
              repo.jdbc()
                  .update(
                      "UPDATE classroom_applications SET current_step=2,comment=?,last_error=NULL"
                          + " WHERE id=?",
                      comment,
                      id);
              repo.audit(user, "M2", id, "REFER", requestId);
              return new Mutation("M2", id, null);
            }
            case "approve" -> {
              if (!time(row, "start_time").toInstant().isAfter(clock.instant()))
                throw ApiException.conflict("申请开始时间已到，不能再审批");
              repo.jdbc()
                  .update("UPDATE classroom_applications SET comment=? WHERE id=?", comment, id);
              recordReview(row, id, user, "APPROVE", comment, requestId);
              if (number(row, "current_step") < number(row, "total_steps"))
                repo.audit(user, "M2", id, "APPROVE_STEP", requestId);
              return restrictions.stage(
                  "M2", id, row, true, user, requestId, "APPROVE", "APPROVED");
            }
            case "return" -> {
              Rules.text(comment, 1000, true);
              recordReview(row, id, user, "RETURN", comment, requestId);
              boolean first = number(row, "current_step") == 1;
              repo.jdbc()
                  .update(
                      "UPDATE classroom_applications SET"
                          + " status=?,current_step=1,comment=?,last_error=NULL WHERE id=?",
                      first ? "RETURNED" : "PENDING",
                      comment,
                      id);
              repo.audit(user, "M2", id, "RETURN", requestId);
              return new Mutation("M2", id, null);
            }
            case "withdraw" -> {
              if (!List.of("PENDING", "RETURNED", "APPROVED", "PROCESSING").contains(current)
                  || (current.equals("PROCESSING")
                      && (number(row, "total_steps") == 1
                          || !"APPROVE".equals(string(row, "pending_action")))))
                throw ApiException.conflict("当前状态不能撤销申请");
              recordReview(row, id, user, "WITHDRAW", null, requestId);
              if (current.equals("PROCESSING")) {
                supersede(id);
                return restrictions.stage(
                    "M2", id, row, false, user, requestId, "WITHDRAW", "WITHDRAWN");
              }
              if (current.equals("APPROVED")) {
                if (!time(row, "start_time").toInstant().isAfter(clock.instant()))
                  throw ApiException.conflict("已批准申请只能在开始前撤销");
                return restrictions.stage(
                    "M2", id, row, false, user, requestId, "WITHDRAW", "WITHDRAWN");
              }
              repo.jdbc()
                  .update(
                      "UPDATE classroom_applications SET status='WITHDRAWN',last_error=NULL WHERE"
                          + " id=?",
                      id);
              repo.audit(user, "M2", id, "WITHDRAW", requestId);
              return new Mutation("M2", id, null);
            }
            default -> throw ApiException.bad("未知申请操作");
          }
        });
  }

  ApprovalPolicyView approvalPolicy(User user) {
    return approval.view(user);
  }

  List<ApprovalHistory> applicationHistory(User user, long id) {
    return repo.history(user, id);
  }

  List<AuditLog> auditLogs(User user, int page, int pageSize) {
    Rules.admin(user);
    return repo.auditLogs(pageSize, Rules.pageOffset(page, pageSize));
  }

  private void checkRevision(Map<String, Object> row, Long revision) {
    if (revision == null && number(row, "total_steps") == 1) return;
    if (revision == null) throw ApiException.bad("审批操作必须提供 revision");
    if (revision != number(row, "revision")) throw ApiException.conflict("申请已被更新，请刷新后重新操作");
  }

  private void recordReview(
      Map<String, Object> row,
      long id,
      User actor,
      String action,
      String comment,
      String requestId) {
    long revision = number(row, "revision") + 1;
    repo.jdbc().update("UPDATE classroom_applications SET revision=? WHERE id=?", revision, id);
    repo.history(
        id,
        (int) number(row, "current_step"),
        revision,
        action,
        actor,
        comment,
        requestId,
        OffsetDateTime.now(clock));
  }

  Result resubmit(User user, long id, String key, ResubmitInput input, String requestId) {
    if (!user.has("APPLICANT") && !user.has("ADMIN")) throw ApiException.forbidden();
    Result replay = writes.replay(user, "M2:" + id + ":resubmit", key, input);
    if (replay != null) return replay;
    var existing = repo.jdbc().queryForList("SELECT * FROM classroom_applications WHERE id=?", id);
    if (existing.isEmpty()) throw new ApiException(404, "NOT_FOUND", "记录不存在");
    var snapshot = existing.getFirst();
    if (number(snapshot, "applicant_id") != user.id()) throw ApiException.forbidden();
    Classroom room = resource.classroom(number(snapshot, "classroom_id"), requestId);
    Rules.classroomAccess(user, room);
    Rules.applicationTime(time(snapshot, "start_time"), time(snapshot, "end_time"), room, clock);
    String purpose = Rules.text(input.purpose(), 1000, true);
    return writes.write(
        user,
        "M2:" + id + ":resubmit",
        key,
        input,
        requestId,
        false,
        () -> {
          var row = repo.locked("M2", id);
          if (number(row, "applicant_id") != user.id()) throw ApiException.forbidden();
          checkRevision(row, input.revision());
          Rules.require(string(row, "status"), "RETURNED");
          if (!time(row, "approval_deadline").toInstant().isAfter(clock.instant()))
            throw ApiException.conflict("申请已超过审批期限");
          recordReview(row, id, user, "RESUBMIT", purpose, requestId);
          repo.jdbc()
              .update(
                  "UPDATE classroom_applications SET"
                      + " status='PENDING',current_step=1,purpose=?,applicant_department=?,last_error=NULL"
                      + " WHERE id=?",
                  purpose,
                  user.department(),
                  id);
          repo.audit(user, "M2", id, "RESUBMIT", requestId);
          return new Mutation("M2", id, null);
        });
  }

  private void supersede(long id) {
    repo.jdbc()
        .update(
            "UPDATE outbox SET status='SUPERSEDED',lease_until=NULL WHERE source_type='M2' AND"
                + " source_id=? AND status IN ('PENDING','SENDING')",
            id);
  }

  void expireApplication(long id) {
    Long intent =
        tx.execute(
            status -> {
              var row = repo.locked("M2", id);
              String current = string(row, "status");
              if (time(row, "approval_deadline").toInstant().isAfter(clock.instant())
                  || (!List.of("PENDING", "RETURNED").contains(current)
                      && !(current.equals("PROCESSING")
                          && "APPROVE".equals(string(row, "pending_action"))))) return null;
              String requestId = "m2-expire-" + id + "-" + number(row, "revision");
              recordReview(row, id, null, "EXPIRE", null, requestId);
              long actor = number(row, "applicant_id");
              if (current.equals("PROCESSING")) {
                supersede(id);
                User owner =
                    new User(
                        actor,
                        "",
                        string(row, "applicant_name"),
                        string(row, "applicant_department"),
                        List.of("APPLICANT"));
                return restrictions
                    .stage("M2", id, row, false, owner, requestId, "EXPIRE", "EXPIRED")
                    .outboxId();
              }
              repo.jdbc()
                  .update(
                      "UPDATE classroom_applications SET"
                          + " status='EXPIRED',pending_action=NULL,last_error=NULL WHERE id=?",
                      id);
              repo.audit(actor, "M2", id, "EXPIRE", requestId);
              return null;
            });
    if (intent != null) outbox.process(intent);
  }
}
