package com.queryhub.app.config.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.app.QueryHubApplication;
import com.queryhub.app.support.TestAdminToken;
import com.queryhub.app.support.TestComponentScanExclusion;
import com.queryhub.app.support.TestMasterKey;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.logging.DeferredLogs;
import org.springframework.boot.support.EnvironmentPostProcessorsFactory;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * P1-12e AC8 (단위 부분): 기동 설정 검사는 app 의 META-INF/spring.factories 로 등록되고, Boot 가 기동할 때 읽는 방식 그대로 불러
 * 오면 Boot 의 설정 파일·JSON 처리기 뒤에 놓인다. 실제 QueryHubApplication 기동은 Metadata 저장소를 열기 전에 멈춘다. 실행 JAR 의
 * spring.factories 는 통합 테스트(BootJarIntegrationTest)가 본다: Boot 4.1.2 의 bootJar 는 main 의 META-INF 를
 * JAR 맨 위로 옮기므로 그 파일은 JAR 맨 위의 META-INF/spring.factories 다 (ADR-034 결정 1).
 */
@ExtendWith(OutputCaptureExtension.class)
class StartupConfigurationGuardRegistrationTest {

  private static final String KEY = EnvironmentPostProcessor.class.getName();

  @TempDir private Path tmp;

  @Test
  void appsSpringFactoriesListsTheGuardUnderTheEnvironmentPostProcessorKey() throws IOException {
    List<String> listing = new ArrayList<>();
    for (URL url :
        Collections.list(getClass().getClassLoader().getResources("META-INF/spring.factories"))) {
      Properties factories = new Properties();
      try (InputStream in = url.openStream()) {
        factories.load(in);
      }
      String value = factories.getProperty(KEY);
      if (value != null && value.contains(StartupConfigurationGuard.class.getName())) {
        listing.add(url.toString());
        assertThat(value.split(",")).containsExactly(StartupConfigurationGuard.class.getName());
        assertThat(factories.stringPropertyNames()).as("이 파일의 키").containsExactly(KEY);
      }
    }

    assertThat(listing)
        .as("app 의 META-INF/spring.factories 하나에만 있다")
        .singleElement()
        .asString()
        .endsWith("/META-INF/spring.factories")
        .doesNotContain(".jar!");
  }

  @Test
  void bootLoadsTheGuardAfterItsConfigDataAndJsonProcessors() {
    List<EnvironmentPostProcessor> processors =
        EnvironmentPostProcessorsFactory.fromSpringFactories(getClass().getClassLoader())
            .getEnvironmentPostProcessors(new DeferredLogs(), new DefaultBootstrapContext());
    List<Class<?>> types = processors.stream().<Class<?>>map(Object::getClass).toList();

    assertThat(types).containsOnlyOnce(StartupConfigurationGuard.class);
    assertThat(types.get(types.size() - 1)).as("맨 뒤").isEqualTo(StartupConfigurationGuard.class);
    assertThat(types.indexOf(StartupConfigurationGuard.class))
        .isGreaterThan(types.indexOf(ConfigDataEnvironmentPostProcessor.class))
        .isGreaterThan(types.indexOf(SpringApplicationJsonEnvironmentPostProcessor.class));
  }

