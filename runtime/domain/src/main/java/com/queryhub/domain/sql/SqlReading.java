package com.queryhub.domain.sql;

import java.util.List;

/**
 * {@link SqlLexer} 가 글 하나를 한 번 읽은 결과 (P2-07a). {@link NamedParameterSql#parse} 가 원문과 주석을 뺀 글의 것을
 * 하나씩 만들어 견준다. 밖으로 내지 않는다.
 *
 * @param occurrences 매개변수가 쓰인 자리, 나오는 순서대로
 * @param findings 발견 사항, 나오는 순서대로
 * @param separatorCount 문장 구분자의 수
 * @param statementCount 내용이 있는 문장의 수
 * @param spans 주석·문자열·따옴표 식별자의 구간: 종류({@link SqlLexer#SPAN_COMMENT} 등), 시작, 끝이 차례로 놓인 정수들
 */
record SqlReading(
    List<ParameterOccurrence> occurrences,
    List<SqlLexFinding> findings,
    int separatorCount,
    int statementCount,
    int[] spans) {}
