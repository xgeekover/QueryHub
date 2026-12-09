package com.queryhub.domain.query;

import java.util.Objects;

/**
 * 조회 결과의 열 하나 (P1-12b F1, F7). 소비자는 행보다 먼저 열 목록을 한 번 받는다.
 *
 * <p>열 이름과 DB 형식 이름은 드라이버가 준 글이라서 제어 문자를 빼고 128 자(코드 포인트)로 자른다. null 이면 빈 문자열이다. {@link
 * ValueKind#UNSUPPORTED} 열은 값을 읽지 않고 모든 칸이 {@link QueryValue.Unsupported} 다 (사람의 결정 B1 「자리표시, LOB은
 * 읽음 (권장)」, 2026-12-09).
 *
 * @param index 열 번호 (1 부터)
 * @param label 열 이름 (드라이버의 열 레이블)
 * @param jdbcType 드라이버가 알린 JDBC 형식 번호 ({@code java.sql.Types} 나 드라이버 고유 번호)
 * @param typeName 드라이버가 알린 DB 형식 이름
 * @param kind 값 종류
 * @param precision 드라이버가 알린 정밀도 (모르면 0)
 * @param scale 드라이버가 알린 소수 자리 수 (모르면 0)
 */
public record ColumnInfo(
    int index,
    String label,
    int jdbcType,
    String typeName,
    ValueKind kind,
    int precision,
    int scale) {

  /** 열 이름과 형식 이름의 최대 길이 (코드 포인트). */
  public static final int MAX_NAME_LENGTH = QueryTexts.MAX_NAME_LENGTH;

  static final String INDEX_OUT_OF_RANGE = "열 번호는 1 이상이어야 한다.";

  /**
   * @throws IllegalArgumentException 열 번호가 1 보다 작으면
   * @throws NullPointerException kind 가 null 이면
   */
  public ColumnInfo {
    if (index < 1) {
      throw new IllegalArgumentException(INDEX_OUT_OF_RANGE);
    }
    Objects.requireNonNull(kind, "kind");
    label = QueryTexts.cleanName(label);
    typeName = QueryTexts.cleanName(typeName);
  }

  /** 값을 읽는 열이면 true ({@link ValueKind#UNSUPPORTED} 가 아니다). */
  public boolean supported() {
    return kind != ValueKind.UNSUPPORTED;
  }
}
