package com.queryhub.domain.query;

/**
 * 조회 결과 열의 값 종류 (P1-12b F1, F7). 열마다 하나이고, 그 열의 모든 칸은 이 종류의 {@link QueryValue} 이거나 {@link
 * QueryValue.Null} 이다. {@link #UNSUPPORTED} 열은 예외다: 모든 칸이 {@link QueryValue.Unsupported} 이고 값을 읽지
 * 않는다 (사람의 결정 B1 「자리표시, LOB은 읽음 (권장)」, 2026-12-09).
 */
public enum ValueKind {
  /** 참과 거짓. {@link QueryValue.Bool}. */
  BOOL,
  /** 정수 (64 비트). {@link QueryValue.Integer}. */
  INTEGER,
  /** 십진수. {@link QueryValue.Decimal}. */
  DECIMAL,
  /** 부동 소수점 수. {@link QueryValue.Double}. */
  DOUBLE,
  /** 문자열 (CLOB, NCLOB 포함, 칸 한도에서 자른다). {@link QueryValue.Text}. */
  TEXT,
  /** 바이트열 (BLOB 포함, 칸 한도에서 자른다). {@link QueryValue.Binary}. */
  BINARY,
  /** 날짜. {@link QueryValue.Date}. */
  DATE,
  /** 시각. {@link QueryValue.Time}. */
  TIME,
  /** 시간대가 있는 시각. {@link QueryValue.TimeTz}. */
  TIME_TZ,
  /** 날짜와 시각. {@link QueryValue.Timestamp}. */
  TIMESTAMP,
  /** 시간대가 있는 날짜와 시각. {@link QueryValue.TimestampTz}. */
  TIMESTAMP_TZ,
  /** 바꾸지 않는 형식: 값을 읽지 않고 모든 칸이 {@link QueryValue.Unsupported} 다. */
  UNSUPPORTED
}
