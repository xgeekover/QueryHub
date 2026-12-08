package com.queryhub.domain.connection;

import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import java.util.Objects;

/**
 * 접속 설정이 규칙에 맞지 않는다. 메시지는 고정 한국어이고 입력 값을 담지 않는다.
 *
 * <p>예외로 허용 목록 밖의 옵션은 이름을 메시지에 넣는다. 옵션 이름은 {@link ConnectionSettings} 가 이름 형식을 이미 검사했으므로 안전하고, 옵션
 * 값은 넣지 않는다.
 */
public final class InvalidConnectionSettingsException extends QueryHubException {

  private static final long serialVersionUID = 1L;

  private final String field;
  private final String rejectedOption;

  private InvalidConnectionSettingsException(String field, String message, String rejectedOption) {
    super(ErrorCode.INVALID_PARAMETER, message);
    this.field = Objects.requireNonNull(field, "field");
    this.rejectedOption = rejectedOption;
  }

  /** 필드 규칙 위반. message 는 고정 문자열이어야 한다(입력 값을 넣지 않는다). */
  static InvalidConnectionSettingsException field(String field, String message) {
    return new InvalidConnectionSettingsException(field, message, null);
  }

  /** DB 종류의 허용 목록에 없거나 고정 속성과 겹치는 옵션. 값은 메시지에 넣지 않는다. */
  public static InvalidConnectionSettingsException optionNotAllowed(String optionName) {
    if (optionName == null || !ConnectionFieldRules.isOptionName(optionName)) {
      throw new IllegalArgumentException("옵션 이름 형식이 아니다.");
    }
    return new InvalidConnectionSettingsException(
        "options", ConnectionFailureKind.OPTION_REJECTED.message(optionName), optionName);
  }

  /**
   * Provider 의 필드 규칙 위반 (P1-10 F4b). 필드 이름과 메시지는 {@link ProviderFieldRule} 이 정한 고정 값이라 입력 값을 담을 길이
   * 없다. Provider 는 이 팩터리로만 필드를 거부한다 ({@link #field(String, String)} 는 이 패키지 밖에서 쓸 수 없다).
   */
  public static InvalidConnectionSettingsException providerRule(ProviderFieldRule rule) {
    Objects.requireNonNull(rule, "rule");
    return new InvalidConnectionSettingsException(rule.field(), rule.message(), null);
  }

  /** 등록된 Provider 가 없는 DB 종류. */
  public static InvalidConnectionSettingsException unsupportedType(DatabaseType type) {
    Objects.requireNonNull(type, "type");
    return new InvalidConnectionSettingsException(
        "type", ConnectionFailureKind.UNSUPPORTED_DATABASE_TYPE.message(null), null);
  }

  /**
   * 규칙을 어긴 필드 이름 (name, type, host, port, databaseName, username, connectTimeout, maxPoolSize,
   * options). name 은 {@link ConnectionName} 이 접속 이름을 거부할 때 쓴다 (P1-08b). Provider 의 필드 규칙 위반이면
   * {@link ProviderFieldRule#field()} 다 (P1-10).
   */
  public String field() {
    return field;
  }

  /** 거부된 옵션 이름. 옵션 거부가 아니면 null. */
  public String rejectedOption() {
    return rejectedOption;
  }

  /**
   * Provider 가 공통 필드 규칙({@link ConnectionSettings})보다 좁히는 규칙 (P1-10 F4b). 상수마다 필드 이름과 고정 한국어 메시지가
   * 있다. 메시지에 입력 값을 넣을 수 없으므로 거부된 값은 어디에도 밝혀지지 않는다. 새 규칙은 여기에 상수로 더한다 (Provider 가 임의의 필드 이름이나 메시지를
   * 만들 수 없다).
   */
  public enum ProviderFieldRule {
    /**
     * 따옴표 없는 식별자만 받는 사용자 이름 (Oracle, P1-10 Q4): 영문자로 시작하고 영문자, 숫자, _ $ # 만 쓴 1-128 자. 'sys as
     * sysdba', 프록시 형식 'a[b]', 공백, 큰따옴표 이름은 거부된다.
     */
    UNQUOTED_IDENTIFIER_USERNAME(
        "username",
        "사용자 이름은 영문자로 시작하고 영문자, 숫자, _ $ # 만 쓴 1-128 자여야 합니다"
            + " (큰따옴표, 공백, AS SYSDBA, 프록시 형식은 쓸 수 없습니다)."),

    /**
     * 역슬래시가 없는 사용자 이름 (SQL Server, P1-11 사람의 결정 (c)): Windows 도메인 형식 DOMAIN&#92;user 는 Windows 인증을
     * 뜻하는데 QueryHub 는 SQL Server 인증만 쓰므로 역슬래시가 든 이름은 거부된다. 'user@domain' 은 SQL 로그인 이름이나 Azure 의
     * 'user@server' 형식일 수 있어서 받는다.
     */
    NO_WINDOWS_DOMAIN_USERNAME(
        "username", "사용자 이름에 역슬래시를 쓸 수 없습니다 (Windows 도메인 형식의 이름과 Windows 인증은 지원하지 않습니다).");

    private final String field;
    private final String message;

    ProviderFieldRule(String field, String message) {
      this.field = field;
      this.message = message;
    }

    /** 거부할 필드 이름 ({@link InvalidConnectionSettingsException#field()} 의 값 가운데 하나). */
    public String field() {
      return field;
    }

    /** 고정 한국어 메시지. 입력 값을 담지 않는다. */
    public String message() {
      return message;
    }
  }
}
