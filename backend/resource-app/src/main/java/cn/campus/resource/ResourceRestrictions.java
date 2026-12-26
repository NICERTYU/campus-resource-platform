package cn.campus.resource;

import static cn.campus.resource.Models.*;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Applies versioned M2 and M3 commands under the same classroom lock as reservations. */
@Service
class ResourceRestrictions {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final ResourceService resources;
  private final ClassroomOccupancy occupancy;
  private final ResourceWrites writes;

  ResourceRestrictions(
      JdbcTemplate db,
      PlatformTransactionManager manager,
      Clock clock,
      ResourceService resources,
      ClassroomOccupancy occupancy,
      ResourceWrites writes) {
    this.db = db;
    this.tx = new TransactionTemplate(manager);
    this.clock = clock;
    this.resources = resources;
    this.occupancy = occupancy;
    this.writes = writes;
  }

  private Timestamp stamp(Instant value) {
    return Timestamp.from(value);
  }

  private Timestamp stamp(OffsetDateTime value) {
    return value == null ? null : stamp(value.toInstant());
  }

  RestrictionResult restriction(String type, long sourceId, RestrictionInput input) {
    if (!List.of("M2", "M3").contains(type)
        || sourceId <= 0
        || input.version() <= 0
        || input.startTime() == null
        || input.requestId() == null
        || !input.requestId().matches("[A-Za-z0-9._:-]{1,100}")) throw ApiError.bad("限制命令参数不正确");
    boolean systemRelease = Boolean.TRUE.equals(input.systemRelease());
    if (systemRelease && (!type.equals("M2") || input.active()))
      throw ApiError.bad("系统补偿仅支持解除 M2 占用");
    if (input.seatId() != null && (!type.equals("M3") || input.seatId() <= 0))
      throw ApiError.bad("仅维修限制可指定有效座位");
    if (type.equals("M2")) TimeRules.interval(input.startTime(), input.endTime());
    else if (input.endTime() != null) throw ApiError.bad("维修限制的结束时间应为空");
    return tx.execute(
        status -> {
          writes.advisory("restriction:" + type + ":" + sourceId);
          occupancy.lockRoom(input.classroomId());
          var digestParts =
              new java.util.ArrayList<Object>(
                  Arrays.asList(
                      type,
                      sourceId,
                      input.version(),
                      input.active(),
                      input.classroomId(),
                      input.startTime().toInstant(),
                      input.endTime() == null ? null : input.endTime().toInstant(),
                      input.actorId()));
          // Preserve hashes of pre-upgrade, room-wide commands.
          if (input.seatId() != null) digestParts.add(input.seatId());
          if (systemRelease) digestParts.add("SYSTEM_RELEASE");
          String digest = writes.hash(digestParts);
          var existing =
              db.queryForList(
                  "SELECT version,active,classroom_id,seat_id,command_hash,start_time FROM restrictions"
                      + " WHERE source_type=? AND source_id=?",
                  type,
                  sourceId);
          var row = existing.isEmpty() ? null : existing.getFirst();
          if (row != null
              && ((Number) row.get("version")).longValue() == input.version()
              && digest.equals(row.get("command_hash"))) {
            // A committed command can lose its response. Acknowledging it performs no writes,
            // even if the original actor's account has since changed.
            return new RestrictionResult(input.version(), (Boolean) row.get("active"), false);
          }
          Long auditActorId;
          long restrictionActorId;
          User actor = null;
          if (systemRelease) {
            if (db.queryForList("SELECT id FROM users WHERE id=?", Long.class, input.actorId())
                .isEmpty()) throw ApiError.missing();
            auditActorId = null;
            restrictionActorId = input.actorId();
          } else {
            actor = resources.user(input.actorId());
            if (type.equals("M2")) {
              if (input.active()) resources.require(actor, "ADMIN");
              else if (!actor.has("APPLICANT") && !actor.has("ADMIN")) throw ApiError.forbidden();
            } else if (!input.active()) resources.require(actor, "ADMIN");
            else if (!actor.has("TECHNICIAN") && !actor.has("ADMIN")) throw ApiError.forbidden();
            auditActorId = actor.id();
            restrictionActorId = actor.id();
          }
          if (row != null) {
            long version = ((Number) row.get("version")).longValue();
            if (((Number) row.get("classroom_id")).longValue() != input.classroomId())
              throw ApiError.conflict("限制来源所属教室不能变更");
            if (!java.util.Objects.equals(row.get("seat_id"), input.seatId()))
              throw ApiError.conflict("限制来源所属座位不能变更");
            if (input.version() < version) {
              resources.sweepLocked(input.classroomId(), input.requestId());
              return new RestrictionResult(version, (Boolean) row.get("active"), false);
            }
            if (input.version() == version)
              throw new ApiError(409, "VERSION_CONFLICT", "同一版本参数不一致");
          }
          if (row == null && input.seatId() != null
              && !db.queryForObject(
                  "SELECT EXISTS(SELECT 1 FROM seats WHERE classroom_id=? AND id=?)",
                  Boolean.class, input.classroomId(), input.seatId()))
            throw ApiError.bad("维修座位不属于该教室");
          if (!type.equals("M3") || !input.active())
            resources.sweepLocked(input.classroomId(), input.requestId());
          Classroom classroom = resources.room(input.classroomId());
          if (input.active() && type.equals("M2")) {
            resources.access(actor, classroom);
            TimeRules.opening(classroom, input.startTime(), input.endTime());
            if (input.endTime().toInstant().isBefore(clock.instant()))
              throw ApiError.conflict("申请时段已经结束");
            boolean reservationConflict =
                db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM reservations r JOIN seats s ON s.id=r.seat_id"
                        + " WHERE s.classroom_id=? AND r.start_time<? AND r.end_time>? AND r.status"
                        + " IN('PENDING','CHECKED_IN'))",
                    Boolean.class,
                    classroom.id(),
                    stamp(input.endTime()),
                    stamp(input.startTime()));
            boolean restrictionConflict =
                db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM restrictions WHERE classroom_id=? AND active AND"
                        + " NOT(source_type=? AND source_id=?) AND start_time<? AND (end_time IS"
                        + " NULL OR end_time>?))",
                    Boolean.class,
                    classroom.id(),
                    type,
                    sourceId,
                    stamp(input.endTime()),
                    stamp(input.startTime()));
            if (reservationConflict || restrictionConflict)
              throw new ApiError(
                  409,
                  "ROOM_OCCUPIED",
                  reservationConflict ? "申请时段已有座位预约，请协调或改选时段" : "申请时段已有整室占用或维修限制，请协调或改选教室");
          }
          Instant start =
              type.equals("M3") && input.active() && existing.isEmpty()
                  ? clock.instant()
                  : input.startTime().toInstant();
          if (type.equals("M3") && !existing.isEmpty())
            start = ((Timestamp) existing.getFirst().get("start_time")).toInstant();
          db.update(
              "INSERT INTO"
                  + " restrictions(source_type,source_id,version,active,classroom_id,seat_id,start_time,end_time,command_hash,actor_id,request_id,updated_at,released_at)"
                  + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(source_type,source_id) DO UPDATE"
                  + " SET version=excluded.version,active=excluded.active,start_time=excluded.start_time,end_time=excluded.end_time,command_hash=excluded.command_hash,actor_id=excluded.actor_id,request_id=excluded.request_id,updated_at=excluded.updated_at,released_at=excluded.released_at",
              type,
              sourceId,
              input.version(),
              input.active(),
              input.classroomId(),
              input.seatId(),
              stamp(start),
              stamp(input.endTime()),
              digest,
              restrictionActorId,
              input.requestId(),
              stamp(clock.instant()),
              input.active() ? null : stamp(clock.instant()));
          if (type.equals("M3") && input.active())
            resources.sweepLocked(input.classroomId(), input.requestId());
          writes.audit(
              auditActorId,
              input.active() ? "RESTRICTION_ESTABLISHED" : "RESTRICTION_RELEASED",
              type,
              sourceId,
              input.requestId());
          return new RestrictionResult(input.version(), input.active(), true);
        });
  }
}
