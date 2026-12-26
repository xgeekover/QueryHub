package com.queryhub.adapter.metadata;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Objects;

/**
 * Metadata 저장소의 시각 문자열 (app_setting 과 database_connection 의 created_at·updated_at, sql_definition 의
 * created_at, sql_definition_version 의 saved_at).
 *
 * <p>UTC 의 고정 폭 문자열 {@value #PATTERN} (마이크로초까지, 예: 2026-01-02T03:04:05.123456Z)이다. 사전순이 시간순이고
 * 마이그레이션의 GLOB 검사가 형식을 지킨다. 저장소 구현은 Clock 의 {@code Instant} 를 이 문자열로 바꿔 바인딩한다. 날짜 객체를 바인딩하지 않는다:
 * sqlite-jdbc 의 기본 날짜 변환은 정수(밀리초)로 저장하고, 벽시계 값은 JVM 시간대에 기댄다. 마이크로초 아래는 버린다. Clock 과 JVM 의 시간대는 쓰지
 * 않는다.
 */
public final class StoreTimestamps {

  /** 저장 시각 형식 (UTC, 고정 폭, 마이크로초). */
  public static final String PATTERN = "uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'";

  private static final DateTimeFormatter FORMAT =
      DateTimeFormatter.ofPattern(PATTERN, Locale.ROOT).withZone(ZoneOffset.UTC);

  private StoreTimestamps() {}

  /** 시각을 저장 문자열로 바꾼다 (마이크로초 아래는 버린다). */
  public static String format(Instant instant) {
    return FORMAT.format(Objects.requireNonNull(instant, "instant"));
  }

  /**
   * 저장 문자열을 시각으로 읽는다. {@link #format} 이 만든 문자열은 같은 시각(마이크로초까지)으로 돌아온다.
   *
   * @throws DateTimeParseException 형식이 다르거나 날짜·시각 값이 범위를 벗어나면
   */
  public static Instant parse(String text) {
    return FORMAT.parse(Objects.requireNonNull(text, "text"), Instant::from);
  }
}
