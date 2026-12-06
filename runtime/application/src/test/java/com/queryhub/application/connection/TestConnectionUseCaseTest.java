package com.queryhub.application.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.connection.ConnectionFailureKind;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.TlsModeOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TestConnectionUseCaseTest {

  private static final ConnectionPassword PASSWORD = ConnectionPassword.of("pw".toCharArray());

  private static final TlsModeOrder PG_ORDER =
      new TlsModeOrder(
          "sslmode",
          List.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full"),
          "prefer");

  /**
   * 받은 설정을 기록하고 정해진 결과를 돌려주는 Provider. checkSettings 는 {@code refused} 이름의 옵션을 거부하고, 순서는 생성할 때 준
   * 값이다.
   */
  private static final class RecordingProvider implements DatabaseProvider {
    private final DatabaseType type;
    private final Optional<TlsModeOrder> order;
    private final List<ConnectionSettings> calls = new ArrayList<>();
    private final List<ConnectionSettings> checks = new ArrayList<>();

    RecordingProvider(DatabaseType type) {
      this(type, Optional.empty());
    }

    RecordingProvider(DatabaseType type, Optional<TlsModeOrder> order) {
      this.type = type;
      this.order = order;
    }

    @Override
    public DatabaseType type() {
      return type;
    }

    @Override
    public ConnectionTestResult testConnection(
        ConnectionSettings settings, ConnectionPassword password) {
      calls.add(settings);
      return ConnectionTestResult.success(type.name(), "1", Duration.ofMillis(3));
    }

    @Override
    public void checkSettings(ConnectionSettings settings) {
      checks.add(settings);
      if (settings.options().containsKey("refused")) {
        throw InvalidConnectionSettingsException.optionNotAllowed("refused");
      }
    }

    @Override
    public Optional<TlsModeOrder> tlsModeOrder() {
      return order;
    }
  }

  private static ConnectionSettings settings(DatabaseType type) {
    return settings(type, Map.of());
  }

  private static ConnectionSettings settings(DatabaseType type, Map<String, String> options) {
    return new ConnectionSettings(
        type, "db.example.com", 1000, "app", "user", Duration.ofSeconds(3), 2, options);
  }

  @Test
  void picksTheProviderByType() {
    RecordingProvider postgres = new RecordingProvider(DatabaseType.POSTGRESQL);
    RecordingProvider mariadb = new RecordingProvider(DatabaseType.MARIADB);
    TestConnectionUseCase useCase = new TestConnectionUseCase(List.of(postgres, mariadb));

    ConnectionTestResult result = useCase.test(settings(DatabaseType.MARIADB), PASSWORD);

    assertThat(result.succeeded()).isTrue();
    assertThat(result.productName()).isEqualTo("MARIADB");
    assertThat(mariadb.calls).hasSize(1);
    assertThat(postgres.calls).isEmpty();
    assertThat(useCase.supportedTypes())
        .containsExactlyInAnyOrder(DatabaseType.POSTGRESQL, DatabaseType.MARIADB);
  }

  @Test
  void oracleAndMssqlAreReportedAsUnsupportedInP107() {
    RecordingProvider postgres = new RecordingProvider(DatabaseType.POSTGRESQL);
    TestConnectionUseCase useCase =
        new TestConnectionUseCase(List.of(postgres, new RecordingProvider(DatabaseType.MARIADB)));

    for (DatabaseType type : List.of(DatabaseType.ORACLE, DatabaseType.MSSQL)) {
      ConnectionTestResult result = useCase.test(settings(type), PASSWORD);
      assertThat(result.succeeded()).isFalse();
      assertThat(result.failureKind()).isEqualTo(ConnectionFailureKind.UNSUPPORTED_DATABASE_TYPE);
      assertThat(result.message()).isEqualTo("이 버전은 아직 이 DB 종류에 접속하지 못합니다.");
    }
    assertThat(postgres.calls).isEmpty();
  }

  /** P1-08b AC9 (e): TLS 모드 순서와 설정 검사를 DB 종류로 고른 Provider 가 답한다. */
  @Test
  void tlsModeOrderAndCheckSettingsArePickedByType() {
    RecordingProvider postgres =
        new RecordingProvider(DatabaseType.POSTGRESQL, Optional.of(PG_ORDER));
    RecordingProvider mariadb = new RecordingProvider(DatabaseType.MARIADB);
    TestConnectionUseCase useCase = new TestConnectionUseCase(List.of(postgres, mariadb));

    assertThat(useCase.tlsModeOrder(DatabaseType.POSTGRESQL)).contains(PG_ORDER);
    assertThat(useCase.tlsModeOrder(DatabaseType.MARIADB)).isEmpty();

    ConnectionSettings forMariaDb = settings(DatabaseType.MARIADB, Map.of("sslMode", "trust"));
    useCase.checkSettings(forMariaDb);
    assertThat(mariadb.checks).containsExactly(forMariaDb);
    assertThat(postgres.checks).isEmpty();

    assertThatThrownBy(
            () -> useCase.checkSettings(settings(DatabaseType.POSTGRESQL, Map.of("refused", "v"))))
        .isInstanceOfSatisfying(
            InvalidConnectionSettingsException.class,
            refused -> assertThat(refused.rejectedOption()).isEqualTo("refused"));
    assertThat(postgres.checks).hasSize(1);
    // 검사는 접속하지 않는다.
    assertThat(postgres.calls).isEmpty();
    assertThat(mariadb.calls).isEmpty();
  }

  /**
   * P1-08b AC9 (e): Provider 가 없는 ORACLE, MSSQL 은 UNSUPPORTED_DATABASE_TYPE 의 고정 메시지(필드 type)로 거부되고
   * 어떤 Provider 도 불리지 않는다.
   */
  @Test
  void oracleAndMssqlAreUnsupportedForCheckSettingsAndTlsModeOrder() {
    RecordingProvider postgres =
        new RecordingProvider(DatabaseType.POSTGRESQL, Optional.of(PG_ORDER));
    RecordingProvider mariadb = new RecordingProvider(DatabaseType.MARIADB);
    TestConnectionUseCase useCase = new TestConnectionUseCase(List.of(postgres, mariadb));
    String unsupported = ConnectionFailureKind.UNSUPPORTED_DATABASE_TYPE.message(null);

    for (DatabaseType type : List.of(DatabaseType.ORACLE, DatabaseType.MSSQL)) {
      assertThatThrownBy(() -> useCase.checkSettings(settings(type)))
          .as(type.name())
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              refused -> {
                assertThat(refused.field()).isEqualTo("type");
                assertThat(refused.rejectedOption()).isNull();
                assertThat(refused.getMessage()).isEqualTo(unsupported);
              });
      assertThatThrownBy(() -> useCase.tlsModeOrder(type))
          .as(type.name())
          .isInstanceOfSatisfying(
              InvalidConnectionSettingsException.class,
              refused -> {
                assertThat(refused.field()).isEqualTo("type");
                assertThat(refused.getMessage()).isEqualTo(unsupported);
              });
    }
    assertThat(postgres.checks).isEmpty();
    assertThat(mariadb.checks).isEmpty();
    assertThat(unsupported).isEqualTo("이 버전은 아직 이 DB 종류에 접속하지 못합니다.");
  }

  @Test
  void checkSettingsAndTlsModeOrderRefuseNull() {
    TestConnectionUseCase useCase =
        new TestConnectionUseCase(List.of(new RecordingProvider(DatabaseType.MARIADB)));
    assertThatThrownBy(() -> useCase.checkSettings(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> useCase.tlsModeOrder(null)).isInstanceOf(NullPointerException.class);
    // Provider 가 순서 대신 null 을 주면 잘못 만든 Provider 다.
    TestConnectionUseCase careless =
        new TestConnectionUseCase(List.of(new RecordingProvider(DatabaseType.MARIADB, null)));
    assertThatThrownBy(() -> careless.tlsModeOrder(DatabaseType.MARIADB))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void refusesTwoProvidersForOneType() {
    assertThatThrownBy(
            () ->
                new TestConnectionUseCase(
                    List.of(
                        new RecordingProvider(DatabaseType.MARIADB),
                        new RecordingProvider(DatabaseType.MARIADB))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new TestConnectionUseCase(List.of()).supportedTypes()).isEmpty();
  }
}
