package com.queryhub.app.config.guard;

import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

/**
 * P103-1 의 두 번째 방어선({@link TomcatBindAddressGuard})을 등록한다. 자동 구성이 아니라 QueryHubApplication 의 컴포넌트
 * 스캔(com.queryhub)이 찾는 설정이라 spring.autoconfigure.exclude 로 뺄 수 없다. lazy 초기화에서도 검사가 기동 중에 일어나도록 빈은 늘
 * 즉시 만든다({@code @Lazy(false)}).
 */
@Configuration(proxyBeanMethods = false)
public class BindAddressGuardConfiguration {

  /** 포트를 열기 전에 desktop 프로파일의 Tomcat 커넥터 주소를 검사한다. */
  @Bean
  @Lazy(false)
  public TomcatBindAddressGuard tomcatBindAddressGuard(
      ApplicationContext applicationContext, Environment environment) {
    return new TomcatBindAddressGuard(
        environment, () -> TomcatBindAddressGuard.connectors(applicationContext));
  }
}
