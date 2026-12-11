package com.queryhub.domain.connection;

/**
 * 접속 테스트의 경고와 사용자에게 보일 고정 한국어 메시지 (P1-12c F15, AR-8 Q6 「경고만 (권장)」). 경고는 성공한 접속 테스트에만 붙고 결과를 실패로 바꾸지
 * 않는다.
 *
 * <p>권한 이름, 권한 행, SQL, 드라이버 메시지는 어떤 메시지에도 옮기지 않는다: 경고는 이 코드와 고정 문구뿐이다.
 */
public enum ConnectionTestWarning {
  /**
   * 계정이 데이터나 스키마를 바꿀 수 있다 (사람의 결정 C1 「데이터·스키마 변경 (권장)」: 보이는 표나 뷰의 DML, 가진 표, CREATE/ALTER/DROP 계열
   * 권한, 슈퍼유저나 관리 역할. EXECUTE 와 임시 표 권한은 세지 않는다).
   */
  WRITE_PRIVILEGE("이 계정에는 쓰기 권한이 있습니다. 읽기 전용 계정을 쓰기를 권장합니다."),

  /** 권한 확인이 실패했거나 제한 시간 안에 끝나지 않았다. 접속 테스트는 그대로 성공이다. */
  PRIVILEGE_CHECK_FAILED("계정의 쓰기 권한을 확인하지 못했습니다. 읽기 전용 계정을 쓰기를 권장합니다.");

  private final String message;

  ConnectionTestWarning(String message) {
    this.message = message;
  }

  /** 사용자에게 보여도 되는 고정 메시지. */
  public String message() {
    return message;
  }
}
