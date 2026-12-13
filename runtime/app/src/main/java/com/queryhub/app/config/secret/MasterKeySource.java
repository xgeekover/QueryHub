package com.queryhub.app.config.secret;

import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.app.config.ProcessVisibleSources;
import com.queryhub.app.config.admin.AdminTokenSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.core.env.Environment;

/**
 * 마스터 키와 복호화 전용 이전 마스터 키를 읽고 검사한다 (P1-04, P1-08c, ADR-023). {@link AdminTokenSource} 와 같은 방식이고
 * desktop 과 server 가 같은 규칙을 쓴다. 규칙에 맞지 않으면 기동을 거부한다(fail closed).
 *
 * <ul>
 *   <li>현재 키의 출처는 둘 중 정확히 하나: {@value #ENV_KEY} 환경변수(느슨한 바인딩으로 {@value #KEY_PROPERTY}) 또는 {@value
 *       #ENV_KEY_FILE} 가 가리키는 파일({@value #KEY_FILE_PROPERTY}). 둘 다 없거나 둘 다 있으면 거부한다. desktop 은 셸이 키
 *       파일에서 읽은 값을 자식 환경변수 {@value #ENV_KEY} 로 넘긴다.
 *   <li>이전 키(키 교체 동안만, 복호화 전용)의 출처는 없거나 둘 중 정확히 하나: {@value #ENV_PREVIOUS_KEY}({@value
 *       #PREVIOUS_KEY_PROPERTY}) 또는 {@value #ENV_PREVIOUS_KEY_FILE}({@value
 *       #PREVIOUS_KEY_FILE_PROPERTY}). 둘 다 있으면 거부한다. 느슨한 바인딩에서 {@value #ENV_KEY} 와 {@value
 *       #ENV_PREVIOUS_KEY} 는 다른 속성이다(이름이 정확히 맞아야 묶인다). desktop 셸은 이전 키 변수를 자식에게 넘기지 않는다(P104-5).
 *   <li>키 속성({@value #KEY_PROPERTY}, {@value #PREVIOUS_KEY_PROPERTY})이 명령행 인자, JVM 시스템 속성, 그 둘에서 넘긴
 *       spring.application.json 에 있으면 프로세스 목록에 보이므로 거부한다({@link ProcessVisibleSources}).
 *   <li>파일: 일반 파일이고 읽을 수 있으며 비어 있지 않고 {@value #MAX_FILE_BYTES} 바이트 이하여야 한다. 끝의 LF 또는 CRLF 하나는 뺀다.
 *   <li>형식: 정확히 {@value #HEX_LENGTH} 자리 16진수(대소문자 무관, 32 바이트). 모든 바이트가 같은 키와 관리자 토큰과 같은 값(대소문자 무관)은
 *       거부한다. 이전 키는 현재 키와 같으면(같은 키 ID, 16진수 대소문자 무관) 거부한다.
 * </ul>
 *
 * <p>값은 어떤 {@code @ConfigurationProperties} 클래스에도 묶지 않는다(Binder 로만 읽는다). 오류 메시지는 변수와 속성 이름만 말하고
 * 값(키, 파일 경로)은 넣지 않는다.
 */
public final class MasterKeySource {

  /** 키(64 자리 16진수)를 담는 환경변수. */
  public static final String ENV_KEY = "QUERYHUB_MASTER_KEY";

  /** 키 파일 경로를 담는 환경변수. */
  public static final String ENV_KEY_FILE = "QUERYHUB_MASTER_KEY_FILE";

  /** 키 속성 이름 ({@value #ENV_KEY} 의 느슨한 바인딩). */
  public static final String KEY_PROPERTY = "queryhub.master-key";

  /** 키 파일 속성 이름 ({@value #ENV_KEY_FILE} 의 느슨한 바인딩). */
  public static final String KEY_FILE_PROPERTY = "queryhub.master-key-file";

  /** 복호화 전용 이전 키(64 자리 16진수)를 담는 환경변수 (P1-08c). */
  public static final String ENV_PREVIOUS_KEY = "QUERYHUB_MASTER_KEY_PREVIOUS";

  /** 이전 키 파일 경로를 담는 환경변수 (P1-08c). */
  public static final String ENV_PREVIOUS_KEY_FILE = "QUERYHUB_MASTER_KEY_PREVIOUS_FILE";

  /** 이전 키 속성 이름 ({@value #ENV_PREVIOUS_KEY} 의 느슨한 바인딩). */
  public static final String PREVIOUS_KEY_PROPERTY = "queryhub.master-key-previous";

  /** 이전 키 파일 속성 이름 ({@value #ENV_PREVIOUS_KEY_FILE} 의 느슨한 바인딩). */
  public static final String PREVIOUS_KEY_FILE_PROPERTY = "queryhub.master-key-previous-file";

