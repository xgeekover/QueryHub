package com.queryhub.application.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.application.connection.PasswordRebindPolicy.Decision;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** P1-08b F11 (5), Q1: 새 비밀번호 없이 고칠 때의 결정. 앞의 조건(PASSWORD_REQUIRED)이 다시 암호화보다 이긴다. */
class PasswordRebindPolicyTest {

  static final TlsModeOrder PG_ORDER =
      new TlsModeOrder(
          "sslmode",
          List.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full"),
          "prefer");

  static final TlsModeOrder MARIADB_ORDER =
      new TlsModeOrder(
          "sslMode", List.of("disable", "trust", "verify-ca", "verify-full"), "disable");

  /**
   * SqlServerJdbcProvider.TLS_MODE_ORDER 의 사본 (값과 기본값은 P1-11 사람의 결정 (b), 순서 trust &lt; disable 은
   * P1-12a 의 사람의 결정 Q3 「trust &lt; disable로 변경 (권장)」, 2026-12-08, BACKLOG P111-1). application 은
   * Provider 모듈을 모르므로 값을 옮겨 적고, SqlServerJdbcProviderTest 가 Provider 쪽 값을 같은 목록으로 고정한다. 등록된
   * Provider 와의 연결은 app 시험이 맡는다 (P1-11 RB1): ConnectionCatalogConfigurationTest 가 등록된 순서 전체(기본값
   * verify-full 포함)를 이 값과 같게 고정하고, ConnectionAdminApiTest 가 실제 Provider 로 verify-full → trust 와
   * disable → trust 를 비밀번호 없이 고치면 400 PASSWORD_REQUIRED 이고 trust → disable 은 다시 암호화됨을 본다.
   */
  static final TlsModeOrder MSSQL_ORDER =
      new TlsModeOrder(
          "sslMode", List.of("trust", "disable", "verify-full", "strict"), "verify-full");

  private static final ConnectionId ID = new ConnectionId("policy-1");

  static ConnectionSettings pg(String host, String database, String user, String sslmode) {
    return settings(DatabaseType.POSTGRESQL, host, 5432, database, user, "sslmode", sslmode);
  }

  static ConnectionSettings maria(String sslMode) {
    return settings(
        DatabaseType.MARIADB, "maria.example.com", 3306, "app", "app_user", "sslMode", sslMode);
  }

  static ConnectionSettings settings(
      DatabaseType type,
      String host,
      int port,
      String database,
      String user,
      String tlsOption,
      String tlsValue) {
    Map<String, String> options = new HashMap<>();
    if (tlsValue != null) {
      options.put(tlsOption, tlsValue);
    }
    return new ConnectionSettings(
        type, host, port, database, user, Duration.ofSeconds(5), 5, options);
  }

  static ConnectionSettings mssql(String sslMode) {
    return settings(
        DatabaseType.MSSQL, "mssql.example.com", 1433, "app", "app_user", "sslMode", sslMode);
  }

  private static ConnectionSettings pg(String sslmode) {
    return pg("db-01.example.com", "app", "app_user", sslmode);
  }

  private static Optional<TlsModeOrder> orderOf(ConnectionSettings requested) {
    return Optional.of(
        switch (requested.type()) {
          case POSTGRESQL -> PG_ORDER;
          case MSSQL -> MSSQL_ORDER;
          default -> MARIADB_ORDER;
        });
  }