  /**
   * 실제 기동: 명령행의 spring.autoconfigure.exclude 는 Metadata 저장소 자동 구성을 빼기 전에 거부된다. 데이터 디렉터리,
   * queryhub.db, queryhub.lock 은 생기지 않고 웹 서버는 시작하지 않는다.
   */
  @Test
  void aRealStartWithAnOperatorExclusionStopsBeforeTheStoreIsOpened() {
    Path dataDir = tmp.resolve("data");
    AtomicBoolean webServerStarted = new AtomicBoolean();
    ApplicationListener<ApplicationEvent> listener =
        event -> {
          if (event instanceof WebServerInitializedEvent) {
            webServerStarted.set(true);
          }
        };
    SpringApplicationBuilder application =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .profiles("desktop")
            .properties(TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
            .initializers(TestComponentScanExclusion::register)
            .listeners(listener);

    Throwable failure =
        catchThrowable(
            () -> {
              try (ConfigurableApplicationContext context =
                  application.run(
                      "--server.address=127.0.0.1",
                      "--server.port=0",
                      "--queryhub.data-dir=" + dataDir,
                      "--spring.autoconfigure.exclude="
                          + "com.queryhub.app.config.metadata.MetadataDatabaseAutoConfiguration")) {
                assertThat(context.isActive()).isTrue();
              }
            });

    assertThat(failure)
        .isInstanceOf(IllegalStateException.class)
        .hasNoCause()
        .hasMessageStartingWith(StartupConfigurationGuard.HEADER)
        .hasMessageContaining("spring.autoconfigure.exclude (명령행 인자) 는 자동 구성을 빼는 설정이다.")
        .hasMessageNotContaining("MetadataDatabaseAutoConfiguration");
    assertThat(failure.getStackTrace())
        .anySatisfy(
            frame ->
                assertThat(frame.getClassName())
                    .isEqualTo(StartupConfigurationGuard.class.getName()));
    assertThat(dataDir).as("데이터 디렉터리를 만들지 않았다").doesNotExist();
    assertThat(webServerStarted).isFalse();
  }

  /**
   * P1-12e 리뷰 A-R1 (a): server.servlet.context-parameters 로 넘긴 Hikari 키(리뷰가 실행 JAR 로 재현한 길)는 실제
   * 기동에서 저장소를 열기 전에 매개변수 이름과 출처로 거부된다. 데이터 디렉터리는 생기지 않고 웹 서버는 시작하지 않는다. 값은 메시지에도 출력에도 없다.
   */
  @Test
  void aRealStartWithHikariKeysAsServletContextParametersStopsBeforeTheStoreIsOpened(
      CapturedOutput output) {
    Path dataDir = tmp.resolve("data");
    AtomicBoolean webServerStarted = new AtomicBoolean();
    ApplicationListener<ApplicationEvent> listener =
        event -> {
          if (event instanceof WebServerInitializedEvent) {
            webServerStarted.set(true);
          }
        };
    SpringApplicationBuilder application =
        new SpringApplicationBuilder(QueryHubApplication.class)
            .web(WebApplicationType.SERVLET)
            .profiles("desktop")
            .properties(TestAdminToken.PROPERTY, TestMasterKey.PROPERTY)
            .initializers(TestComponentScanExclusion::register)
            .listeners(listener);

    Throwable failure =
        catchThrowable(
            () -> {
              try (ConfigurableApplicationContext context =
                  application.run(
                      "--server.address=127.0.0.1",
                      "--server.port=0",
                      "--queryhub.data-dir=" + dataDir,
                      "--server.servlet.context-parameters.spring.datasource.hikari"
                          + ".connection-init-sql=SELECT qh_marker_fn()",
                      "--server.servlet.context-parameters.spring.datasource.hikari"
                          + ".catalog=qh_marker_catalog")) {
                assertThat(context.isActive()).isTrue();
              }
            });

    assertThat(failure)
        .isInstanceOf(IllegalStateException.class)
        .hasNoCause()
        .hasMessageStartingWith(StartupConfigurationGuard.HEADER)
        .hasMessageContaining(
            "server.servlet.context-parameters.spring.datasource.hikari.catalog (명령행 인자),"
                + " server.servlet.context-parameters.spring.datasource.hikari.connection-init-sql"
                + " (명령행 인자) 는 허용하지 않는 Metadata 풀 설정이다")
        .hasMessageNotContaining("qh_marker");
    assertThat(dataDir).as("데이터 디렉터리를 만들지 않았다").doesNotExist();
    assertThat(webServerStarted).isFalse();
    assertThat(output.getAll()).as("값은 출력에 없다").doesNotContain("qh_marker");
  }

  /**
   * ApplicationContextRunner 는 SpringApplication 을 거치지 않으므로 spring.factories 의
   * EnvironmentPostProcessor(이 검사)를 돌리지 않는다. 이 테스트의 컨텍스트에는 Metadata 저장소 자동 구성이 없으므로 이 검사가 거부하는 설정을
   * 넣어도 실패하지 않는다. 다만 P1-12e 리뷰 A-R1 (b) 의 수정(2회차)부터 Metadata 저장소 자동 구성 전체를 띄운 컨텍스트에서는 풀을 쓰기 전의 다시
   * 보기(MetadataPoolCheck → StartupConfigurationGuard.checkPoolSettings)가 그 가운데 R15·H1 의 설정을 거부한다.
   * 그래서 MetadataFlywayConnectionTest 는 그 거부를 기대하고, ADR-012 의 고정은 접속 정보 빈 둘만 둔 컨텍스트에서 따로 본다.
   */
  @Test
  void applicationContextRunnerDoesNotRunTheGuard() {
    new ApplicationContextRunner()
        .withPropertyValues(
            "spring.autoconfigure.exclude=com.example.Anything",
            "spring.datasource.url=jdbc:sqlite::memory:",
            "spring.datasource.hikari.catalog=main")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getEnvironment().getProperty("spring.datasource.url"))
                  .isEqualTo("jdbc:sqlite::memory:");
            });
  }
}
