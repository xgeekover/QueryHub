package com.queryhub.app.config.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.queryhub.adapter.crypto.AesGcmSecretCipher;
import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.config.connection.StoredPasswordKeyReport.Reencryption;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.TestSqlite;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.KeyReport;
import com.queryhub.application.connection.ConnectionCatalog.ReencryptionResult;
import com.queryhub.application.connection.ConnectionRepository;
import com.queryhub.application.connection.ConnectionStoreException;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.application.connection.TestConnectionUseCase;
import com.queryhub.application.secret.SecretContext;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * P1-08b F6, AC11: 기동할 때의 저장된 비밀번호 키 보고.
 *
 * <ul>
 *   <li>단위: 수와 키 ID 만 담은 한 줄 (모두 현재 키면 INFO, 아니면 WARN). 저장소 실패(STORE_BUSY, STORE_FAILED)와 다른 실행 예외는
 *       분류나 클래스 이름만 남기고 던지지 않는다 (Queen 결정 3).
 *   <li>컨텍스트(AC11): 키 K1 로 쓴 행이 있는 저장소를 키 K2 로 띄우면 기동은 성공하고 보고 줄이 정확히 하나다 (수 1, K1 의 키 ID, 암호문 없음).
 *       그 행의 testStored 는 PASSWORD_KEY_UNKNOWN 이다. 보고 중 저장소가 실패해도 기동은 계속한다.
 *   <li>P1-08c AC9: 이전 키가 있을 때 기동 때의 다시 암호화 줄은 키 보고보다 먼저 한 줄이고 수와 현재·이전 키 ID 만 담는다. 현재 키가 아닌 채 남은
 *       행이 없으면 INFO, 있으면 WARN 이다. 실패해도 분류나 클래스 이름만 남기고 키 보고는 그대로 한다. 앱 기동 시험은
 *       StoredPasswordReencryptionStartupTest 에 있다.
 * </ul>
 *
 * <p>K1 은 고정 테스트 키(TestMasterKey, NOT A SECRET)이고 K2 는 실행마다 무작위로 만든 버리는 키다.
 */
class StoredPasswordKeyReportTest {

  private static final String REPORT = "저장된 접속 비밀번호의 키 보고";

  private static final String REENCRYPTION = "저장된 접속 비밀번호 재암호화";

  /** 줄에 적는 키 ID 의 예 (키 ID 는 비밀이 아니다). */
  private static final String CURRENT_KID = "1111111111111111";

  private static final String PREVIOUS_KID = "2222222222222222";

  private static final SecureRandom RANDOM = new SecureRandom();

  @TempDir Path tmp;

  private final Logger logger = (Logger) LoggerFactory.getLogger(StoredPasswordKeyReport.class);
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
  private Level previousLevel;

  @BeforeAll
  static void loadNative() throws Exception {
    TestSqlite.loadNativeOnce();
  }

