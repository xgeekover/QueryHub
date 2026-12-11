package com.queryhub.domain.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConnectionTestResultTest {

  @Test
  void successKeepsSanitizedProductTextAndAFixedMessage() {
    ConnectionTestResult result =
        ConnectionTestResult.success(
            "PostgreSQL\n\u0000", " 16.15 " + "x".repeat(200), Duration.ofMillis(12));
    assertThat(result.succeeded()).isTrue();
    assertThat(result.outcome()).isEqualTo(ConnectionTestOutcome.SUCCESS);
    assertThat(result.failureKind()).isNull();
    assertThat(result.productName()).isEqualTo("PostgreSQL");
    assertThat(result.productVersion()).startsWith("16.15").hasSizeLessThanOrEqualTo(128);
    assertThat(result.message()).isEqualTo("연결에 성공했습니다.");
    assertThat(ConnectionTestResult.success(null, null, Duration.ZERO).productName()).isEmpty();
  }

  @Test
  void everyFailureKindHasAFixedKoreanMessage() {
    for (ConnectionFailureKind kind : EnumSet.allOf(ConnectionFailureKind.class)) {
      ConnectionTestResult result = ConnectionTestResult.failure(kind, Duration.ofSeconds(1));
      assertThat(result.succeeded()).isFalse();
      assertThat(result.message()).isNotBlank().isEqualTo(kind.message(null));
      assertThat(result.productName()).isNull();
    }
    assertThat(ConnectionFailureKind.OPTION_REJECTED.message(null)).isEqualTo("허용되지 않은 접속 옵션입니다.");
  }

  /**
   * P1-07: MariaDB 는 일반 사용자에게 없는 DB 와 권한 없는 DB 를 같은 1044 로 알린다. 그래서 DATABASE_NOT_FOUND 의 고정 메시지는 두
   * 원인을 모두 말하고 이름과 권한을 함께 확인하라고 한다(ADR-027).
   */
  @Test
  void databaseNotFoundMessageNamesBothTheMissingDatabaseAndMissingPrivileges() {
    assertThat(ConnectionFailureKind.DATABASE_NOT_FOUND.message(null))
        .isEqualTo("데이터베이스를 찾을 수 없거나 이 사용자에게 접근 권한이 없습니다. 데이터베이스 이름과 사용자 권한을 확인하세요.")
        .contains("이름")
        .contains("권한")
        .isEqualTo(ConnectionFailureKind.DATABASE_NOT_FOUND.message("ignored"));
  }

  @Test
  void optionRejectionNamesTheOptionOnly() {
    ConnectionTestResult result =
        ConnectionTestResult.optionRejected("socketFactory", Duration.ZERO);
    assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.OPTION_REJECTED);
    assertThat(result.message()).isEqualTo("허용되지 않은 접속 옵션입니다: socketFactory");
    assertThatThrownBy(() -> ConnectionTestResult.optionRejected("bad name=x", Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    InvalidConnectionSettingsException refusal =
        InvalidConnectionSettingsException.optionNotAllowed("socketFactory");
    assertThat(refusal.rejectedOption()).isEqualTo("socketFactory");
    assertThat(refusal.field()).isEqualTo("options");
    assertThat(refusal.getMessage()).isEqualTo(result.message());
    assertThat(InvalidConnectionSettingsException.unsupportedType(DatabaseType.ORACLE).field())
        .isEqualTo("type");
  }

  @Test
  void inconsistentResultsAreRefused() {
    assertThatThrownBy(
            () ->
                new ConnectionTestResult(
                    ConnectionTestOutcome.SUCCESS,
                    ConnectionFailureKind.TIMEOUT,
                    "x",
                    "y",
                    Duration.ZERO,
                    null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new ConnectionTestResult(
                    ConnectionTestOutcome.FAILURE,
                    ConnectionFailureKind.TIMEOUT,
                    "driver text",
                    null,
                    Duration.ZERO,
                    null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new ConnectionTestResult(
                    ConnectionTestOutcome.FAILURE,
                    ConnectionFailureKind.TIMEOUT,
                    null,
                    null,
                    Duration.ZERO,
                    "sslmode"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                ConnectionTestResult.failure(ConnectionFailureKind.TIMEOUT, Duration.ofMillis(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** P1-12c AC11: 경고 코드는 둘이고 고정 문구는 F15 의 글 그대로다. */
  @Test
  void theWarningsAreTwoCodesWithTheFixedF15Messages() {
    assertThat(ConnectionTestWarning.values())
        .containsExactly(
            ConnectionTestWarning.WRITE_PRIVILEGE, ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);
    assertThat(ConnectionTestWarning.WRITE_PRIVILEGE.message())
        .isEqualTo("이 계정에는 쓰기 권한이 있습니다. 읽기 전용 계정을 쓰기를 권장합니다.");
    assertThat(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED.message())
        .isEqualTo("계정의 쓰기 권한을 확인하지 못했습니다. 읽기 전용 계정을 쓰기를 권장합니다.");
  }

  /** P1-12c AC11: 경고 없는 기존 팩토리와 생성자(인자 6 개)는 빈 목록이다. 목록은 null 이 아니고 바꿀 수 없다. */
  @Test
  void existingFactoriesAndTheSixArgumentConstructorHaveAnEmptyImmutableWarningList() {
    List<ConnectionTestResult> results =
        List.of(
            ConnectionTestResult.success("PostgreSQL", "16.4", Duration.ZERO),
            ConnectionTestResult.failure(ConnectionFailureKind.TIMEOUT, Duration.ZERO),
            ConnectionTestResult.optionRejected("socketFactory", Duration.ZERO),
            new ConnectionTestResult(
                ConnectionTestOutcome.SUCCESS, null, "x", "y", Duration.ZERO, null));
    for (ConnectionTestResult result : results) {
      assertThat(result.warnings()).as("%s", result).isNotNull().isEmpty();
      assertThatThrownBy(() -> result.warnings().add(ConnectionTestWarning.WRITE_PRIVILEGE))
          .isInstanceOf(UnsupportedOperationException.class);
    }
    assertThat(ConnectionTestResult.success("PostgreSQL", "16.4", Duration.ZERO))
        .isEqualTo(ConnectionTestResult.success("PostgreSQL", "16.4", Duration.ZERO, List.of()));
  }

  /**
   * P1-12c AC11: 경고가 붙은 성공은 여전히 성공이고 메시지도 성공의 고정 문구다. 목록은 사본이라 넘긴 목록을 바꿔도 결과는 그대로이고, 결과의 목록은 바꿀 수
   * 없다.
   */
  @Test
  void aSuccessWithWarningsStaysASuccessAndKeepsAnImmutableCopy() {
    List<ConnectionTestWarning> given =
        new ArrayList<>(List.of(ConnectionTestWarning.WRITE_PRIVILEGE));
    ConnectionTestResult result =
        ConnectionTestResult.success("MariaDB", "12.3", Duration.ofMillis(7), given);
    given.add(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED);

    assertThat(result.succeeded()).isTrue();
    assertThat(result.failureKind()).isNull();
    assertThat(result.message()).isEqualTo("연결에 성공했습니다.");
    assertThat(result.warnings()).containsExactly(ConnectionTestWarning.WRITE_PRIVILEGE);
    assertThatThrownBy(() -> result.warnings().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(
            ConnectionTestResult.success(
                    "x",
                    "y",
                    Duration.ZERO,
                    List.of(
                        ConnectionTestWarning.PRIVILEGE_CHECK_FAILED,
                        ConnectionTestWarning.WRITE_PRIVILEGE))
                .warnings())
        .as("나온 순서 그대로")
        .containsExactly(
            ConnectionTestWarning.PRIVILEGE_CHECK_FAILED, ConnectionTestWarning.WRITE_PRIVILEGE);
  }

  /** P1-12c AC11: 실패에 경고를 붙이거나, null 목록, null 경고, 같은 경고 두 번은 거부한다. */
  @Test
  void warningsOnAFailureNullsAndDuplicatesAreRefused() {
    for (ConnectionTestWarning warning : ConnectionTestWarning.values()) {
      assertThatThrownBy(
              () ->
                  new ConnectionTestResult(
                      ConnectionTestOutcome.FAILURE,
                      ConnectionFailureKind.TIMEOUT,
                      null,
                      null,
                      Duration.ZERO,
                      null,
                      List.of(warning)))
          .as("%s", warning)
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(
            () ->
                new ConnectionTestResult(
                    ConnectionTestOutcome.SUCCESS, null, "x", "y", Duration.ZERO, null, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(
            () ->
                ConnectionTestResult.success(
                    "x",
                    "y",
                    Duration.ZERO,
                    Arrays.asList(ConnectionTestWarning.WRITE_PRIVILEGE, null)))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(
            () ->
                ConnectionTestResult.success(
                    "x",
                    "y",
                    Duration.ZERO,
                    List.of(
                        ConnectionTestWarning.WRITE_PRIVILEGE,
                        ConnectionTestWarning.WRITE_PRIVILEGE)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void connectionIdIsRestrictedToPoolNameSafeCharacters() {
    assertThat(new ConnectionId("conn-1_A").value()).isEqualTo("conn-1_A");
    assertThat(new ConnectionId("42").toString()).isEqualTo("42");
    for (String bad : new String[] {"", "-x", "a b", "a:b", "a/b", "a".repeat(65), "한글"}) {
      assertThatThrownBy(() -> new ConnectionId(bad)).isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() -> new ConnectionId(null)).isInstanceOf(IllegalArgumentException.class);
  }
}
