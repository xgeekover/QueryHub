package com.queryhub.app.config.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.queryhub.adapter.crypto.AesGcmSecretCipher;
import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import com.queryhub.app.support.WithoutMetadataDatabase;
import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.secret.SecretCipherException;
import com.queryhub.application.secret.SecretContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * P1-04 AC12: 마스터 키가 없거나 틀리면 두 프로파일 모두 웹 서버가 포트를 열기 전에 기동이 멈춘다(지연 초기화를 켜도). 실제 QueryHubApplication
 * 을 Metadata DB 없이 루프백의 포트 0 으로 띄운다(AdminSecurityStartupTest 와 같은 방식). 관리자 토큰은 언제나 맞게 주므로 실패 원인은
 * 키뿐이다.
 *
 * <p>P1-08c AC2: 이전 키(QUERYHUB_MASTER_KEY_PREVIOUS, _FILE) 설정이 틀리면 마찬가지로 포트를 열기 전에 멈춘다. 맞으면 키 목록 빈이
 * 이전 키를 알리고, 이전 키로 봉인한 값이 풀리며, INFO 한 줄에 두 키 ID 가 남는다.
 */
@ExtendWith(OutputCaptureExtension.class)
class MasterKeyStartupTest {

  private static final String KEY = TestMasterKey.VALUE;

  private static final String PREVIOUS = TestMasterKey.PREVIOUS_VALUE;

  /** 현재 키도 이전 키도 아닌 세 번째 테스트 키. NOT A SECRET. */
  private static final String THIRD =
      "3c9e5a7b1d2f4068ae1b3c5d7f9e0a2b4c6d8e0f1a3b5c7d9e1f2a4b6c8d0e1f";

