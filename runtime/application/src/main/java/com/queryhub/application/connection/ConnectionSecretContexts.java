package com.queryhub.application.connection;

import com.queryhub.application.secret.SecretContext;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 업무 DB 비밀번호 암호문의 문맥(AAD) (P1-08b F5). 암호문을 접속 ID 와 접속 대상 필드에 묶는다: 암호문을 다른 행으로 옮기거나, 저장 파일에서 묶인
 * 필드(종류, 호스트, 포트, 데이터베이스 이름, 사용자 이름, 옵션)를 직접 바꾸면 복호화가 실패한다. 이름, 접속 제한 시간, 풀 크기, 사용 여부는 묶지 않는다.
 *
 * <p>레코드 ID 형식 (판 {@value #BINDING_VERSION}):
 *
 * <pre>
 * recordId = connectionId + ":" + "b1" + ":" + lowercase-hex(SHA-256(binding))
 * binding  = str(type.name()) || str(host) || u32(port) || str(databaseName) || str(username)
 *            || u32(n) || n x ( str(optionName) || str(optionValue) )   (옵션 이름의 String 순서)
 * str(s)   = u32(UTF-8 바이트 수) || UTF-8 바이트
 * u32(x)   = 4 바이트 big-endian 부호 없는 정수
 * </pre>
 *
 * <p>모든 문자열 앞에 길이가 붙으므로 이웃한 필드 사이에서 글자를 옮겨도 같은 binding 이 되지 않는다. 호스트는 {@link ConnectionSettings} 가
 * 저장하는 문자열 그대로다 (괄호 없는 IPv6, 대소문자 그대로). 접속 ID 는 {@code [A-Za-z0-9][A-Za-z0-9_-]{0,63}} 이라 {@code :}
 * 가 없다. 레코드 ID 는 언제나 64 + 4 + 64 = 132 바이트 이하라서 {@link SecretContext#MAX_RECORD_ID_BYTES} 안에 든다.
 *
 * <p>판 표식은 묶는 방식을 바꿀 때 올린다. 표식이 다르면 레코드 ID 가 달라 옛 암호문은 새 방식으로 풀리지 않는다 (저장 형식 qh1 과 ADR-024 의 AAD
 * 구성은 그대로다).
 */
public final class ConnectionSecretContexts {

  /** 묶는 방식의 판 표식. */
  public static final String BINDING_VERSION = "b1";

  private static final String SEPARATOR = ":";

  private static final HexFormat HEX = HexFormat.of();

  private ConnectionSecretContexts() {}

  /**
   * 이 접속 정보의 비밀번호 문맥: 용도 {@link SecretContext#DATABASE_CONNECTION_PASSWORD}, 레코드 ID {@link
   * #recordId}.
   *
   * @throws NullPointerException 인자가 null 이면
   * @throws IllegalArgumentException 묶는 필드에 짝이 맞지 않는 서로게이트가 있어 UTF-8 로 바꿀 수 없으면 (예: 사용자 이름). 메시지에
   *     값은 없다
   */
  public static SecretContext password(ConnectionId id, ConnectionSettings settings) {
    return SecretContext.databaseConnectionPassword(recordId(id, settings));
  }

  /**
   * 레코드 ID: {@code <connectionId>:b1:<SHA-256 hex>} (클래스 설명의 형식).
   *
   * @throws NullPointerException 인자가 null 이면
   * @throws IllegalArgumentException 묶는 필드에 짝이 맞지 않는 서로게이트가 있으면. 메시지에 값은 없다
   */
  public static String recordId(ConnectionId id, ConnectionSettings settings) {
    Objects.requireNonNull(id, "id");
    byte[] digest = sha256(binding(settings));
    return id.value() + SEPARATOR + BINDING_VERSION + SEPARATOR + HEX.formatHex(digest);
  }

  /** 해시하기 전의 binding 바이트 (클래스 설명의 형식). 알려진 답 시험이 이 바이트를 고정한다. */
  static byte[] binding(ConnectionSettings settings) {
    Objects.requireNonNull(settings, "settings");
    ByteArrayOutputStream out = new ByteArrayOutputStream(256);
    writeString(out, settings.type().name());
    writeString(out, settings.host());
    writeU32(out, settings.port());
    writeString(out, settings.databaseName());
    writeString(out, settings.username());
    // ConnectionSettings 는 이미 이름 순이지만, 이 형식이 그 구현에 기대지 않도록 다시 정렬한다.
    Map<String, String> options = new TreeMap<>(settings.options());
    writeU32(out, options.size());
    for (Map.Entry<String, String> option : options.entrySet()) {
      writeString(out, option.getKey());
      writeString(out, option.getValue());
    }
    return out.toByteArray();
  }

  private static void writeString(ByteArrayOutputStream out, String text) {
    byte[] bytes = strictUtf8(text);
    writeU32(out, bytes.length);
    out.write(bytes, 0, bytes.length);
  }

  private static void writeU32(ByteArrayOutputStream out, int value) {
    out.write(value >>> 24);
    out.write(value >>> 16);
    out.write(value >>> 8);
    out.write(value);
  }

  /** 짝이 맞지 않는 서로게이트를 '?' 로 바꾸지 않고 거부한다: 서로 다른 두 문자열이 같은 바이트가 되지 않는다. */
  private static byte[] strictUtf8(String text) {
    try {
      ByteBuffer encoded =
          StandardCharsets.UTF_8
              .newEncoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .encode(CharBuffer.wrap(text));
      byte[] bytes = new byte[encoded.remaining()];
      encoded.get(bytes);
      return bytes;
    } catch (CharacterCodingException invalid) {
      throw new IllegalArgumentException("접속 설정에 짝이 맞지 않는 서로게이트 문자가 있어 비밀번호 문맥을 만들 수 없다.");
    }
  }

  private static byte[] sha256(byte[] input) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(input);
    } catch (NoSuchAlgorithmException missing) {
      // 모든 Java SE 구현은 SHA-256 을 가져야 한다 (MessageDigest 명세).
      throw new IllegalStateException("이 JDK 에 SHA-256 이 없다.", missing);
    }
  }
}
