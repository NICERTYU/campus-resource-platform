package cn.campus.resource;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Shared classroom lock and occupancy queries for resource writes. */
@Service
class ClassroomOccupancy {
  private final JdbcTemplate db;
  private final Clock clock;

  ClassroomOccupancy(JdbcTemplate db, Clock clock) {
    this.db = db;
    this.clock = clock;
  }

  private Timestamp stamp(Instant value) {
    return Timestamp.from(value);
  }

  private Timestamp stamp(OffsetDateTime value) {
    return value == null ? null : stamp(value.toInstant());
  }

  void lockRoom(long id) {
    if (db.queryForList("SELECT id FROM classrooms WHERE id=? FOR UPDATE", Long.class, id)
        .isEmpty()) throw ApiError.missing();
  }

  List<String> restrictionTypes(long room, OffsetDateTime start, OffsetDateTime end) {
    return db.queryForList(
        "SELECT DISTINCT source_type FROM restrictions WHERE classroom_id=? AND active AND"
            + " start_time<? AND (end_time IS NULL OR end_time>?) ORDER BY source_type",
        String.class,
        room,
        stamp(end),
        stamp(start));
  }

  boolean occupied(long seat, OffsetDateTime start, OffsetDateTime end) {
    return db.queryForObject(
        "SELECT EXISTS(SELECT 1 FROM reservations WHERE seat_id=? AND start_time<? AND end_time>?"
            + " AND (status='CHECKED_IN' OR (status='PENDING' AND check_in_deadline>?)))",
        Boolean.class,
        seat,
        stamp(end),
        stamp(start),
        stamp(clock.instant()));
  }

  Set<Long> occupiedSeats(long roomId, OffsetDateTime start, OffsetDateTime end) {
    return new HashSet<>(
        db.queryForList(
            "SELECT DISTINCT r.seat_id FROM reservations r JOIN seats s ON s.id=r.seat_id"
                + " WHERE s.classroom_id=? AND r.start_time<? AND r.end_time>?"
                + " AND (r.status='CHECKED_IN' OR (r.status='PENDING' AND r.check_in_deadline>?))",
            Long.class,
            roomId,
            stamp(end),
            stamp(start),
            stamp(clock.instant())));
  }

  boolean liveRecords(long room) {
    return db.queryForObject(
        "SELECT EXISTS(SELECT 1 FROM reservations r JOIN seats s ON s.id=r.seat_id WHERE"
            + " s.classroom_id=? AND r.status IN('PENDING','CHECKED_IN') AND r.end_time>?) OR"
            + " EXISTS(SELECT 1 FROM restrictions WHERE classroom_id=? AND active AND (end_time IS"
            + " NULL OR end_time>?))",
        Boolean.class,
        room,
        stamp(clock.instant()),
        room,
        stamp(clock.instant()));
  }
}
