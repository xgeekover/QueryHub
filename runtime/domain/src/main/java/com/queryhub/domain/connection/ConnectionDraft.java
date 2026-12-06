package com.queryhub.domain.connection;

import java.util.Objects;

/**
 * 저장하려고 받은 접속 정보 (P1-08b F2). 만들기와 고치기의 입력이다.
 *
 * <p>비밀번호는 담지 않는다. 비밀번호는 {@link ConnectionPassword} 로 따로 넘기고, 그 객체의 주인은 넘긴 쪽이다. 그래서 이 레코드의
 * toString, equals 에는 비밀번호도 암호문도 없다. toString 의 설정 부분은 {@link ConnectionSettings#toString()} 이라 옵션
 * 값을 빼고 옵션 이름만 보인다.
 *
 * @param name 접속 이름
 * @param settings 접속 설정. 생성자가 이미 필드를 검사했다. DB 별 허용 목록은 저장하는 쪽(ConnectionCatalog)이 Provider 로 검사한다
 * @param enabled 켜져 있는지. 지금은 저장만 하고 동작은 없다
 */
public record ConnectionDraft(ConnectionName name, ConnectionSettings settings, boolean enabled) {

  /**
   * @throws NullPointerException name 이나 settings 가 null 이면
   */
  public ConnectionDraft {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(settings, "settings");
  }

  /** 옵션 값과 비밀 값 없이 보인다. */
  @Override
  public String toString() {
    return "ConnectionDraft[name=" + name + ", settings=" + settings + ", enabled=" + enabled + "]";
  }
}
