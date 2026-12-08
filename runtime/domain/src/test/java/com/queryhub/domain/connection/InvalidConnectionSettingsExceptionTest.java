package com.queryhub.domain.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.InvalidConnectionSettingsException.ProviderFieldRule;
import com.queryhub.domain.error.ErrorCode;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P1-10 F4b: Provider 의 필드 규칙 위반은 고정 필드 이름과 고정 메시지로만 만든다. */
class InvalidConnectionSettingsExceptionTest {

  /** Provider 가 더 좁힐 수 있는 필드 (ConnectionSettings 의 필드 가운데 접속 대상과 계정). */
  private static final Set<String> PROVIDER_FIELDS =
      Set.of("host", "port", "databaseName", "username");

  @Test
  void providerRuleCarriesOnlyTheRuleFieldAndItsFixedMessage() {
    InvalidConnectionSettingsException refused =
        InvalidConnectionSettingsException.providerRule(
            ProviderFieldRule.UNQUOTED_IDENTIFIER_USERNAME);

    assertThat(refused.field()).isEqualTo("username");
    assertThat(refused.getMessage())
        .isEqualTo(
            "사용자 이름은 영문자로 시작하고 영문자, 숫자, _ $ # 만 쓴 1-128 자여야 합니다"
                + " (큰따옴표, 공백, AS SYSDBA, 프록시 형식은 쓸 수 없습니다).");
    assertThat(refused.rejectedOption()).isNull();
    assertThat(refused.getCause()).isNull();
    assertThat(refused.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
  }

  @Test
  void theSqlServerUsernameRuleCarriesOnlyItsFieldAndFixedMessage() {
    InvalidConnectionSettingsException refused =
        InvalidConnectionSettingsException.providerRule(
            ProviderFieldRule.NO_WINDOWS_DOMAIN_USERNAME);

    assertThat(refused.field()).isEqualTo("username");
    assertThat(refused.getMessage())
        .isEqualTo("사용자 이름에 역슬래시를 쓸 수 없습니다" + " (Windows 도메인 형식의 이름과 Windows 인증은 지원하지 않습니다).");
    assertThat(refused.rejectedOption()).isNull();
    assertThat(refused.getCause()).isNull();
    assertThat(refused.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
  }

  @Test
  void theRuleConstantsArePinned() {
    assertThat(ProviderFieldRule.values())
        .containsExactly(
            ProviderFieldRule.UNQUOTED_IDENTIFIER_USERNAME,
            ProviderFieldRule.NO_WINDOWS_DOMAIN_USERNAME);
    assertThat(ProviderFieldRule.NO_WINDOWS_DOMAIN_USERNAME.message())
        .isNotEqualTo(ProviderFieldRule.UNQUOTED_IDENTIFIER_USERNAME.message());
  }

  @Test
  void everyRuleNamesAKnownFieldAndHasAPlainFixedMessage() {
    for (ProviderFieldRule rule : ProviderFieldRule.values()) {
      assertThat(rule.field()).as(rule.name()).isIn(PROVIDER_FIELDS);
      // 메시지는 형식 문자열이 아니다 (값을 끼워 넣을 자리가 없다).
      assertThat(rule.message())
          .as(rule.name())
          .isNotBlank()
          .doesNotContain("%")
          .doesNotContain("{")
          .endsWith(".");
      InvalidConnectionSettingsException refused =
          InvalidConnectionSettingsException.providerRule(rule);
      assertThat(refused.field()).isEqualTo(rule.field());
      assertThat(refused.getMessage()).isEqualTo(rule.message());
    }
  }

  @Test
  void providerRuleRefusesNull() {
    assertThatThrownBy(() -> InvalidConnectionSettingsException.providerRule(null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void theOtherFactoriesKeepTheirShape() {
    InvalidConnectionSettingsException option =
        InvalidConnectionSettingsException.optionNotAllowed("sslMode");
    assertThat(option.field()).isEqualTo("options");
    assertThat(option.rejectedOption()).isEqualTo("sslMode");
    assertThat(option.getMessage())
        .isEqualTo(ConnectionFailureKind.OPTION_REJECTED.message("sslMode"));
    assertThatThrownBy(() -> InvalidConnectionSettingsException.optionNotAllowed("bad name"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(InvalidConnectionSettingsException.unsupportedType(DatabaseType.MSSQL).field())
        .isEqualTo("type");
  }
}