  @TempDir Path dir;

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void startupWithoutAKeyFailsBeforeThePortOpens(String profile) {
    Attempt attempt = start(profile, false, Map.of());

    assertRefused(attempt, "QUERYHUB_MASTER_KEY");
    assertThat(attempt.message()).contains("QUERYHUB_MASTER_KEY_FILE");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void startupWithoutAKeyFailsAlsoWithLazyInitialization(String profile) {
    assertRefused(start(profile, true, Map.of()), "QUERYHUB_MASTER_KEY");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void aValidKeyFromTheEnvironmentStartsAndProvidesTheCipher(String profile) throws IOException {
    Path file = write(KEY.toUpperCase(Locale.ROOT) + "\r\n");
    for (Map<String, Object> variables :
        List.<Map<String, Object>>of(
            Map.of("QUERYHUB_MASTER_KEY", KEY),
            Map.of("QUERYHUB_MASTER_KEY_FILE", file.toString()))) {
      Attempt attempt = start(profile, true, variables);
      assertThat(attempt.failure()).isNull();
      assertThat(attempt.webServerStarted()).isTrue();
      assertThat(attempt.roundTrip()).isEqualTo("round-trip");
      assertThat(attempt.ring()).isNotNull();
      assertThat(attempt.ring().hasPreviousKey()).isFalse();
      assertThat(attempt.ring().currentKid()).isEqualTo(kidOf(KEY));
    }
  }

  // ---- P1-08c AC2: 이전 키 ----

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void aValidPreviousKeyStartsDecryptsPreviousKeyValuesAndLogsBothKeyIds(
      String profile, CapturedOutput output) throws IOException {
    Path file = write(PREVIOUS.toUpperCase(Locale.ROOT) + "\n");
    SecretContext context = SecretContext.databaseConnectionPassword("rotation");
    String underPrevious = sealer(PREVIOUS).encrypt("sealed-under-previous", context);
    String underThird = sealer(THIRD).encrypt("sealed-under-a-third-key", context);
    for (Map<String, Object> variables :
        List.<Map<String, Object>>of(
            Map.of("QUERYHUB_MASTER_KEY", KEY, "QUERYHUB_MASTER_KEY_PREVIOUS", PREVIOUS),
            Map.of(
                "QUERYHUB_MASTER_KEY",
                KEY,
                "QUERYHUB_MASTER_KEY_PREVIOUS_FILE",
                file.toString()))) {
      Attempt attempt = start(profile, true, variables);

      assertThat(attempt.failure()).isNull();
      assertThat(attempt.webServerStarted()).isTrue();
      assertThat(attempt.roundTrip()).isEqualTo("round-trip");
      assertThat(attempt.ring()).isNotNull();
      assertThat(attempt.ring().hasPreviousKey()).isTrue();
      assertThat(attempt.ring().currentKid()).isEqualTo(kidOf(KEY));
      assertThat(attempt.ring().previousKid()).contains(kidOf(PREVIOUS));
      assertThat(attempt.ring().toString())
          .contains(kidOf(KEY), kidOf(PREVIOUS))
          .doesNotContainIgnoringCase(KEY)
          .doesNotContainIgnoringCase(PREVIOUS);
      SecretCipher cipher = attempt.cipher();
      assertThat(cipher).isNotNull();
      assertThat(cipher.decrypt(underPrevious, context)).isEqualTo("sealed-under-previous");
      assertThat(cipher.keyId(cipher.encrypt("fresh", context))).isEqualTo(kidOf(KEY));
      SecretCipherException unknown =
          catchThrowableOfType(
              SecretCipherException.class, () -> cipher.decrypt(underThird, context));
      assertThat(unknown).isNotNull();
      assertThat(unknown.reason()).isEqualTo(SecretCipherException.Reason.UNKNOWN_KEY);
    }
    assertThat(output.getAll())
        .contains("마스터 키를 읽었다 (키 ID " + kidOf(KEY) + ", 복호화 전용 이전 키 ID " + kidOf(PREVIOUS) + ").")
        .doesNotContainIgnoringCase(KEY)
        .doesNotContainIgnoringCase(PREVIOUS)
        .doesNotContain(dir.toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void invalidPreviousKeySettingsFailBeforeThePortOpens(String profile) throws IOException {
    Path missing = dir.resolve("missing-previous.key");
    Path previousFile = write(PREVIOUS);
    Path weakFile = write("11".repeat(32) + "\n");
    Map<String, Map<String, Object>> cases = new LinkedHashMap<>();
    cases.put("자리 16진수", withKey("QUERYHUB_MASTER_KEY_PREVIOUS", PREVIOUS.substring(1)));
    cases.put("모든 바이트가 같다", withKey("QUERYHUB_MASTER_KEY_PREVIOUS", "00".repeat(32)));
    cases.put("현재 마스터 키", withKey("QUERYHUB_MASTER_KEY_PREVIOUS", KEY.toUpperCase(Locale.ROOT)));
    cases.put(
        "함께 설정",
        withKey(
            "QUERYHUB_MASTER_KEY_PREVIOUS",
            PREVIOUS,
            "QUERYHUB_MASTER_KEY_PREVIOUS_FILE",
            previousFile.toString()));
    cases.put("일반 파일이 아니다", withKey("QUERYHUB_MASTER_KEY_PREVIOUS_FILE", missing.toString()));
    cases.put("모든 바이트가", withKey("QUERYHUB_MASTER_KEY_PREVIOUS_FILE", weakFile.toString()));
    for (Map.Entry<String, Map<String, Object>> entry : cases.entrySet()) {
      Attempt attempt = start(profile, false, entry.getValue());
      assertRefused(
          attempt,
          "QUERYHUB_MASTER_KEY_PREVIOUS",
          PREVIOUS,
          previousFile.toString(),
          missing.toString(),
          weakFile.toString());
      assertThat(attempt.message()).contains(entry.getKey()).contains("이전 마스터 키");
    }
    // 지연 초기화를 켜도 같다.
    assertRefused(
        start(profile, true, withKey("QUERYHUB_MASTER_KEY_PREVIOUS", "00".repeat(32))),
        "QUERYHUB_MASTER_KEY_PREVIOUS");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void previousKeyOnTheCommandLineIsRefused(String profile) {
    Attempt attempt =
        start(
            profile,
            false,
            Map.of("QUERYHUB_MASTER_KEY", KEY),
            "--queryhub.master-key-previous=" + PREVIOUS);

    assertRefused(attempt, "queryhub.master-key-previous", PREVIOUS);
    assertThat(attempt.message()).contains("명령행 인자");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void bothSourcesAreRefused(String profile) throws IOException {
    Path file = write(KEY);
    Attempt attempt =
        start(
            profile,
            false,
            Map.of("QUERYHUB_MASTER_KEY", KEY, "QUERYHUB_MASTER_KEY_FILE", file.toString()));

    assertRefused(attempt, "QUERYHUB_MASTER_KEY_FILE", file.toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void keyOnTheCommandLineIsRefused(String profile) {
    Attempt attempt =
        start(profile, false, Map.of("QUERYHUB_MASTER_KEY", KEY), "--queryhub.master-key=" + KEY);

    assertRefused(attempt, "queryhub.master-key");
    assertThat(attempt.message()).contains("명령행 인자");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void keyInSpringApplicationJsonOnTheCommandLineIsRefused(String profile) {
    Attempt attempt =
        start(
            profile,
            false,
            Map.of(),
            "--spring.application.json={\"queryhub\":{\"master-key\":\"" + KEY + "\"}}");

    assertRefused(attempt, "queryhub.master-key");
    assertThat(attempt.message()).contains("spring.application.json");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void keyAsASystemPropertyIsRefused(String profile) {
    assertSystemPropertyRefused(profile, "queryhub.master-key", KEY, "JVM 시스템 속성");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void keyInSpringApplicationJsonAsASystemPropertyIsRefused(String profile) {
    assertSystemPropertyRefused(
        profile,
        "spring.application.json",
        "{\"queryhub\":{\"master-key\":\"" + KEY + "\"}}",
        "spring.application.json");
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void badKeyFilesAreRefused(String profile) throws IOException {
    Path missing = dir.resolve("missing.key");
    Path directory = Files.createDirectories(dir.resolve("a-directory"));
    Path empty = write("");
    Path tooLarge = write(KEY + "\n" + "#".repeat(4096));
    for (Path file : List.of(missing, directory, empty, tooLarge)) {
      Attempt attempt = start(profile, false, Map.of("QUERYHUB_MASTER_KEY_FILE", file.toString()));
      assertRefused(attempt, "QUERYHUB_MASTER_KEY_FILE", file.toString());
    }
  }

  @Test
  void unreadableKeyFileIsRefused() throws IOException {
    Path file = write(KEY);
    assertThat(file.toFile().setReadable(false, false)).isTrue();
    try {
      assertThat(Files.isReadable(file)).as("테스트는 root 가 아닌 사용자로 돈다").isFalse();
      Attempt attempt = start("server", false, Map.of("QUERYHUB_MASTER_KEY_FILE", file.toString()));
      assertRefused(attempt, "QUERYHUB_MASTER_KEY_FILE", file.toString());
      assertThat(attempt.message()).contains("읽을 수 없다");
    } finally {
      assertThat(file.toFile().setReadable(true, true)).isTrue();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"desktop", "server"})
  void malformedWeakAndAdminTokenKeysAreRefused(String profile) throws IOException {
    String shortKey = KEY.substring(1);
    String weak = "00".repeat(32);
    for (String value : List.of(shortKey, KEY + "0", KEY.replace('a', 'g'), weak)) {
      assertRefused(
          start(profile, false, Map.of("QUERYHUB_MASTER_KEY", value)),
          "QUERYHUB_MASTER_KEY",
          value);
      Path file = write(value + "\n");
      assertRefused(
          start(profile, false, Map.of("QUERYHUB_MASTER_KEY_FILE", file.toString())),
          "QUERYHUB_MASTER_KEY_FILE",
          value,
          file.toString());
    }
    // 관리자 토큰과 같은 값: 토큰을 키 값으로 덮어쓴다(기본 속성보다 앞선 환경변수 소스).
    Attempt sameAsToken =
        start(
            profile,
            false,
            Map.of(
                "QUERYHUB_MASTER_KEY", KEY, "QUERYHUB_ADMIN_TOKEN", KEY.toUpperCase(Locale.ROOT)));
    assertRefused(sameAsToken, "QUERYHUB_ADMIN_TOKEN");
    assertThat(sameAsToken.message()).contains("관리자 토큰").contains("QUERYHUB_MASTER_KEY");
  }

  private void assertSystemPropertyRefused(
      String profile, String property, String value, String expected) {
    String previous = System.getProperty(property);
    System.setProperty(property, value);
    try {
      Attempt attempt = start(profile, false, Map.of());
      assertRefused(attempt, "queryhub.master-key");
      assertThat(attempt.message()).contains(expected);
    } finally {
      if (previous == null) {
        System.clearProperty(property);
      } else {
        System.setProperty(property, previous);
      }
    }
  }

  private void assertRefused(Attempt attempt, String named, String... values) {
    assertThat(attempt.failure()).as("기동이 실패해야 한다").isNotNull();
    assertThat(attempt.failure()).rootCause().isInstanceOf(IllegalStateException.class);
    assertThat(attempt.message())
        .startsWith("마스터 키 설정이 잘못되어 런타임을 시작하지 않는다.")
        .contains(named)
        .doesNotContainIgnoringCase(KEY)
        .doesNotContain(dir.toString());
    for (String value : values) {
      assertThat(attempt.message()).doesNotContainIgnoringCase(value);
    }
    assertThat(attempt.webServerStarted()).as("포트를 열기 전에 실패해야 한다").isFalse();
  }

  /** 맞는 현재 키에 이전 키 변수를 더한 환경변수. */
  private static Map<String, Object> withKey(String... nameValuePairs) {
    Map<String, Object> variables = new HashMap<>();
    variables.put("QUERYHUB_MASTER_KEY", KEY);
    for (int i = 0; i < nameValuePairs.length; i += 2) {
      variables.put(nameValuePairs[i], nameValuePairs[i + 1]);
    }
    return variables;
  }

  /** 이 키 하나로만 암호화하는 암호기 (이전 키나 세 번째 키로 봉인한 값을 만든다). */
  private static SecretCipher sealer(String hex) {
    return new AesGcmSecretCipher(new MasterKey(HexFormat.of().parseHex(hex)), List.of());
  }

  private static String kidOf(String hex) {
    return new MasterKey(HexFormat.of().parseHex(hex)).kid();
  }

  private Path write(String content) throws IOException {
    Path file = Files.createTempFile(dir, "master", ".key");
    Files.writeString(file, content, StandardCharsets.UTF_8);
    return file;
  }

  /**
   * 앱을 띄운다. 키 변수는 OS 환경변수와 같은 종류의 속성 소스(SystemEnvironmentPropertySource)로 넣어 느슨한 바인딩을 그대로 거친다. 이
   * 소스는 프로세스 목록에 보이는 소스가 아니다.
   */
  private static Attempt start(
      String profile, boolean lazy, Map<String, Object> variables, String... extraArgs) {
    AtomicBoolean webServerStarted = new AtomicBoolean();
    List<String> roundTrip = new ArrayList<>();
    List<SecretCipher> ciphers = new ArrayList<>();
    List<MasterKeyRing> rings = new ArrayList<>();
    ApplicationListener<ApplicationEvent> listener =
        event -> {
          if (event instanceof WebServerInitializedEvent) {
            webServerStarted.set(true);
          }
        };
    SpringApplication application =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .lazyInitialization(lazy)
            .profiles(profile)
            .properties(WithoutMetadataDatabase.PROPERTY, TestAdminToken.PROPERTY)
            .initializers(
                TestComponentScanExclusion::register,
                context ->
                    context
                        .getEnvironment()
                        .getPropertySources()
                        .addFirst(
                            new SystemEnvironmentPropertySource(
                                "qhTest-"
                                    + StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                                new HashMap<>(variables))))
            .listeners(listener)
            .build();
    List<String> args = new ArrayList<>(List.of("--server.address=127.0.0.1", "--server.port=0"));
    args.addAll(List.of(extraArgs));
    Throwable failure =
        catchThrowable(
            () -> {
              try (ConfigurableApplicationContext context =
                  application.run(args.toArray(String[]::new))) {
                SecretCipher cipher = context.getBean(SecretCipher.class);
                SecretContext secretContext = SecretContext.databaseConnectionPassword("startup");
                roundTrip.add(
                    cipher.decrypt(cipher.encrypt("round-trip", secretContext), secretContext));
                ciphers.add(cipher);
                rings.add(context.getBean(MasterKeyRing.class));
              }
            });
    return new Attempt(
        failure,
        webServerStarted.get(),
        roundTrip.isEmpty() ? null : roundTrip.get(0),
        ciphers.isEmpty() ? null : ciphers.get(0),
        rings.isEmpty() ? null : rings.get(0));
  }

  /**
   * @param cipher 기동한 컨텍스트의 암호기 빈 (컨텍스트를 닫은 뒤에도 쓸 수 있는 객체다)
   * @param ring 기동한 컨텍스트의 키 목록 빈
   */
  private record Attempt(
      @Nullable Throwable failure,
      boolean webServerStarted,
      @Nullable String roundTrip,
      @Nullable SecretCipher cipher,
      @Nullable MasterKeyRing ring) {

    String message() {
      Throwable root = failure;
      while (root != null && root.getCause() != null) {
        root = root.getCause();
      }
      return root == null ? "" : String.valueOf(root.getMessage());
    }
  }
}
