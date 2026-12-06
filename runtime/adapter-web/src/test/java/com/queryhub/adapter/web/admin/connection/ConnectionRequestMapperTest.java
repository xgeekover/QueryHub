package com.queryhub.adapter.web.admin.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.queryhub.application.connection.ConnectionCatalog.ConnectionInput;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.error.ErrorCode;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ConnectionRequestMapperTest {

  private static final String SECRET = "pw-marker-5c1e";

  @Test
  void mapsEveryFieldAndSecondsBecomeADuration() {
    ConnectionInput input = ConnectionRequestMapper.toInput(create().build());

    assertThat(input.name()).isEqualTo("Sales");
    assertThat(input.type()).isEqualTo(DatabaseType.POSTGRESQL);
    assertThat(input.host()).isEqualTo("db-01");
    assertThat(input.port()).isEqualTo(5432);
    assertThat(input.databaseName()).isEqualTo("sales");
    assertThat(input.username()).isEqualTo("reader");
    assertThat(input.connectTimeout()).isEqualTo(Duration.ofSeconds(10));
    assertThat(input.maxPoolSize()).isEqualTo(5);
    assertThat(input.options()).containsExactlyEntriesOf(Map.of("sslmode", "verify-full"));
    assertThat(input.enabled()).isTrue();
  }

  @Test
  void stringFieldsAndOptionsAreLeftToTheCatalog() {
    Builder builder = create();
    builder.name = null;
    builder.host = null;
    builder.databaseName = null;
    builder.username = null;
    builder.options = null;

    ConnectionInput input = ConnectionRequestMapper.toInput(builder.build());

    assertThat(input.name()).isNull();
    assertThat(input.host()).isNull();
    assertThat(input.databaseName()).isNull();
    assertThat(input.username()).isNull();
    assertThat(input.options()).isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"type", "port", "connectTimeoutSeconds", "maxPoolSize", "enabled"})
  void aMissingNumberBooleanOrTypeIsNotZeroOrFalseButAFieldError(String field) {
    Builder builder = create();
    switch (field) {
      case "type" -> builder.type = null;
      case "port" -> builder.port = null;
      case "connectTimeoutSeconds" -> builder.connectTimeoutSeconds = null;
      case "maxPoolSize" -> builder.maxPoolSize = null;
      default -> builder.enabled = null;
    }

    ConnectionCatalogException e =
        catchThrowableOfType(
            ConnectionCatalogException.class,
            () -> ConnectionRequestMapper.toInput(builder.build()));

    assertThat(e.kind()).isEqualTo(Kind.INVALID_SETTINGS);
    assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_PARAMETER);
    assertThat(e.field()).isEqualTo(field);
  }

  @ParameterizedTest
  @ValueSource(strings = {"postgresql", "Postgresql", "POSTGRES", " POSTGRESQL", "POSTGRESQL ", ""})
  void typeMustBeExactlyADatabaseTypeName(String type) {
    Builder builder = create();
    builder.type = type;

    ConnectionCatalogException e =
        catchThrowableOfType(
            ConnectionCatalogException.class,
            () -> ConnectionRequestMapper.toInput(builder.build()));

    assertThat(e.field()).isEqualTo("type");
    assertThat(e.getMessage()).doesNotContain(type.isBlank() ? "\u0000" : type.strip());
  }

  @Test
  void aKnownTypeWithoutAProviderIsLeftToTheCatalog() {
    Builder builder = create();
    builder.type = "ORACLE";

    assertThat(ConnectionRequestMapper.toInput(builder.build()).type())
        .isEqualTo(DatabaseType.ORACLE);
  }

  @Test
  void updateNeedsAVersion() {
    UpdateConnectionRequest withoutVersion = update(null, null);

    ConnectionCatalogException e =
        catchThrowableOfType(
            ConnectionCatalogException.class,
            () -> ConnectionRequestMapper.requiredVersion(withoutVersion));

    assertThat(e.field()).isEqualTo("version");
    assertThat(ConnectionRequestMapper.requiredVersion(update(null, 7L))).isEqualTo(7L);
  }

  @Test
  void createNeedsAPassword() {
    ConnectionCatalogException e =
        catchThrowableOfType(
            ConnectionCatalogException.class, () -> ConnectionRequestMapper.requiredPassword(null));

    assertThat(e.kind()).isEqualTo(Kind.INVALID_SETTINGS);
    assertThat(e.field()).isEqualTo("password");
  }

  @Test
  void aPasswordIsCopiedAndTheRequestArrayIsLeftForTheCaller() {
    char[] chars = SECRET.toCharArray();

    ConnectionPassword password = ConnectionRequestMapper.requiredPassword(chars);

    assertThat(password.copyChars()).containsExactly(SECRET.toCharArray());
    assertThat(chars).containsExactly(SECRET.toCharArray());
    password.destroy();
    assertThat(chars).containsExactly(SECRET.toCharArray());
  }

  @Test
  void anAbsentPasswordOnUpdateMeansNoNewPassword() {
    assertThat(ConnectionRequestMapper.optionalPassword(null)).isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"empty", "tooLong", "unpairedSurrogate"})
  void aBadPasswordIsInvalidPasswordOnCreateAndUpdate(String shape) {
    char[] chars =
        switch (shape) {
          case "empty" -> new char[0];
          case "tooLong" -> filled(ConnectionPassword.MAX_LENGTH + 1);
          default -> new char[] {'a', '\uD800', 'b'};
        };

    for (boolean create : new boolean[] {true, false}) {
      ConnectionCatalogException e =
          catchThrowableOfType(
              ConnectionCatalogException.class,
              () -> {
                if (create) {
                  ConnectionRequestMapper.requiredPassword(chars);
                } else {
                  ConnectionRequestMapper.optionalPassword(chars);
                }
              });
      assertThat(e.kind()).isEqualTo(Kind.INVALID_PASSWORD);
      assertThat(e.getCause()).isNull();
      assertThat(ConnectionRequestMapper.apiError(e).field()).isEqualTo("password");
    }
  }

  @Test
  void wipeZeroesTheArray() {
    char[] chars = SECRET.toCharArray();

    ConnectionRequestMapper.wipe(chars);
    ConnectionRequestMapper.wipe(null);

    assertThat(new String(chars)).isEqualTo("\0".repeat(SECRET.length()));
  }

  @Test
  void theDomainTimeoutFieldIsRenamedInFieldAndMessage() {
    for (ConnectionCatalogException domain :
        new ConnectionCatalogException[] {
          ConnectionCatalogException.invalidSettings("connectTimeout"),
          ConnectionCatalogException.storedConnectionInvalid("connectTimeout")
        }) {
      ConnectionRequestMapper.ApiError error = ConnectionRequestMapper.apiError(domain);

      assertThat(error.field()).isEqualTo("connectTimeoutSeconds");
      assertThat(error.exception().kind()).isEqualTo(domain.kind());
      assertThat(error.exception().field()).isEqualTo("connectTimeoutSeconds");
      assertThat(error.exception().clientMessage())
          .isEqualTo(domain.kind().message() + " 필드: connectTimeoutSeconds");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"name", "type", "host", "port", "databaseName", "username", "maxPoolSize"})
  void domainFieldsWithTheSameApiNameKeepTheException(String field) {
    ConnectionCatalogException domain = ConnectionCatalogException.storedConnectionInvalid(field);

    ConnectionRequestMapper.ApiError error = ConnectionRequestMapper.apiError(domain);

    assertThat(error.exception()).isSameAs(domain);
    assertThat(error.field()).isEqualTo(field);
  }

  @Test
  void aRejectedOptionPointsAtOptionsNotAtTheOptionName() {
    ConnectionRequestMapper.ApiError error =
        ConnectionRequestMapper.apiError(
            ConnectionCatalogException.optionRejected("socketFactory"));

    assertThat(error.field()).isEqualTo("options");
  }

  @ParameterizedTest
  @EnumSource(
      value = Kind.class,
      names = {
        "INVALID_SETTINGS",
        "STORED_CONNECTION_INVALID",
        "OPTION_REJECTED",
        "INVALID_PASSWORD"
      },
      mode = EnumSource.Mode.EXCLUDE)
  void otherKindsHaveNoField(Kind kind) {
    ConnectionCatalogException exception = ConnectionCatalogException.of(kind);

    ConnectionRequestMapper.ApiError error = ConnectionRequestMapper.apiError(exception);

    assertThat(error.exception()).isSameAs(exception);
    assertThat(error.field()).isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"jdbcUrl", "unknownProperties", "encryptedPassword", "connectTimeoutX"})
  void namesOutsideTheApiNeverBecomeAField(String name) {
    assertThat(ConnectionRequestMapper.apiFieldName(name)).isNull();
    ConnectionRequestMapper.ApiError error =
        ConnectionRequestMapper.apiError(ConnectionCatalogException.invalidSettings(name));
    assertThat(error.field()).isNull();
  }

  // ---- 도우미 ----

  private static char[] filled(int length) {
    char[] chars = new char[length];
    Arrays.fill(chars, 'x');
    return chars;
  }

  private static UpdateConnectionRequest update(char[] password, Long version) {
    Builder b = create();
    return new UpdateConnectionRequest(
        b.name,
        b.type,
        b.host,
        b.port,
        b.databaseName,
        b.username,
        b.connectTimeoutSeconds,
        b.maxPoolSize,
        b.options,
        b.enabled,
        password,
        version);
  }

  static Builder create() {
    return new Builder();
  }

  /** 완전한 본문에서 시작해 필드 하나씩 바꾼다. */
  static final class Builder {
    String name = "Sales";
    String type = "POSTGRESQL";
    String host = "db-01";
    Integer port = 5432;
    String databaseName = "sales";
    String username = "reader";
    Integer connectTimeoutSeconds = 10;
    Integer maxPoolSize = 5;
    Map<String, String> options = new HashMap<>(Map.of("sslmode", "verify-full"));
    Boolean enabled = true;
    char[] password = SECRET.toCharArray();

    CreateConnectionRequest build() {
      return new CreateConnectionRequest(
          name,
          type,
          host,
          port,
          databaseName,
          username,
          connectTimeoutSeconds,
          maxPoolSize,
          options,
          enabled,
          password);
    }
  }
}
