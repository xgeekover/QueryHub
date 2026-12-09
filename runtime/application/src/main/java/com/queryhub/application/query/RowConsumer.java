package com.queryhub.application.query;

import com.queryhub.domain.query.ColumnInfo;
import com.queryhub.domain.query.QueryValue;
import java.util.List;

/**
 * 조회 결과를 한 행씩 받는 쪽 (P1-12b F2, ADR-005). 실행기는 행을 목록에 모으지 않는다: 열 목록을 한 번 준 다음 행마다 한 번 부른다.
 *
 * <p>소비자는 조회를 실행한 스레드에서 불린다. 소비자가 예외를 던지면 실행기는 트랜잭션을 되돌리고 연결을 돌려준 뒤 그 예외를 그대로 던진다.
 */
public interface RowConsumer {

  /** 다음 행을 받을지. */
  enum Next {
    /** 다음 행을 준다. */
    CONTINUE,
    /** 여기서 멈춘다. 잘림이 아니다 ({@code QueryResultSummary.truncated()} 는 false). */
    STOP
  }

  /**
   * 열 목록. 첫 행보다 먼저 한 번 불린다 (행이 없어도).
   *
   * @param columns 바꿀 수 없는 목록, 열 번호 순
   */
  void columns(List<ColumnInfo> columns);

  /**
   * 한 행.
   *
   * @param values 바꿀 수 없는 목록, 열 번호 순. 열 수와 같다
   * @return 다음 행을 받을지 (null 은 안 된다)
   */
  Next row(List<QueryValue> values);
}
