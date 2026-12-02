package cn.campus.resource;

import static cn.campus.resource.Models.User;

import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.HexFormat;
import java.util.function.Supplier;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Resource transaction, advisory lock, request fingerprint and audit support. */
@Service
class ResourceWrites {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final ObjectMapper json;

  ResourceWrites(
      JdbcTemplate db, PlatformTransactionManager manager, Clock clock, ObjectMapper json) {
    this.db = db;
    this.tx = new TransactionTemplate(manager);
    this.clock = clock;
    this.json = json;
  }

  void advisory(String key) {
    db.execute(
        (ConnectionCallback<Void>)
            c -> {
              try (var s =
                  c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,0))")) {
                s.setString(1, key);
                s.execute();
              }
              return null;
            });
  }

  void audit(Long actor, String action, String type, Long id, String requestId) {
    db.update(
        "INSERT INTO audit_logs(actor_id,action,object_type,object_id,request_id,created_at)"
            + " VALUES(?,?,?,?,?,?)",
        actor,
        action,
        type,
        id,
        requestId,
        Timestamp.from(clock.instant()));
  }

  String hash(Object body) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(body)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  Object mutate(
      User actor, String action, String key, Object body, Supplier<Object> change) {
    if (key != null && (key.isBlank() || key.length() > 150))
      throw ApiError.bad("幂等键长度应为 1 至 150 字符");
    return tx.execute(
        status -> {
          String digest = hash(body);
          if (key != null) {
            advisory("idempotency:" + actor.id() + ":" + action + ":" + key);
            var results =
                db.queryForList(
                    "SELECT request_hash,result_json FROM idempotency_results WHERE user_id=? AND"
                        + " action=? AND request_key=?",
                    actor.id(),
                    action,
                    key);
            if (!results.isEmpty()) {
              if (!results.getFirst().get("request_hash").equals(digest))
                throw new ApiError(409, "IDEMPOTENCY_CONFLICT", "同一幂等键不能用于不同请求");
              try {
                return json.readValue(
                    results.getFirst().get("result_json").toString(), Object.class);
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            }
          }
          Object result = change.get();
          if (key != null && !(result instanceof ApiError)) {
            try {
              db.update(
                  "INSERT INTO"
                      + " idempotency_results(user_id,action,request_key,request_hash,result_json,created_at)"
                      + " VALUES(?,?,?,?,?,?)",
                  actor.id(),
                  action,
                  key,
                  digest,
                  json.writeValueAsString(result),
                  Timestamp.from(clock.instant()));
            } catch (tools.jackson.core.JacksonException e) {
              throw new IllegalStateException(e);
            }
          }
          return result;
        });
  }
}
