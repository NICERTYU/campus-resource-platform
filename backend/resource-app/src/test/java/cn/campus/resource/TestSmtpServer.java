package cn.campus.resource;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** A local SMTP recipient that accepts real MIME messages and never relays them. */
final class TestSmtpServer implements AutoCloseable {
  final List<MimeMessage> messages = new CopyOnWriteArrayList<>();
  final AtomicInteger attempts = new AtomicInteger();
  volatile boolean reject;
  private final ServerSocket server;
  private final Thread thread;

  TestSmtpServer() throws IOException {
    server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
    thread = Thread.startVirtualThread(() -> {
      while (!server.isClosed()) {
        try (var socket = server.accept()) {
          receive(socket);
        } catch (Exception e) {
          if (!server.isClosed()) throw new AssertionError(e);
        }
      }
    });
  }

  int port() {
    return server.getLocalPort();
  }

  void reset() {
    messages.clear();
    attempts.set(0);
    reject = false;
  }

  private void receive(Socket socket) throws Exception {
    socket.setSoTimeout(5000);
    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
    var writer = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII);
    writer.print("220 localhost\r\n");
    writer.flush();
    for (String line; (line = reader.readLine()) != null; ) {
      if (line.equals("QUIT")) {
        writer.print("221 bye\r\n");
        writer.flush();
        break;
      }
      if (line.equals("DATA")) {
        writer.print("354 send message\r\n");
        writer.flush();
        StringBuilder raw = new StringBuilder();
        while ((line = reader.readLine()) != null && !line.equals("."))
          raw.append(line.startsWith("..") ? line.substring(1) : line).append("\r\n");
        attempts.incrementAndGet();
        if (reject) {
          writer.print("451 try later\r\n");
          writer.flush();
          continue;
        }
        messages.add(new MimeMessage(Session.getInstance(new Properties()),
            new ByteArrayInputStream(raw.toString().getBytes(StandardCharsets.US_ASCII))));
      }
      writer.print("250 OK\r\n");
      writer.flush();
    }
  }

  @Override
  public void close() throws Exception {
    server.close();
    thread.join(6000);
  }
}
