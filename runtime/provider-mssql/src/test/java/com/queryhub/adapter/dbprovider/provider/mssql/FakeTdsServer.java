package com.queryhub.adapter.dbprovider.provider.mssql;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * P1-11 AC10 (run C): TDS 의 앞부분(PRELOGIN, LOGIN7 받기, ERROR 토큰 응답)만 흉내 내는 127.0.0.1 의 가짜 SQL Server.
 * 포트는 운영체제가 고르고(0), 읽기 제한 시간은 {@link #READ_TIMEOUT_MILLIS} 다. 연결마다 생성자의 {@link Script} 를 돌리고,
 * 클라이언트가 보낸 바이트는 모두 {@link #received()} 에 남긴다 (TLS 를 풀지 않는다: 남는 것은 선로의 바이트 그대로다).
 *
 * <p>패킷 모양은 run A 가 실제 드라이버(mssql-jdbc 13.4.0.jre11)로 확인했다 (findings §12): 8 바이트 머리(종류, 상태, BE 길이,
 * SPID, 패킷 번호, 창), PRELOGIN 의 선택 항목 표(종류, BE 오프셋, BE 길이, 끝 0xFF), 최소 PRELOGIN 응답(VERSION 6 바이트,
 * ENCRYPTION 1 바이트), LOGIN7 의 user/password/database 의 ib/cch 오프셋 40/42, 44/46, 68/70, ERROR(0xAA)
 * 와 DONE(0xFD) 토큰.
 */
final class FakeTdsServer implements AutoCloseable {

  static final int PACKET_PRELOGIN = 0x12;
  static final int PACKET_LOGIN7 = 0x10;
  static final int PACKET_REPLY = 0x04;

  static final int ENCRYPT_OFF = 0x00;
  static final int ENCRYPT_ON = 0x01;
  static final int ENCRYPT_NOT_SUP = 0x02;
  static final int ENCRYPT_REQ = 0x03;

  static final int TLS_HANDSHAKE_RECORD = 0x16;
  static final int TLS_CLIENT_HELLO = 0x01;

  /** 연결 하나에서 서버가 기다리는 가장 긴 시간. 시험의 접속 제한 시간(1-3 초)보다 길다. */
  static final int READ_TIMEOUT_MILLIS = 4_000;

  private static final int HEADER_LENGTH = 8;
  private static final int OPTION_ENCRYPTION = 0x01;
  private static final int OPTION_TERMINATOR = 0xFF;

  /** fatal handshake_failure (TLS 1.2 레코드). */
  private static final byte[] TLS_FATAL_ALERT = {0x15, 0x03, 0x03, 0x00, 0x02, 0x02, 0x28};

  /**
   * 연결 하나의 대화. 끝에서 {@link Conversation#finish()} 또는 {@link Conversation#awaitClientClose()} 를 부른다.
   */
  @FunctionalInterface
  interface Script {
    void run(Conversation conversation) throws IOException;
  }

  /** 클라이언트가 보낸 TDS 패킷 하나 (머리의 종류와 상태, 본문). */
  record Packet(int type, int status, byte[] payload) {
    int payloadByte(int index) {
      return index < payload.length ? payload[index] & 0xFF : -1;
    }
  }

  private final Script script;
  private final ServerSocket socket =
      new ServerSocket(0, 5, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
  private final ByteArrayOutputStream received = new ByteArrayOutputStream();
  private final ByteArrayOutputStream afterScript = new ByteArrayOutputStream();
  private final List<Packet> packets = new CopyOnWriteArrayList<>();
  private final AtomicInteger connections = new AtomicInteger();
  private final AtomicReference<String> ending = new AtomicReference<>("none");
  private final Thread acceptor;

  FakeTdsServer(Script script) throws IOException {
    this.script = script;
    this.acceptor = new Thread(this::serve, "fake-tds-server");
    acceptor.setDaemon(true);
    acceptor.start();
  }

  int port() {
    return socket.getLocalPort();
  }

  int connections() {
    return connections.get();
  }

  /** 클라이언트가 보낸 바이트 전부 (연결 순서대로). */
  byte[] received() {
    synchronized (received) {
      return received.toByteArray();
    }
  }

  /** 대본이 읽은 패킷 다음에 클라이언트가 보낸 바이트 (finish, awaitClientClose 가 읽은 것). */
  byte[] receivedAfterScript() {
    synchronized (received) {
      return afterScript.toByteArray();
    }
  }

  /** 대본이 읽은 TDS 패킷. TLS 레코드로 읽은 바이트는 여기에 없다. */
  List<Packet> packets() {
    return List.copyOf(packets);
  }

  /**
   * 마지막 대화가 끝난 모양: {@code client-closed} (클라이언트가 먼저 끊었다), {@code server-timeout} (서버의 읽기 제한 시간),
   * {@code eof-in-script} (대본이 패킷을 기다리는데 클라이언트가 끊었다), 또는 다른 예외의 클래스 이름.
   */
  String ending() {
    return ending.get();
  }

  private void serve() {
    while (!socket.isClosed()) {
      try (Socket client = socket.accept()) {
        connections.incrementAndGet();
        client.setSoTimeout(READ_TIMEOUT_MILLIS);
        try {
          script.run(new Conversation(client));
        } catch (EOFException clientGone) {
          ending.set("eof-in-script");
        } catch (SocketTimeoutException silence) {
          ending.set("server-timeout");
        } catch (IOException other) {
          ending.set(other.getClass().getName());
        }
      } catch (IOException closedOrGone) {
        // 서버가 닫혔거나 클라이언트가 끊었다. 다음 연결을 기다리거나 끝난다.
      }
    }
  }

  @Override
  public void close() throws IOException {
    socket.close();
    try {
      acceptor.join(10_000);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("가짜 TDS 서버 스레드를 기다리다 끊겼다", interrupted);
    }
    assertThat(acceptor.isAlive()).as("가짜 TDS 서버 스레드가 끝났다").isFalse();
  }

  /** 서버의 PRELOGIN 응답: 종류 0x04, 상태 0x01(EOM), VERSION 16.0.2000, ENCRYPTION 하나. 26 바이트. */
  static byte[] preloginResponse(int encryption) {
    byte[] options = {
      0x00,
      0x00,
      0x0B,
      0x00,
      0x06, // VERSION, 오프셋 11, 길이 6
      OPTION_ENCRYPTION,
      0x00,
      0x11,
      0x00,
      0x01, // ENCRYPTION, 오프셋 17, 길이 1
      (byte) OPTION_TERMINATOR,
      0x10,
      0x00,
      0x07,
      (byte) 0xD0,
      0x00,
      0x00, // 16.0.2000, 하위 빌드 0
      (byte) encryption
    };
    return packet(PACKET_REPLY, options);
  }

  /**
   * LOGIN7 에 대한 거절: ERROR 토큰(번호, 상태 1, 등급, 메시지, 서버 이름, 프로시저 없음, 줄 1) 과 DONE(DONE_ERROR). 드라이버는 이것을
   * 그 번호의 SQLServerException 으로 만든다 (findings §9).
   */
  static byte[] loginErrorResponse(int number, int severity) {
    String message = "Fake server error " + number;
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    writeLittleEndian(body, number, 4);
    body.write(1);
    body.write(severity);
    writeLittleEndian(body, message.length(), 2);
    body.writeBytes(message.getBytes(StandardCharsets.UTF_16LE));
    String server = "fake";
    body.write(server.length());
    body.writeBytes(server.getBytes(StandardCharsets.UTF_16LE));
    body.write(0);
    writeLittleEndian(body, 1, 4);
    ByteArrayOutputStream tokens = new ByteArrayOutputStream();
    tokens.write(0xAA);
    writeLittleEndian(tokens, body.size(), 2);
    tokens.writeBytes(body.toByteArray());
    tokens.write(0xFD);
    writeLittleEndian(tokens, 0x0002, 2);
    writeLittleEndian(tokens, 0, 2);
    writeLittleEndian(tokens, 0, 8);
    return packet(PACKET_REPLY, tokens.toByteArray());
  }

  /** 클라이언트 PRELOGIN 의 ENCRYPTION 값. 없으면 -1. */
  static int clientEncryption(Packet prelogin) {
    byte[] payload = prelogin.payload();
    for (int i = 0; i + 4 < payload.length && (payload[i] & 0xFF) != OPTION_TERMINATOR; i += 5) {
      if ((payload[i] & 0xFF) == OPTION_ENCRYPTION) {
        int offset = ((payload[i + 1] & 0xFF) << 8) | (payload[i + 2] & 0xFF);
        return offset < payload.length ? payload[offset] & 0xFF : -1;
      }
    }
    return -1;
  }

  /** LOGIN7 의 사용자 이름 (UTF-16LE). */
  static String loginUser(Packet login) {
    return utf16(login.payload(), 40);
  }

  /** LOGIN7 의 데이터베이스 이름 (UTF-16LE). */
  static String loginDatabase(Packet login) {
    return utf16(login.payload(), 68);
  }

  /** LOGIN7 의 비밀번호를 푼다: 바이트마다 XOR 0xA5 다음 니블 맞바꿈, 그 결과가 UTF-16LE. */
  static String loginPassword(Packet login) {
    byte[] payload = login.payload();
    int offset = unsignedShortLittleEndian(payload, 44);
    int chars = unsignedShortLittleEndian(payload, 46);
    byte[] plain = new byte[chars * 2];
    for (int i = 0; i < plain.length; i++) {
      int value = (payload[offset + i] & 0xFF) ^ 0xA5;
      plain[i] = (byte) (((value & 0x0F) << 4) | ((value & 0xF0) >> 4));
    }
    return new String(plain, StandardCharsets.UTF_16LE);
  }

  private static String utf16(byte[] payload, int field) {
    int offset = unsignedShortLittleEndian(payload, field);
    int chars = unsignedShortLittleEndian(payload, field + 2);
    return new String(payload, offset, chars * 2, StandardCharsets.UTF_16LE);
  }

  private static int unsignedShortLittleEndian(byte[] data, int offset) {
    return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
  }

  private static byte[] packet(int type, byte[] payload) {
    int length = HEADER_LENGTH + payload.length;
    byte[] packet = new byte[length];
    packet[0] = (byte) type;
    packet[1] = 0x01;
    packet[2] = (byte) (length >> 8);
    packet[3] = (byte) length;
    packet[6] = 0x01;
    System.arraycopy(payload, 0, packet, HEADER_LENGTH, payload.length);
    return packet;
  }

  private static void writeLittleEndian(ByteArrayOutputStream out, long value, int bytes) {
    for (int i = 0; i < bytes; i++) {
      out.write((int) (value >>> (8 * i)) & 0xFF);
    }
  }

  /** 연결 하나의 읽기와 쓰기. 읽은 바이트는 모두 {@link #received} 에 남는다. */
  final class Conversation {
    private final Socket client;
    private final InputStream in;
    private final OutputStream out;

    private Conversation(Socket client) throws IOException {
      this.client = client;
      this.in = client.getInputStream();
      this.out = client.getOutputStream();
    }

    /** TDS 패킷 하나를 읽는다. 클라이언트가 끊었으면 EOFException. */
    Packet readPacket() throws IOException {
      byte[] header = readFully(HEADER_LENGTH);
      int length = ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
      if (length < HEADER_LENGTH) {
        throw new IOException("TDS 머리의 길이가 8 보다 작다: " + length);
      }
      Packet packet = new Packet(header[0] & 0xFF, header[1] & 0xFF, readFully(length - 8));
      packets.add(packet);
      return packet;
    }

    /** TLS 레코드 하나(5 바이트 머리와 본문)를 그대로 읽는다. */
    byte[] readTlsRecord() throws IOException {
      byte[] header = readFully(5);
      int length = ((header[3] & 0xFF) << 8) | (header[4] & 0xFF);
      byte[] body = readFully(length);
      byte[] record = new byte[5 + length];
      System.arraycopy(header, 0, record, 0, 5);
      System.arraycopy(body, 0, record, 5, length);
      return record;
    }

    void write(byte[] bytes) throws IOException {
      out.write(bytes);
      out.flush();
    }

    /** TLS 의 fatal alert 를 보낸다. */
    void sendTlsAlert() throws IOException {
      write(TLS_FATAL_ALERT);
    }

    /** 서버 쪽 쓰기를 닫고(FIN) 클라이언트가 끊을 때까지 남은 바이트를 읽는다. */
    void finish() throws IOException {
      client.shutdownOutput();
      awaitClientClose();
    }

    /** 아무것도 보내지 않고 클라이언트가 끊을 때까지(또는 서버의 읽기 제한 시간까지) 읽는다. */
    void awaitClientClose() throws IOException {
      byte[] buffer = new byte[4096];
      try {
        int count;
        while ((count = in.read(buffer)) >= 0) {
          synchronized (received) {
            received.write(buffer, 0, count);
            afterScript.write(buffer, 0, count);
          }
        }
        ending.set("client-closed");
      } catch (SocketTimeoutException silence) {
        ending.set("server-timeout");
      }
    }

    private byte[] readFully(int length) throws IOException {
      byte[] data = new byte[length];
      int offset = 0;
      while (offset < length) {
        int count = in.read(data, offset, length - offset);
        if (count < 0) {
          throw new EOFException("클라이언트가 끊었다");
        }
        synchronized (received) {
          received.write(data, offset, count);
        }
        offset += count;
      }
      return data;
    }
  }
}
