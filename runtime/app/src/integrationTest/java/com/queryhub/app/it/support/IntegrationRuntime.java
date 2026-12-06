package com.queryhub.app.it.support;

import com.queryhub.app.QueryHubApplication;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 통합 테스트 도우미 (P1-08b): 자기 데이터 디렉터리로 실제 런타임(QueryHubApplication, desktop)을 루프백(127.0.0.1)의 포트 0 에
 * 띄운다. 관리자 토큰과 마스터 키는 고정 통합 테스트 값({@link IntegrationHttp})을 프로세스 목록에 보이지 않는 기본 속성으로 넘긴다.
 *
 * <p>공유 컨텍스트({@link QueryHubIntegrationTest})와 달리 시험마다 새 저장소를 쓴다 (V1 만 있는 저장소의 올리기, 업무 DB 컨테이너 시험의
 * 카탈로그).
 */
public final class IntegrationRuntime {

  private IntegrationRuntime() {}

  /** 런타임을 띄운다. 실패하면 예외를 그대로 던진다. */
  public static ConfigurableApplicationContext start(Path dataDir, String... extraArgs) {
    return application(new AtomicBoolean()).run(arguments(dataDir, extraArgs));
  }

  /** 기동을 시도한다. 뜨면 바로 닫는다. 실패와, 웹 서버가 포트를 열었는지를 돌려준다. */
  public static Attempt attempt(Path dataDir, String... extraArgs) {
    AtomicBoolean webServerStarted = new AtomicBoolean();
    SpringApplication application = application(webServerStarted);
    try (ConfigurableApplicationContext context = application.run(arguments(dataDir, extraArgs))) {
      Throwable inactive =
          context.isActive() ? null : new IllegalStateException("기동한 컨텍스트가 활성이 아니다");
      return new Attempt(inactive, webServerStarted.get());
    } catch (RuntimeException failure) {
      return new Attempt(failure, webServerStarted.get());
    }
  }

  /**
   * 기동 시도의 결과.
   *
   * @param failure 기동 실패 (성공했으면 null)
   * @param webServerStarted 웹 서버가 포트를 열었는지
   */
  public record Attempt(Throwable failure, boolean webServerStarted) {

    /** 실패와 그 원인 사슬. */
    public List<Throwable> causes() {
      List<Throwable> causes = new ArrayList<>();
      for (Throwable cause = failure;
          cause != null && !causes.contains(cause);
          cause = cause.getCause()) {
        causes.add(cause);
      }
      return causes;
    }
  }

  private static SpringApplication application(AtomicBoolean webServerStarted) {
    ApplicationListener<ApplicationEvent> webServerListener =
        event -> {
          if (event instanceof WebServerInitializedEvent) {
            webServerStarted.set(true);
          }
        };
    return new SpringApplicationBuilder(QueryHubApplication.class)
        .web(WebApplicationType.SERVLET)
        .profiles("desktop")
        .properties(IntegrationHttp.ADMIN_TOKEN_PROPERTY, IntegrationHttp.MASTER_KEY_PROPERTY)
        .listeners(webServerListener)
        .build();
  }

  private static String[] arguments(Path dataDir, String... extraArgs) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--server.address=127.0.0.1", "--server.port=0", "--queryhub.data-dir=" + dataDir));
    args.addAll(List.of(extraArgs));
    return args.toArray(String[]::new);
  }
}