  @BeforeEach
  void captureReportLogger() {
    previousLevel = logger.getLevel();
    logger.setLevel(Level.INFO);
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void releaseReportLogger() {
    logger.detachAppender(appender);
    appender.stop();
    logger.setLevel(previousLevel);
  }

  // ---- 단위 ----

  @Test
  void rowsUnderTheCurrentKeyOnlyAreOneInfoLineWithCounts() {
    MasterKey current = randomKey();
    AesGcmSecretCipher cipher = new AesGcmSecretCipher(current, List.of());
    List<StoredConnectionRow> rows =
        List.of(row(cipher.encrypt("pw-1", context())), row(cipher.encrypt("pw-2", context())));

    report(cipher, () -> rows).report();

    assertThat(appender.list).hasSize(1);
    ILoggingEvent event = appender.list.get(0);
    assertThat(event.getLevel()).isEqualTo(Level.INFO);
    assertThat(event.getFormattedMessage())
        .isEqualTo(REPORT + ": 전체 2, 현재 마스터 키 2, 다른 키 0 {}, 읽지 못함 0");
  }

  @Test
  void otherKeysAndUnreadableValuesAreOneWarnLineWithCountsAndKidsOnly() {
    MasterKey current = randomKey();
    MasterKey other = randomKey();
    AesGcmSecretCipher cipher = new AesGcmSecretCipher(current, List.of());
    AesGcmSecretCipher otherCipher = new AesGcmSecretCipher(other, List.of());
    List<String> stored =
        List.of(
            cipher.encrypt("pw-1", context()),
            otherCipher.encrypt("pw-2", context()),
            otherCipher.encrypt("pw-3", context()),
            "not-a-stored-value");
    List<StoredConnectionRow> rows = stored.stream().map(StoredPasswordKeyReportTest::row).toList();

    report(cipher, () -> rows).report();

    assertThat(appender.list).hasSize(1);
    ILoggingEvent event = appender.list.get(0);
    assertThat(event.getLevel()).isEqualTo(Level.WARN);
    assertThat(event.getFormattedMessage())
        .as("이전 키가 없는 기동의 안내: 이전 키를 설정하고 다시 시작하라")
        .isEqualTo(
            REPORT
                + ": 전체 4, 현재 마스터 키 1, 다른 키 2 {"
                + other.kid()
                + "=2}, 읽지 못함 1"
                + " - 키 목록에 없는 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다"
                + " (이전 키의 행은 이전 키를 설정하고 다시 시작하면 현재 키로 옮겨진다)");
    for (String value : stored) {
      assertThat(event.getFormattedMessage()).doesNotContain(value);
      String body = value.substring(value.lastIndexOf('.') + 1);
      assertThat(event.getFormattedMessage()).doesNotContain(body);
    }
    assertThat(event.getThrowableProxy()).isNull();
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({"BUSY, STORE_BUSY", "FAILED, STORE_FAILED"})
  void aStoreFailureIsLoggedByKindOnlyAndNeverThrown(
      ConnectionStoreException.Kind storeKind, Kind reported) {
    AesGcmSecretCipher cipher = new AesGcmSecretCipher(randomKey(), List.of());
    StoredPasswordKeyReport report =
        report(
            cipher,
            () -> {
              throw new ConnectionStoreException(storeKind);
            });

    assertThatCode(report::report).doesNotThrowAnyException();

    assertThat(appender.list).hasSize(1);
    ILoggingEvent event = appender.list.get(0);
    assertThat(event.getLevel()).isEqualTo(Level.WARN);
    assertThat(event.getFormattedMessage()).isEqualTo(REPORT + "를 만들지 못했다 (기동은 계속한다): " + reported);
    assertThat(event.getThrowableProxy()).as("예외와 그 메시지는 남기지 않는다").isNull();
  }

  @Test
  void anUnexpectedRuntimeExceptionIsLoggedByClassNameOnlyAndNeverThrown() {
    StoredPasswordKeyReport report =
        new StoredPasswordKeyReport(
            () -> {
              throw new IllegalStateException("secret-looking detail");
            });

    assertThatCode(report::afterSingletonsInstantiated).doesNotThrowAnyException();

    assertThat(appender.list).hasSize(1);
    assertThat(appender.list.get(0).getFormattedMessage())
        .isEqualTo(REPORT + "를 만들지 못했다 (기동은 계속한다): java.lang.IllegalStateException");
    assertThat(appender.list.get(0).getThrowableProxy()).isNull();
  }

  // ---- P1-08c AC9: 기동 때의 다시 암호화 줄 ----

  @Test
  void withNothingLeftOffTheCurrentKeyReencryptionIsOneInfoLineBeforeTheReport() {
    List<String> order = new ArrayList<>();
    StoredPasswordKeyReport startup =
        new StoredPasswordKeyReport(
            job(
                () -> {
                  order.add("reencrypt");
                  return new ReencryptionResult(5, 2, 3, 0, 0, 0, 0, 0);
                }),
            () -> {
              order.add("report");
              return new KeyReport(5, 5, Map.of(), 0);
            });

    startup.afterSingletonsInstantiated();

    assertThat(order).containsExactly("reencrypt", "report");
    assertThat(appender.list).hasSize(2);
    ILoggingEvent reencryption = appender.list.get(0);
    assertThat(reencryption.getLevel()).isEqualTo(Level.INFO);
    assertThat(reencryption.getFormattedMessage())
        .isEqualTo(
            reencryptionLine(
                "전체 5, 대상 3, 다시 암호화 3, 모르는 키 0, 손상 0, 규칙 위반 0, 동시 변경으로 건너뜀 0, 저장소 실패 0"
                    + " - 모든 행이 현재 키다. 이전 키 설정을 지우고 다시 시작해도 된다"));
    assertThat(appender.list.get(1).getLevel()).isEqualTo(Level.INFO);
    assertThat(appender.list.get(1).getFormattedMessage())
        .isEqualTo(REPORT + ": 전체 5, 현재 마스터 키 5, 다른 키 0 {}, 읽지 못함 0");
    appender.list.forEach(StoredPasswordKeyReportTest::assertCountsAndKidsOnly);
  }

  /** K4: 이전 키와 맞는 행이 하나도 없어도(대상 0) INFO 다. 행이 없는 저장소도 같다. */
  @ParameterizedTest(name = "total {0}")
  @CsvSource({"0", "4"})
  void aPreviousKeyThatMatchesNoRowIsInfo(int total) {
    new StoredPasswordKeyReport(
            job(() -> new ReencryptionResult(total, total, 0, 0, 0, 0, 0, 0)),
            () -> new KeyReport(total, total, Map.of(), 0))
        .afterSingletonsInstantiated();

    assertThat(appender.list).hasSize(2);
    assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.INFO);
    assertThat(appender.list.get(0).getFormattedMessage())
        .startsWith(reencryptionLine("전체 " + total + ", 대상 0, 다시 암호화 0, 모르는 키 0, "));
    appender.list.forEach(StoredPasswordKeyReportTest::assertCountsAndKidsOnly);
  }

  /** F7, F10: 현재 키가 아닌 채 남은 행이 하나라도 있으면 WARN 이고 남은 수와 다시 입력하라는 안내가 붙는다. 어느 종류든 같다. */
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "unknownKey, 1, 0, 0, 0, 0",
    "damaged, 0, 1, 0, 0, 0",
    "invalid, 0, 0, 1, 0, 0",
    "skippedConcurrent, 0, 0, 0, 1, 0",
    "storeFailed, 0, 0, 0, 0, 1",
    "all, 2, 1, 1, 1, 3"
  })
  void anyRowLeftOffTheCurrentKeyMakesTheReencryptionLineAWarn(
      String description,
      int unknownKey,
      int damaged,
      int invalid,
      int skippedConcurrent,
      int storeFailed) {
    int left = unknownKey + damaged + invalid + skippedConcurrent + storeFailed;
    ReencryptionResult result =
        new ReencryptionResult(
            3 + left, 1, 2, unknownKey, damaged, invalid, skippedConcurrent, storeFailed);

    new StoredPasswordKeyReport(job(() -> result), () -> new KeyReport(1, 1, Map.of(), 0))
        .afterSingletonsInstantiated();

    ILoggingEvent event = appender.list.get(0);
    assertThat(event.getLevel()).isEqualTo(Level.WARN);
    assertThat(event.getFormattedMessage())
        .isEqualTo(
            reencryptionLine(
                "전체 "
                    + (3 + left)
                    + ", 대상 "
                    + (2 + left)
                    + ", 다시 암호화 2, 모르는 키 "
                    + unknownKey
                    + ", 손상 "
                    + damaged
                    + ", 규칙 위반 "
                    + invalid
                    + ", 동시 변경으로 건너뜀 "
                    + skippedConcurrent
                    + ", 저장소 실패 "
                    + storeFailed
                    + " - 현재 키로 옮기지 못한 "
                    + left
                    + " 행의 비밀번호는 다시 입력해 저장해야 한다"
                    + " (저장소 실패나 동시 변경으로 건너뛴 행은 이전 키를 둔 채 다시 시작하면 다시 시도한다)"));
    assertThat(appender.list).hasSize(2);
    appender.list.forEach(StoredPasswordKeyReportTest::assertCountsAndKidsOnly);
  }

  /** K4: 다시 암호화가 실패해도(행을 읽지 못함, 다른 실행 예외) 분류나 클래스 이름만 WARN 으로 남기고 키 보고는 그대로 한다. */
  @Test
  void aFailedReencryptionIsLoggedByKindOrClassNameOnlyAndTheReportStillRuns() {
    for (RuntimeException failure :
        List.of(
            ConnectionCatalogException.of(Kind.STORE_BUSY),
            ConnectionCatalogException.of(Kind.STORE_FAILED),
            new IllegalStateException("secret-looking detail qh1." + PREVIOUS_KID + ".body"))) {
      appender.list.clear();
      StoredPasswordKeyReport startup =
          new StoredPasswordKeyReport(
              job(
                  () -> {
                    throw failure;
                  }),
              () -> new KeyReport(0, 0, Map.of(), 0));

      assertThatCode(startup::afterSingletonsInstantiated).doesNotThrowAnyException();

      assertThat(appender.list).hasSize(2);
      ILoggingEvent event = appender.list.get(0);
      assertThat(event.getLevel()).isEqualTo(Level.WARN);
      String expected =
          failure instanceof ConnectionCatalogException catalogFailure
              ? catalogFailure.kind().name()
              : failure.getClass().getName();
      assertThat(event.getFormattedMessage())
          .isEqualTo(
              REENCRYPTION
                  + " (현재 키 ID "
                  + CURRENT_KID
                  + ", 이전 키 ID "
                  + PREVIOUS_KID
                  + ")를 하지 못했다 (기동은 계속한다): "
                  + expected);
      assertThat(appender.list.get(1).getFormattedMessage()).startsWith(REPORT + ": 전체 0");
      appender.list.forEach(StoredPasswordKeyReportTest::assertCountsAndKidsOnly);
    }
  }

  /**
   * P1-08c 리뷰 A-R2: 이전 키가 있는 기동에서는 다시 암호화가 이미 돌았으므로 키 보고의 WARN 안내가 다시 시작하라고 하지 않고 바로 앞 재암호화 줄의 수를
   * 가리킨다. 다시 암호화가 행 몇 개를 남겼을 때도, 아예 하지 못했을 때도 같다. 이전 키가 없을 때의 안내는 위 시험이 고정한다.
   */
  @Test
  void withAPreviousKeyTheReportWarnPointsAtTheReencryptionLineInsteadOfARestart() {
    List<Supplier<ReencryptionResult>> runs =
        List.of(
            () -> new ReencryptionResult(4, 1, 1, 1, 1, 0, 0, 0),
            () -> {
              throw ConnectionCatalogException.of(Kind.STORE_BUSY);
            });
    for (Supplier<ReencryptionResult> run : runs) {
      appender.list.clear();
      new StoredPasswordKeyReport(
              job(run),
              () -> new KeyReport(4, 2, Map.of(PREVIOUS_KID, 1, "3333333333333333", 1), 0))
          .afterSingletonsInstantiated();

      assertThat(appender.list).hasSize(2);
      ILoggingEvent event = appender.list.get(1);
      assertThat(event.getLevel()).isEqualTo(Level.WARN);
      assertThat(event.getFormattedMessage())
          .isEqualTo(
              REPORT
                  + ": 전체 4, 현재 마스터 키 2, 다른 키 2 {"
                  + PREVIOUS_KID
                  + "=1, 3333333333333333=1}, 읽지 못함 0"
                  + " - 키 목록에 없는 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다"
                  + " (이전 키를 둔 이번 기동은 재암호화를 이미 시도했다."
                  + " 이전 키의 행이 남은 까닭은 바로 앞 재암호화 줄의 수를 본다)")
          .doesNotContain("다시 시작하면");
      appender.list.forEach(StoredPasswordKeyReportTest::assertCountsAndKidsOnly);
    }
  }

  /** K1: 이전 키가 없으면 다시 암호화하지 않는다 (줄도 없다). 키 보고만 한다. */
  @Test
  void withoutAPreviousKeyThereIsNoReencryptionAndOnlyTheReport() {
    new StoredPasswordKeyReport(null, () -> new KeyReport(0, 0, Map.of(), 0))
        .afterSingletonsInstantiated();

    assertThat(appender.list)
        .singleElement()
        .satisfies(event -> assertThat(event.getFormattedMessage()).startsWith(REPORT));
    assertThatThrownBy(() -> new Reencryption(null, CURRENT_KID, PREVIOUS_KID))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void theResultCountsEveryRowOnceAndRefusesNegativeCounts() {
    ReencryptionResult result = new ReencryptionResult(10, 3, 2, 1, 1, 1, 1, 1);
    assertThat(result.candidates()).isEqualTo(7);
    assertThat(result.remaining()).isEqualTo(5);
    assertThatThrownBy(() -> new ReencryptionResult(3, 1, 1, 0, 0, 0, 0, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ReencryptionResult(0, 1, -1, 0, 0, 0, 0, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // ---- 컨텍스트 (AC11, F6) ----

  /** 출력은 이 메서드 동안만 붙잡는다 (클래스 단위로도 붙잡으면 OutputCapture 가 같은 줄을 두 번 돌려준다). */
  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void aRowUnderAnotherKeyIsReportedOnceAtStartupAndIsPasswordKeyUnknown(CapturedOutput output)
      throws Exception {
    Path dataDir = tmp.resolve("data");
    String k1Kid = new MasterKey(HexFormat.of().parseHex(TestMasterKey.VALUE)).kid();
    byte[] k2Bytes = randomBytes();
    String k2 = HexFormat.of().formatHex(k2Bytes);
    String password = "t5-" + UUID.randomUUID();
    ConnectionId id;
    try (ConfigurableApplicationContext k1Context = start(dataDir, TestMasterKey.VALUE)) {
      assertThat(reportLines(output.getAll()))
          .singleElement()
          .asString()
          .contains(" INFO ")
          .endsWith(REPORT + ": 전체 0, 현재 마스터 키 0, 다른 키 0 {}, 읽지 못함 0");
      id =
          k1Context
              .getBean(ConnectionCatalog.class)
              .create(
                  ConnectionCatalogConfigurationTest.input("k1-row", Map.of()),
                  ConnectionPassword.of(password.toCharArray()))
              .id();
    }
    String stored = storedPassword(dataDir, id);
    assertThat(stored).startsWith("qh1." + k1Kid + ".");
    int k2Start = output.getAll().length();

    try (ConfigurableApplicationContext k2Context = start(dataDir, k2)) {
      assertThat(k2Context.isActive()).as("다른 키의 행이 있어도 기동한다").isTrue();
      String k2Output = output.getAll().substring(k2Start);
      List<String> lines = reportLines(k2Output);
      assertThat(lines).as("기동할 때의 보고 줄").hasSize(1);
      assertThat(lines.get(0))
          .contains(" WARN ")
          .contains(REPORT + ": 전체 1, 현재 마스터 키 0, 다른 키 1 {" + k1Kid + "=1}, 읽지 못함 0");
      assertThat(k2Output.indexOf(lines.get(0)))
          .as("보고는 Metadata 저장소 기동 검사 뒤에 온다")
          .isGreaterThan(k2Output.indexOf("SQLite 설정(PRAGMA)을 확인했다"));
      assertThat(k2Output.indexOf("SQLite 설정(PRAGMA)을 확인했다")).isNotNegative();

      assertThatThrownBy(() -> k2Context.getBean(ConnectionCatalog.class).testStored(id))
          .isInstanceOfSatisfying(
              ConnectionCatalogException.class,
              failure -> assertThat(failure.kind()).isEqualTo(Kind.PASSWORD_KEY_UNKNOWN))
          .hasMessage(Kind.PASSWORD_KEY_UNKNOWN.message())
          .hasNoCause();
    }

    String all = output.getAll();
    assertThat(all)
        .as("출력에는 암호문, 비밀번호, 키가 없다")
        .doesNotContain(stored)
        .doesNotContain(stored.substring(stored.lastIndexOf('.') + 1))
        .doesNotContain(password)
        .doesNotContainIgnoringCase(TestMasterKey.VALUE)
        .doesNotContainIgnoringCase(k2)
        .doesNotContain(TestAdminToken.VALUE);
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void aStoreFailureDuringTheStartupReportIsLoggedByKindAndStartupContinues(CapturedOutput output)
      throws Exception {
    Path dataDir = tmp.resolve("data");
    try (ConfigurableApplicationContext first = start(dataDir, TestMasterKey.VALUE)) {
      assertThat(first.isActive()).isTrue();
    }
    try (Connection connection =
            DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("queryhub.db"));
        Statement statement = connection.createStatement()) {
      statement.execute("DROP TABLE database_connection_option");
      statement.execute("DROP TABLE database_connection");
    }
    int secondStart = output.getAll().length();

    try (ConfigurableApplicationContext second = start(dataDir, TestMasterKey.VALUE)) {
      assertThat(second.isActive()).as("보고가 실패해도 기동한다").isTrue();
      List<String> lines = reportLines(output.getAll().substring(secondStart));
      assertThat(lines).hasSize(1);
      assertThat(lines.get(0))
          .contains(" WARN ")
          .endsWith(REPORT + "를 만들지 못했다 (기동은 계속한다): STORE_FAILED");
      assertThat(
              second
                  .getBean(JdbcClient.class)
                  .sql("SELECT COUNT(*) FROM app_setting")
                  .query(Integer.class)
                  .single())
          .as("저장소의 다른 표는 그대로 쓸 수 있다")
          .isZero();
    }
  }

  // ---- 도우미 ----

  private static List<String> reportLines(String output) {
    return output.lines().filter(line -> line.contains(REPORT)).toList();
  }

  private static ConfigurableApplicationContext start(Path dataDir, String masterKeyHex) {
    return new SpringApplicationBuilder(QueryHubApplication.class)
        .web(WebApplicationType.SERVLET)
        .profiles("desktop")
        .properties(TestAdminToken.PROPERTY, "queryhub.master-key=" + masterKeyHex)
        .initializers(TestComponentScanExclusion::register)
        .run("--server.address=127.0.0.1", "--server.port=0", "--queryhub.data-dir=" + dataDir);
  }

  private static String storedPassword(Path dataDir, ConnectionId id) throws Exception {
    try (Connection connection =
            DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("queryhub.db"));
        var statement =
            connection.prepareStatement(
                "SELECT encrypted_password FROM database_connection WHERE connection_id = ?")) {
      statement.setString(1, id.value());
      try (var rows = statement.executeQuery()) {
        assertThat(rows.next()).isTrue();
        return rows.getString(1);
      }
    }
  }

  private static StoredPasswordKeyReport report(
      AesGcmSecretCipher cipher, Supplier<List<StoredConnectionRow>> rows) {
    return new StoredPasswordKeyReport(
        new ConnectionCatalog(
                new RowsRepository(rows),
                cipher,
                new TestConnectionUseCase(List.of()),
                new ConnectionCatalogConfigurationTest.FixedPools())
            ::keyReport);
  }

  private static Reencryption job(Supplier<ReencryptionResult> run) {
    return new Reencryption(run, CURRENT_KID, PREVIOUS_KID);
  }

  private static String reencryptionLine(String counts) {
    return REENCRYPTION + " (현재 키 ID " + CURRENT_KID + ", 이전 키 ID " + PREVIOUS_KID + "): " + counts;
  }

  /** P1-08c AC9: 줄에는 수와 키 ID 만 있다. 접속 ID 모양(UUID), 저장 값의 머리글, 64 자리 16진수(키)가 없다. */
  private static void assertCountsAndKidsOnly(ILoggingEvent event) {
    assertThat(event.getFormattedMessage())
        .doesNotContain("qh1.")
        .doesNotContainPattern("[0-9a-fA-F]{64}")
        .doesNotContainPattern("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    assertThat(event.getThrowableProxy()).isNull();
  }

  private static byte[] randomBytes() {
    byte[] bytes = new byte[MasterKey.LENGTH];
    do {
      RANDOM.nextBytes(bytes);
    } while (MasterKey.allIdentical(bytes));
    return bytes;
  }

  private static MasterKey randomKey() {
    return new MasterKey(randomBytes());
  }

  private static SecretContext context() {
    return SecretContext.databaseConnectionPassword("report-" + UUID.randomUUID());
  }

  private static StoredConnectionRow row(String encryptedPassword) {
    Instant now = Instant.parse("2026-11-28T00:00:00Z");
    return new StoredConnectionRow(
        new ConnectionId(UUID.randomUUID().toString()),
        new StoredConnectionRow.Values(
            "name",
            "name",
            "POSTGRESQL",
            "127.0.0.1",
            5432,
            "qh",
            "qh_user",
            5000,
            2,
            true,
            Map.of(),
            encryptedPassword),
        1,
        now,
        now);
  }

  /** findAll 만 있는 저장소. */
  private record RowsRepository(Supplier<List<StoredConnectionRow>> rows)
      implements ConnectionRepository {

    @Override
    public StoredConnectionRow insert(ConnectionId id, StoredConnectionRow.Values values) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<StoredConnectionRow> find(ConnectionId id) {
      throw new UnsupportedOperationException();
    }

    @Override
    public List<StoredConnectionRow> findAll() {
      return new ArrayList<>(rows.get());
    }

    @Override
    public StoredConnectionRow update(
        ConnectionId id, long expectedVersion, StoredConnectionRow.Values values) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean replaceEncryptedPassword(
        ConnectionId id, long expectedVersion, String expectedEncrypted, String newEncrypted) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void delete(ConnectionId id) {
      throw new UnsupportedOperationException();
    }
  }
}
