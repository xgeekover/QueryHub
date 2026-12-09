package com.queryhub.domain.query;

/**
 * 드라이버가 준 이름(열 이름, DB 형식 이름)을 결과에 담기 전에 다듬는다: 제어 문자를 빼고 {@value #MAX_NAME_LENGTH} 자(코드 포인트)로 자른다.
 */
final class QueryTexts {

  /** 열 이름과 형식 이름의 최대 길이 (코드 포인트). */
  static final int MAX_NAME_LENGTH = 128;

  private QueryTexts() {}

  /** null 이면 빈 문자열. 서로게이트 쌍을 가르지 않는다. */
  static String cleanName(String text) {
    if (text == null) {
      return "";
    }
    StringBuilder clean = new StringBuilder(Math.min(text.length(), MAX_NAME_LENGTH));
    text.codePoints()
        .filter(codePoint -> !Character.isISOControl(codePoint))
        .limit(MAX_NAME_LENGTH)
        .forEach(clean::appendCodePoint);
    return clean.toString();
  }
}
