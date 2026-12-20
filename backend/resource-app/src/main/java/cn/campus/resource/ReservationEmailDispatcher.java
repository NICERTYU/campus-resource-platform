package cn.campus.resource;

import jakarta.mail.MessagingException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ReservationEmailDispatcher {
  private final JdbcTemplate db;
  private final Clock clock;
  private final ReservationMailer mail;
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(TimeRules.CAMPUS);

  ReservationEmailDispatcher(JdbcTemplate db, Clock clock, ReservationMailer mail) {
    this.db = db;
    this.clock = clock;
    this.mail = mail;
  }

  private record Claim(long id, int attempt) {}
  private record Message(String recipient, String subject, String text) {}

  @Scheduled(fixedDelayString = "${campus.mail.scan-ms:5000}",
             initialDelayString = "${campus.mail.scan-ms:5000}")
  void dispatch() {
    if (!mail.available()) return;
    for (int i = 0; i < 30; i++) {
      Instant now = clock.instant();
      // One autocommit statement leases a single event. No DB transaction spans SMTP.
      var claims = db.query("""
          WITH due AS (
            SELECT id FROM reservation_notifications
            WHERE email_status IN ('QUEUED','SENDING') AND email_next_at<=?
            ORDER BY email_next_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
          )
          UPDATE reservation_notifications n SET email_status='SENDING',
            email_next_at=?,email_attempts=email_attempts+1
          FROM due WHERE n.id=due.id RETURNING n.id,n.email_attempts
          """, (rs, n) -> new Claim(rs.getLong(1), rs.getInt(2)),
          Timestamp.from(now), Timestamp.from(now.plusSeconds(120)));
      if (claims.isEmpty()) break;
      deliver(claims.getFirst());
    }
  }

  @Scheduled(fixedDelay = 60000, initialDelay = 60000)
  void clearExpired() {
    var now = Timestamp.from(clock.instant());
    db.update("DELETE FROM reservation_email_limits WHERE retry_after<=?", now);
    db.update("DELETE FROM reservation_email_settings WHERE expires_at<=?", now);
  }

  private void deliver(Claim claim) {
    var now = Timestamp.from(clock.instant());
    var messages = db.query("""
        SELECT m.address,n.type,r.start_time,r.check_in_deadline,c.name,s.label
        FROM reservation_notifications n
        JOIN reservation_email_settings m ON m.user_id=n.user_id AND m.binding=n.email_binding
        JOIN users u ON u.id=n.user_id AND u.enabled
        JOIN user_roles ur ON ur.user_id=u.id AND ur.role='STUDENT'
        JOIN reservations r ON r.id=n.reservation_id AND r.user_id=n.user_id
        JOIN seats s ON s.id=r.seat_id JOIN classrooms c ON c.id=s.classroom_id
        WHERE n.id=? AND m.code_hash IS NULL AND n.email_status='SENDING' AND n.email_attempts=?
          AND ((n.type='STARTING_SOON' AND r.status='PENDING' AND ? < r.start_time)
            OR (n.type='CHECK_IN_REMINDER' AND r.status='PENDING' AND ? < r.check_in_deadline)
            OR (n.type='NO_SHOW_CANCELLED' AND r.status='NO_SHOW'))
        """, (rs, i) -> {
          String subject = switch (rs.getString("type")) {
            case "STARTING_SOON" -> "座位预约即将开始";
            case "CHECK_IN_REMINDER" -> "座位预约尚未签到";
            case "NO_SHOW_CANCELLED" -> "未签到，预约已自动取消";
            default -> throw new IllegalStateException("未知预约事件");
          };
          String detail = rs.getString("type").equals("NO_SHOW_CANCELLED")
              ? "座位已释放，系统已记录一次违约。"
              : "请在 " + TIME.format(rs.getTimestamp("check_in_deadline").toInstant()) + " 前到场签到。";
          return new Message(rs.getString("address"), subject,
              subject + "\n" + rs.getString("name") + " · " + rs.getString("label")
              + "\n开始时间（北京时间）：" + TIME.format(rs.getTimestamp("start_time").toInstant())
              + "\n" + detail + "\n如需停用邮件，请在「我的预约 → 站内提醒」中设置。");
        }, claim.id(), claim.attempt(), now, now);
    if (messages.isEmpty()) {
      finish(claim, "SKIPPED", null);
      return;
    }
    if (claim.attempt() > 3) {
      finish(claim, "FAILED", null);
      return;
    }
    var message = messages.getFirst();
    try {
      mail.send(message.recipient(), message.subject(), message.text());
      finish(claim, "ACCEPTED", null);
    } catch (MessagingException failure) {
      // SMTP exceptions may include recipients and server responses. Keep them out of logs.
      if (claim.attempt() >= 3) finish(claim, "FAILED", null);
      else finish(claim, "QUEUED", Timestamp.from(clock.instant().plusSeconds(30L * claim.attempt())));
    }
  }

  private void finish(Claim claim, String state, Timestamp next) {
    db.update("""
        UPDATE reservation_notifications SET email_status=?,email_next_at=?
        WHERE id=? AND email_status='SENDING' AND email_attempts=?
        """, state, next, claim.id(), claim.attempt());
  }
}
