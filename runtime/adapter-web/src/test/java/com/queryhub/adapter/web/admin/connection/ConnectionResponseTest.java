package com.queryhub.adapter.web.admin.connection;

import static org.assertj.core.api.Assertions.assertThat;

import com.queryhub.adapter.web.common.response.SuccessEnvelope;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionName;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.ConnectionTestWarning;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.StoredConnection;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ConnectionResponseTest {

  private static final String SECRET = "pw-marker-9a4d";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Pattern SECRET_LIKE =
      Pattern.compile("(?i).*(password|secret|cipher|encrypted|key|unknown).*");

  private static final List<String> CONNECTION_FIELDS =
      List.of(
          "id",
          "name",
          "type",
          "host",
          "port",
          "databaseName",
          "username",
          "connectTimeoutSeconds",
          "maxPoolSize",
          "options",
          "enabled",
          "version",
          "createdAt",
          "updatedAt");

  static StoredConnection stored() {
    return new StoredConnection(
        new ConnectionId("c-1"),
        new ConnectionName("Sales"),
        new ConnectionSettings(
            DatabaseType.POSTGRESQL,
            "db-01",
            5432,
            "sales",
            "reader",
            Duration.ofSeconds(15),
            4,
            Map.of("sslmode", "verify-full", "ApplicationName", "qh")),
        true,
        3,
        Instant.parse("2026-12-06T01:02:03Z"),
        Instant.parse("2026-12-06T04:05:06.789Z"));
  }

  @Test
  void aConnectionHasExactlyTheF2FieldsInOrder() {
    JsonNode json = JSON.valueToTree(ConnectionResponse.from(stored()));

    assertThat(json.propertyNames()).containsExactlyElementsOf(CONNECTION_FIELDS);
    assertThat(json.path("id").stringValue()).isEqualTo("c-1");
    assertThat(json.path("name").stringValue()).isEqualTo("Sales");
    assertThat(json.path("type").stringValue()).isEqualTo("POSTGRESQL");
    assertThat(json.path("host").stringValue()).isEqualTo("db-01");
    assertThat(json.path("port").intValue()).isEqualTo(5432);
    assertThat(json.path("databaseName").stringValue()).isEqualTo("sales");
    assertThat(json.path("username").stringValue()).isEqualTo("reader");
    assertThat(json.path("connectTimeoutSeconds").longValue()).isEqualTo(15L);
    assertThat(json.path("maxPoolSize").intValue()).isEqualTo(4);
    assertThat(json.path("options").propertyNames())
        .as("이름 순, 값 포함")
        .containsExactly("ApplicationName", "sslmode");
    assertThat(json.path("options").path("sslmode").stringValue()).isEqualTo("verify-full");
    assertThat(json.path("enabled").booleanValue()).isTrue();
    assertThat(json.path("version").longValue()).isEqualTo(3L);
    assertThat(json.path("createdAt").stringValue()).isEqualTo("2026-12-06T01:02:03Z");
    assertThat(json.path("updatedAt").stringValue()).isEqualTo("2026-12-06T04:05:06.789Z");
  }

  @Test
  void noOptionsIsAnEmptyObject() {
    ConnectionResponse response =
        new ConnectionResponse("c", "n", "MARIADB", "h", 1, "d", "u", 1, 1, null, false, 1, "", "");

    assertThat(JSON.valueToTree(response).path("options").isObject()).isTrue();
    assertThat(response.options()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      classes = {
        ConnectionResponse.class,
        ConnectionListItem.class,
        ConnectionTestResponse.class,
        ConnectionTestResponse.Warning.class
      })
  void responseTypesHaveNoSecretField(Class<?> type) {
    assertThat(Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName))
        .isNotEmpty()
        .noneMatch(name -> SECRET_LIKE.matcher(name).matches());
  }

  @Test
  void aValidListItemIsValidPlusTheConnectionFields() {
    StoredConnection connection = stored();
    ConnectionCatalog.ListEntry entry =
        new ConnectionCatalog.ListEntry(connection.id(), connection);

    JsonNode json = JSON.valueToTree(ConnectionListItem.from(entry));

    assertThat(json.propertyNames().iterator().next()).isEqualTo("valid");
    assertThat(json.propertyNames()).hasSize(CONNECTION_FIELDS.size() + 1);
    assertThat(json.propertyNames()).containsAll(CONNECTION_FIELDS);
    assertThat(json.path("valid").booleanValue()).isTrue();
    JsonNode single = JSON.valueToTree(ConnectionResponse.from(connection));
    for (String field : CONNECTION_FIELDS) {
      assertThat(json.path(field)).as(field).isEqualTo(single.path(field));
    }
  }

  @Test
  void anInvalidListItemIsOnlyValidAndId() {
    ConnectionCatalog.ListEntry entry =
        new ConnectionCatalog.ListEntry(new ConnectionId("broken-1"), null);

    JsonNode json = JSON.valueToTree(ConnectionListItem.from(entry));

    assertThat(json.propertyNames()).containsExactly("valid", "id");
    assertThat(json.path("valid").booleanValue()).isFalse();
    assertThat(json.path("id").stringValue()).isEqualTo("broken-1");
  }

  /** P1-09 의 여덟 키 그대로에 P1-12c F19 의 warnings 를 더한 아홉 키 (순서 그대로). */
  static final List<String> TEST_RESULT_KEYS =
      List.of(
          "succeeded",
          "outcome",
          "failureKind",
          "message",
          "productName",
          "productVersion",
          "elapsedMillis",
          "rejectedOption",
          "warnings");

  @Test
  void aSuccessfulTestHasProductInformationAndANullFailureKind() {
    JsonNode json =
        JSON.valueToTree(
            ConnectionTestResponse.from(
                ConnectionTestResult.success("PostgreSQL", "16.4", Duration.ofMillis(42))));

    assertThat(json.propertyNames()).containsExactlyElementsOf(TEST_RESULT_KEYS);
    assertThat(json.path("warnings").isArray()).isTrue();
    assertThat(json.path("warnings")).isEmpty();
    assertThat(json.path("succeeded").booleanValue()).isTrue();
    assertThat(json.path("outcome").stringValue()).isEqualTo("SUCCESS");
    assertThat(json.path("failureKind").isNull()).isTrue();
    assertThat(json.path("message").stringValue()).isEqualTo("연결에 성공했습니다.");
    assertThat(json.path("productName").stringValue()).isEqualTo("PostgreSQL");
    assertThat(json.path("productVersion").stringValue()).isEqualTo("16.4");
    assertThat(json.path("elapsedMillis").longValue()).isEqualTo(42L);
    assertThat(json.path("rejectedOption").isNull()).isTrue();
  }

  @Test
  void aFailedTestIsAResultWithTheFixedMessage() {
    ConnectionTestResponse unreachable =
        ConnectionTestResponse.from(
            ConnectionTestResult.failure(ConnectionFailureKind.UNREACHABLE, Duration.ofSeconds(2)));
    ConnectionTestResponse rejected =
        ConnectionTestResponse.from(
            ConnectionTestResult.optionRejected("socketFactory", Duration.ZERO));

    assertThat(unreachable.succeeded()).isFalse();
    assertThat(unreachable.outcome()).isEqualTo("FAILURE");
    assertThat(unreachable.failureKind()).isEqualTo("UNREACHABLE");
    assertThat(unreachable.message()).isEqualTo(ConnectionFailureKind.UNREACHABLE.message(null));
    assertThat(unreachable.productName()).isNull();
    assertThat(unreachable.elapsedMillis()).isEqualTo(2000L);
    assertThat(rejected.failureKind()).isEqualTo("OPTION_REJECTED");
    assertThat(rejected.rejectedOption()).isEqualTo("socketFactory");
    // P1-12c AC14: 실패의 warnings 는 빈 배열이다 (null 도 없는 키도 아니다).
    for (ConnectionTestResponse failure : List.of(unreachable, rejected)) {
      assertThat(failure.warnings()).isEmpty();
      JsonNode json = JSON.valueToTree(failure);
      assertThat(json.propertyNames()).containsExactlyElementsOf(TEST_RESULT_KEYS);
      assertThat(json.path("warnings").isArray()).isTrue();
      assertThat(json.path("warnings")).isEmpty();
    }
  }

  /**
   * P1-12c AC14: WRITE_PRIVILEGE 가 붙은 성공은 warnings 가 {@code [{code: WRITE_PRIVILEGE, message: 고정
   * 문구}]} 다. 항목의 키는 code 와 message 둘뿐이고, 앞의 여덟 키는 경고 없는 성공과 같다 (더하기만 했다).
   */
  @Test
  void aSuccessWithTheWritePrivilegeWarningSerialisesItAsCodeAndMessage() {
    ConnectionTestResult plain =
        ConnectionTestResult.success("MariaDB", "12.3", Duration.ofMillis(9));
    ConnectionTestResult warned =
        ConnectionTestResult.success(
            "MariaDB",
            "12.3",
            Duration.ofMillis(9),
            List.of(ConnectionTestWarning.WRITE_PRIVILEGE));

    JsonNode json = JSON.valueToTree(ConnectionTestResponse.from(warned));
    JsonNode without = JSON.valueToTree(ConnectionTestResponse.from(plain));

    assertThat(json.propertyNames()).containsExactlyElementsOf(TEST_RESULT_KEYS);
    assertThat(json.path("succeeded").booleanValue()).isTrue();
    assertThat(json.path("message").stringValue()).isEqualTo("연결에 성공했습니다.");
    JsonNode warnings = json.path("warnings");
    assertThat(warnings.isArray()).isTrue();
    assertThat(warnings).hasSize(1);
    assertThat(warnings.get(0).propertyNames()).containsExactly("code", "message");
    assertThat(warnings.get(0).path("code").stringValue()).isEqualTo("WRITE_PRIVILEGE");
    assertThat(warnings.get(0).path("message").stringValue())
        .isEqualTo("이 계정에는 쓰기 권한이 있습니다. 읽기 전용 계정을 쓰기를 권장합니다.");
    for (String key : TEST_RESULT_KEYS.subList(0, 8)) {
      assertThat(json.path(key)).as(key).isEqualTo(without.path(key));
    }

    JsonNode failed =
        JSON.valueToTree(
            ConnectionTestResponse.from(
                ConnectionTestResult.success(
                    "x",
                    "y",
                    Duration.ZERO,
                    List.of(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED))));
    assertThat(failed.path("warnings").get(0).path("code").stringValue())
        .isEqualTo("PRIVILEGE_CHECK_FAILED");
    assertThat(failed.path("warnings").get(0).path("message").stringValue())
        .isEqualTo(ConnectionTestWarning.PRIVILEGE_CHECK_FAILED.message());
  }

  /** P1-12c: 응답의 warnings 는 바꿀 수 없는 사본이고, null 로 만들어도 빈 목록이다. */
  @Test
  void theWarningListIsAnImmutableCopyAndNeverNull() {
    List<ConnectionTestResponse.Warning> given =
        new java.util.ArrayList<>(
            List.of(new ConnectionTestResponse.Warning("WRITE_PRIVILEGE", "m")));
    ConnectionTestResponse response =
        new ConnectionTestResponse(true, "SUCCESS", null, "m", "p", "v", 1, null, given);
    given.clear();

    assertThat(response.warnings()).hasSize(1);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> response.warnings().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(
            new ConnectionTestResponse(false, "FAILURE", "TIMEOUT", "m", null, null, 1, null, null)
                .warnings())
        .isEmpty();
  }

  @Test
  void requestToStringHidesThePasswordAndOptionValues() {
    ConnectionRequestMapperTest.Builder builder = ConnectionRequestMapperTest.create();
    builder.password = SECRET.toCharArray();
    builder.options = Map.of("sslmode", "verify-" + SECRET);
    CreateConnectionRequest create = builder.build();
    UpdateConnectionRequest update =
        new UpdateConnectionRequest(
            "Sales",
            "POSTGRESQL",
            "db-01",
            5432,
            "sales",
            "reader",
            10,
            5,
            Map.of("sslmode", "verify-" + SECRET),
            true,
            SECRET.toCharArray(),
            2L);

    for (Object request : new Object[] {create, update}) {
      assertThat(request.toString())
          .doesNotContain(SECRET)
          .contains("password=******", "options=[sslmode]");
      // 요청 본문이 성공 응답으로 바로 쓰이는 일은 없지만, 감싸도 같다.
      assertThat(SuccessEnvelope.of(request, "r-1").toString()).doesNotContain(SECRET);
    }
    assertThat(update.toString()).contains("version=2");
  }

  @Test
  void anAbsentPasswordIsShownAsNull() {
    ConnectionRequestMapperTest.Builder builder = ConnectionRequestMapperTest.create();
    builder.password = null;

    assertThat(builder.build().toString()).contains("password=null");
  }
}
