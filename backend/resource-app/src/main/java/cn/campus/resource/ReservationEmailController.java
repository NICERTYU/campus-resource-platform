package cn.campus.resource;

import jakarta.mail.MessagingException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/reservations/email")
class ReservationEmailController {
  private final ResourceService resources;
  private final ResourceWrites writes;
  private final JdbcTemplate db;
  private final ReservationMailer mail;
  private final TransactionTemplate tx;
  private final SecureRandom random = new SecureRandom();
  private final BCryptPasswordEncoder codes = new BCryptPasswordEncoder();

  ReservationEmailController(ResourceService resources, ResourceWrites writes, JdbcTemplate db,
      ReservationMailer mail, PlatformTransactionManager manager) {
    this.resources = resources;
    this.writes = writes;
    this.db = db;
    this.mail = mail;
    this.tx = new TransactionTemplate(manager);
  }

  record Address(String email) {}
  record Verification(String code) {}
  record Settings(boolean available, boolean enabled, String maskedAddress) {}

  private long student(Authentication auth) {
    var actor = resources.byUsername(auth.getName());
    resources.require(actor, "STUDENT");
    return actor.id();
  }

  @GetMapping
  Settings settings(Authentication auth) {
    var addresses = db.queryForList(
        "SELECT address FROM reservation_email_settings WHERE user_id=? AND code_hash IS NULL",
        String.class, student(auth));
    if (addresses.isEmpty()) return new Settings(mail.available(), false, null);
    String address = addresses.getFirst();
    return new Settings(mail.available(), true, address.charAt(0) + "***" + address.substring(address.indexOf('@')));
  }

  private void throttle(String key, Instant now) {
    int changed = db.update("""
        INSERT INTO reservation_email_limits(scope_hash,retry_after) VALUES(?,?)
        ON CONFLICT(scope_hash) DO UPDATE SET retry_after=excluded.retry_after
        WHERE reservation_email_limits.retry_after<=?
        """, writes.hash(key), Timestamp.from(now.plusSeconds(60)), Timestamp.from(now));
    if (changed == 0) throw new ApiError(429, "EMAIL_RATE_LIMIT", "发送过于频繁，请一分钟后重试");
  }

  @PostMapping("/code")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void requestCode(Authentication auth, @RequestBody Address input) {
    long user = student(auth);
    String address = Objects.toString(input.email(), "").trim();
    if (!ReservationMailer.validAddress(address)) throw ApiError.bad("请输入有效的邮箱地址");
    if (!mail.available()) throw new ApiError(503, "EMAIL_DISABLED", "管理员尚未配置邮件服务");
    String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    UUID binding = UUID.randomUUID();
    tx.executeWithoutResult(status -> {
      var now = resources.now();
      throttle("user:" + user, now);
      throttle("address:" + address.toLowerCase(Locale.ROOT), now);
      int changed = db.update("""
          INSERT INTO reservation_email_settings(user_id,address,binding,code_hash,expires_at)
          VALUES(?,?,?,?,?)
          ON CONFLICT(user_id) DO UPDATE SET address=excluded.address,binding=excluded.binding,
            code_hash=excluded.code_hash,expires_at=excluded.expires_at,failures=0
          WHERE reservation_email_settings.code_hash IS NOT NULL
          """, user, address, binding, codes.encode(code), Timestamp.from(now.plusSeconds(600)));
      if (changed == 0) throw ApiError.conflict("请先停用已绑定的邮箱");
    });
    try {
      mail.send(address, "验证预约提醒邮箱", "验证码：" + code + "，10 分钟内有效。请勿转发。如非本人操作，请忽略。");
    } catch (MessagingException failed) {
      db.update("DELETE FROM reservation_email_settings WHERE user_id=? AND binding=? AND code_hash IS NOT NULL",
          user, binding);
      throw new ApiError(503, "EMAIL_UNAVAILABLE", "验证邮件发送失败，请稍后重试");
    }
  }

  @PostMapping("/verify")
  Settings verify(Authentication auth, @RequestBody Verification input) {
    long user = student(auth);
    if (input.code() == null || !input.code().matches("[0-9]{6}")) throw ApiError.bad("请输入六位验证码");
    boolean verified = Boolean.TRUE.equals(tx.execute(status -> {
      var hashes = db.queryForList("""
          SELECT code_hash FROM reservation_email_settings WHERE user_id=? AND code_hash IS NOT NULL
          AND expires_at>? AND failures<5 FOR UPDATE
          """, String.class, user, Timestamp.from(resources.now()));
      if (hashes.isEmpty()) return false;
      if (!codes.matches(input.code(), hashes.getFirst())) {
        db.update("UPDATE reservation_email_settings SET failures=failures+1 WHERE user_id=?", user);
        return false; // Commit the failed attempt before returning the HTTP error.
      }
      db.update("UPDATE reservation_email_settings SET code_hash=NULL,expires_at=NULL WHERE user_id=?", user);
      return true;
    }));
    if (!verified) throw ApiError.bad("验证码错误或已失效，请重新获取");
    return settings(auth);
  }

  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void disable(Authentication auth) {
    db.update("DELETE FROM reservation_email_settings WHERE user_id=?", student(auth));
  }
}
