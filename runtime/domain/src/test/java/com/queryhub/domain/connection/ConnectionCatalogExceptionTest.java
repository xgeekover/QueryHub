package com.queryhub.domain.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.error.QueryHubException;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** P1-08b F2, AC5, AC12: 접속 정보 저장소의 실패는 고정 분류와 고정 한국어 메시지이고 입력 값을 담지 않는다. */
class ConnectionCatalogExceptionTest {

  private static final Set<Kind> NAMED =
      EnumSet.of(Kind.INVALID_SETTINGS, Kind.OPTION_REJECTED, Kind.STORED_CONNECTION_INVALID);

  @Test
  void kindsAreExactlyTheseWithDistinctMessages() {
    assertThat(Kind.values())
        .extracting(Kind::name)
        .containsExactly(
            "NOT_FOUND",
            "NAME_TAKEN",
            "VERSION_CONFLICT",
            "CONNECTION_IN_USE",
            "STORE_BUSY",
            "STORE_FAILED",
            "INVALID_SETTINGS",
            "OPTION_REJECTED",
            "UNSUPPORTED_DATABASE_TYPE",
            "STORED_CONNECTION_INVALID",
            "PASSWORD_REQUIRED",
            "INVALID_PASSWORD",
            "PASSWORD_KEY_UNKNOWN",
            "PASSWORD_DAMAGED");
    assertThat(Kind.values()).extracting(Kind::message).doesNotHaveDuplicates();
    assertThat(Kind.values())
        .allSatisfy(kind -> assertThat(kind.message()).isNotBlank().containsPattern("[가-힣]"));
  }

