package com.queryhub.domain.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.text.Normalizer;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** P1-08b F2, AC5: 접속 이름 규칙과 같은 이름을 가르는 키. */
class ConnectionNameTest {

  private static final String MESSAGE = "접속 이름은 1-100 자이고 제어 문자, 서식 문자, 앞뒤 공백이 없어야 합니다.";

  /** NFC 한글 "운영디비" 와 같은 글자의 NFD 형태. */
  private static final String HANGUL_NFC = "운영디비";

  private static final String HANGUL_NFD = Normalizer.normalize(HANGUL_NFC, Normalizer.Form.NFD);

  @ParameterizedTest
  @ValueSource(
      strings = {
        "prod",
        "Prod DB (읽기 전용)",
        "운영 DB",
        "a",
        "café-42",
        "x😀y",
        "😀",
        "탭 없이 가운데 공백  두 칸",
        "privateuse"
      })
  void acceptsNamesAndKeepsTheirCase(String value) {
    assertThat(new ConnectionName(value).value()).isEqualTo(value);
    assertThat(new ConnectionName(value).toString()).isEqualTo(value);
  }

  @Test
  void normalizesToNfc() {
    assertThat(HANGUL_NFD).isNotEqualTo(HANGUL_NFC);

    ConnectionName fromNfd = new ConnectionName(HANGUL_NFD);

    assertThat(fromNfd.value()).isEqualTo(HANGUL_NFC);
    assertThat(fromNfd).isEqualTo(new ConnectionName(HANGUL_NFC));
    assertThat(new ConnectionName("café").value()).isEqualTo("café");
  }

  @Test
  void keyIgnoresCaseAndNormalizationButTheValueKeepsTheCase() {
    ConnectionName upper = new ConnectionName("Prod");
    ConnectionName lower = new ConnectionName("prod");

    assertThat(upper.key()).isEqualTo(lower.key()).isEqualTo("prod");
    assertThat(upper).isNotEqualTo(lower);
    assertThat(upper.value()).isEqualTo("Prod");
    assertThat(new ConnectionName("PROD-" + HANGUL_NFD).key())
        .isEqualTo(new ConnectionName("prod-" + HANGUL_NFC).key());
    assertThat(new ConnectionName("CAFÉ").key()).isEqualTo(new ConnectionName("café").key());
    assertThat(new ConnectionName("Prod").key()).isNotEqualTo(new ConnectionName("Prod2").key());
  }

  @Test
  void keyUsesLocaleRootWhateverTheDefaultLocaleIs() {
    Locale saved = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      // 터키어 규칙이면 'I' 가 점 없는 'ı' 가 된다.
      assertThat(new ConnectionName("TITLE").key()).isEqualTo("title");
      Locale.setDefault(Locale.forLanguageTag("lt-LT"));
      assertThat(new ConnectionName("Ì").key()).isEqualTo("ì");
    } finally {
      Locale.setDefault(saved);
    }
  }

  @Test
  void lengthIsCountedInCodePointsAfterNormalization() {
    assertThat(new ConnectionName("a".repeat(100)).value()).hasSize(100);
    // 서로게이트 쌍 100 개 = 200 char 이지만 100 코드 포인트다.
    String emoji = "😀".repeat(100);
    assertThat(new ConnectionName(emoji).value()).isEqualTo(emoji);
    // NFD 한글 100 음절(200 코드 포인트 이상)은 NFC 로 100 코드 포인트다.
    String nfd = Normalizer.normalize("가".repeat(100), Normalizer.Form.NFD);
    assertThat(nfd.codePointCount(0, nfd.length())).isEqualTo(200);
    assertThat(new ConnectionName(nfd).value()).isEqualTo("가".repeat(100));

    assertRefused("a".repeat(101));
    assertRefused("😀".repeat(101));
    assertRefused(Normalizer.normalize("가".repeat(101), Normalizer.Form.NFD));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "a\u0000b",
        "tab\there",
        "line\nbreak",
        "cr\rreturn",
        "del\u007f",
        "c1\u0085control",
        "c1\u009bcsi",
        "zero​width",
        "joiner‍here",
        "lrm‎mark",
        "rlo‮override",
        "bom﻿here",
        "soft­hyphen",
        "tag󠀁char",
        "lone\uDC00surrogate",
        "lone\uD800",
        " leading",
        "trailing ",
        " ",
        " nbsp",
        "nbsp ",
        "　ideographic",
        "ideographic　",
        " em",
        "em ",
        " line",
        " narrow"
      })
  void refusesWithAFixedMessageNamingTheFieldOnly(String value) {
    assertRefused(value);
  }

  @Test
  void refusesNull() {
    assertRefused(null);
  }

  private static void assertRefused(String value) {
    InvalidConnectionSettingsException e =
        catchThrowableOfType(
            InvalidConnectionSettingsException.class, () -> new ConnectionName(value));
    assertThat(e).as("거부해야 한다: %s", value == null ? null : value.length()).isNotNull();
    assertThat(e.field()).isEqualTo("name");
    assertThat(e.rejectedOption()).isNull();
    assertThat(e.getMessage()).isEqualTo(MESSAGE);
    assertThat(e.clientMessage()).isEqualTo(MESSAGE);
    assertThat(e.getCause()).isNull();
    if (value != null && value.strip().length() > 1) {
      assertThat(e.getMessage()).doesNotContain(value.strip());
    }
  }
}
