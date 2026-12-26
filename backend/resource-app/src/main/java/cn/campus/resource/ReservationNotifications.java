package cn.campus.resource;

import java.sql.Timestamp;
import java.time.Clock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** V4 plans and V5 inbox events share the same decision and commit together. */
@Service
class ReservationNotifications {
  private final JdbcTemplate db;
  private final Clock clock;

  ReservationNotifications(JdbcTemplate db, Clock clock) {
    this.db = db;
    this.clock = clock;
  }

  private static final String PLAN = """
      INSERT INTO reservation_notifications(reservation_id,user_id,type,scheduled_at,created_at)
      SELECT r.id,r.user_id,p.type,p.due,?
      FROM reservations r
      CROSS JOIN LATERAL (VALUES
        ('PRE_START_REMINDER',r.start_time - interval '15 minutes'),
        ('NO_SHOW_WARNING',r.start_time + interval '10 minutes')
      ) p(type,due)
      WHERE r.status='PENDING'
      """;

  // Called inside the reservation transaction.
  void schedule(long reservationId) {
    db.update(PLAN + " AND r.id=?", Timestamp.from(clock.instant()), reservationId);
  }

  // The reservation transition and withdrawal of outstanding reminders commit together.
  void stop(long reservationId) {
    db.update("""
        UPDATE reservation_notifications
        SET status=CASE WHEN status='PENDING' THEN 'SKIPPED' ELSE status END,
            email_status=CASE WHEN email_status='QUEUED' THEN 'SKIPPED' ELSE email_status END,
            email_next_at=CASE WHEN email_status='QUEUED' THEN NULL ELSE email_next_at END
        WHERE reservation_id=? AND (status='PENDING' OR email_status='QUEUED')
        """, reservationId);
  }

  void noShow(long reservationId) {
    var now = Timestamp.from(clock.instant());
    db.update("""
        INSERT INTO reservation_notifications(reservation_id,user_id,type,scheduled_at,
                                              created_at,status,delivered_at,
                                              email_binding,email_status,email_next_at)
        SELECT r.id,r.user_id,n.type,?,?, 'SENT',?,
               m.binding, CASE WHEN m.binding IS NOT NULL THEN 'QUEUED' END,?
        FROM reservations r CROSS JOIN (VALUES ('NO_SHOW_CANCELLED'),('CANCELLED_NOTICE')) n(type)
        LEFT JOIN reservation_email_settings m ON m.user_id=r.user_id AND m.code_hash IS NULL
            AND n.type='NO_SHOW_CANCELLED'
        WHERE r.id=? AND r.status='NO_SHOW'
        ON CONFLICT(reservation_id,type) DO NOTHING
        """, now, now, now, now, reservationId);
  }

  @Transactional
  public void processDue() {
    var now = Timestamp.from(clock.instant());
    // Repair missing plans for reservations created before the scheduler was introduced.
    db.update(PLAN + """
         AND NOT EXISTS (SELECT 1 FROM reservation_notifications n
                         WHERE n.reservation_id=r.id AND n.type=p.type)
        ON CONFLICT(reservation_id,type) DO NOTHING
        """, now);
    // Lock only due rows. A concurrent check-in or another scanner can finish first.
    db.update("""
        WITH due AS (
          SELECT n.id, CASE n.type
            WHEN 'PRE_START_REMINDER' THEN r.status='PENDING' AND ? < r.start_time
            WHEN 'NO_SHOW_WARNING' THEN r.status='PENDING' AND ? < r.check_in_deadline
            WHEN 'CANCELLED_NOTICE' THEN r.status='NO_SHOW'
          END AS eligible
          FROM reservation_notifications n JOIN reservations r ON r.id=n.reservation_id
          WHERE n.status='PENDING' AND n.scheduled_at<=?
            AND n.type IN ('PRE_START_REMINDER','NO_SHOW_WARNING','CANCELLED_NOTICE')
          ORDER BY r.id,n.id FOR UPDATE OF r,n SKIP LOCKED
        ), processed AS (
          UPDATE reservation_notifications n
          SET status=CASE WHEN due.eligible THEN 'SENT' ELSE 'SKIPPED' END,
              delivered_at=CASE WHEN due.eligible THEN ?::timestamptz END
          FROM due WHERE due.id=n.id
          RETURNING n.*
        )
        INSERT INTO reservation_notifications(reservation_id,user_id,type,scheduled_at,
                                              created_at,status,delivered_at,
                                              email_binding,email_status,email_next_at)
        SELECT p.reservation_id,p.user_id,CASE p.type
            WHEN 'PRE_START_REMINDER' THEN 'STARTING_SOON'
            WHEN 'NO_SHOW_WARNING' THEN 'CHECK_IN_REMINDER'
            WHEN 'CANCELLED_NOTICE' THEN 'NO_SHOW_CANCELLED'
          END,scheduled_at,delivered_at,'SENT',delivered_at,
          m.binding,CASE WHEN m.binding IS NOT NULL THEN 'QUEUED' END,delivered_at
        FROM processed p LEFT JOIN reservation_email_settings m
          ON m.user_id=p.user_id AND m.code_hash IS NULL
        WHERE p.status='SENT'
        ON CONFLICT(reservation_id,type) DO NOTHING
        """, now, now, now, now);
  }
}
