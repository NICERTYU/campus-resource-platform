package cn.campus.resource;

import static cn.campus.resource.Models.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ResourceIntegrationTest {
  static final String MODULE_KEY = "resource-integration-module-key-32-characters";
  static final AtomicReference<Instant> TIME =
      new AtomicReference<>(Instant.parse("2026-10-12T01:50:00Z"));
  final PostgreSQLContainer postgres = new TestPostgres();
  ConfigurableApplicationContext app;
  TestSmtpServer smtp;
  ResourceService service;
  ResourceRestrictions restrictions;
  JdbcTemplate db;
  String base;
  final ObjectMapper json =
      new ObjectMapper()
          .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  @TestConfiguration(proxyBeanMethods = false)
  static class TestClock {
    @Bean
    @Primary
    Clock controlledClock() {
      return new Clock() {
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
          return this;
        }

        public Instant instant() {
          return TIME.get();
        }
      };
    }
  }

  @BeforeAll
  void start() throws Exception {
    smtp = new TestSmtpServer();
    postgres.start();
    restart();
  }

  void restart() {
    app =
        new SpringApplication(ResourceApplication.class, TestClock.class)
            .run(
                "--server.port=0",
                "--campus.mail.host=127.0.0.1",
                "--campus.mail.port=" + smtp.port(),
                "--campus.mail.from=campus@example.test",
                "--campus.mail.security=local",
                "--campus.mail.username=",
                "--campus.mail.password=",
                "--campus.mail.scan-ms=3600000",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--campus.module-key=" + MODULE_KEY,
                "--campus.timeout-scan-ms=3600000");
    service = app.getBean(ResourceService.class);
    restrictions = app.getBean(ResourceRestrictions.class);
    db = app.getBean(JdbcTemplate.class);
    base = "http://localhost:" + app.getEnvironment().getProperty("local.server.port");
  }

  @AfterAll
  void stop() throws Exception {
    if (smtp != null) smtp.close();
    if (app != null) app.close();
    postgres.stop();
  }

  @BeforeEach
  void clean() {
    smtp.reset();
    TIME.set(Instant.parse("2026-10-12T01:50:00Z"));
    db.execute(
        "TRUNCATE"
            + " reservation_email_limits,audit_logs,idempotency_results,check_in_attempts,check_in_codes,violations,restrictions,seat_slots,reservations,seats,classrooms,user_roles,users"
            + " RESTART IDENTITY CASCADE");
    db.update("UPDATE settings SET max_reservation_hours=4 WHERE id=1");
    app.getBean(DemoSeeder.class).seed();
  }

  User user(String username) {
    return service.byUsername(username);
  }

  org.springframework.security.core.Authentication auth(String username) {
    return new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
        username, null);
  }

  OffsetDateTime from() {
    return OffsetDateTime.parse("2026-10-12T10:00:00+08:00");
  }

  ReserveRequest booking(long seat) {
    return new ReserveRequest(seat, from(), from().plusHours(1));
  }

  RestrictionInput restriction(long version, boolean active, long actor) {
    return new RestrictionInput(
        version, active, 1, from(), from().plusHours(1), actor, "integration-command");
  }

  @Test
  void repeatableSeedingAndMigrationPreserveData() {
    app.getBean(DemoSeeder.class).seed();
    assertEquals(6, db.queryForObject("SELECT count(*) FROM users", Integer.class));
    assertEquals(72, db.queryForObject("SELECT count(*) FROM seats", Integer.class));
    assertEquals(
        7,
        db.queryForObject(
            "SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL",
            Integer.class));
    db.update("UPDATE users SET display_name='Updated' WHERE username='student'");
    app.getBean(DemoSeeder.class).seed();
    assertEquals("Updated", user("student").displayName());
  }

  @Test
  void versionOneDatabaseUpgradesWithoutLosingBusinessData() {
    var v1 =
        org.flywaydb.core.Flyway.configure()
            .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
            .schemas("resource_upgrade")
            .defaultSchema("resource_upgrade")
            .locations("classpath:db/migration")
            .target("1")
            .load();
    try {
      v1.migrate();
      db.update(
          "INSERT INTO resource_upgrade.users(username,password_hash,display_name,department)"
              + " VALUES('retained','hash','Existing student','CS')");
      var latest =
          org.flywaydb.core.Flyway.configure()
              .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
              .schemas("resource_upgrade")
              .defaultSchema("resource_upgrade")
              .locations("classpath:db/migration")
              .load();
      latest.migrate();
      assertEquals(
          "Existing student",
          db.queryForObject(
              "SELECT display_name FROM resource_upgrade.users WHERE username='retained'",
              String.class));
      assertEquals(
          7,
          db.queryForObject(
              "SELECT count(*) FROM resource_upgrade.flyway_schema_history WHERE success AND"
                  + " version IS NOT NULL",
              Integer.class));
      assertEquals(
          1,
          db.queryForObject(
              "SELECT count(*) FROM pg_indexes WHERE schemaname='resource_upgrade' AND"
                  + " indexname='reservations_due'",
              Integer.class));
      assertThrows(
          org.springframework.dao.DataIntegrityViolationException.class,
          () ->
              db.update(
                  "INSERT INTO resource_upgrade.users(username,password_hash,display_name)"
                      + " VALUES('RETAINED','hash','Conflicting case variant')"));
      latest.validate();
    } finally {
      db.execute("DROP SCHEMA IF EXISTS resource_upgrade CASCADE");
    }
  }

  @Test
  void upstreamVersionFourUpgradePreservesExistingDataAndSupportsLocalEvents(
      @TempDir Path publishedMigrations) throws Exception {
    var item = (Reservation) service.reserve(user("student"), booking(1), null, "upgrade-v4");
    // Use a frozen copy of the published V4, not the active V4 under test, to establish history.
    for (String filename :
        List.of(
            "V1__resource_schema.sql",
            "V2__reservation_lookup_indexes.sql",
            "V3__case_insensitive_usernames.sql",
            "V4__m1_follow_up.sql")) {
      String location = filename.startsWith("V4") ? "/db/upstream-v4/" : "/db/migration/";
      try (var source = getClass().getResourceAsStream(location + filename)) {
        assertNotNull(source, filename);
        Files.copy(source, publishedMigrations.resolve(filename));
      }
    }
    var legacy =
        org.flywaydb.core.Flyway.configure()
            .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
            .schemas("resource_upgrade_v4")
            .defaultSchema("resource_upgrade_v4")
            .locations("filesystem:" + publishedMigrations)
            .load();
    try {
      legacy.migrate();
      for (String table : List.of("users", "classrooms", "seats", "reservations"))
        db.update("INSERT INTO resource_upgrade_v4." + table + " SELECT * FROM resource." + table);
      db.update(
          "INSERT INTO resource_upgrade_v4.reservation_notifications"
              + " (reservation_id,user_id,type,scheduled_at,status,delivered_at,created_at)"
              + " VALUES(?,?,'PRE_START_REMINDER',?,'SENT',?,?),"
              + " (?,?,'NO_SHOW_WARNING',?,'PENDING',NULL,?),"
              + " (?,?,'CANCELLED_NOTICE',?,'SKIPPED',NULL,?)",
          item.id(),
          user("student").id(),
          from().minusMinutes(15),
          from(),
          from(),
          item.id(),
          user("student").id(),
          from().plusMinutes(10),
          from(),
          item.id(),
          user("student").id(),
          from().plusMinutes(15),
          from());
      var before =
          db.queryForList(
              "SELECT id,reservation_id,user_id,type,scheduled_at,status,delivered_at,created_at FROM resource_upgrade_v4.reservation_notifications ORDER BY id");
      var checksum =
          db.queryForObject(
              "SELECT checksum FROM resource_upgrade_v4.flyway_schema_history WHERE version='4'",
              Integer.class);
      var latest =
          org.flywaydb.core.Flyway.configure()
              .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
              .schemas("resource_upgrade_v4")
              .defaultSchema("resource_upgrade_v4")
              .locations("classpath:db/migration")
              .load();
      // migrate validates the published V4 checksum while applying V5 through V7.
      assertEquals(3, latest.migrate().migrationsExecuted);
      latest.validate();
      assertEquals(0, db.queryForObject(
          "SELECT count(*) FROM resource_upgrade_v4.reservation_notifications WHERE email_status IS NOT NULL",
          Integer.class));
      assertEquals(
          checksum,
          db.queryForObject(
              "SELECT checksum FROM resource_upgrade_v4.flyway_schema_history WHERE version='4'",
              Integer.class));
      assertEquals(
          before,
          db.queryForList(
              "SELECT id,reservation_id,user_id,type,scheduled_at,status,delivered_at,created_at FROM resource_upgrade_v4.reservation_notifications ORDER BY id"));
      assertEquals(
          1,
          db.queryForObject(
              "SELECT count(*) FROM resource_upgrade_v4.reservations WHERE id=? AND"
                  + " status='PENDING'",
              Integer.class,
              item.id()));
      db.update(
          "INSERT INTO resource_upgrade_v4.reservation_notifications"
              + " (reservation_id,user_id,type,created_at)"
              + " VALUES(?,?,'STARTING_SOON',?)",
          item.id(),
          user("student").id(),
          from());
      assertEquals(
          4,
          db.queryForObject(
              "SELECT count(*) FROM resource_upgrade_v4.reservation_notifications", Integer.class));
      assertEquals(0, latest.migrate().migrationsExecuted);
    } finally {
      db.execute("DROP SCHEMA IF EXISTS resource_upgrade_v4 CASCADE");
    }
  }

  @Test
  void bothNotificationHttpContractsRemainScopedAndDoNotMixEventTypes() throws Exception {
    var item = (Reservation) service.reserve(user("student"), booking(1), null, "merged-notify");
    TIME.set(from().minusMinutes(15).toInstant());
    service.sweep();
    service.sweep();
    var student = login("student");
    var local = send(student, "GET", "/api/v1/reservations/notifications", null, null);
    assertEquals(200, local.statusCode(), local.body());
    var saved = json.readTree(local.body());
    assertEquals(1, saved.size());
    assertEquals("STARTING_SOON", saved.get(0).get("type").asText());
    assertEquals("AVAILABLE", saved.get(0).get("notificationStatus").asText());
    var upstream = send(student, "GET", "/api/v1/notifications/mine", null, null);
    assertEquals(200, upstream.statusCode(), upstream.body());
    var planned = json.readTree(upstream.body());
    assertEquals(2, planned.size());
    assertTrue(planned.findValuesAsText("type").contains("PRE_START_REMINDER"));
    assertFalse(planned.findValuesAsText("type").contains("STARTING_SOON"));
    var other = login("student2");
    for (String path :
        List.of("/api/v1/reservations/notifications", "/api/v1/notifications/mine")) {
      var response = send(other, "GET", path, null, null);
      assertEquals(200, response.statusCode());
      assertTrue(json.readTree(response.body()).isEmpty());
      assertEquals(401, send(HttpClient.newHttpClient(), "GET", path, null, null).statusCode());
    }
    String csrf =
        json.readTree(send(student, "GET", "/api/v1/auth/csrf", null, null).body())
            .get("token")
            .asText();
    assertEquals(
        400,
        send(student, "POST", "/api/v1/reservations/" + item.id() + "/reuse", "{}", csrf)
            .statusCode());
  }

  @Test
  void reservationsAreIdempotentAndUserCannotOverlapOrAccessOtherDepartment() throws Exception {
    Object first = service.reserve(user("student"), booking(1), "key", "r1");
    Object repeated = service.reserve(user("student"), booking(1), "key", "r2");
    var transportJson = app.getBean(tools.jackson.databind.ObjectMapper.class);
    assertEquals(
        transportJson.writeValueAsString(first), transportJson.writeValueAsString(repeated));
    assertEquals(1, db.queryForObject("SELECT count(*) FROM reservations", Integer.class));
    assertEquals(
        409,
        assertThrows(
                ApiError.class, () -> service.reserve(user("student"), booking(2), "key", "r3"))
            .status);
    assertEquals(
        409,
        assertThrows(ApiError.class, () -> service.reserve(user("student"), booking(2), null, "r3"))
            .status);
    assertEquals(
        403,
        assertThrows(
                ApiError.class, () -> service.reserve(user("outsider"), booking(25), null, "r3"))
            .status);
    Reservation next =
        (Reservation)
            service.reserve(
                user("student"),
                new ReserveRequest(1, from().plusHours(1), from().plusHours(2)),
                null,
                "r4");
    assertEquals("PENDING", next.status());
  }

  @Test
  void wrongOwnerCannotCancelAndCheckedInReservationCanCancelBeforeEnd() {
    Reservation item = (Reservation) service.reserve(user("student"), booking(1), null, "r1");
    assertEquals(
        403,
        assertThrows(ApiError.class, () -> service.cancel(user("student2"), item.id(), null, "r2"))
            .status);
    assertEquals(
        400,
        assertThrows(
                ApiError.class,
                () -> service.checkIn(user("student"), item.id(), "000000", null, "r3"))
            .status);
    assertEquals(
        1,
        db.queryForObject(
            "SELECT failures FROM check_in_attempts WHERE reservation_id=?",
            Integer.class,
            item.id()));
    assertEquals(
        "CHECKED_IN",
        ((Reservation) service.checkIn(user("student"), item.id(), "246810", null, "r4")).status());
    assertEquals(
        "CANCELLED",
        ((Reservation) service.cancel(user("student"), item.id(), null, "r5")).status());
    assertEquals(0, db.queryForObject("SELECT count(*) FROM seat_slots", Integer.class));
  }

  @Test
  void wrongCodeRateLimitDoesNotRollBackFailures() {
    Reservation item = (Reservation) service.reserve(user("student"), booking(1), null, "r1");
    for (int i = 0; i < 5; i++)
      assertEquals(
          400,
          assertThrows(
                  ApiError.class,
                  () -> service.checkIn(user("student"), item.id(), "000000", null, "r2"))
              .status);
    assertEquals(
        429,
        assertThrows(
                ApiError.class,
                () -> service.checkIn(user("student"), item.id(), "246810", null, "r3"))
            .status);
  }

  @Test
  void timeoutIsIdempotentAndReleasesEntireReservation() {
    Reservation item =
        (Reservation)
            service.reserve(
                user("student"), new ReserveRequest(1, from(), from().plusHours(4)), null, "r1");
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    service.sweep();
    assertEquals("NO_SHOW", service.reservation(item.id()).status());
    assertEquals(1, service.violations(user("student")).size());
    assertEquals(0, db.queryForObject("SELECT count(*) FROM seat_slots", Integer.class));
    assertThrows(
        ApiError.class, () -> service.checkIn(user("student"), item.id(), "246810", null, "r3"));
  }

  @Test
  void seatRepairIsScopedForCheckInAndNoShowAndCannotChangeTarget() {
    var student = user("student");
    var other = user("student2");
    var first = (Reservation) service.reserve(student, booking(1), null, "first");
    var second = (Reservation) service.reserve(other, booking(2), null, "second");
    var third = (Reservation) service.reserve(user("admin"), booking(3), null, "third");
    var start = new RestrictionInput(1, true, 1, from(), null, user("technician").id(),
        "seat-start", false, 1L);
    assertTrue(restrictions.restriction("M3", 101, start).applied());
    assertFalse(restrictions.restriction("M3", 101, start).applied());
    var moved = new RestrictionInput(2, false, 1, from(), null, user("admin").id(),
        "seat-moved", false, 2L);
    assertEquals(409, assertThrows(ApiError.class,
        () -> restrictions.restriction("M3", 101, moved)).status);
    assertEquals(409, assertThrows(ApiError.class,
        () -> service.checkIn(student, first.id(), "246810", null, "blocked")).status);
    service.checkIn(other, second.id(), "246810", null, "allowed");
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    assertEquals("MAINTENANCE", service.reservation(first.id()).cancelReason());
    assertEquals("CHECKED_IN", service.reservation(second.id()).status());
    assertEquals("NO_SHOW", service.reservation(third.id()).status());
    assertTrue(service.violations(student).isEmpty());
    assertEquals(1, service.violations(user("admin")).size());
  }

  @Test
  void cancellationWithdrawsPlansAndInboxBeforePagingAndKeepsHistory() throws Exception {
    bind(login("student"));
    var student = user("student");
    var item = (Reservation) service.reserve(student, booking(1), null, "notify-before-cancel");
    service.sweep();
    assertEquals("QUEUED", mailState());
    service.cancel(student, item.id(), null, "cancel");
    assertTrue(service.notifications(student, 1, 50).isEmpty());
    assertTrue(service.scheduledNotifications(student, 1, 50).isEmpty());
    assertEquals(0, db.queryForObject("SELECT count(*) FROM reservation_notifications"
        + " WHERE status='PENDING' OR email_status='QUEUED'", Integer.class));
    assertEquals("CANCELLED", service.mine(student, 1, 1, "history").getFirst().status());
    app.getBean(ReservationEmailDispatcher.class).dispatch();
    assertTrue(smtp.messages.isEmpty());
    TIME.set(from().plusMinutes(20).toInstant());
    service.sweep();
    assertTrue(service.notifications(student, 1, 50).isEmpty());
    assertTrue(service.violations(student).isEmpty());
  }

  @Test
  void historicalReservationCanBeReusedOnlyByOwnerAndSchedulesNotifications() {
    Reservation item =
        (Reservation) service.reserve(user("student"), booking(1), null, "reuse-source");
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    Reservation reused =
        (Reservation)
            service.reuse(
                user("student"),
                item.id(),
                new ReuseRequest(from().plusDays(1), from().plusDays(1).plusHours(2)),
                "reuse-new",
                "reuse-request");
    assertEquals("PENDING", reused.status());
    assertEquals(
        2,
        db.queryForObject(
            "SELECT count(*) FROM reservation_notifications WHERE reservation_id=?",
            Integer.class,
            reused.id()));
    assertThrows(
        ApiError.class,
        () ->
            service.reuse(
                user("student2"),
                item.id(),
                new ReuseRequest(from().plusDays(1), from().plusDays(1).plusHours(1)),
                null,
                "wrong-owner"));
  }

  @Test
  void notificationProcessingIsIdempotentAndStatisticsAreAdminOnly() {
    Reservation item = (Reservation) service.reserve(user("student"), booking(1), null, "notify");
    TIME.set(from().minusMinutes(15).toInstant());
    service.sweep();
    service.sweep();
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM reservation_notifications WHERE reservation_id=? AND"
                + " type='PRE_START_REMINDER'",
            Integer.class,
            item.id()));
    assertEquals(
        "SENT",
        db.queryForObject(
            "SELECT status FROM reservation_notifications WHERE reservation_id=? AND"
                + " type='PRE_START_REMINDER'",
            String.class,
            item.id()));
    var stats = app.getBean(ReservationStatistics.class);
    var statistics = stats.seats(auth("admin"), null, from(), from().plusDays(1));
    assertEquals(3, statistics.size());
    assertEquals(24, statistics.getFirst().seatCount());
    assertThrows(
        ApiError.class,
        () -> stats.seats(auth("student"), null, from(), from().plusDays(1)));
  }

  @Test
  void maintenanceKeepsExistingBookingBlocksCheckInAndWaivesTimeoutViolation() {
    Reservation item = (Reservation) service.reserve(user("student"), booking(1), null, "r1");
    restrictions.restriction(
        "M3",
        1,
        new RestrictionInput(1, true, 1, from(), null, user("technician").id(), "repair-start"));
    assertEquals("PENDING", service.reservation(item.id()).status());
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () -> service.checkIn(user("student"), item.id(), "246810", null, "r2"))
            .status);
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    assertEquals("CANCELLED", service.reservation(item.id()).status());
    assertEquals("MAINTENANCE", service.reservation(item.id()).cancelReason());
    assertTrue(service.violations(user("student")).isEmpty());
  }

  @Test
  void maintenanceBeginningAtDeadlineWaivesViolationButLaterStartDoesNot() {
    Reservation boundary =
        (Reservation) service.reserve(user("student"), booking(1), null, "boundary-booking");
    TIME.set(from().plusMinutes(15).toInstant());
    restrictions.restriction(
        "M3",
        11,
        new RestrictionInput(
            1, true, 1, from(), null, user("technician").id(), "boundary-maintenance"));
    assertEquals("CANCELLED", service.reservation(boundary.id()).status());
    assertEquals("MAINTENANCE", service.reservation(boundary.id()).cancelReason());
    assertTrue(service.violations(user("student")).isEmpty());
    TIME.set(Instant.parse("2026-10-12T01:50:00Z"));
    Reservation late =
        (Reservation) service.reserve(user("student2"), booking(25), null, "late-booking");
    TIME.set(from().plusMinutes(16).toInstant());
    restrictions.restriction(
        "M3",
        12,
        new RestrictionInput(
            1, true, 2, from(), null, user("technician").id(), "late-maintenance"));
    assertEquals("NO_SHOW", service.reservation(late.id()).status());
    assertEquals(1, service.violations(user("student2")).size());
  }

  @Test
  void scheduledFailureOnOneRecordDoesNotBlockHealthyRoomPeer() {
    Reservation broken =
        (Reservation) service.reserve(user("student"), booking(1), null, "broken-booking");
    Reservation healthy =
        (Reservation) service.reserve(user("student2"), booking(2), null, "healthy-booking");
    TIME.set(from().plusMinutes(15).toInstant());
    db.execute(
        "ALTER TABLE audit_logs ADD CONSTRAINT force_single_failure"
            + " CHECK(action<>'RESERVATION_NO_SHOW' OR object_id<>"
            + broken.id()
            + ")");
    try {
      service.sweep();
      assertEquals("PENDING", service.reservation(broken.id()).status());
      assertEquals("NO_SHOW", service.reservation(healthy.id()).status());
      assertTrue(service.violations(user("student")).isEmpty());
      assertEquals(1, service.violations(user("student2")).size());
      assertEquals(
          1,
          db.queryForObject(
              "SELECT count(*) FROM seat_slots WHERE reservation_id=?",
              Integer.class,
              broken.id()));
      assertEquals(
          0,
          db.queryForObject(
              "SELECT count(*) FROM seat_slots WHERE reservation_id=?",
              Integer.class,
              healthy.id()));
    } finally {
      db.execute("ALTER TABLE audit_logs DROP CONSTRAINT force_single_failure");
    }
    service.sweep();
    assertEquals("NO_SHOW", service.reservation(broken.id()).status());
    assertEquals(1, service.violations(user("student")).size());
    assertEquals(1, service.violations(user("student2")).size());
  }

  @Test
  void sourceRetentionTombstonesAndParameterConflictsAreEnforced() {
    var admin = user("admin");
    var technician = user("technician");
    RestrictionInput approval = restriction(1, true, admin.id());
    assertTrue(restrictions.restriction("M2", 9, approval).applied());
    assertFalse(restrictions.restriction("M2", 9, approval).applied());
    restrictions.restriction(
        "M3", 1, new RestrictionInput(1, true, 1, from(), null, technician.id(), "m3a"));
    restrictions.restriction(
        "M3", 2, new RestrictionInput(1, true, 1, from(), null, technician.id(), "m3b"));
    restrictions.restriction("M2", 9, restriction(2, false, user("applicant").id()));
    assertFalse(restrictions.restriction("M2", 9, approval).active());
    restrictions.restriction(
        "M3", 1, new RestrictionInput(2, false, 1, from(), null, admin.id(), "m3a-release"));
    assertEquals(
        List.of("M3"),
        service
            .availability(user("student"), 1, from(), from().plusHours(1), null)
            .getFirst()
            .restrictionTypes());
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () ->
                    restrictions.restriction(
                        "M3",
                        2,
                        new RestrictionInput(1, false, 1, from(), null, admin.id(), "bad-version")))
            .status);
    restrictions.restriction(
        "M3", 2, new RestrictionInput(2, false, 1, from(), null, admin.id(), "m3b-release"));
    assertTrue(
        service
            .availability(user("student"), 1, from(), from().plusHours(1), null)
            .getFirst()
            .available());
    assertEquals(
        3, db.queryForObject("SELECT count(*) FROM restrictions WHERE NOT active", Integer.class));
  }

  @Test
  void concurrentSameSeatRequestsHaveOneWinner() throws Exception {
    CyclicBarrier barrier = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<Boolean> first =
          () ->
              attempt(
                  barrier,
                  () -> service.reserve(user("student"), booking(1), null, "concurrent-1"));
      Callable<Boolean> second =
          () ->
              attempt(
                  barrier,
                  () -> service.reserve(user("student2"), booking(1), null, "concurrent-2"));
      var futures = pool.invokeAll(List.of(first, second));
      assertNotEquals(futures.get(0).get(), futures.get(1).get());
    }
    assertEquals(1, db.queryForObject("SELECT count(*) FROM reservations", Integer.class));
    assertEquals(1, db.queryForObject("SELECT count(*) FROM seat_slots", Integer.class));
  }

  @Test
  void concurrentPersonalBookingAndApprovalCannotBothOccupyRoom() throws Exception {
    CyclicBarrier barrier = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var futures =
          pool.invokeAll(
              List.<Callable<Boolean>>of(
                  () ->
                      attempt(
                          barrier,
                          () -> service.reserve(user("student"), booking(1), null, "race-m1")),
                  () ->
                      attempt(
                          barrier,
                          () ->
                              restrictions.restriction(
                                  "M2", 99, restriction(1, true, user("admin").id())))));
      assertNotEquals(futures.get(0).get(), futures.get(1).get());
    }
    assertEquals(
        1,
        db.queryForObject(
            "SELECT (SELECT count(*) FROM reservations)+(SELECT count(*) FROM restrictions WHERE"
                + " active)",
            Integer.class));
  }

  boolean attempt(CyclicBarrier barrier, java.util.function.Supplier<Object> action)
      throws Exception {
    barrier.await(10, TimeUnit.SECONDS);
    try {
      action.get();
      return true;
    } catch (ApiError error) {
      assertEquals(409, error.status);
      return false;
    }
  }

  @Test
  void checkInAndTimeoutRaceRespectBothSidesOfDeadline() throws Exception {
    Reservation checked =
        (Reservation) service.reserve(user("student"), booking(1), null, "checked-race");
    Reservation missed =
        (Reservation) service.reserve(user("student2"), booking(2), null, "missed-race");
    TIME.set(from().plusMinutes(15).minusSeconds(1).toInstant());
    try (var pool = Executors.newFixedThreadPool(2)) {
      CyclicBarrier before = new CyclicBarrier(2);
      var beforeResults =
          pool.invokeAll(
              List.<Callable<Boolean>>of(
                  () ->
                      attempt(
                          before,
                          () ->
                              service.checkIn(
                                  user("student"),
                                  checked.id(),
                                  "246810",
                                  null,
                                  "before-deadline")),
                  () ->
                      attempt(
                          before,
                          () -> {
                            service.sweep();
                            return true;
                          })));
      assertTrue(beforeResults.get(0).get());
      assertTrue(beforeResults.get(1).get());
      assertEquals("CHECKED_IN", service.reservation(checked.id()).status());
      TIME.set(from().plusMinutes(15).toInstant());
      CyclicBarrier at = new CyclicBarrier(2);
      var atResults =
          pool.invokeAll(
              List.<Callable<Boolean>>of(
                  () ->
                      attempt(
                          at,
                          () ->
                              service.checkIn(
                                  user("student2"), missed.id(), "246810", null, "at-deadline")),
                  () ->
                      attempt(
                          at,
                          () -> {
                            service.sweep();
                            return true;
                          })));
      assertFalse(atResults.get(0).get());
      assertTrue(atResults.get(1).get());
    }
    assertEquals("CHECKED_IN", service.reservation(checked.id()).status());
    assertEquals("NO_SHOW", service.reservation(missed.id()).status());
    assertTrue(service.violations(user("student")).isEmpty());
    service.sweep();
    assertEquals(1, service.violations(user("student2")).size());
  }

  @Test
  void maintenanceAndReservationRacePreservesEarlierRecordAndBlocksNewWrites() throws Exception {
    CyclicBarrier barrier = new CyclicBarrier(2);
    boolean booked;
    try (var pool = Executors.newFixedThreadPool(2)) {
      var results =
          pool.invokeAll(
              List.<Callable<Boolean>>of(
                  () ->
                      attempt(
                          barrier,
                          () ->
                              service.reserve(
                                  user("student"), booking(1), null, "maintenance-race-booking")),
                  () ->
                      attempt(
                          barrier,
                          () ->
                              restrictions.restriction(
                                  "M3",
                                  45,
                                  new RestrictionInput(
                                      1,
                                      true,
                                      1,
                                      from(),
                                      null,
                                      user("technician").id(),
                                      "maintenance-race-repair")))));
      booked = results.get(0).get();
      assertTrue(results.get(1).get());
    }
    assertEquals(
        booked ? 1 : 0, db.queryForObject("SELECT count(*) FROM reservations", Integer.class));
    if (booked) assertEquals("PENDING", service.mine(user("student")).getFirst().status());
    assertFalse(
        service
            .availability(user("student2"), 1, from(), from().plusHours(1), null)
            .getFirst()
            .available());
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () -> service.reserve(user("student2"), booking(2), null, "after-maintenance"))
            .status);
    assertTrue(service.violations(user("student")).isEmpty());
  }

  @Test
  void auditFailureRollsBackReservationAndSlots() {
    db.execute(
        "ALTER TABLE audit_logs ADD CONSTRAINT force_failure CHECK(action<>'RESERVATION_CREATED')");
    try {
      assertThrows(
          org.springframework.dao.DataIntegrityViolationException.class,
          () -> service.reserve(user("student"), booking(1), null, "r1"));
      assertEquals(0, db.queryForObject("SELECT count(*) FROM reservations", Integer.class));
      assertEquals(0, db.queryForObject("SELECT count(*) FROM seat_slots", Integer.class));
    } finally {
      db.execute("ALTER TABLE audit_logs DROP CONSTRAINT force_failure");
    }
  }

  @Test
  void timeoutTransactionFailureCanRetryWithoutPartialViolation() {
    Reservation item = (Reservation) service.reserve(user("student"), booking(1), null, "r1");
    TIME.set(from().plusMinutes(15).toInstant());
    db.execute(
        "ALTER TABLE audit_logs ADD CONSTRAINT force_timeout_failure"
            + " CHECK(action<>'RESERVATION_NO_SHOW')");
    try {
      service.sweep();
      assertEquals("PENDING", service.reservation(item.id()).status());
      assertTrue(service.violations(user("student")).isEmpty());
      assertEquals(1, db.queryForObject("SELECT count(*) FROM seat_slots", Integer.class));
    } finally {
      db.execute("ALTER TABLE audit_logs DROP CONSTRAINT force_timeout_failure");
    }
    service.sweep();
    assertEquals("NO_SHOW", service.reservation(item.id()).status());
    assertEquals(1, service.violations(user("student")).size());
  }

  @Test
  void maintenanceClockAndInternalActorAuthorizationAreEnforced() {
    assertEquals(
        403,
        assertThrows(
                ApiError.class,
                () -> restrictions.restriction("M2", 1, restriction(1, true, user("student").id())))
            .status);
    restrictions.restriction(
        "M3",
        1,
        new RestrictionInput(
            1, true, 1, from().plusDays(10), null, user("technician").id(), "m3-clock"));
    assertEquals(
        TIME.get(),
        db.queryForObject(
                "SELECT start_time FROM restrictions WHERE source_type='M3' AND source_id=1",
                java.sql.Timestamp.class)
            .toInstant());
    assertEquals(
        403,
        assertThrows(
                ApiError.class,
                () ->
                    restrictions.restriction(
                        "M3",
                        1,
                        new RestrictionInput(
                            2, false, 1, from(), null, user("technician").id(), "m3-release")))
            .status);
  }

  @Test
  void committedRestrictionCanBeAcknowledgedAfterActorIsDisabled() throws Exception {
    long technician = user("technician").id();
    var start = new RestrictionInput(1, true, 1, from(), null, technician, "m3-start");
    var client = HttpClient.newHttpClient();
    var uri = URI.create(base + "/internal/v1/restrictions/M3/1");
    String body = json.writeValueAsString(start);
    var request =
        HttpRequest.newBuilder(uri)
            .header("Content-Type", "application/json")
            .header("X-Module-Key", MODULE_KEY)
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();
    var first = client.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, first.statusCode(), first.body());
    assertTrue(json.readTree(first.body()).path("applied").asBoolean());
    db.update("UPDATE users SET enabled=false WHERE id=?", technician);

    // The replay bypasses the original actor's current roles, but still needs module auth.
    assertEquals(
        403,
        send(client, "PUT", "/internal/v1/restrictions/M3/1", body, null).statusCode());
    var replay = client.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, replay.statusCode(), replay.body());
    assertEquals(new RestrictionResult(1, true, false), json.readValue(replay.body(), RestrictionResult.class));
    var changed =
        new RestrictionInput(1, true, 1, from().plusMinutes(1), null, technician, "m3-changed");
    assertThrows(ApiError.class, () -> restrictions.restriction("M3", 1, changed));
    var next = new RestrictionInput(2, true, 1, from(), null, technician, "m3-next");
    assertEquals(
        403, assertThrows(ApiError.class, () -> restrictions.restriction("M3", 1, next)).status);
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM audit_logs WHERE action='RESTRICTION_ESTABLISHED'",
            Integer.class));
    assertEquals(new RestrictionResult(1, true, false), restrictions.restriction("M3", 1, start));
  }

  @Test
  void unsafeRoomAndSeatConfigurationChangesAreRejected() {
    service.reserve(user("student"), booking(1), null, "r1");
    var room = service.room(1);
    assertThrows(
        ApiError.class,
        () ->
            service.updateRoom(
                user("admin"),
                1,
                new ClassroomInput(
                    room.name(),
                    room.building(),
                    room.floor(),
                    room.department(),
                    LocalTime.of(11, 0),
                    room.closeTime(),
                    true),
                null,
                "r2"));
    assertThrows(
        ApiError.class,
        () -> service.updateSeat(user("admin"), 1, new SeatInput("01", true, false), null, "r3"));
    assertEquals(
        403,
        assertThrows(ApiError.class, () -> service.updateSettings(user("student"), 8, null, "r4"))
            .status);
    assertThrows(
        ApiError.class, () -> service.updateSettings(user("admin"), 13, null, "too-many-hours"));
    service.updateSettings(user("admin"), 2, null, "r4");
    assertThrows(
        ApiError.class,
        () ->
            service.reserve(
                user("student2"), new ReserveRequest(2, from(), from().plusHours(3)), null, "r5"));
  }

  @Test
  void applicationRestartRecoversMissedTimeoutsWithoutDuplicateViolation() {
    Reservation item = (Reservation) service.reserve(user("student"), booking(1), null, "r1");
    app.close();
    TIME.set(from().plusMinutes(16).toInstant());
    restart();
    assertEquals("NO_SHOW", service.reservation(item.id()).status());
    service.sweep();
    assertEquals(1, service.violations(user("student")).size());
  }

  @Test
  void realHttpSessionCsrfIdentityAndModuleAuthentication() throws Exception {
    var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    var client = HttpClient.newBuilder().cookieHandler(cookies).build();
    assertEquals(401, send(client, "GET", "/api/v1/auth/me", null, null).statusCode());
    assertEquals(
        403,
        send(
                client,
                "POST",
                "/api/v1/auth/login",
                "{\"username\":\"student\",\"password\":\"Campus123!\"}",
                null)
            .statusCode());
    String csrf =
        json.readTree(send(client, "GET", "/api/v1/auth/csrf", null, null).body())
            .get("token")
            .asText();
    assertEquals(
        200,
        send(
                client,
                "POST",
                "/api/v1/auth/login",
                "{\"username\":\"student\",\"password\":\"Campus123!\"}",
                csrf)
            .statusCode());
    csrf =
        json.readTree(send(client, "GET", "/api/v1/auth/csrf", null, null).body())
            .get("token")
            .asText();
    var me = send(client, "GET", "/api/v1/auth/me", null, null);
    assertEquals("student", json.readTree(me.body()).get("username").asText());
    String bookingBody =
        json.writeValueAsString(
            Map.of(
                "seatId",
                1,
                "startTime",
                from().toString(),
                "endTime",
                from().plusHours(1).toString()));
    var reserveRequest =
        HttpRequest.newBuilder(URI.create(base + "/api/v1/reservations"))
            .header("Content-Type", "application/json")
            .header("X-CSRF-TOKEN", csrf)
            .header("Idempotency-Key", "http-repeat")
            .POST(HttpRequest.BodyPublishers.ofString(bookingBody))
            .build();
    var firstReservation = client.send(reserveRequest, HttpResponse.BodyHandlers.ofString());
    var replayReservation = client.send(reserveRequest, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, firstReservation.statusCode(), firstReservation.body());
    assertEquals(200, replayReservation.statusCode(), replayReservation.body());
    assertEquals(
        json.readTree(firstReservation.body()),
        json.readTree(replayReservation.body()),
        "Idempotent replay must preserve the exact HTTP representation including timestamp"
            + " offsets");
    assertTrue(json.readTree(firstReservation.body()).get("startTime").asText().endsWith("+08:00"));
    assertEquals(1, db.queryForObject("SELECT count(*) FROM reservations", Integer.class));
    assertEquals(403, send(client, "POST", "/api/v1/reservations", "{}", null).statusCode());
    String cookie =
        cookies.getCookieStore().getCookies().stream()
            .filter(c -> c.getName().equals("JSESSIONID"))
            .map(c -> "JSESSIONID=" + c.getValue())
            .findFirst()
            .orElseThrow();
    String body =
        json.writeValueAsString(Map.of("cookie", cookie, "csrfToken", csrf, "write", true));
    var internal =
        HttpRequest.newBuilder(URI.create(base + "/internal/v1/identity"))
            .header("Content-Type", "application/json")
            .header("X-Module-Key", MODULE_KEY)
            .header("X-Request-ID", "http-identity")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    var identity = client.send(internal, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, identity.statusCode(), identity.body());
    assertEquals("http-identity", identity.headers().firstValue("X-Request-ID").orElseThrow());
    assertEquals(403, send(client, "POST", "/internal/v1/identity", body, null).statusCode());
    assertEquals(200, send(client, "POST", "/api/v1/auth/logout", "{}", csrf).statusCode());
    assertEquals(401, client.send(internal, HttpResponse.BodyHandlers.ofString()).statusCode());
  }

  @Test
  void realHttpHistoryPaginationHasStableDistinctPagesAndRejectsInvalidParameters()
      throws Exception {
    Reservation first =
        (Reservation) service.reserve(user("student"), booking(1), null, "page-first");
    Reservation second =
        (Reservation)
            service.reserve(
                user("student"),
                new ReserveRequest(1, from().plusHours(1), from().plusHours(2)),
                null,
                "page-second");
    var student = login("student");
    var pageOne =
        json.readTree(
            send(
                    student,
                    "GET",
                    "/api/v1/reservations/mine?page=1&pageSize=1&statusGroup=current",
                    null,
                    null)
                .body());
    var pageTwo =
        json.readTree(
            send(
                    student,
                    "GET",
                    "/api/v1/reservations/mine?page=2&pageSize=1&statusGroup=current",
                    null,
                    null)
                .body());
    assertEquals(1, pageOne.size());
    assertEquals(second.id(), pageOne.get(0).get("id").asLong());
    assertEquals(1, pageTwo.size());
    assertEquals(first.id(), pageTwo.get(0).get("id").asLong());
    assertEquals(
        400,
        send(student, "GET", "/api/v1/reservations/mine?pageSize=201", null, null).statusCode());
    assertEquals(
        400, send(student, "GET", "/api/v1/reservations/mine?page=0", null, null).statusCode());
    assertEquals(
        400,
        send(student, "GET", "/api/v1/reservations/mine?statusGroup=unknown", null, null)
            .statusCode());
    service.cancel(user("student"), second.id(), null, "cancel-page-second");
    var filtered =
        json.readTree(
            send(
                    student,
                    "GET",
                    "/api/v1/reservations/mine?pageSize=1&statusGroup=current",
                    null,
                    null)
                .body());
    assertEquals(
        first.id(), filtered.get(0).get("id").asLong(), "Filtering must happen before pagination");
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    TIME.set(Instant.parse("2026-10-12T01:50:00Z"));
    service.reserve(
        user("student"),
        new ReserveRequest(1, from().plusHours(2), from().plusHours(3)),
        null,
        "page-third");
    TIME.set(from().plusHours(2).plusMinutes(15).toInstant());
    service.sweep();
    var violationOne =
        json.readTree(
            send(student, "GET", "/api/v1/violations/mine?pageSize=1&page=1", null, null).body());
    var violationTwo =
        json.readTree(
            send(student, "GET", "/api/v1/violations/mine?pageSize=1&page=2", null, null).body());
    assertEquals(1, violationOne.size());
    assertEquals(1, violationTwo.size());
    assertNotEquals(violationOne.get(0).get("id"), violationTwo.get(0).get("id"));
    assertEquals(
        400, send(student, "GET", "/api/v1/violations/mine?pageSize=0", null, null).statusCode());
    var admin = login("admin");
    var auditOne =
        json.readTree(
            send(admin, "GET", "/api/v1/admin/audit-logs?pageSize=1&page=1", null, null).body());
    var auditTwo =
        json.readTree(
            send(admin, "GET", "/api/v1/admin/audit-logs?pageSize=1&page=2", null, null).body());
    assertEquals(1, auditOne.size());
    assertEquals(1, auditTwo.size());
    assertNotEquals(auditOne.get(0).get("id"), auditTwo.get(0).get("id"));
    assertEquals(
        400, send(admin, "GET", "/api/v1/admin/audit-logs?pageSize=201", null, null).statusCode());
    assertTrue(
        json.readTree(
                send(student, "GET", "/api/v1/reservations/mine?statusGroup=current", null, null)
                    .body())
            .isEmpty());
  }

  @Test
  void historyReuseCreatesNewOwnedReservationAndReplaysIdempotently() throws Exception {
    var student = user("student");
    var old = (Reservation) service.reserve(student, booking(1), null, "m1-original");
    service.cancel(student, old.id(), null, "m1-cancel");
    var input = new ReuseRequest(from().plusDays(1), from().plusDays(1).plusHours(1));
    var first = service.reuse(student, old.id(), input, "reuse-key", "m1-reuse");
    var again = service.reuse(student, old.id(), input, "reuse-key", "m1-repeat");
    var transport = app.getBean(tools.jackson.databind.ObjectMapper.class);
    assertEquals(transport.writeValueAsString(first), transport.writeValueAsString(again));
    assertNotEquals(old.id(), ((Reservation) first).id());
    assertEquals("CANCELLED", service.reservation(old.id()).status());
    assertEquals(2, db.queryForObject("SELECT count(*) FROM reservations", Integer.class));
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () ->
                    service.reuse(
                        student,
                        old.id(),
                        new ReuseRequest(from().plusDays(2), from().plusDays(2).plusHours(1)),
                        "reuse-key",
                        "m1-changed"))
            .status);
  }

  @Test
  void historyReuseRejectsOtherOwnersCurrentRecordsAndRemovedRoles() {
    var old = (Reservation) service.reserve(user("student"), booking(1), null, "m1-source");
    var input = new ReuseRequest(from().plusDays(1), from().plusDays(1).plusHours(1));
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () -> service.reuse(user("student"), old.id(), input, null, "m1-current"))
            .status);
    service.cancel(user("student"), old.id(), null, "m1-cancel");
    for (String username : List.of("student2", "admin", "technician"))
      assertEquals(
          403,
          assertThrows(
                  ApiError.class,
                  () -> service.reuse(user(username), old.id(), input, null, "m1-foreign"))
              .status);
    db.update("DELETE FROM user_roles WHERE user_id=? AND role='STUDENT'", user("student").id());
    assertEquals(
        403,
        assertThrows(
                ApiError.class,
                () -> service.reuse(user("student"), old.id(), input, null, "m1-role"))
            .status);
  }

  @Test
  void historyReuseRevalidatesDatesDurationOpeningSeatAndDepartment() {
    var old = (Reservation) service.reserve(user("student"), booking(25), null, "m1-source");
    service.cancel(user("student"), old.id(), null, "m1-cancel");
    for (var input :
        List.of(
            new ReuseRequest(from().minusDays(1), from().minusDays(1).plusHours(1)),
            new ReuseRequest(from().plusDays(31), from().plusDays(31).plusHours(1)),
            new ReuseRequest(from().plusDays(1), from().plusDays(1).plusHours(5)),
            new ReuseRequest(from().plusDays(1).withHour(7), from().plusDays(1).withHour(8)),
            new ReuseRequest(from().plusDays(1).plusMinutes(1), from().plusDays(1).plusHours(1))))
      assertEquals(
          400,
          assertThrows(
                  ApiError.class,
                  () -> service.reuse(user("student"), old.id(), input, null, "m1-validation"))
              .status);
    var valid = new ReuseRequest(from().plusDays(1), from().plusDays(1).plusHours(1));
    db.update("UPDATE seats SET enabled=false WHERE id=25");
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () -> service.reuse(user("student"), old.id(), valid, null, "m1-disabled"))
            .status);
    db.update("UPDATE seats SET enabled=true WHERE id=25");
    db.update("UPDATE users SET department='ART' WHERE username='student'");
    assertEquals(
        403,
        assertThrows(
                ApiError.class,
                () -> service.reuse(user("student"), old.id(), valid, null, "m1-department"))
            .status);
  }

  @Test
  void historyReuseRevalidatesM2AndM3Restrictions() {
    var old = (Reservation) service.reserve(user("student"), booking(1), null, "m1-source");
    service.cancel(user("student"), old.id(), null, "m1-cancel");
    var input = new ReuseRequest(from().plusDays(1), from().plusDays(1).plusHours(1));
    restrictions.restriction(
        "M2",
        910,
        new RestrictionInput(
            1, true, 1, input.startTime(), input.endTime(), user("admin").id(), "m1-m2"));
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () -> service.reuse(user("student"), old.id(), input, null, "m1-conflict"))
            .status);
    restrictions.restriction(
        "M2",
        910,
        new RestrictionInput(
            2, false, 1, input.startTime(), input.endTime(), user("admin").id(), "m1-release"));
    restrictions.restriction(
        "M3", 911, new RestrictionInput(1, true, 1, from(), null, user("admin").id(), "m1-m3"));
    assertEquals(
        409,
        assertThrows(
                ApiError.class,
                () -> service.reuse(user("student"), old.id(), input, null, "m1-maintenance"))
            .status);
  }

  @Test
  void reuseRejectsOverlappingBookingsButAcceptsAdjacentOnes() {
    var student = user("student");
    var old = (Reservation) service.reserve(student, booking(1), null, "source");
    service.cancel(student, old.id(), null, "cancel");
    var slot = new ReuseRequest(from(), from().plusHours(1));
    service.reserve(student, booking(2), null, "another-seat");
    assertEquals(
        409, assertThrows(ApiError.class, () -> service.reuse(student, old.id(), slot, null, "overlap")).status);
    var adjacent = new ReuseRequest(slot.endTime(), slot.endTime().plusHours(1));
    var result = (Reservation) service.reuse(student, old.id(), adjacent, null, "adjacent");
    assertEquals(1, result.seatId());
    assertEquals(2, db.queryForObject("SELECT count(*) FROM seat_slots", Integer.class));
  }

  private static final String EMAIL = "/api/v1/reservations/email";
  private static final String ADDRESS = "{\"email\":\"student@example.test\"}";

  private String csrfFor(HttpClient client) throws Exception {
    return json.readTree(send(client, "GET", "/api/v1/auth/csrf", null, null).body()).get("token").asText();
  }

  private String receivedCode() throws Exception {
    var message = smtp.messages.getLast();
    assertEquals("student@example.test", message.getAllRecipients()[0].toString());
    var match = java.util.regex.Pattern.compile("验证码：([0-9]{6})").matcher(message.getContent().toString());
    assertTrue(match.find());
    return "{\"code\":\"" + match.group(1) + "\"}";
  }

  private void bind(HttpClient client) throws Exception {
    var csrf = csrfFor(client);
    assertEquals(204, send(client, "POST", EMAIL + "/code", ADDRESS, csrf).statusCode());
    var verification = receivedCode();
    var result = send(client, "POST", EMAIL + "/verify", verification, csrf);
    assertEquals(200, result.statusCode(), result.body());
    assertEquals("s***@example.test", json.readTree(result.body()).get("maskedAddress").asText());
    assertFalse(result.body().contains("student@example.test"));
    assertEquals(400, send(client, "POST", EMAIL + "/verify", verification, csrf).statusCode());
    smtp.reset();
  }

  private String mailState() {
    return service.notifications(user("student"), 1, 50).getFirst().get("emailStatus").toString();
  }

  @Test
  void emailVerificationIsScopedThrottledAndExpires() throws Exception {
    var client = login("student");
    var csrf = csrfFor(client);
    assertEquals(401, send(HttpClient.newHttpClient(), "GET", EMAIL, null, null).statusCode());
    assertEquals(403, send(login("technician"), "GET", EMAIL, null, null).statusCode());
    assertEquals(403, send(client, "POST", EMAIL + "/code", ADDRESS, null).statusCode());
    assertEquals(400, send(client, "POST", EMAIL + "/code",
        json.writeValueAsString(Map.of("email", "bad@example.test\r\nBcc: x@example.test")), csrf).statusCode());
    assertEquals(204, send(client, "POST", EMAIL + "/code", ADDRESS, csrf).statusCode());
    var code = receivedCode();
    var other = login("student2");
    assertEquals(400, send(other, "POST", EMAIL + "/verify", code, csrfFor(other)).statusCode());
    assertEquals(429, send(other, "POST", EMAIL + "/code", ADDRESS, csrfFor(other)).statusCode());
    assertEquals(429, send(client, "POST", EMAIL + "/code", ADDRESS, csrf).statusCode());
    assertEquals(1, smtp.messages.size());
    String wrong = code.contains("000000") ? code.replace("000000","111111") : "{\"code\":\"000000\"}";
    for (int i = 0; i < 5; i++)
      assertEquals(400, send(client, "POST", EMAIL + "/verify", wrong, csrf).statusCode());
    assertEquals(400, send(client, "POST", EMAIL + "/verify", code, csrf).statusCode());
    TIME.set(TIME.get().plusSeconds(60));
    assertEquals(204, send(client, "POST", EMAIL + "/code", ADDRESS, csrf).statusCode());
    TIME.set(TIME.get().plusSeconds(600));
    assertEquals(400, send(client, "POST", EMAIL + "/verify", receivedCode(), csrf).statusCode());
    app.getBean(ReservationEmailDispatcher.class).clearExpired();
    assertEquals(0, db.queryForObject("SELECT count(*) FROM reservation_email_settings", Integer.class));
  }

  @Test
  void emailSmtpDeliversEachReminderOnceIncludingNoShow() throws Exception {
    bind(login("student"));
    var worker = app.getBean(ReservationEmailDispatcher.class);
    service.reserve(user("student"), booking(1), null, "mail");
    service.reserve(user("student2"), booking(2), null, "unsubscribed");
    int index = 0;
    for (int minute : List.of(-15, 10, 15)) {
      TIME.set(from().plusMinutes(minute).toInstant());
      service.sweep();
      service.sweep();
      assertEquals("QUEUED", mailState());
      try (var pool = Executors.newFixedThreadPool(2)) {
        var a = pool.submit(worker::dispatch);
        var b = pool.submit(worker::dispatch);
        a.get();
        b.get();
      }
      worker.dispatch();
      assertEquals("ACCEPTED", mailState());
      assertEquals(++index, smtp.messages.size());
      var message = smtp.messages.getLast();
      assertEquals("student@example.test", message.getAllRecipients()[0].toString());
      assertTrue(message.getSubject().contains(List.of("即将开始","尚未签到","已自动取消").get(index - 1)));
      assertTrue(message.getContent().toString().contains("2026-10-12 10:00"));
      assertEquals("NOT_REQUESTED", service.notifications(user("student2"),1,50).getFirst().get("emailStatus"));
    }
    assertEquals(1, service.violations(user("student")).size());
  }

  @Test
  void emailRetriesAfterRestartAndSkipsUnboundOrExpiredReminders() throws Exception {
    bind(login("student"));
    service.reserve(user("student"), booking(1), null, "mail");
    service.sweep();
    smtp.reject = true;
    var worker = app.getBean(ReservationEmailDispatcher.class);
    worker.dispatch();
    worker.dispatch();
    assertEquals(1, smtp.attempts.get());
    assertEquals("QUEUED", mailState());
    app.close();
    TIME.set(TIME.get().plusSeconds(30));
    smtp.reject = false;
    restart();
    worker = app.getBean(ReservationEmailDispatcher.class);
    worker.dispatch();
    assertEquals(1, smtp.messages.size());
    assertEquals("ACCEPTED", mailState());
    TIME.set(from().plusMinutes(10).toInstant());
    service.sweep();
    TIME.set(from().plusMinutes(15).toInstant());
    worker.dispatch();
    assertEquals("SKIPPED", mailState());
    service.sweep();
    var student = login("student");
    assertEquals(204, send(student, "DELETE", EMAIL, null, csrfFor(student)).statusCode());
    worker.dispatch();
    assertEquals("SKIPPED", mailState());
    assertEquals(1, smtp.messages.size());
  }

  @Test
  void emailFailureStopsAtThreeAttemptsAndPreservesInbox() throws Exception {
    bind(login("student"));
    service.reserve(user("student"), booking(1), null, "mail");
    service.sweep();
    smtp.reject = true;
    var worker = app.getBean(ReservationEmailDispatcher.class);
    for (int second : List.of(0,30,90,180)) {
      TIME.set(from().minusMinutes(10).plusSeconds(second).toInstant());
      worker.dispatch();
    }
    assertEquals(3, smtp.attempts.get());
    assertEquals("FAILED", mailState());
    assertEquals("AVAILABLE", service.notifications(user("student"),1,50).getFirst().get("notificationStatus"));
  }

  @Test
  void emailRecoversExpiredLeaseAndSuppressesCheckedInReminder() throws Exception {
    bind(login("student"));
    var item = (Reservation) service.reserve(user("student"), booking(1), null, "mail");
    service.sweep();
    var worker = app.getBean(ReservationEmailDispatcher.class);
    db.update("""
        UPDATE reservation_notifications SET email_status='SENDING',email_attempts=1,
        email_next_at=? WHERE type='STARTING_SOON'
        """, from().minusMinutes(8));
    worker.dispatch();
    assertTrue(smtp.messages.isEmpty());
    TIME.set(from().minusMinutes(8).toInstant());
    worker.dispatch();
    assertEquals(1, smtp.messages.size());
    TIME.set(from().plusMinutes(10).toInstant());
    service.sweep();
    service.checkIn(user("student"), item.id(), "246810", null, "in");
    worker.dispatch();
    assertEquals("SKIPPED", mailState());
    assertEquals(1, smtp.messages.size());
  }

  @Test
  void emailRejectsInsecureRelayAndFailedVerificationDoesNotSubscribe() throws Exception {
    assertThrows(IllegalArgumentException.class, () ->
        new ReservationMailer("mail.example.test", 25, "local", "", "", "campus@example.test"));
    assertFalse(new ReservationMailer("", 587, "starttls", "", "", "").available());
    var student = login("student");
    smtp.reject = true;
    var failed = send(student, "POST", EMAIL + "/code", ADDRESS, csrfFor(student));
    assertEquals(503, failed.statusCode());
    assertFalse(failed.body().contains("student@example.test"));
    assertEquals(0, db.queryForObject("SELECT count(*) FROM reservation_email_settings", Integer.class));
    service.reserve(user("student"), booking(1), null, "mail");
    service.sweep();
    assertEquals("NOT_REQUESTED", mailState());
  }

  private Notification plan(String type) {
    return service.scheduledNotifications(user("student"), 1, 50).stream()
        .filter(n -> type.equals(n.type())).findFirst().orElseThrow();
  }

  @Test
  void restartSkipsExpiredPlanAndPublishesOnlyLiveReminder() {
    var item = (Reservation) service.reserve(user("student"), booking(1), null, "restart");
    db.update("DELETE FROM reservation_notifications WHERE type='NO_SHOW_WARNING'");
    app.close();
    TIME.set(from().plusMinutes(12).toInstant());
    restart();
    assertEquals("SKIPPED", plan("PRE_START_REMINDER").status());
    assertNull(plan("PRE_START_REMINDER").deliveredAt());
    var warning = plan("NO_SHOW_WARNING");
    assertEquals("SENT", warning.status());
    assertEquals(TIME.get(), warning.deliveredAt().toInstant());
    TIME.set(from().plusMinutes(14).toInstant());
    service.sweep();
    assertEquals(warning, plan("NO_SHOW_WARNING"));
    var inbox = service.notifications(user("student"), 1, 50);
    assertEquals(1, inbox.size());
    assertEquals("CHECK_IN_REMINDER", inbox.getFirst().get("type"));
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    service.sweep();
    assertEquals("NO_SHOW", service.reservation(item.id()).status());
    assertEquals("SENT", plan("CANCELLED_NOTICE").status());
    assertEquals(2, service.notifications(user("student"), 1, 50).size());
    assertEquals(1, service.violations(user("student")).size());
  }

  @Test
  void startAndDeadlineAreExclusiveForLateScans() {
    service.reserve(user("student"), booking(1), null, "boundary");
    TIME.set(from().toInstant());
    service.sweep();
    assertEquals("SKIPPED", plan("PRE_START_REMINDER").status());
    assertEquals("PENDING", plan("NO_SHOW_WARNING").status());
    assertTrue(service.notifications(user("student"), 1, 50).isEmpty());
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    assertEquals("SKIPPED", plan("NO_SHOW_WARNING").status());
    assertNull(plan("NO_SHOW_WARNING").deliveredAt());
    var inbox = service.notifications(user("student"), 1, 50);
    assertEquals(1, inbox.size());
    assertEquals("NO_SHOW_CANCELLED", inbox.getFirst().get("type"));
  }

  @Test
  void remindersArePersistentScopedAndUniqueAtActualScanBoundaries() {
    service.reserve(user("student"), booking(1), null, "m1-remind");
    TIME.set(from().minusMinutes(15).minusSeconds(1).toInstant());
    service.sweep();
    assertTrue(service.notifications(user("student"), 1, 50).isEmpty());
    TIME.set(from().minusMinutes(15).toInstant());
    service.sweep();
    service.sweep();
    assertEquals(1, service.notifications(user("student"), 1, 50).size());
    TIME.set(from().plusMinutes(10).minusSeconds(1).toInstant());
    service.sweep();
    assertEquals(1, service.notifications(user("student"), 1, 50).size());
    TIME.set(from().plusMinutes(10).toInstant());
    service.sweep();
    service.sweep();
    assertEquals(2, service.notifications(user("student"), 1, 50).size());
    assertTrue(service.notifications(user("student2"), 1, 50).isEmpty());
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    service.sweep();
    var events = service.notifications(user("student"), 1, 50);
    assertEquals(3, events.size());
    assertEquals("NO_SHOW_CANCELLED", events.getFirst().get("type"));
    assertEquals("AVAILABLE", events.getFirst().get("notificationStatus"));
    assertEquals(1, service.notifications(user("student"), 2, 1).size());
    assertEquals(
        400,
        assertThrows(ApiError.class, () -> service.notifications(user("student"), 0, 50)).status);
    assertEquals(1, db.queryForObject("SELECT count(*) FROM violations", Integer.class));
  }

  @Test
  void checkedInAndMaintenanceCancelledReservationsDoNotReceiveFalseNoShowEvents() {
    var first = (Reservation) service.reserve(user("student"), booking(1), null, "m1-book");
    service.checkIn(user("student"), first.id(), "246810", null, "m1-in");
    service.reserve(user("student2"), booking(2), null, "m1-book-other");
    restrictions.restriction(
        "M3",
        912,
        new RestrictionInput(1, true, 1, from(), null, user("admin").id(), "m1-maintenance"));
    TIME.set(from().plusMinutes(15).toInstant());
    service.sweep();
    assertTrue(service.notifications(user("student"), 1, 50).isEmpty());
    assertTrue(service.notifications(user("student2"), 1, 50).isEmpty());
    assertEquals(0, db.queryForObject("SELECT count(*) FROM violations", Integer.class));
  }

  private void maintenanceAt(int minute, long order, Long seat, boolean active) {
    TIME.set(from().plusMinutes(minute).toInstant());
    restrictions.restriction(
        "M3",
        order,
        new RestrictionInput(
            active ? 1 : 2, active, 1, from(), null, user("admin").id(), "m3-" + order, null, seat));
  }

  private double maintenanceSeatHours() {
    var day = from().toLocalDate();
    return app.getBean(ReservationStatistics.class)
        .report(auth("admin"), day, day, 1L).rows().getFirst().maintenanceSeatHours();
  }

  @Test
  void singleSeatRepairDoesNotChargeAnEntireClassroom() {
    maintenanceAt(0, 951, 1L, true);
    TIME.set(from().plusHours(2).toInstant());
    assertEquals(2.0, maintenanceSeatHours(), 0.0001);
    maintenanceAt(120, 951, 1L, false);
    TIME.set(from().plusHours(4).toInstant());
    assertEquals(2.0, maintenanceSeatHours(), 0.0001);
  }

  @Test
  void maintenanceUnionsPerSeatAndCountsRoomTimeOnlyOnce() {
    maintenanceAt(0, 951, 1L, true);
    maintenanceAt(30, 952, 1L, true);
    maintenanceAt(30, 953, 2L, true);
    maintenanceAt(60, 951, 1L, false);
    maintenanceAt(60, 954, null, true);
    maintenanceAt(90, 952, 1L, false);
    maintenanceAt(120, 954, null, false);
    maintenanceAt(150, 953, 2L, false);
    // 10-11: 1 + 0.5 seat-hours. 11-12: all 24. 12-12:30: seat 2 alone.
    assertEquals(26.0, maintenanceSeatHours(), 0.0001);
    var stats = app.getBean(ReservationStatistics.class);
    var room = stats.seats(auth("admin"), 1L, from(), from().plusHours(3)).getFirst();
    assertEquals(2.5, room.maintenanceHours(), 0.0001);
  }

  @Test
  void maintenanceClipsToOpeningAndUsesCurrentEnabledCapacity() {
    maintenanceAt(-180, 951, 1L, true);
    maintenanceAt(-60, 951, 1L, false);
    // The classroom opens at 08:00. Only the second hour of 07:00-09:00 counts.
    assertEquals(1.0, maintenanceSeatHours(), 0.0001);
    service.updateSeat(user("admin"), 1, new SeatInput("01", true, false), null, "disable");
    assertEquals(0.0, maintenanceSeatHours(), 0.0001);
  }

  @Test
  void operationalStatisticsUseFullCountsClippedHoursAndMergedMaintenance() {
    var first = (Reservation) service.reserve(user("student"), booking(1), null, "m1-book");
    service.checkIn(user("student"), first.id(), "246810", null, "m1-in");
    var second =
        (Reservation) service.reserve(user("student2"), booking(2), null, "m1-book-cancel");
    service.cancel(user("student2"), second.id(), null, "m1-cancel");
    service.reserve(
        user("student2"),
        new ReserveRequest(2, from().plusHours(1), from().plusHours(2)),
        null,
        "m1-no-show");
    TIME.set(from().plusHours(2).toInstant());
    service.sweep();
    restrictions.restriction(
        "M3", 913, new RestrictionInput(1, true, 1, from(), null, user("admin").id(), "m1-m3-a"));
    TIME.set(from().plusHours(2).plusMinutes(30).toInstant());
    restrictions.restriction(
        "M3", 914, new RestrictionInput(1, true, 1, from(), null, user("admin").id(), "m1-m3-b"));
    TIME.set(from().plusHours(3).toInstant());
    restrictions.restriction(
        "M3",
        913,
        new RestrictionInput(2, false, 1, from(), null, user("admin").id(), "m1-release-a"));
    TIME.set(from().plusHours(3).plusMinutes(30).toInstant());
    var auth =
        new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
            "admin", null);
    var stats = app.getBean(ReservationStatistics.class);
    var row = stats.report(auth, from().toLocalDate(), from().toLocalDate(), 1L).rows().getFirst();
    assertEquals(3, row.reservationCount());
    assertEquals(1, row.cancelledCount());
    assertEquals(1, row.noShowCount());
    assertEquals(1.0, row.bookedSeatHours(), 0.0001);
    assertEquals(336.0, row.capacitySeatHours(), 0.0001);
    assertEquals(36.0, row.maintenanceSeatHours(), 0.0001);
    assertEquals(1.0 / 336, row.utilization(), 0.0001);
    var filtered = stats.seats(auth, 1L, from().plusMinutes(30), from().plusHours(14));
    assertEquals(1, filtered.size());
    var seat = filtered.getFirst();
    assertEquals(1, seat.cancelledCount());
    assertEquals(1, seat.noShowCount());
    assertEquals(0.5, seat.usedHours(), 0.0001);
    assertEquals(0.5, seat.reservedHours(), 0.0001);
    assertEquals(0.5 / (24 * 11.5), seat.utilizationRate(), 0.000001);
    assertEquals(1.5, seat.maintenanceHours(), 0.0001);
    db.update("UPDATE seats SET enabled=false WHERE classroom_id=1");
    assertNull(
        stats
            .report(auth, from().toLocalDate(), from().toLocalDate(), 1L)
            .rows()
            .getFirst()
            .utilization());
  }

  @Test
  void seatReportClipsCapacityAndExcludesExpiredPendingWithoutWaitingForScanner() {
    var stats = app.getBean(ReservationStatistics.class);
    var start = from().minusHours(3);
    var end = from().plusMinutes(30);
    db.update("UPDATE seats SET enabled=false WHERE classroom_id=1 AND id>2");
    var first = (Reservation) service.reserve(user("student"), booking(1), null, "checked");
    service.checkIn(user("student"), first.id(), "246810", null, "in");
    service.reserve(user("student2"), booking(2), null, "pending");
    var row = stats.seats(auth("admin"), 1L, start, end).getFirst();
    assertEquals(2, row.seatCount());
    assertEquals(1, row.reservedHours());
    assertEquals(0.5, row.usedHours());
    assertEquals(0.1, row.utilizationRate(), 0.000001);
    TIME.set(from().plusMinutes(15).toInstant());
    assertEquals(0.5, stats.seats(auth("admin"), 1L, start, end).getFirst().reservedHours());
    db.update("UPDATE classrooms SET enabled=false WHERE id=1");
    var closed = stats.seats(auth("admin"), 1L, start, end).getFirst();
    assertEquals(0, closed.seatCount());
    assertEquals(0, closed.usedHours());
    assertEquals(0, closed.utilizationRate());
  }

  @Test
  void seatStatisticsRequireAdminAndFilterByRoomOverHttp() throws Exception {
    String path = "/api/v1/admin/seat-statistics?from=2026-10-12T00:00:00Z&to=2026-10-13T00:00:00Z&classroomId=1";
    assertEquals(401, send(HttpClient.newHttpClient(), "GET", path, null, null).statusCode());
    var denied = send(login("student"), "GET", path, null, null);
    assertEquals(403, denied.statusCode());
    assertFalse(json.readTree(denied.body()).get("requestId").asText().isBlank());
    var admin = login("admin");
    var response = send(admin, "GET", path, null, null);
    assertEquals(200, response.statusCode(), response.body());
    var rows = json.readTree(response.body());
    assertEquals(1, rows.size());
    assertEquals(1, rows.get(0).get("classroomId").asLong());
    assertEquals(24, rows.get(0).get("seatCount").asInt());
    assertFalse(response.body().contains("userId"));
    for (String date : List.of("2026-10-12", "2026-11-13"))
      assertEquals(400, send(admin, "GET", path.replace("2026-10-13", date), null, null).statusCode());
  }

  @Test
  void m1StatisticsAndNotificationsEnforceRealHttpPermissionsAndValidation() throws Exception {
    var anonymous = HttpClient.newHttpClient();
    String path = "/api/v1/admin/reservation-statistics?startDate=2026-10-12&endDate=2026-10-12";
    assertEquals(401, send(anonymous, "GET", path, null, null).statusCode());
    var student = login("student");
    var forbidden = send(student, "GET", path, null, null);
    assertEquals(403, forbidden.statusCode());
    assertFalse(json.readTree(forbidden.body()).get("requestId").asText().isBlank());
    assertEquals(
        200, send(student, "GET", "/api/v1/reservations/notifications", null, null).statusCode());
    var admin = login("admin");
    var report = send(admin, "GET", path, null, null);
    assertEquals(200, report.statusCode(), report.body());
    assertEquals(3, json.readTree(report.body()).get("rows").size());
    assertFalse(report.body().contains("username"));
    assertEquals(
        400,
        send(
                admin,
                "GET",
                "/api/v1/admin/reservation-statistics?startDate=2026-10-12&endDate=2026-11-12",
                null,
                null)
            .statusCode());
    assertEquals(
        400,
        send(
                admin,
                "GET",
                "/api/v1/admin/reservation-statistics?startDate=2026-10-13&endDate=2026-10-12",
                null,
                null)
            .statusCode());
  }

  @Test
  void systemReleaseReleasesM2RestrictionEvenAfterApplicantIsDisabledOrDemoted() {
    long adminId = user("admin").id();
    long applicantId = user("applicant").id();
    assertTrue(restrictions.restriction("M2", 901, restriction(1, true, adminId)).applied());
    assertFalse(
        service
            .availability(user("student"), 1, from(), from().plusHours(1), null)
            .getFirst()
            .available());
    db.update("UPDATE users SET enabled=false WHERE id=?", applicantId);
    db.update("DELETE FROM user_roles WHERE user_id=?", applicantId);
    assertEquals(
        403,
        assertThrows(
                ApiError.class,
                () ->
                    restrictions.restriction(
                        "M2",
                        901,
                        new RestrictionInput(
                            2, false, 1, from(), from().plusHours(1), applicantId, "normal-rel")))
            .status);
    assertEquals(
        400,
        assertThrows(
                ApiError.class,
                () ->
                    restrictions.restriction(
                        "M2",
                        902,
                        new RestrictionInput(
                            1,
                            true,
                            1,
                            from(),
                            from().plusHours(1),
                            applicantId,
                            "bad-sys-activate",
                            true)))
            .status);
    assertEquals(
        400,
        assertThrows(
                ApiError.class,
                () ->
                    restrictions.restriction(
                        "M3",
                        902,
                        new RestrictionInput(
                            1, false, 1, from(), null, applicantId, "bad-sys-m3", true)))
            .status);
    RestrictionInput compensation =
        new RestrictionInput(
            2, false, 1, from(), from().plusHours(1), applicantId, "m2-expire-901", true);
    var released = restrictions.restriction("M2", 901, compensation);
    assertTrue(released.applied());
    assertFalse(released.active());
    assertEquals(2, released.version());
    assertTrue(
        service
            .availability(user("student"), 1, from(), from().plusHours(1), null)
            .getFirst()
            .available());
    var replay = restrictions.restriction("M2", 901, compensation);
    assertFalse(replay.applied());
    assertFalse(replay.active());
    assertEquals(2, replay.version());
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM audit_logs WHERE object_type='M2' AND object_id=901"
                + " AND action='RESTRICTION_RELEASED' AND actor_id IS NULL AND request_id='m2-expire-901'",
            Integer.class));
  }

  @Test
  void requestIdAcceptsColonAndEnforcesUnifiedMaxLength() throws Exception {
    var client = HttpClient.newHttpClient();
    var withColon =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/csrf"))
                .header("X-Request-ID", "edge:trace-01")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, withColon.statusCode());
    assertEquals("edge:trace-01", withColon.headers().firstValue("X-Request-ID").orElseThrow());
    String tooLong = "a".repeat(65);
    var replaced =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/csrf"))
                .header("X-Request-ID", tooLong)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, replaced.statusCode());
    String echoed = replaced.headers().firstValue("X-Request-ID").orElseThrow();
    assertNotEquals(tooLong, echoed);
    assertTrue(echoed.length() <= 64);
  }

  HttpClient login(String username) throws Exception {
    var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    var client = HttpClient.newBuilder().cookieHandler(cookies).build();
    String csrf =
        json.readTree(send(client, "GET", "/api/v1/auth/csrf", null, null).body())
            .get("token")
            .asText();
    var response =
        send(
            client,
            "POST",
            "/api/v1/auth/login",
            json.writeValueAsString(Map.of("username", username, "password", "Campus123!")),
            csrf);
    assertEquals(200, response.statusCode(), response.body());
    return client;
  }

  HttpResponse<String> send(HttpClient client, String method, String path, String body, String csrf)
      throws Exception {
    var request = HttpRequest.newBuilder(URI.create(base + path));
    if (csrf != null) request.header("X-CSRF-TOKEN", csrf);
    if (body != null) request.header("Content-Type", "application/json");
    request.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body));
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