  static Stream<Arguments> matrix() {
    return Stream.of(
        // 접속 대상이 바뀌면 다시 받는다.
        Arguments.of("type", pg(null), maria(null), Decision.PASSWORD_REQUIRED),
        // RB1: 종류만 다르다 (같은 호스트, 포트, 사용자, 데이터베이스, 옵션 없음). 종류 비교만 이 결정을 낸다.
        Arguments.of(
            "type only (PG db-01:5432 -> MariaDB db-01:5432)",
            pg(null),
            settings(
                DatabaseType.MARIADB,
                "db-01.example.com",
                5432,
                "app",
                "app_user",
                "sslMode",
                null),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "host",
            pg(null),
            pg("db-02.example.com", "app", "app_user", null),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "host case only",
            pg(null),
            pg("DB-01.example.com", "app", "app_user", null),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "IPv6 notation only",
            pg("2001:db8::1", "app", "app_user", null),
            pg("2001:db8:0::1", "app", "app_user", null),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "port",
            pg(null),
            settings(
                DatabaseType.POSTGRESQL,
                "db-01.example.com",
                5433,
                "app",
                "app_user",
                "sslmode",
                null),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "username",
            pg(null),
            pg("db-01.example.com", "app", "other", null),
            Decision.PASSWORD_REQUIRED),
        // TLS 가 약해지면 다시 받는다 (옵션이 없으면 드라이버 기본값).
        Arguments.of(
            "PG verify-full -> disable",
            pg("verify-full"),
            pg("disable"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of("PG prefer -> allow", pg("prefer"), pg("allow"), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "PG verify-full -> verify-ca",
            pg("verify-full"),
            pg("verify-ca"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "PG verify-full -> absent", pg("verify-full"), pg(null), Decision.PASSWORD_REQUIRED),
        Arguments.of("PG absent -> allow", pg(null), pg("allow"), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "MariaDB verify-ca -> trust",
            maria("verify-ca"),
            maria("trust"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "MariaDB trust -> absent", maria("trust"), maria(null), Decision.PASSWORD_REQUIRED),
        // P1-11 AC7: SQL Server (기본값 verify-full). P1-12a AC11, 사람의 결정 Q3:
        // 「trust < disable로 변경 (권장)」
        // 순서 trust < disable < verify-full < strict.
        Arguments.of(
            "MSSQL verify-full -> trust",
            mssql("verify-full"),
            mssql("trust"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "MSSQL absent -> trust", mssql(null), mssql("trust"), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "MSSQL absent -> disable", mssql(null), mssql("disable"), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "MSSQL strict -> absent", mssql("strict"), mssql(null), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "MSSQL strict -> verify-full",
            mssql("strict"),
            mssql("verify-full"),
            Decision.PASSWORD_REQUIRED),
        // P1-12a AC11: trust 가 disable 보다 약하므로 disable -> trust 는 비밀번호를 다시 받는다 (P1-11 에서는
        // REENCRYPT).
        Arguments.of(
            "MSSQL disable -> trust", mssql("disable"), mssql("trust"), Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "MSSQL verify-full -> disable",
            mssql("verify-full"),
            mssql("disable"),
            Decision.PASSWORD_REQUIRED),
        // 같거나 강한 TLS 와 그 밖의 묶인 필드는 다시 암호화한다.
        Arguments.of("PG absent -> prefer", pg(null), pg("prefer"), Decision.REENCRYPT),
        Arguments.of(
            "PG prefer -> verify-full", pg("prefer"), pg("verify-full"), Decision.REENCRYPT),
        Arguments.of("PG disable -> absent", pg("disable"), pg(null), Decision.REENCRYPT),
        Arguments.of("PG absent -> require", pg(null), pg("require"), Decision.REENCRYPT),
        Arguments.of(
            "MariaDB disable -> absent", maria("disable"), maria(null), Decision.REENCRYPT),
        Arguments.of(
            "MariaDB disable -> trust", maria("disable"), maria("trust"), Decision.REENCRYPT),
        Arguments.of(
            "MariaDB absent -> verify-full", maria(null), maria("verify-full"), Decision.REENCRYPT),
        Arguments.of(
            "MSSQL trust -> verify-full", mssql("trust"), mssql("verify-full"), Decision.REENCRYPT),
        Arguments.of("MSSQL trust -> absent", mssql("trust"), mssql(null), Decision.REENCRYPT),
        Arguments.of("MSSQL absent -> strict", mssql(null), mssql("strict"), Decision.REENCRYPT),
        Arguments.of(
            "MSSQL verify-full -> absent", mssql("verify-full"), mssql(null), Decision.REENCRYPT),
        // P1-12a AC11: trust -> disable 은 강해지는 쪽이라 비밀번호 없이 다시 암호화한다 (P1-11 에서는 PASSWORD_REQUIRED).
        Arguments.of(
            "MSSQL trust -> disable", mssql("trust"), mssql("disable"), Decision.REENCRYPT),
        Arguments.of(
            "MSSQL disable -> verify-full",
            mssql("disable"),
            mssql("verify-full"),
            Decision.REENCRYPT),
        Arguments.of(
            "databaseName",
            pg(null),
            pg("db-01.example.com", "app2", "app_user", null),
            Decision.REENCRYPT),
        // 앞의 조건이 이긴다.
        Arguments.of(
            "databaseName + weaker TLS",
            pg("verify-full"),
            pg("db-01.example.com", "app2", "app_user", "require"),
            Decision.PASSWORD_REQUIRED),
        Arguments.of(
            "host + stronger TLS",
            pg("disable"),
            pg("db-02.example.com", "app", "app_user", "verify-full"),
            Decision.PASSWORD_REQUIRED),
        // 묶인 필드가 같으면 그대로 둔다.
        Arguments.of("nothing bound", pg("require"), pg("require"), Decision.KEEP),
        Arguments.of(
            "timeout and pool size only",
            pg("require"),
            new ConnectionSettings(
                DatabaseType.POSTGRESQL,
                "db-01.example.com",
                5432,
                "app",
                "app_user",
                Duration.ofSeconds(30),
                20,
                Map.of("sslmode", "require")),
            Decision.KEEP));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("matrix")
  void followsTheQ1Matrix(
      String label, ConnectionSettings stored, ConnectionSettings requested, Decision expected) {
    Decision decision = PasswordRebindPolicy.decide(stored, requested, orderOf(requested));

    assertThat(decision).isEqualTo(expected);
    // 결정은 묶인 필드를 비교한 것이므로 문맥의 변화와 어긋나지 않는다: KEEP 이면 문맥이 같고, 아니면 다르다.
    boolean sameContext =
        ConnectionSecretContexts.recordId(ID, stored)
            .equals(ConnectionSecretContexts.recordId(ID, requested));
    assertThat(sameContext).isEqualTo(decision == Decision.KEEP);
  }

  @Test
  void aNonTlsOptionChangeReencryptsAndATypeWithoutATlsOrderNeverComparesStrength() {
    ConnectionSettings plain = pg("require");
    Map<String, String> withName = new HashMap<>(plain.options());
    withName.put("applicationName", "qh");
    ConnectionSettings named =
        new ConnectionSettings(
            DatabaseType.POSTGRESQL,
            "db-01.example.com",
            5432,
            "app",
            "app_user",
            Duration.ofSeconds(5),
            5,
            withName);
    assertThat(PasswordRebindPolicy.decide(plain, named, Optional.of(PG_ORDER)))
        .isEqualTo(Decision.REENCRYPT);

    // TLS 모드 옵션이 없는 종류: 옵션 값이 바뀌어도 세기를 비교하지 않는다.
    assertThat(PasswordRebindPolicy.decide(pg("verify-full"), pg("disable"), Optional.empty()))
        .isEqualTo(Decision.REENCRYPT);
    assertThat(PasswordRebindPolicy.decide(pg("verify-full"), pg("verify-full"), Optional.empty()))
        .isEqualTo(Decision.KEEP);
  }

  @Test
  void aValueOutsideTheOrderIsRefusedAndNullsAreRefused() {
    // 허용 목록 검사를 통과한 설정에서는 일어나지 않는다. 일어나면 조용히 지나가지 않는다.
    assertThatThrownBy(
            () -> PasswordRebindPolicy.decide(pg("bogus"), pg("prefer"), Optional.of(PG_ORDER)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("bogus");
    assertThatThrownBy(() -> PasswordRebindPolicy.decide(null, pg(null), Optional.of(PG_ORDER)))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> PasswordRebindPolicy.decide(pg(null), null, Optional.of(PG_ORDER)))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> PasswordRebindPolicy.decide(pg(null), pg(null), null))
        .isInstanceOf(NullPointerException.class);
  }
}
