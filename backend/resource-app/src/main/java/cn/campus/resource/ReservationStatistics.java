package cn.campus.resource;

import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class ReservationStatistics {
  private final ResourceService service;
  private final JdbcTemplate db;

  ReservationStatistics(ResourceService service, JdbcTemplate db) {
    this.service = service;
    this.db = db;
  }

  record Span(Instant start, Instant end) {}

  record Row(
      long classroomId,
      String classroomName,
      long reservationCount,
      long cancelledCount,
      long noShowCount,
      long maintenanceCancelledCount,
      double bookedSeatHours,
      double capacitySeatHours,
      double maintenanceSeatHours,
      Double utilization) {}

  record Report(LocalDate startDate, LocalDate endDate, List<Row> rows) {}

  record SeatRow(
      long classroomId, String classroomName, long seatCount, double reservedHours,
      double usedHours, double utilizationRate, long cancelledCount, long noShowCount,
      double maintenanceHours, OffsetDateTime from, OffsetDateTime to) {}

  private record Metrics(Row row, long seats, double usedHours, double maintenanceHours) {
    SeatRow byTime(OffsetDateTime from, OffsetDateTime to) {
      return new SeatRow(
          row.classroomId(), row.classroomName(), seats, row.bookedSeatHours(), usedHours,
          row.capacitySeatHours() == 0 ? 0 : usedHours / row.capacitySeatHours(),
          row.cancelledCount(), row.noShowCount(), maintenanceHours, from, to);
    }
  }

  @GetMapping("/seat-statistics")
  public List<SeatRow> seats(
      Authentication auth,
      @RequestParam(required = false) Long classroomId,
      @RequestParam OffsetDateTime from,
      @RequestParam OffsetDateTime to) {
    service.require(service.byUsername(auth.getName()), "ADMIN");
    TimeRules.interval(from, to);
    if (Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0)
      throw ApiError.bad("统计时间范围不能超过31天");
    return calculate(classroomId, from.toInstant(), to.toInstant(), false).stream()
        .map(m -> m.byTime(from, to))
        .toList();
  }

  @GetMapping("/reservation-statistics")
  public Report report(
      Authentication auth,
      @RequestParam LocalDate startDate,
      @RequestParam LocalDate endDate,
      @RequestParam(required = false) Long classroomId) {
    service.require(service.byUsername(auth.getName()), "ADMIN");
    if (startDate == null
        || endDate == null
        || endDate.isBefore(startDate)
        || ChronoUnit.DAYS.between(startDate, endDate) >= 31)
      throw ApiError.bad("请选择首尾有效且不超过31天的统计日期");
    if (classroomId != null) service.room(classroomId);
    Instant from = startDate.atStartOfDay(TimeRules.CAMPUS).toInstant();
    Instant to = endDate.plusDays(1).atStartOfDay(TimeRules.CAMPUS).toInstant();
    var rows = calculate(classroomId, from, to, true).stream().map(Metrics::row).toList();
    return new Report(startDate, endDate, rows);
  }

  private List<Metrics> calculate(Long classroomId, Instant from, Instant to, boolean countByStart) {
    LocalDate startDate = from.atZone(TimeRules.CAMPUS).toLocalDate();
    LocalDate endDate = to.minusNanos(1).atZone(TimeRules.CAMPUS).toLocalDate();
    Instant now = service.now();
    var rooms =
        db.queryForList(
            "SELECT c.*,(SELECT count(*) FROM seats s WHERE s.classroom_id=c.id AND s.enabled)"
                + " capacity FROM classrooms c WHERE (?::bigint IS NULL OR c.id=?) ORDER BY c.id",
            classroomId,
            classroomId);
    var rows = new ArrayList<Metrics>();
    for (var room : rooms) {
      long id = ((Number) room.get("id")).longValue();
      long capacity =
          Boolean.TRUE.equals(room.get("enabled"))
              ? ((Number) room.get("capacity")).longValue()
              : 0;
      LocalTime open = ((java.sql.Time) room.get("open_time")).toLocalTime();
      LocalTime close = ((java.sql.Time) room.get("close_time")).toLocalTime();
      List<Span> openings = new ArrayList<>();
      for (LocalDate day = startDate; !day.isAfter(endDate); day = day.plusDays(1)) {
        Instant start = day.atTime(open).atZone(TimeRules.CAMPUS).toInstant();
        Instant end = day.atTime(close).atZone(TimeRules.CAMPUS).toInstant();
        if (start.isBefore(from)) start = from;
        if (end.isAfter(to)) end = to;
        if (start.isBefore(end)) openings.add(new Span(start, end));
      }
      var counts =
          db.queryForMap(
              "SELECT count(*) total,count(*) FILTER(WHERE r.status='CANCELLED') cancelled,"
                  + " count(*) FILTER(WHERE r.status='NO_SHOW') no_show,"
                  + " count(*) FILTER(WHERE r.cancel_reason='MAINTENANCE') maintenance"
                  + " FROM reservations r JOIN seats s ON s.id=r.seat_id"
                  + " WHERE s.classroom_id=? AND "
                  + (countByStart ? "r.start_time>=?" : "r.end_time>?")
                  + " AND r.start_time<?",
              id,
              Timestamp.from(from),
              Timestamp.from(to));
      var booked = new ArrayList<Span>();
      var used = new ArrayList<Span>();
      db.query(
              "SELECT r.start_time,r.end_time,r.status FROM reservations r JOIN seats s ON s.id=r.seat_id"
                  + " WHERE s.classroom_id=? AND s.enabled AND r.start_time<? AND r.end_time>?"
                  + " AND (r.status IN('CHECKED_IN','COMPLETED') OR (r.status='PENDING'"
                  + " AND r.check_in_deadline>?))",
              rs -> {
                Span slot = new Span(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2).toInstant());
                booked.add(slot);
                if (!"PENDING".equals(rs.getString(3))) used.add(slot);
              },
              id,
              Timestamp.from(to),
              Timestamp.from(from),
              Timestamp.from(now));
      var repairs = new Maintenance();
      db.query(
          """
          SELECT r.start_time, LEAST(COALESCE(r.released_at, ?), ?) AS finish,
                 r.seat_id, s.enabled
          FROM restrictions r
          LEFT JOIN seats s ON s.id = r.seat_id AND s.classroom_id = r.classroom_id
          WHERE r.classroom_id = ? AND r.source_type = 'M3' AND r.start_time < ?
            AND COALESCE(r.released_at, ?) > ?
          """,
          rs -> {
            var span = new Span(rs.getTimestamp("start_time").toInstant(),
                rs.getTimestamp("finish").toInstant());
            repairs.add(span, rs.getObject("seat_id", Long.class), rs.getBoolean("enabled"));
          },
          Timestamp.from(now),
          Timestamp.from(now),
          id,
          Timestamp.from(to),
          Timestamp.from(now),
          Timestamp.from(from));
      double capacityHours = hours(openings, List.of(new Span(from, to))) * capacity;
      double usedHours = capacity == 0 ? 0 : hours(used, openings);
      double bookedHours = capacity == 0 ? 0 : hours(booked, openings);
      double maintenanceHours = hours(merge(repairs.all), openings);
      var row = new Row(
              id,
              room.get("name").toString(),
              number(counts, "total"),
              number(counts, "cancelled"),
              number(counts, "no_show"),
              number(counts, "maintenance"),
              bookedHours,
              capacityHours,
              repairs.seatHours(capacity, openings),
              capacityHours == 0 ? null : bookedHours / capacityHours);
      rows.add(new Metrics(row, capacity, usedHours, maintenanceHours));
    }
    return rows;
  }

  private static final class Maintenance {
    final List<Span> all = new ArrayList<>();
    final List<Span> wholeRoom = new ArrayList<>();
    final Map<Long, List<Span>> bySeat = new HashMap<>();

    void add(Span span, Long seatId, boolean enabled) {
      all.add(span);
      if (seatId == null) wholeRoom.add(span);
      else if (enabled) bySeat.computeIfAbsent(seatId, key -> new ArrayList<>()).add(span);
    }

    double seatHours(long capacity, List<Span> openings) {
      if (capacity == 0) return 0;
      // Only seats with individual repairs need their own union with room-wide intervals.
      var room = merge(wholeRoom);
      double total = hours(room, openings) * (capacity - bySeat.size());
      for (var spans : bySeat.values()) {
        var combined = new ArrayList<>(room);
        combined.addAll(spans);
        total += hours(merge(combined), openings);
      }
      return total;
    }
  }

  private static long number(Map<String, Object> values, String name) {
    return ((Number) values.get(name)).longValue();
  }

  static List<Span> merge(List<Span> spans) {
    var sorted =
        spans.stream()
            .filter(s -> s.end().isAfter(s.start()))
            .sorted(Comparator.comparing(Span::start))
            .toList();
    var result = new ArrayList<Span>();
    for (var span : sorted) {
      if (result.isEmpty() || result.getLast().end().isBefore(span.start())) result.add(span);
      else {
        Span previous = result.removeLast();
        result.add(
            new Span(
                previous.start(),
                previous.end().isAfter(span.end()) ? previous.end() : span.end()));
      }
    }
    return result;
  }

  static double hours(List<Span> spans, List<Span> openings) {
    double seconds = 0;
    for (var span : spans)
      for (var opening : openings) {
        Instant start = span.start().isAfter(opening.start()) ? span.start() : opening.start();
        Instant end = span.end().isBefore(opening.end()) ? span.end() : opening.end();
        if (end.isAfter(start)) seconds += Duration.between(start, end).toMillis() / 1000.0;
      }
    return seconds / 3600.0;
  }
}