  @Test
  void fixedMessagesThatTheRequirementsName() {
    assertThat(Kind.PASSWORD_REQUIRED.message())
        .isEqualTo("DB 종류, 호스트, 포트, 사용자가 바뀌었거나 TLS 모드가 약해졌습니다. 비밀번호를 다시 입력하세요.");
    assertThat(Kind.PASSWORD_KEY_UNKNOWN.message()).contains("비밀번호를 다시 입력");
    assertThat(Kind.PASSWORD_DAMAGED.message()).contains("비밀번호를 다시 입력");
    assertThat(Kind.NAME_TAKEN.message()).isEqualTo("같은 이름의 접속 정보가 이미 있습니다 (대소문자는 가리지 않습니다).");
    assertThat(Kind.CONNECTION_IN_USE.message())
        .isEqualTo(
            "SQL 정의가 이 접속 정보를 쓰고 있어서 삭제하거나 DB 종류를 바꿀 수 없습니다."
                + " 먼저 그 SQL 정의를 삭제하거나 다른 접속 정보를 쓰도록 고치세요.");
    assertThat(Kind.STORE_BUSY.message()).isEqualTo("저장소가 사용 중입니다. 잠시 후 다시 시도하세요.");
    assertThat(Kind.STORE_FAILED.message()).isEqualTo("저장소 작업이 실패했습니다. 다시 시도하고, 계속되면 관리자에게 알리세요.");
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void kindsWithoutANameUseTheFixedMessageOnly(Kind kind) {
    if (NAMED.contains(kind)) {
      assertThatThrownBy(() -> ConnectionCatalogException.of(kind))
          .isInstanceOf(IllegalArgumentException.class);
      return;
    }
    ConnectionCatalogException e = ConnectionCatalogException.of(kind);

    assertThat(e).isInstanceOf(QueryHubException.class);
    assertThat(e.kind()).isEqualTo(kind);
    assertThat(e.getMessage()).isEqualTo(kind.message());
    assertThat(e.clientMessage()).isEqualTo(kind.message());
    assertThat(e.errorCode()).isEqualTo(kind.errorCode());
    assertThat(e.field()).isNull();
    assertThat(e.rejectedOption()).isNull();
    assertThat(e.getCause()).isNull();
    assertThat(e.getSuppressed()).isEmpty();
  }

  /** P1-09 F6 의 최종 대응. 테스트가 독립적으로 적은 표이고 모든 분류를 담는다. */
  private static final Map<Kind, ErrorCode> F6 =
      Map.ofEntries(
          Map.entry(Kind.NOT_FOUND, ErrorCode.NOT_FOUND),
          Map.entry(Kind.NAME_TAKEN, ErrorCode.NAME_TAKEN),
          Map.entry(Kind.VERSION_CONFLICT, ErrorCode.VERSION_CONFLICT),
          Map.entry(Kind.CONNECTION_IN_USE, ErrorCode.CONNECTION_IN_USE),
          Map.entry(Kind.STORE_BUSY, ErrorCode.STORE_BUSY),
          Map.entry(Kind.STORE_FAILED, ErrorCode.STORE_FAILED),
          Map.entry(Kind.INVALID_SETTINGS, ErrorCode.INVALID_PARAMETER),
          Map.entry(Kind.OPTION_REJECTED, ErrorCode.INVALID_PARAMETER),
          Map.entry(Kind.UNSUPPORTED_DATABASE_TYPE, ErrorCode.INVALID_PARAMETER),
          Map.entry(Kind.STORED_CONNECTION_INVALID, ErrorCode.STORED_CONNECTION_INVALID),
          Map.entry(Kind.PASSWORD_REQUIRED, ErrorCode.PASSWORD_REQUIRED),
          Map.entry(Kind.INVALID_PASSWORD, ErrorCode.INVALID_PARAMETER),
          Map.entry(Kind.PASSWORD_KEY_UNKNOWN, ErrorCode.PASSWORD_KEY_UNKNOWN),
          Map.entry(Kind.PASSWORD_DAMAGED, ErrorCode.PASSWORD_DAMAGED));

  @Test
  void theF6TableCoversEveryKind() {
    assertThat(F6.keySet()).containsExactlyInAnyOrder(Kind.values());
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void everyKindUsesTheFinalErrorCodeOfF6(Kind kind) {
    assertThat(kind.errorCode()).as("%s", kind).isEqualTo(F6.get(kind));
    // 만든 예외도 같은 코드를 쓴다 (이름이 붙는 분류는 전용 메서드로 만든다).
    ConnectionCatalogException e =
        switch (kind) {
          case INVALID_SETTINGS -> ConnectionCatalogException.invalidSettings("host");
          case STORED_CONNECTION_INVALID ->
              ConnectionCatalogException.storedConnectionInvalid("host");
          case OPTION_REJECTED -> ConnectionCatalogException.optionRejected("sslmode");
          default -> ConnectionCatalogException.of(kind);
        };
    assertThat(e.errorCode()).as("%s", kind).isEqualTo(F6.get(kind));
  }

  @Test
  void noKindIsAnInternalError() {
    // 저장된 상태와 저장소의 실패도 전용 코드다. INTERNAL_ERROR(500 의 일반 코드)를 쓰는 분류는 없다.
    assertThat(Kind.values()).extracting(Kind::errorCode).doesNotContain(ErrorCode.INTERNAL_ERROR);
  }

  @Test
  void invalidSettingsNamesTheFieldOnly() {
    ConnectionCatalogException e = ConnectionCatalogException.invalidSettings("host");

    assertThat(e.kind()).isEqualTo(Kind.INVALID_SETTINGS);
    assertThat(e.field()).isEqualTo("host");
    assertThat(e.rejectedOption()).isNull();
    assertThat(e.getMessage()).isEqualTo("접속 설정이 올바르지 않습니다. 필드: host");
    assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
    assertThat(e.getCause()).isNull();
  }

  @Test
  void storedConnectionInvalidNamesTheFieldOnly() {
    ConnectionCatalogException e =
        ConnectionCatalogException.storedConnectionInvalid("connectTimeout");

    assertThat(e.kind()).isEqualTo(Kind.STORED_CONNECTION_INVALID);
    assertThat(e.field()).isEqualTo("connectTimeout");
    assertThat(e.rejectedOption()).isNull();
    assertThat(e.getMessage())
        .isEqualTo(Kind.STORED_CONNECTION_INVALID.message() + " 필드: connectTimeout");
    assertThat(e.errorCode()).isEqualTo(ErrorCode.STORED_CONNECTION_INVALID);
  }

  @Test
  void optionRejectedNamesTheOptionButNotTheValue() {
    ConnectionCatalogException e = ConnectionCatalogException.optionRejected("sslmode");

    assertThat(e.kind()).isEqualTo(Kind.OPTION_REJECTED);
    assertThat(e.field()).isEqualTo("options");
    assertThat(e.rejectedOption()).isEqualTo("sslmode");
    assertThat(e.getMessage()).isEqualTo("허용되지 않은 접속 옵션 또는 옵션 값입니다. 옵션: sslmode");
  }

  /** 이름 자리에 값이 끼어들지 못한다: 필드 이름과 옵션 이름 형식이 아니면 만들지 않는다. */
  @ParameterizedTest
  @ValueSource(
      strings = {"", "Host", "host name", "host=db.evil", "a/b", "pw-Secret!1", "필드", "host\n"})
  void refusesFieldNamesThatAreNotIdentifiers(String field) {
    assertThatThrownBy(() -> ConnectionCatalogException.invalidSettings(field))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("필드 이름 형식이 아니다.");
    assertThatThrownBy(() -> ConnectionCatalogException.storedConnectionInvalid(field))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("필드 이름 형식이 아니다.");
  }

  @Test
  void fieldNamesAreAtMost64Characters() {
    assertThat(ConnectionCatalogException.invalidSettings("a".repeat(64)).field()).hasSize(64);
    assertThatThrownBy(() -> ConnectionCatalogException.invalidSettings("a".repeat(65)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ConnectionCatalogException.storedConnectionInvalid("a".repeat(65)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "ssl mode", "sslmode=disable", "1sslmode", "옵션", "a/b"})
  void refusesOptionNamesThatAreNotOptionNames(String optionName) {
    assertThatThrownBy(() -> ConnectionCatalogException.optionRejected(optionName))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("옵션 이름 형식이 아니다.");
  }

  @Test
  void refusesNulls() {
    assertThatThrownBy(() -> ConnectionCatalogException.of(null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> ConnectionCatalogException.invalidSettings(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ConnectionCatalogException.storedConnectionInvalid(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ConnectionCatalogException.optionRejected(null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
