package com.queryhub.adapter.dbprovider;

/**
 * 조회 경로가 한 호출의 여러 결과(여러 문장)를 언제 보는가 (P1-12b F14, 사람의 결정 B5 「사후 감지+기록 (권장)」). {@link
 * JdbcProviderSpi#moreResultsCheck()} 가 정한다. 어느 쪽이든 결과가 더 있으면 되돌리고 연결을 풀에서 내보내며 MULTIPLE_STATEMENTS
 * 다.
 */
public enum MoreResultsCheck {
  /**
   * 소비자에게 열이나 행을 주기 전에, 첫 결과 집합을 연 채({@code getMoreResults(KEEP_CURRENT_RESULT)}) 본다. 드라이버가 그 확인에서
   * 첫 결과를 메모리에 모으지 않을 때 쓴다 (pgjdbc 는 execute 가 돌아올 때 모든 결과를 받아 두었다, Oracle 은 한 호출에 문장이 하나다). 기본이다.
   */
  BEFORE_ROWS,
  /**
   * 행을 다 준 뒤(끝까지 읽었거나, 잘렸거나, 소비자가 멈췄다) {@code getMoreResults(CLOSE_CURRENT_RESULT)} 로 본다. 결과가 더 있으면
   * 요약을 돌려주지 않고 실패한다 (소비자는 이미 행을 받았다). 행 전의 확인이 스트리밍 중인 첫 결과를 드라이버 안에 다 읽어 두는 드라이버용이다: MariaDB
   * Connector/J 3.5.11 ({@code Result.fetchRemaining}, ADR-005 의 스트리밍).
   */
  AFTER_ROWS
}