  /** 키의 16진수 자릿수 (32 바이트). */
  public static final int HEX_LENGTH = MasterKey.LENGTH * 2;

  /** 키 파일의 최대 크기(바이트). */
  public static final int MAX_FILE_BYTES = 4096;

  private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]{" + HEX_LENGTH + "}");

  /** 현재 키의 자리. */
  private static final Slot CURRENT =
      new Slot(
          "마스터 키",
          ENV_KEY,
          KEY_PROPERTY,
          ENV_KEY_FILE,
          KEY_FILE_PROPERTY,
          " 서버는 "
              + ENV_KEY
              + " 환경변수나 "
              + ENV_KEY_FILE
              + " (비밀 파일 경로) 중 하나만 설정한다. 키는 "
              + HEX_LENGTH
              + " 자리 16진수다(예: openssl rand -hex 32). desktop 은 셸이 키 파일에서 읽어 넘긴다.");

  /** 복호화 전용 이전 키의 자리 (P1-08c). */
  private static final Slot PREVIOUS =
      new Slot(
          "이전 마스터 키",
          ENV_PREVIOUS_KEY,
          PREVIOUS_KEY_PROPERTY,
          ENV_PREVIOUS_KEY_FILE,
          PREVIOUS_KEY_FILE_PROPERTY,
          " 이전 마스터 키는 키를 바꾸는 동안만 서버에서 "
              + ENV_PREVIOUS_KEY
              + " 환경변수나 "
              + ENV_PREVIOUS_KEY_FILE
              + " (비밀 파일 경로) 중 하나로 설정한다. 값은 바꾸기 전의 마스터 키("
              + HEX_LENGTH
              + " 자리 16진수)이고 복호화에만 쓴다. 필요 없으면 둘 다 지운다.");

  private MasterKeySource() {}

  /**
   * 환경에서 마스터 키를 읽고 검사한다.
   *
   * @throws IllegalStateException 키를 쓸 수 없을 때. 메시지에 값은 없다.
   */
  public static MasterKey load(Environment environment) {
    Read read =
        read(environment, CURRENT)
            .orElseThrow(
                () ->
                    refuse(
                        CURRENT,
                        "마스터 키가 없다: "
                            + CURRENT.keyName()
                            + "도 "
                            + CURRENT.fileName()
                            + "도 설정되지 않았다."));
    MasterKey masterKey = parse(read.hex(), read.origin(), CURRENT);
    rejectAdminTokenReuse(read, CURRENT, environment);
    return masterKey;
  }

  /**
   * 환경에서 복호화 전용 이전 마스터 키를 읽고 검사한다 (P1-08c F1). 이전 키 설정이 없으면 빈 값이다. 규칙은 현재 키와 같고, 현재 키와 같은 키도 거부한다.
   *
   * @param current {@link #load} 로 읽은 현재 키
   * @throws IllegalStateException 이전 키 설정이 규칙에 맞지 않을 때. 메시지에 값은 없다.
   */
  public static Optional<MasterKey> loadPrevious(Environment environment, MasterKey current) {
    Objects.requireNonNull(current, "current");
    Optional<Read> read = read(environment, PREVIOUS);
    if (read.isEmpty()) {
      return Optional.empty();
    }
    MasterKey previous = parse(read.get().hex(), read.get().origin(), PREVIOUS);
    rejectAdminTokenReuse(read.get(), PREVIOUS, environment);
    if (previous.kid().equals(current.kid())) {
      throw refuse(
          PREVIOUS,
          read.get().origin()
              + " 가 현재 마스터 키("
              + CURRENT.keyName()
              + " 또는 "
              + CURRENT.fileName()
              + ")와 같다(같은 키 ID). 이전 키에는 바꾸기 전의 키를 넣는다.");
    }
    return Optional.of(previous);
  }

  /** 한 자리의 키 문자열을 읽는다. 키 속성이 프로세스 목록에 보이는 곳에 있거나 두 출처가 함께 있으면 거부한다. 설정이 없으면 빈 값. */
  private static Optional<Read> read(Environment environment, Slot slot) {
    Optional<String> visible = ProcessVisibleSources.findKey(environment, slot.key());
    if (visible.isPresent()) {
      throw refuse(
          slot,
          slot.label()
              + "("
              + slot.keyProperty()
              + ")가 "
              + visible.get()
              + "로 넘어왔다. 비밀 값은 프로세스 목록에 보이는 명령행 인자나 JVM 시스템 속성(spring.application.json 포함)으로 넘기지 않는다.");
    }
    Binder binder = Binder.get(environment);
    String key = binder.bind(slot.keyProperty(), String.class).orElse(null);
    String keyFile = binder.bind(slot.fileProperty(), String.class).orElse(null);
    if (key != null && keyFile != null) {
      throw refuse(slot, slot.keyName() + "와 " + slot.fileName() + "가 함께 설정되었다. 하나만 설정한다.");
    }
    if (key == null && keyFile == null) {
      return Optional.empty();
    }
    return Optional.of(
        key != null
            ? new Read(key, slot.keyName())
            : new Read(readFile(keyFile, slot), slot.fileName() + " 파일의 키"));
  }

  /** 키 형식(64 자리 16진수, 모든 바이트가 같지 않음)을 검사하고 키를 만든다. */
  private static MasterKey parse(String hex, String origin, Slot slot) {
    if (!HEX.matcher(hex).matches()) {
      throw refuse(slot, origin + " 는 정확히 " + HEX_LENGTH + " 자리 16진수(0-9, a-f, A-F)여야 한다.");
    }
    byte[] bytes = HexFormat.of().parseHex(hex);
    if (MasterKey.allIdentical(bytes)) {
      throw refuse(slot, origin + " 의 모든 바이트가 같다. 무작위로 만든 키를 쓴다.");
    }
    return new MasterKey(bytes);
  }

  /**
   * 관리자 토큰을 마스터 키로 다시 쓰지 않는다. 토큰은 HTTP 요청마다 오가므로 키와 노출 경로가 다르다. 토큰이 없거나 틀리면 비교하지 않는다(그 경우는 관리자 토큰
   * 검사가 기동을 거부한다).
   */
  private static void rejectAdminTokenReuse(Read read, Slot slot, Environment environment) {
    String adminToken;
    try {
      adminToken = AdminTokenSource.load(environment);
    } catch (IllegalStateException e) {
      return;
    }
    if (read.hex().equalsIgnoreCase(adminToken)) {
      throw refuse(
          slot,
          read.origin()
              + " 가 관리자 토큰("
              + AdminTokenSource.ENV_TOKEN
              + ")과 같다. 마스터 키와 관리자 토큰은 따로 만든다.");
    }
  }

  private static String readFile(@Nullable String location, Slot slot) {
    String name = slot.fileName();
    if (location == null || location.isEmpty()) {
      throw refuse(slot, name + " 가 비어 있다.");
    }
    Path path;
    try {
      path = Path.of(location);
    } catch (InvalidPathException e) {
      throw refuse(slot, name + " 가 올바른 파일 경로가 아니다.");
    }
    if (!Files.isRegularFile(path)) {
      throw refuse(slot, name + " 가 가리키는 파일이 없거나 일반 파일이 아니다.");
    }
    byte[] bytes;
    try (InputStream in = Files.newInputStream(path)) {
      bytes = in.readNBytes(MAX_FILE_BYTES + 1);
    } catch (IOException | SecurityException e) {
      throw refuse(slot, name + " 가 가리키는 파일을 읽을 수 없다.");
    }
    if (bytes.length == 0) {
      throw refuse(slot, name + " 가 가리키는 파일이 비어 있다.");
    }
    if (bytes.length > MAX_FILE_BYTES) {
      throw refuse(slot, name + " 가 가리키는 파일이 " + MAX_FILE_BYTES + " 바이트보다 크다.");
    }
    String text = new String(bytes, StandardCharsets.UTF_8);
    if (text.endsWith("\r\n")) {
      return text.substring(0, text.length() - 2);
    }
    if (text.endsWith("\n")) {
      return text.substring(0, text.length() - 1);
    }
    return text;
  }

  private static IllegalStateException refuse(Slot slot, String reason) {
    return new IllegalStateException("마스터 키 설정이 잘못되어 런타임을 시작하지 않는다. " + reason + slot.howTo());
  }

  /**
   * 키 하나의 자리: 이름들과 거부 메시지의 안내. 값은 담지 않는다.
   *
   * @param label 메시지에서 부르는 이름 ("마스터 키", "이전 마스터 키")
   * @param howTo 거부 메시지 끝에 붙는 설정 안내
   */
  private record Slot(
      String label,
      String envKey,
      String keyProperty,
      String envFile,
      String fileProperty,
      String howTo) {

    ConfigurationPropertyName key() {
      return ConfigurationPropertyName.of(keyProperty);
    }

    String keyName() {
      return envKey + "(" + keyProperty + ")";
    }

    String fileName() {
      return envFile + "(" + fileProperty + ")";
    }
  }

  /**
   * 읽은 키 문자열과 그 출처의 이름(메시지용, 값이나 경로는 없다).
   *
   * @param hex 검사 전의 키 문자열
   * @param origin 변수와 속성 이름으로 된 출처
   */
  private record Read(String hex, String origin) {

    @Override
    public String toString() {
      return "Read[origin=" + origin + "]";
    }
  }
}
