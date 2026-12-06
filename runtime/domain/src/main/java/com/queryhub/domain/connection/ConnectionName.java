package com.queryhub.domain.connection;

import java.text.Normalizer;
import java.util.Locale;

/**
 * 저장된 접속 정보의 이름 (P1-08b F2). 화면에 보이는 이름이고, 같은 키({@link #key()})를 가진 이름은 둘 저장할 수 없다.
 *
 * <p>생성자는 값을 NFC 로 정규화한 뒤 검사한다. 그래서 NFD 로 입력한 한글과 NFC 로 입력한 한글은 같은 값이 된다. 대소문자는 그대로 둔다.
 *
 * <p>규칙 (정규화한 값에 대해):
 *
 * <ul>
 *   <li>1-{@value #MAX_CODE_POINTS} 개의 코드 포인트
 *   <li>ISO 제어 문자({@link Character#isISOControl}), 유니코드 서식 문자(Cf, 예: 너비 없는 공백, 방향 바꿈 문자), 짝이 맞지 않는
 *       서로게이트가 없다
 *   <li>앞뒤에 공백이 없다. 공백은 {@link Character#isWhitespace} 와 {@link Character#isSpaceChar} 둘 다로 본다(줄 바꿈
 *       없는 공백 U+00A0 도 공백이다)
 * </ul>
 *
 * <p>검사 실패는 필드 {@code name} 의 {@link InvalidConnectionSettingsException} 이고, 메시지는 고정 한국어이며 입력 값을 담지
 * 않는다.
 *
 * @param value NFC 로 정규화된 이름
 */
public record ConnectionName(String value) {

  /** 이름의 최대 길이(코드 포인트 수). */
  public static final int MAX_CODE_POINTS = 100;

  /** 규칙 위반의 고정 메시지. 입력 값을 넣지 않는다. */
  static final String INVALID_MESSAGE =
      "접속 이름은 1-" + MAX_CODE_POINTS + " 자이고 제어 문자, 서식 문자, 앞뒤 공백이 없어야 합니다.";

  /**
   * 값을 NFC 로 정규화하고 검사한다.
   *
   * @throws InvalidConnectionSettingsException 규칙에 맞지 않으면 (필드 {@code name}). 메시지에 값은 없다.
   */
  public ConnectionName {
    if (value == null) {
      throw invalid();
    }
    value = Normalizer.normalize(value, Normalizer.Form.NFC);
    int codePoints = value.codePointCount(0, value.length());
    if (codePoints < 1 || codePoints > MAX_CODE_POINTS) {
      throw invalid();
    }
    if (value.codePoints().anyMatch(ConnectionName::isForbidden)) {
      throw invalid();
    }
    if (isSpace(value.codePointAt(0)) || isSpace(value.codePointBefore(value.length()))) {
      throw invalid();
    }
  }

  /**
   * 같은 이름인지 가르는 키: NFC 값을 {@link Locale#ROOT} 로 소문자로 바꾼 것이다. 소문자로 바꾸면서 정규형이 깨지는 드문 경우를 위해 한 번 더 NFC
   * 로 정규화한다. 그래서 {@code Prod} 와 {@code prod}, NFD 와 NFC 한글은 같은 키다. 전체 유니코드 대소문자 접기(ß, 점 없는 i)는 하지
   * 않는다.
   */
  public String key() {
    return Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
  }

  /** 이름 그대로. 비밀 값이 아니다. */
  @Override
  public String toString() {
    return value;
  }

  private static boolean isForbidden(int codePoint) {
    int type = Character.getType(codePoint);
    return Character.isISOControl(codePoint)
        || type == Character.FORMAT
        || type == Character.SURROGATE;
  }

  private static boolean isSpace(int codePoint) {
    return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
  }

  private static InvalidConnectionSettingsException invalid() {
    return InvalidConnectionSettingsException.field("name", INVALID_MESSAGE);
  }
}
