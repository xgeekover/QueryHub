package com.queryhub.app.config.guard;

import java.util.List;

/** 기동 설정 검사의 규칙 하나 ({@link StartupConfigurationGuard}). */
interface GuardRule {

  /** 거부할 설정을 Boot 가 보는 소스 순서대로 돌려준다. 없으면 빈 목록. */
  List<Finding> findings(List<GuardedSource> sources);

  /**
   * 거부 문장. 설정을 말하고 고치는 방법을 말한다. 값은 담지 않는다.
   *
   * @param offending 거부한 설정과 그 출처를 키 이름 순으로 늘어놓은 글 (예: {@code spring.datasource.url (명령행 인자)})
   */
  String refusal(String offending);

  /**
   * 거부한 설정 하나.
   *
   * @param key Boot 가 쓰는 설정 이름 (예: {@code spring.datasource.hikari.catalog}, {@code
   *     spring.autoconfigure.exclude[0]})
   * @param source 출처 설명 (예: {@code 명령행 인자}, {@code OS 환경변수 SPRING_DATASOURCE_URL})
   */
  record Finding(String key, String source) {}
}
