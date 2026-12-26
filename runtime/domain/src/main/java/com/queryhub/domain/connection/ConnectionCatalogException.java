package com.queryhub.domain.connection;

import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 접속 정보를 저장, 조회, 수정, 삭제, 시험하지 못했다 (P1-08b F2). ConnectionCatalog 가 던지는 유일한 실패다.
 *
 * <p>분류({@link Kind})마다 메시지가 고정되어 있고 입력 값, 비밀번호, 암호문, 드라이버 문장을 담지 않는다. 덧붙는 것은 세 분류의 이름뿐이다: {@link
 * Kind#INVALID_SETTINGS} 와 {@link Kind#STORED_CONNECTION_INVALID} 는 규칙을 어긴 필드 이름, {@link
 * Kind#OPTION_REJECTED} 는 거부된 옵션 이름(값은 아님). 필드 이름은 {@code [a-z][A-Za-z0-9]{0,63}}, 옵션 이름은 옵션 이름
 * 형식이어야 하므로 입력 값이 끼어들 수 없다.
 *
 * <p>원인 예외를 붙이지 않는다. 원인(저장소 예외, 암호기 예외, 드라이버 예외)의 메시지나 원인 사슬로 값이 새는 길을 만들지 않기 위해서다.
 *
 * <p>{@link ErrorCode} 대응 (P1-09 F6, HTTP 상태는 웹 어댑터가 정한다): 없음은 {@link ErrorCode#NOT_FOUND}, 입력 값을
 * 고쳐야 하는 것(INVALID_SETTINGS, OPTION_REJECTED, UNSUPPORTED_DATABASE_TYPE, INVALID_PASSWORD)은 {@link
 * ErrorCode#INVALID_PARAMETER}, 나머지는 같은 이름의 코드다 (NAME_TAKEN, VERSION_CONFLICT, CONNECTION_IN_USE,
 * PASSWORD_REQUIRED, STORE_BUSY, STORE_FAILED, STORED_CONNECTION_INVALID, PASSWORD_KEY_UNKNOWN,
 * PASSWORD_DAMAGED). 저장된 상태 때문에 생기는 실패(새 비밀번호로 다시 저장하거나 지워서 고친다)는 서버 오류가 아니다.
 */
public final class ConnectionCatalogException extends QueryHubException {

  private static final long serialVersionUID = 1L;

  private static final Pattern FIELD_NAME = Pattern.compile("[a-z][A-Za-z0-9]{0,63}");

  /** 실패 분류와 고정 메시지. */
  public enum Kind {
    /** 그 ID 의 접속 정보가 없다. */
    NOT_FOUND(ErrorCode.NOT_FOUND, "접속 정보를 찾을 수 없습니다.", Detail.NONE),
    /** 같은 이름(대소문자, NFC/NFD 를 가리지 않는다)의 접속 정보가 이미 있다. */
    NAME_TAKEN(ErrorCode.NAME_TAKEN, "같은 이름의 접속 정보가 이미 있습니다 (대소문자는 가리지 않습니다).", Detail.NONE),
    /** 읽은 뒤에 다른 곳에서 먼저 고쳤다 (낙관적 잠금 버전이 다르다). */
    VERSION_CONFLICT(
        ErrorCode.VERSION_CONFLICT, "다른 곳에서 접속 정보를 먼저 고쳤습니다. 다시 읽은 뒤 고치세요.", Detail.NONE),
    /** SQL 정의가 쓰는 접속 정보를 지우거나 DB 종류를 바꾸려 했다 (P2-06b). 아무것도 쓰지 않았다. 어느 정의인지는 말하지 않는다. */
    CONNECTION_IN_USE(
        ErrorCode.CONNECTION_IN_USE,
        "SQL 정의가 이 접속 정보를 쓰고 있어서 삭제하거나 DB 종류를 바꿀 수 없습니다. 먼저 그 SQL 정의를 삭제하거나 다른 접속 정보를 쓰도록 고치세요.",
        Detail.NONE),
    /** 저장소 잠금이 대기 시간 안에 풀리지 않았다. 아무것도 쓰지 않았다. */
    STORE_BUSY(ErrorCode.STORE_BUSY, "저장소가 사용 중입니다. 잠시 후 다시 시도하세요.", Detail.NONE),
    /** 잠금 대기 밖의 저장소 실패 (입출력 오류, 디스크 부족, 손상된 파일 같은 것). 실패한 쓰기는 아무것도 남기지 않았다. */
    STORE_FAILED(ErrorCode.STORE_FAILED, "저장소 작업이 실패했습니다. 다시 시도하고, 계속되면 관리자에게 알리세요.", Detail.NONE),
    /** 입력한 접속 설정이 규칙에 맞지 않는다. 필드 이름이 붙는다. */
    INVALID_SETTINGS(ErrorCode.INVALID_PARAMETER, "접속 설정이 올바르지 않습니다.", Detail.FIELD),
    /** DB 종류의 허용 목록에 없는 옵션이거나 허용되지 않은 옵션 값이다. 옵션 이름이 붙는다. */
    OPTION_REJECTED(ErrorCode.INVALID_PARAMETER, "허용되지 않은 접속 옵션 또는 옵션 값입니다.", Detail.OPTION),
    /** 이 버전에 Provider 가 없는 DB 종류는 저장하지 않는다. */
    UNSUPPORTED_DATABASE_TYPE(
        ErrorCode.INVALID_PARAMETER, "이 버전은 아직 이 DB 종류의 접속 정보를 저장하지 못합니다.", Detail.NONE),
    /** 저장된 행이 규칙에 맞지 않는다 (저장소 밖에서 바뀌었다). 필드 이름이 붙는다. */
    STORED_CONNECTION_INVALID(
        ErrorCode.STORED_CONNECTION_INVALID,
        "저장된 접속 정보가 규칙에 맞지 않습니다. 새 비밀번호와 함께 다시 저장하거나 삭제하세요.",
        Detail.FIELD),
    /** 비밀번호에 묶인 접속 대상이 바뀌었거나 TLS 모드가 약해져서 새 비밀번호가 있어야 고칠 수 있다. 아무것도 쓰지 않았다. */
    PASSWORD_REQUIRED(
        ErrorCode.PASSWORD_REQUIRED,
        "DB 종류, 호스트, 포트, 사용자가 바뀌었거나 TLS 모드가 약해졌습니다. 비밀번호를 다시 입력하세요.",
        Detail.NONE),
    /** 비밀번호를 암호화할 수 없다 (너무 길거나 올바른 유니코드 문자열이 아니다). */
    INVALID_PASSWORD(ErrorCode.INVALID_PARAMETER, "비밀번호가 너무 길거나 올바른 문자열이 아닙니다.", Detail.NONE),
    /** 저장된 비밀번호를 암호화한 마스터 키가 지금 키 목록에 없다. */
    PASSWORD_KEY_UNKNOWN(
        ErrorCode.PASSWORD_KEY_UNKNOWN,
        "저장된 비밀번호를 다른 마스터 키로 암호화했습니다. 비밀번호를 다시 입력해 저장하세요.",
        Detail.NONE),
    /** 저장된 비밀번호를 복호화하지 못했다 (값이 손상되었거나 묶인 필드가 저장소 밖에서 바뀌었다). */
    PASSWORD_DAMAGED(
        ErrorCode.PASSWORD_DAMAGED,
        "저장된 비밀번호를 복호화하지 못했습니다 (값이 손상되었거나 저장소 밖에서 바뀌었습니다). 비밀번호를 다시 입력해 저장하세요.",
        Detail.NONE);

    private final ErrorCode errorCode;
    private final String message;
    private final Detail detail;

    Kind(ErrorCode errorCode, String message, Detail detail) {
      this.errorCode = errorCode;
      this.message = message;
      this.detail = detail;
    }

    /** 이 분류의 오류 코드 (P1-09 F6). */
    public ErrorCode errorCode() {
      return errorCode;
    }

    /** 이 분류의 고정 메시지. 이름이 붙는 분류는 이 뒤에 " 필드: name" 또는 " 옵션: name" 이 붙는다. */
    public String message() {
      return message;
    }
  }

  /** 메시지 뒤에 붙는 이름의 종류. */
  private enum Detail {
    NONE(null),
    FIELD("필드"),
    OPTION("옵션");

    private final String label;

    Detail(String label) {
      this.label = label;
    }
  }

  private final Kind kind;
  private final String field;
  private final String rejectedOption;

  private ConnectionCatalogException(Kind kind, String field, String rejectedOption, String name) {
    super(kind.errorCode, message(kind, name));
    this.kind = kind;
    this.field = field;
    this.rejectedOption = rejectedOption;
  }

  /**
   * 이름이 붙지 않는 분류의 실패.
   *
   * @throws IllegalArgumentException kind 가 이름이 붙는 분류(INVALID_SETTINGS, STORED_CONNECTION_INVALID,
   *     OPTION_REJECTED)이면. 그 분류는 전용 메서드로 만든다.
   */
  public static ConnectionCatalogException of(Kind kind) {
    Objects.requireNonNull(kind, "kind");
    if (kind.detail != Detail.NONE) {
      throw new IllegalArgumentException("이 분류는 필드나 옵션 이름이 있어야 한다: " + kind);
    }
    return new ConnectionCatalogException(kind, null, null, null);
  }

  /**
   * 입력한 설정의 규칙 위반 ({@link Kind#INVALID_SETTINGS}).
   *
   * @param field 규칙을 어긴 필드 이름 (예: name, host, options). {@code [a-z][A-Za-z0-9]{0,63}}
   * @throws IllegalArgumentException 필드 이름 형식이 아니면. 메시지에 값은 없다.
   */
  public static ConnectionCatalogException invalidSettings(String field) {
    requireFieldName(field);
    return new ConnectionCatalogException(Kind.INVALID_SETTINGS, field, null, field);
  }

  /**
   * 저장된 행의 규칙 위반 ({@link Kind#STORED_CONNECTION_INVALID}).
   *
   * @param field 규칙을 어긴 필드 이름. {@code [a-z][A-Za-z0-9]{0,63}}
   * @throws IllegalArgumentException 필드 이름 형식이 아니면. 메시지에 값은 없다.
   */
  public static ConnectionCatalogException storedConnectionInvalid(String field) {
    requireFieldName(field);
    return new ConnectionCatalogException(Kind.STORED_CONNECTION_INVALID, field, null, field);
  }

  /**
   * 허용되지 않은 옵션이나 옵션 값 ({@link Kind#OPTION_REJECTED}). 필드는 {@code options} 다. 값은 받지 않는다.
   *
   * @param optionName 옵션 이름. {@code [A-Za-z][A-Za-z0-9_.-]{0,63}}
   * @throws IllegalArgumentException 옵션 이름 형식이 아니면. 메시지에 값은 없다.
   */
  public static ConnectionCatalogException optionRejected(String optionName) {
    if (optionName == null || !ConnectionFieldRules.isOptionName(optionName)) {
      throw new IllegalArgumentException("옵션 이름 형식이 아니다.");
    }
    return new ConnectionCatalogException(Kind.OPTION_REJECTED, "options", optionName, optionName);
  }

  /** 실패 분류. */
  public Kind kind() {
    return kind;
  }

  /** 규칙을 어긴 필드 이름 (INVALID_SETTINGS, STORED_CONNECTION_INVALID, OPTION_REJECTED). 다른 분류에서는 null. */
  public String field() {
    return field;
  }

  /** 거부된 옵션 이름 (OPTION_REJECTED). 다른 분류에서는 null. */
  public String rejectedOption() {
    return rejectedOption;
  }

  private static String message(Kind kind, String name) {
    if (kind.detail == Detail.NONE) {
      return kind.message;
    }
    return kind.message + " " + kind.detail.label + ": " + name;
  }

  private static void requireFieldName(String field) {
    if (field == null || !FIELD_NAME.matcher(field).matches()) {
      throw new IllegalArgumentException("필드 이름 형식이 아니다.");
    }
  }
}
