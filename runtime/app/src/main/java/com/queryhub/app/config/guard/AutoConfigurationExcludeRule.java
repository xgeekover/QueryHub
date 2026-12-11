package com.queryhub.app.config.guard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;

/**
 * P0B-R14 (사람의 결정 E1 「운영 설정에서 오면 거부 (권장)」, 2026-12-11): 비어 있지 않은 {@code
 * spring.autoconfigure.exclude} 를 코드만 만들 수 있는 소스({@link GuardedSource#codeOnly()}) 밖에서 받으면 거부한다.
 *
 * <p>어느 자동 구성이든 거부한다. QueryHub 의 MetadataDatabaseAutoConfiguration 을 빼면 저장소 검사, 잠금, 풀 연결 확인이 모두
 * 빠지고, Boot 의 FlywayAutoConfiguration 을 빼면 기동 검사(MetadataDatabaseStartupCheck)가 마이그레이션을 조용히 건너뛰며,
 * DataSource 나 Security 자동 구성을 빼면 다른 검사가 약해진다. 명령행 인자, -D, OS 환경변수(SPRING_AUTOCONFIGURE_EXCLUDE,
 * SPRING_AUTOCONFIGURE_EXCLUDE_0), 색인 표기([0]), SPRING_APPLICATION_JSON, 설정 파일과 프로파일 파일,
 * spring.config.import 로 읽은 파일이 모두 운영 소스다. 테스트 도우미 WithoutMetadataDatabase 는 코드만 만들 수 있는 두 소스로 넘기므로
 * 그대로 동작한다.
 *
 * <p>빈 값(빈 글, 쉼표와 공백만 있는 글)은 Boot 가 아무것도 빼지 않으므로 받는다.
 */
final class AutoConfigurationExcludeRule implements GuardRule {

  static final ConfigurationPropertyName EXCLUDE =
      ConfigurationPropertyName.of("spring.autoconfigure.exclude");

  /** 셀 수 없는 소스에서 색인 표기를 찾는 이름. Boot 의 색인 바인딩도 [0] 이 없으면 더 보지 않는다. */
  private static final ConfigurationPropertyName FIRST_INDEX =
      ConfigurationPropertyName.of("spring.autoconfigure.exclude[0]");

  @Override
  public List<Finding> findings(List<GuardedSource> sources) {
    List<Finding> findings = new ArrayList<>();
    for (GuardedSource source : sources) {
      if (source.codeOnly()) {
        continue;
      }
      for (ConfigurationPropertyName name : candidates(source)) {
        ConfigurationProperty property = source.get(name);
        if (property != null && namesSomething(property.getValue())) {
          findings.add(source.finding(name));
        }
      }
    }
    return findings;
  }

  @Override
  public String refusal(String offending) {
    return offending
        + " 는 자동 구성을 빼는 설정이다. 운영 설정(명령행 인자, JVM 시스템 속성, OS 환경변수, SPRING_APPLICATION_JSON, 설정 파일)에서"
        + " 넘기면 Metadata 저장소 검사나 마이그레이션 같은 기동 검사를 건너뛸 수 있어 받지 않는다. 이 설정을 지워라.";
  }

  /** 소스에서 볼 이름: 그 이름 자체와 그 아래 이름(색인 표기 [0], [1] 등). */
  private static List<ConfigurationPropertyName> candidates(GuardedSource source) {
    List<ConfigurationPropertyName> names = new ArrayList<>();
    names.add(EXCLUDE);
    source
        .iterable()
        .ifPresentOrElse(
            iterable ->
                iterable.stream().filter(EXCLUDE::isAncestorOf).sorted().forEach(names::add),
            () -> names.add(FIRST_INDEX));
    return names;
  }

  /** 값이 클래스 이름을 하나라도 담는지. 쉼표로 나눈 조각이 모두 비어 있으면 Boot 는 아무것도 빼지 않는다. */
  static boolean namesSomething(@Nullable Object value) {
    if (value == null) {
      return false;
    }
    if (value instanceof Object[] array) {
      return namesSomething(Arrays.asList(array));
    }
    if (value instanceof Collection<?> collection) {
      for (Object element : collection) {
        if (namesSomething(element)) {
          return true;
        }
      }
      return false;
    }
    for (String part : value.toString().split(",", -1)) {
      if (!part.isBlank()) {
        return true;
      }
    }
    return false;
  }
}
