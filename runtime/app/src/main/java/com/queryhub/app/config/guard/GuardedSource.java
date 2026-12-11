package com.queryhub.app.config.guard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.origin.Origin;
import org.springframework.boot.origin.PropertySourceOrigin;
import org.springframework.boot.origin.SystemEnvironmentOrigin;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.core.env.CommandLinePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.web.context.support.StandardServletEnvironment;

/**
 * 기동 설정 검사가 보는 속성 소스 하나. Spring 의 속성 소스와, 느슨한 바인딩으로 키를 찾게 바꾼 Boot 의 소스({@link
 * ConfigurationPropertySource})를 함께 든다. Boot 의 바인더(Binder)가 소스마다 쓰는 것과 같은 어댑터라서, 환경변수
 * 표기(SPRING_DATASOURCE_URL), 대소문자와 대시가 다른 표기, 색인 표기([0]), 펼친 JSON 이 Boot 가 읽는 그대로 보인다.
 *
 * <p>서블릿 컨텍스트 매개변수 (P1-12e 리뷰 A-R1): {@code server.servlet.context-parameters.<키>} 는 웹 서버를 만들 때 서블릿
 * 컨텍스트의 초기화 매개변수가 되고, Spring 은 그 뒤에 환경의 servletContextInitParams 자리(이 검사가 돌 때는 빈 자리표시다)를 그 매개변수를 읽는
 * 소스로 바꾼다. Metadata 풀(dataSource 빈)은 그 뒤에 묶이므로 그 키들은 다른 설정처럼 풀에 들어간다. 그래서 소스마다 그 소스가 넘기는 매개변수의 키를
 * Boot 의 바인더로 {@code Map<String, String>} 처럼 묶어(Boot 가 ServerProperties 를 묶는 방식) {@link
 * #contextParameters()} 로 한 소스를 더 만든다. 그 소스의 키는 설정 이름으로 읽히고 같은 규칙을 받는다. 거부 항목은 {@code
 * server.servlet.context-parameters.<키>} 와 원래 소스를 말한다.
 *
 * @param propertySource Spring 의 속성 소스 (이름으로 출처를 말한다). 매개변수 소스는 그 매개변수를 넘긴 원래 소스다.
 * @param source 느슨한 바인딩으로 키를 찾을 수 있게 바꾼 소스. 매개변수 소스는 매개변수의 키(설정 이름)와 값을 담는다.
 * @param contextParametersOf 매개변수 소스면 원래 소스를 바꾼 것(출처의 파일 줄, 환경변수 이름을 찾는다). 보통의 소스는 null.
 */
