package com.queryhub.app.config.guard;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;

/**
 * P0B-R15 (사람의 결정 E2 「출처와 상관없이 기동 거부 (권장)」, 2026-12-11): 런타임이 쓰지 않는 Metadata 저장소 접속 설정 여섯 개를 어느
 * 소스에서든(빈 값 포함, 느슨한 바인딩의 모든 표기) 받으면 거부한다.
 *
 * <p>Metadata 저장소의 URL 은 런타임이 데이터 디렉터리로 정하고(MetadataJdbcConnectionDetails), Flyway 는 그 풀로
 * 마이그레이션한다(MetadataFlywayConnectionDetails, ADR-012). 그래서 이 설정들은 예전에는 조용히 무시되었다. 풀을 쓰기 전의 다시
 * 보기(MetadataPoolCheck → StartupConfigurationGuard.checkPoolSettings)가 두 번째 방어선이고, 두 접속 정보 빈은 세 번째
 * 방어선으로 그대로 남는다 (ADR-034 결정 4).
 */
final class IgnoredConnectionKeyRule implements GuardRule {

  /** 거부하는 설정. 이 순서는 메시지와 상관없다 (메시지는 키 이름 순이다). */
  static final List<ConfigurationPropertyName> KEYS =
      List.of(
          ConfigurationPropertyName.of("spring.datasource.url"),
          ConfigurationPropertyName.of("spring.datasource.username"),
          ConfigurationPropertyName.of("spring.datasource.password"),
          ConfigurationPropertyName.of("spring.flyway.url"),
          ConfigurationPropertyName.of("spring.flyway.user"),
          ConfigurationPropertyName.of("spring.flyway.password"));

  @Override
  public List<Finding> findings(List<GuardedSource> sources) {
    List<Finding> findings = new ArrayList<>();
    for (GuardedSource source : sources) {
      for (ConfigurationPropertyName key : KEYS) {
        if (source.get(key) != null) {
          findings.add(source.finding(key));
        }
      }
    }
    return findings;
  }

  @Override
  public String refusal(String offending) {
    return offending
        + " 는 런타임이 쓰지 않는 Metadata 저장소 접속 설정이다. 저장소의 접속은 런타임이 데이터 디렉터리(QUERYHUB_DATA_DIR 또는"
        + " queryhub.data-dir)로 정하고 Flyway 도 그 풀로 마이그레이션한다. 이 설정을 지워라.";
  }
}
