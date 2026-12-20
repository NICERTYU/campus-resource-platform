package cn.campus.resource;

import jakarta.mail.*;
import jakarta.mail.internet.*;
import java.util.Properties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ReservationMailer {
  private final Session session;
  private final String from;

  ReservationMailer(
      @Value("${campus.mail.host:}") String host,
      @Value("${campus.mail.port:587}") int port,
      @Value("${campus.mail.security:starttls}") String security,
      @Value("${campus.mail.username:}") String username,
      @Value("${campus.mail.password:}") String password,
      @Value("${campus.mail.from:}") String from) {
    this.from = from;
    if (host.isBlank()) {
      session = null;
      return;
    }
    if (!validAddress(from) || port < 1 || port > 65535 || username.isBlank() != password.isBlank())
      throw new IllegalArgumentException("请检查 SMTP 发件人、端口和认证配置");
    Properties p = new Properties();
    p.setProperty("mail.smtp.host", host);
    p.setProperty("mail.smtp.port", String.valueOf(port));
    p.setProperty("mail.smtp.connectiontimeout", "5000");
    p.setProperty("mail.smtp.timeout", "5000");
    p.setProperty("mail.smtp.writetimeout", "5000");
    p.setProperty("mail.smtp.ssl.checkserveridentity", "true");
    switch (security) {
      case "starttls" -> {
        p.setProperty("mail.smtp.starttls.enable", "true");
        p.setProperty("mail.smtp.starttls.required", "true");
      }
      case "ssl" -> p.setProperty("mail.smtp.ssl.enable", "true");
      case "local" -> {
        if (!host.equals("127.0.0.1") || !username.isBlank())
          throw new IllegalArgumentException("明文 SMTP 仅可用于本机无认证测试");
      }
      default -> throw new IllegalArgumentException("SMTP_SECURITY 应为 starttls、ssl 或 local");
    }
    p.setProperty("mail.smtp.auth", String.valueOf(!username.isBlank()));
    session = Session.getInstance(p, new Authenticator() {
      @Override
      protected PasswordAuthentication getPasswordAuthentication() {
        return new PasswordAuthentication(username, password);
      }
    });
  }

  boolean available() {
    return session != null;
  }

  static boolean validAddress(String value) {
    if (value == null || value.length() > 254
        || !value.matches("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]+[.][A-Za-z]{2,63}")) return false;
    try {
      new InternetAddress(value, true).validate();
      return true;
    } catch (AddressException invalid) {
      return false;
    }
  }

  void send(String address, String subject, String body) throws MessagingException {
    if (!available() || !validAddress(address)) throw new MessagingException("邮件配置不可用");
    var message = new MimeMessage(session);
    message.setFrom(new InternetAddress(from));
    message.setRecipient(Message.RecipientType.TO, new InternetAddress(address));
    message.setSubject("【校园资源平台】" + subject, "UTF-8");
    message.setText(body, "UTF-8");
    Transport.send(message);
  }
}