record GuardedSource(
    PropertySource<?> propertySource,
    ConfigurationPropertySource source,
    @Nullable ConfigurationPropertySource contextParametersOf) {

  /** 서블릿 컨텍스트 매개변수를 넘기는 설정 (Boot 4.1.2 ServerProperties.Servlet.contextParameters). */
  static final ConfigurationPropertyName CONTEXT_PARAMETERS =
      ConfigurationPropertyName.of("server.servlet.context-parameters");

  /**
   * spring-test 의 인라인 테스트 속성 소스 이름 ({@code @TestPropertySource(properties=...)}, {@code
   * SpringBootTest(properties=...)}). spring-test 7.0.10 의 {@code
   * TestPropertySourceUtils.INLINED_PROPERTIES_PROPERTY_SOURCE_NAME} 과 같은 글이다. 운영 코드는 spring-test 에
   * 기대지 않으므로 글로 적고, 단위 테스트(StartupConfigurationGuardTest)가 그 상수와 같은지 본다.
   */
  static final String INLINED_TEST_PROPERTIES = "Inlined Test Properties";

  /**
   * Boot 가 펼친 JSON 을 넣는 속성 소스의 이름. Boot 4.1.2 의 SpringApplicationJsonEnvironmentPostProcessor 가 속성
   * 이름과 같은 글로 만든다 (ProcessVisibleSources 와 같은 판단).
   */
  private static final String JSON_PROPERTY_SOURCE_NAME =
      SpringApplicationJsonEnvironmentPostProcessor.SPRING_APPLICATION_JSON_PROPERTY;

  /**
   * 환경에서 검사할 속성 소스를 Boot 가 보는 순서(앞이 우선)로 돌려준다. 맨 앞의 {@code configurationProperties} 소스(뒤의 모든 소스를 다시
   * 보여 주는 묶음, ConfigurationPropertySources.attach)는 뺀다.
   */
  static List<GuardedSource> of(ConfigurableEnvironment environment) {
    List<GuardedSource> sources = new ArrayList<>();
    for (PropertySource<?> propertySource : environment.getPropertySources()) {
      if (ConfigurationPropertySources.isAttachedConfigurationPropertySource(propertySource)) {
        continue;
      }
      ConfigurationPropertySource adapted = ConfigurationPropertySource.from(propertySource);
      if (adapted != null) {
        sources.add(new GuardedSource(propertySource, adapted, null));
      }
    }
    return sources;
  }

  /** 소스 목록 뒤에 각 소스가 넘기는 서블릿 컨텍스트 매개변수의 소스({@link #contextParameters()})를 같은 순서로 붙인다. */
  static List<GuardedSource> withContextParameters(List<GuardedSource> sources) {
    List<GuardedSource> all = new ArrayList<>(sources);
    for (GuardedSource source : sources) {
      source.contextParameters().ifPresent(all::add);
    }
    return all;
  }

  /**
   * 이 소스가 {@code server.servlet.context-parameters} 로 넘기는 서블릿 컨텍스트 매개변수를 설정 이름으로 읽는 소스. 넘기는 매개변수가
   * 없으면 빈 값이다.
   *
   * <p>키는 Boot 의 바인더로 이 소스 하나만 {@code Map<String, String>} 으로 묶어 얻는다. 그래서 대괄호 표기({@code
   * context-parameters[spring.datasource.hikari.catalog]}),
   * 환경변수(SERVER_SERVLET_CONTEXTPARAMETERS_…), 펼친 JSON, YAML 의 중첩 키가 Boot 가 매개변수 이름으로 만드는 그대로 나온다.
   * 값은 자리표시를 풀지 않은 그대로다(값은 R14 만 보고, 메시지에는 나오지 않는다). 바인더가 이 소스를 맵으로 묶지 못하면(예: {@code
   * server.servlet.context-parameters} 자체에 놓인 글) 빈 값이다: Boot 도 ServerProperties 를 묶을 때 같은 이유로 실패해
   * 저장소를 열기 전에 기동이 멈추고, 이 소스는 매개변수를 넘기지 않는다.
   */
  Optional<GuardedSource> contextParameters() {
    if (contextParametersOf != null) {
      return Optional.empty();
    }
    Map<String, String> parameters;
    try {
      parameters =
          new Binder(source)
              .bind(CONTEXT_PARAMETERS, Bindable.mapOf(String.class, String.class))
              .orElse(Map.of());
    } catch (BindException unbindable) {
      return Optional.empty();
    }
    if (parameters.isEmpty()) {
      return Optional.empty();
    }
    MapPropertySource keys =
        new MapPropertySource(
            propertySource.getName() + " (" + CONTEXT_PARAMETERS + ")",
            new LinkedHashMap<String, Object>(parameters));
    return Optional.of(
        new GuardedSource(propertySource, ConfigurationPropertySource.from(keys), source));
  }

  /**
   * 코드만 만들 수 있는 소스인지: {@code defaultProperties} (SpringApplication.setDefaultProperties,
   * SpringApplicationBuilder.properties) 와 spring-test 의 {@value #INLINED_TEST_PROPERTIES}. 운영자는
   * 명령행 인자, -D, 환경변수, SPRING_APPLICATION_JSON, 설정 파일로 이 이름의 소스를 만들 수 없다.
   */
  boolean codeOnly() {
    String name = propertySource.getName();
    return DefaultPropertiesPropertySource.NAME.equals(name)
        || INLINED_TEST_PROPERTIES.equals(name);
  }

  /** 키를 느슨한 바인딩으로 찾는다. 없으면 null. */
  @Nullable ConfigurationProperty get(ConfigurationPropertyName name) {
    return source.getConfigurationProperty(name);
  }

  /** 키 목록을 셀 수 있는 소스면 그 소스. 셀 수 없는 소스(예: random, 서블릿 매개변수 자리표시)는 빈 값이다. */
  Optional<IterableConfigurationPropertySource> iterable() {
    return source instanceof IterableConfigurationPropertySource iterable
        ? Optional.of(iterable)
        : Optional.empty();
  }

  /**
   * 이 소스에서 찾은 키의 거부 항목. 값은 담지 않는다. 매개변수 소스의 키는 {@code server.servlet.context-parameters.<키>} 로 말한다.
   */
  GuardRule.Finding finding(ConfigurationPropertyName name) {
    String key = contextParametersOf == null ? name.toString() : CONTEXT_PARAMETERS + "." + name;
    return new GuardRule.Finding(key, describe(name));
  }

  /**
   * 오류 메시지에 쓰는 출처 설명. 값은 들어 있지 않다. 명령행 인자와 JVM 시스템 속성은 ProcessVisibleSources 와 같은 말을 쓴다. 환경변수는 변수
   * 이름을, 설정 파일은 파일과 줄을 덧붙인다.
   */
  String describe(ConfigurationPropertyName name) {
    String sourceName = propertySource.getName();
    if (CommandLinePropertySource.COMMAND_LINE_PROPERTY_SOURCE_NAME.equals(sourceName)) {
      return "명령행 인자";
    }
    if (StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME.equals(sourceName)) {
      return "JVM 시스템 속성(-D)";
    }
    if (DefaultPropertiesPropertySource.NAME.equals(sourceName)) {
      return "코드의 기본 속성(defaultProperties)";
    }
    if (INLINED_TEST_PROPERTIES.equals(sourceName)) {
      return "테스트 인라인 속성(" + INLINED_TEST_PROPERTIES + ")";
    }
    if (JSON_PROPERTY_SOURCE_NAME.equals(sourceName)) {
      return "SPRING_APPLICATION_JSON 또는 spring.application.json 으로 넘긴 JSON";
    }
    if (StandardServletEnvironment.SERVLET_CONTEXT_PROPERTY_SOURCE_NAME.equals(sourceName)) {
      return "서블릿 컨텍스트 매개변수(" + sourceName + ")";
    }
    if (StandardServletEnvironment.SERVLET_CONFIG_PROPERTY_SOURCE_NAME.equals(sourceName)) {
      return "서블릿 설정 매개변수(" + sourceName + ")";
    }
    if (StandardServletEnvironment.JNDI_PROPERTY_SOURCE_NAME.equals(sourceName)) {
      return "JNDI 속성(" + sourceName + ")";
    }
    Origin origin = origin(name);
    if (propertySource instanceof SystemEnvironmentPropertySource
        || StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME.equals(sourceName)) {
      String variable = variableName(origin);
      return variable == null ? "OS 환경변수" : "OS 환경변수 " + variable;
    }
    TextResourceOrigin file = textResourceOrigin(origin);
    if (file != null) {
      return "설정 파일 " + file;
    }
    if (propertySource instanceof OriginTrackedMapPropertySource) {
      return "설정 파일 '" + sourceName + "'";
    }
    return "속성 소스 '" + sourceName + "'";
  }

  /** 설정의 출처(파일 줄, 환경변수 이름). 매개변수 소스는 원래 소스의 {@code server.servlet.context-parameters.<키>} 를 본다. */
  private @Nullable Origin origin(ConfigurationPropertyName name) {
    ConfigurationProperty property =
        contextParametersOf == null
            ? source.getConfigurationProperty(name)
            : contextParametersOf.getConfigurationProperty(CONTEXT_PARAMETERS.append(name));
    return property == null ? null : property.getOrigin();
  }

  /** 환경변수의 원래 이름 (예: SPRING_DATASOURCE_HIKARI_CATALOG). 알 수 없으면 null. */
  private static @Nullable String variableName(@Nullable Origin origin) {
    for (Origin current = origin; current != null; current = inner(current)) {
      if (current instanceof SystemEnvironmentOrigin variable) {
        return variable.getProperty();
      }
    }
    return origin instanceof PropertySourceOrigin wrapper ? wrapper.getPropertyName() : null;
  }

  private static @Nullable TextResourceOrigin textResourceOrigin(@Nullable Origin origin) {
    for (Origin current = origin; current != null; current = inner(current)) {
      if (current instanceof TextResourceOrigin text) {
        return text;
      }
    }
    return null;
  }

  private static @Nullable Origin inner(Origin origin) {
    return origin instanceof PropertySourceOrigin wrapper ? wrapper.getOrigin() : null;
  }
}
