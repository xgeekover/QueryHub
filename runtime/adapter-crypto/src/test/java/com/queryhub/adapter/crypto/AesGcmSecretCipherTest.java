package com.queryhub.adapter.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.queryhub.application.secret.SecretCipherException;
import com.queryhub.application.secret.SecretCipherException.Reason;
import com.queryhub.application.secret.SecretContext;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** P1-04 F2, F3, AC5-AC11: AES-256-GCM 비밀 값 암호기. */
class AesGcmSecretCipherTest {

  private static final SecretContext CONTEXT = SecretContext.databaseConnectionPassword("conn-42");

  private static final String KAT_PLAINTEXT = "비밀번호 p@ss-1";

  private static final String KAT_NONCE_HEX = "a0a1a2a3a4a5a6a7a8a9aaab";

  /**
   * 고정 값 검사의 기대 저장 값. 형식 설명(F3)대로 JDK Cipher 를 직접 부르는 별도 프로그램으로 만들었다(이 모듈의 코드를 쓰지 않았다). 키 ID 는
   * openssl 로 따로 계산했다. NOT A SECRET: 테스트 키(TestKeys.KAT_KEY_HEX)의 고정 벡터다.
   */
  private static final String KAT_STORED =
      "qh1.a4f112edae0b1004.oKGio6SlpqeoqaqrDaH4xvVL6Q3qiB9rJwqArQOBaN_-V6w-AsnnL-pgS1uH0m0";

  private static final String STORED_PATTERN = "^qh1[.][0-9a-f]{16}[.][A-Za-z0-9_-]+$";

  private static final String BASE64URL =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

  private final AesGcmSecretCipher cipher = new AesGcmSecretCipher(TestKeys.kat(), List.of());

  @ParameterizedTest
  @ValueSource(strings = {"plain-ascii-Password!1", "한글 비밀번호 😀 ü", ""})
  void roundTrips(String plaintext) {
    String stored = cipher.encrypt(plaintext, CONTEXT);

    assertStoredShape(stored);
    assertThat(cipher.decrypt(stored, CONTEXT)).isEqualTo(plaintext);
  }

  @Test
  void roundTripsTheLongestPlaintext() {
    String ascii = "a".repeat(4096);
    // 1365 자 x 3 바이트 + 1 = 4096 바이트
    String korean = "가".repeat(1365) + "a";
    assertThat(korean.getBytes(StandardCharsets.UTF_8)).hasSize(4096);

    for (String plaintext : List.of(ascii, korean)) {
      String stored = cipher.encrypt(plaintext, CONTEXT);
      assertStoredShape(stored);
      assertThat(Base64.getUrlDecoder().decode(stored.substring(21))).hasSize(12 + 4096 + 16);
      assertThat(cipher.decrypt(stored, CONTEXT)).isEqualTo(plaintext);
    }
  }

  @Test
  void refusesPlaintextLongerThan4096Utf8Bytes() {
    assertReason(() -> cipher.encrypt("a".repeat(4097), CONTEXT), Reason.PLAINTEXT_TOO_LONG);
    // 1366 자 x 3 바이트 = 4098 바이트 (문자 수는 4096 보다 적다)
    assertReason(() -> cipher.encrypt("가".repeat(1366), CONTEXT), Reason.PLAINTEXT_TOO_LONG);
  }

  /** P1-08b AC13 (P104-R1): 짝이 맞지 않는 서로게이트는 두 경로 모두 INVALID_PLAINTEXT 이다. */
  @ParameterizedTest
  @ValueSource(strings = {"pw\uDC00", "pw\uD800", "\uDC00\uD800pw", "p\uD83Dw", "\uDE00"})
  void refusesPlaintextThatIsNotValidUnicodeOnBothPaths(String plaintext) {
    SecretCipherException fromString =
        catchThrowableOfType(SecretCipherException.class, () -> cipher.encrypt(plaintext, CONTEXT));
    char[] chars = plaintext.toCharArray();
    SecretCipherException fromChars =
        catchThrowableOfType(SecretCipherException.class, () -> cipher.encrypt(chars, CONTEXT));

    for (SecretCipherException e : List.of(fromString, fromChars)) {
      assertThat(e).as("SecretCipherException 이어야 한다").isNotNull();
      assertThat(e.reason()).isEqualTo(Reason.INVALID_PLAINTEXT);
      assertThat(e.getMessage()).isEqualTo(Reason.INVALID_PLAINTEXT.message()).doesNotContain("pw");
      assertThat(e.getCause()).isNull();
    }
    assertThat(chars).as("호출한 쪽의 배열은 바꾸지 않는다").containsExactly(plaintext.toCharArray());
  }

  @Test
  void aValidSurrogatePairIsAcceptedOnBothPaths() {
    String emoji = "pw-\uD83D\uDE00";

    assertThat(cipher.decrypt(cipher.encrypt(emoji, CONTEXT), CONTEXT)).isEqualTo(emoji);
    assertThat(cipher.decryptChars(cipher.encrypt(emoji.toCharArray(), CONTEXT), CONTEXT))
        .containsExactly(emoji.toCharArray());
  }

  @Test
  void knownAnswer() {
    AesGcmSecretCipher fixed = fixedNonceCipher();

    assertThat(fixed.encrypt(KAT_PLAINTEXT, CONTEXT)).isEqualTo(KAT_STORED);
    assertThat(cipher.decrypt(KAT_STORED, CONTEXT)).isEqualTo(KAT_PLAINTEXT);
    assertThat(fixed.currentKid()).isEqualTo(TestKeys.KAT_KID);
  }

  /** P1-08b AC13: 같은 nonce 면 char[] 경로와 String 경로가 같은 저장 값을 만든다. 고정 벡터는 그대로다. */
  @Test
  void charArrayPathGivesTheKnownAnswerToo() {
    AesGcmSecretCipher fixed = fixedNonceCipher();
    char[] plaintext = KAT_PLAINTEXT.toCharArray();

    assertThat(fixed.encrypt(plaintext, CONTEXT)).isEqualTo(KAT_STORED);
    assertThat(plaintext).as("호출한 쪽의 배열은 바꾸지 않는다").containsExactly(KAT_PLAINTEXT.toCharArray());
    assertThat(cipher.decryptChars(KAT_STORED, CONTEXT))
        .containsExactly(KAT_PLAINTEXT.toCharArray());
    for (String text :
        List.of("", "plain-ascii-Password!1", "한글 비밀번호 \uD83D\uDE00 ü", "가".repeat(1365) + "a")) {
      assertThat(fixed.encrypt(text.toCharArray(), CONTEXT))
          .as("길이 %d", text.length())
          .isEqualTo(fixed.encrypt(text, CONTEXT));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"plain-ascii-Password!1", "한글 비밀번호 😀 ü", ""})
  void charArrayPathsRoundTripAndMixWithTheStringPaths(String plaintext) {
    String fromChars = cipher.encrypt(plaintext.toCharArray(), CONTEXT);
    String fromString = cipher.encrypt(plaintext, CONTEXT);

    assertStoredShape(fromChars);
    assertThat(cipher.decryptChars(fromChars, CONTEXT)).containsExactly(plaintext.toCharArray());
    assertThat(cipher.decrypt(fromChars, CONTEXT)).isEqualTo(plaintext);
    assertThat(cipher.decryptChars(fromString, CONTEXT)).containsExactly(plaintext.toCharArray());
  }

  @Test
  void decryptCharsReturnsAFreshArrayEveryTime() {
    String stored = cipher.encrypt("fresh-array", CONTEXT);
    char[] first = cipher.decryptChars(stored, CONTEXT);
    Arrays.fill(first, '\0');

    char[] second = cipher.decryptChars(stored, CONTEXT);

    assertThat(second).isNotSameAs(first).containsExactly("fresh-array".toCharArray());
  }

  @Test
  void charArrayPathRefusesPlaintextLongerThan4096Utf8Bytes() {
    assertReason(
        () -> cipher.encrypt("a".repeat(4097).toCharArray(), CONTEXT), Reason.PLAINTEXT_TOO_LONG);
    assertReason(
        () -> cipher.encrypt("가".repeat(1366).toCharArray(), CONTEXT), Reason.PLAINTEXT_TOO_LONG);
    String longest = cipher.encrypt("가".repeat(1365).concat("a").toCharArray(), CONTEXT);
    assertThat(cipher.decryptChars(longest, CONTEXT)).hasSize(1366);
  }

  /** P1-08b AC13: decryptChars 도 문맥, 키 ID, 형식을 decrypt 와 똑같이 확인한다. */
  @Test
  void decryptCharsRefusesLikeDecrypt() {
    String stored = cipher.encrypt("pw".toCharArray(), CONTEXT);

    assertReason(
        () -> cipher.decryptChars(stored, SecretContext.databaseConnectionPassword("conn-43")),
        Reason.AUTHENTICATION_FAILED);
    assertReason(
        () -> cipher.decryptChars(stored, new SecretContext("other.purpose", "conn-42")),
        Reason.AUTHENTICATION_FAILED);
    assertReason(
        () -> new AesGcmSecretCipher(TestKeys.other(), List.of()).decryptChars(stored, CONTEXT),
        Reason.UNKNOWN_KEY);
    assertReason(() -> cipher.decryptChars("not-a-secret", CONTEXT), Reason.MALFORMED);
    assertReason(() -> cipher.decryptChars(null, CONTEXT), Reason.MALFORMED);
    assertReason(
        () -> cipher.decryptChars("qh2" + KAT_STORED.substring(3), CONTEXT),
        Reason.UNSUPPORTED_VERSION);
  }

  /** P1-08b F7: null 인자는 NullPointerException 이다 (SecretCipher Javadoc). */
  @Test
  void nullArgumentsAreNullPointerExceptions() {
    String stored = cipher.encrypt("pw", CONTEXT);

    assertThatThrownBy(() -> cipher.encrypt((String) null, CONTEXT))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> cipher.encrypt((char[]) null, CONTEXT))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> cipher.encrypt("pw", null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> cipher.encrypt("pw".toCharArray(), null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> cipher.decrypt(stored, null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> cipher.decryptChars(stored, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> cipher.reencrypt(stored, null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void everySingleCharacterChangeOfTheBodyIsRefused() {
    int bodyStart = KAT_STORED.lastIndexOf('.') + 1;
    Set<Reason> seen = EnumSet.noneOf(Reason.class);
    int attempts = 0;
    for (int i = bodyStart; i < KAT_STORED.length(); i++) {
      for (char replacement : BASE64URL.toCharArray()) {
        if (replacement == KAT_STORED.charAt(i)) {
          continue;
        }
        String tampered = replaceAt(KAT_STORED, i, replacement);
        seen.add(
            refusedReason(tampered, EnumSet.of(Reason.AUTHENTICATION_FAILED, Reason.MALFORMED)));
        attempts++;
      }
    }
    assertThat(attempts).isEqualTo((KAT_STORED.length() - bodyStart) * 63);
    assertThat(seen).contains(Reason.AUTHENTICATION_FAILED, Reason.MALFORMED);
  }

  @Test
  void everySingleCharacterChangeOfVersionKidOrSeparatorIsRefused() {
    String alphabet = BASE64URL + ".=+/ ";
    int bodyStart = KAT_STORED.lastIndexOf('.') + 1;
    for (int i = 0; i < bodyStart; i++) {
      for (char replacement : alphabet.toCharArray()) {
        if (replacement == KAT_STORED.charAt(i)) {
          continue;
        }
        refusedReason(
            replaceAt(KAT_STORED, i, replacement),
            EnumSet.of(Reason.UNSUPPORTED_VERSION, Reason.MALFORMED, Reason.UNKNOWN_KEY));
      }
    }
    assertReason(
        () -> cipher.decrypt("qh2" + KAT_STORED.substring(3), CONTEXT), Reason.UNSUPPORTED_VERSION);
    assertReason(
        () -> cipher.decrypt(KAT_STORED.replace(".a4f1", ".b4f1"), CONTEXT), Reason.UNKNOWN_KEY);
  }

  @Test
  void changingTheKidToAnotherKeyOfTheRingFailsAuthentication() {
    // 머리말이 AAD 에 들어 있으므로, 키 ID 만 다른 키의 것으로 바꾼 값은 그 키로도 인증되지 않는다.
    AesGcmSecretCipher ring = new AesGcmSecretCipher(TestKeys.kat(), List.of(TestKeys.other()));
    String swapped = KAT_STORED.replace(TestKeys.KAT_KID, TestKeys.other().kid());

    assertReason(() -> ring.decrypt(swapped, CONTEXT), Reason.AUTHENTICATION_FAILED);
  }

  @Test
  void everyTruncationIsRefusedAndShortOnesAreMalformed() {
    int minimumLength = KAT_STORED.lastIndexOf('.') + 1 + 38;
    for (int length = 0; length < KAT_STORED.length(); length++) {
      String truncated = KAT_STORED.substring(0, length);
      if (length < minimumLength) {
        // 머리말 안에서 잘렸거나 본문이 28 바이트보다 짧다.
        assertReason(() -> cipher.decrypt(truncated, CONTEXT), Reason.MALFORMED);
      } else {
        // 본문에는 길이 필드가 없다: 여전히 28 바이트 이상의 정규 base64url 이면 GCM 태그가 거부한다.
        refusedReason(truncated, EnumSet.of(Reason.MALFORMED, Reason.AUTHENTICATION_FAILED));
      }
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"=", "==", " ", "\n", "\r\n", "\t", ".", ".x", "..", "\u0000", "가", "+", "/"})
  void extendedOrPaddedValuesAreMalformed(String suffix) {
    assertReason(() -> cipher.decrypt(KAT_STORED + suffix, CONTEXT), Reason.MALFORMED);
    assertReason(() -> cipher.decrypt(" " + KAT_STORED, CONTEXT), Reason.MALFORMED);
  }

  @Test
  void appendedBase64CharactersAreRefused() {
    for (char extra : BASE64URL.toCharArray()) {
      refusedReason(KAT_STORED + extra, EnumSet.of(Reason.MALFORMED, Reason.AUTHENTICATION_FAILED));
      refusedReason(
          KAT_STORED + extra + extra, EnumSet.of(Reason.MALFORMED, Reason.AUTHENTICATION_FAILED));
    }
  }

  @Test
  void whitespaceInsideAndStandardBase64AreMalformed() {
    int bodyStart = KAT_STORED.lastIndexOf('.') + 1;
    String body = KAT_STORED.substring(bodyStart);
    String header = KAT_STORED.substring(0, bodyStart);
    byte[] payload = Base64.getUrlDecoder().decode(body);

    assertReason(
        () -> cipher.decrypt(header + body.substring(0, 5) + " " + body.substring(5), CONTEXT),
        Reason.MALFORMED);
    assertReason(
        () -> cipher.decrypt(header + body.substring(0, 5) + "\n" + body.substring(5), CONTEXT),
        Reason.MALFORMED);
    String standard = Base64.getEncoder().encodeToString(payload);
    assertThat(standard).as("이 벡터는 표준 base64 의 + / 와 패딩을 쓴다").containsAnyOf("+", "/", "=");
    assertReason(() -> cipher.decrypt(header + standard, CONTEXT), Reason.MALFORMED);
  }

  @Test
  void nonceIsFreshForEveryEncryption() {
    Set<String> nonces = new HashSet<>();
    Set<String> stored = new HashSet<>();
    for (int i = 0; i < 10_000; i++) {
      String value = cipher.encrypt("same plaintext", CONTEXT);
      stored.add(value);
      byte[] payload = Base64.getUrlDecoder().decode(value.substring(value.lastIndexOf('.') + 1));
      nonces.add(HexFormat.of().formatHex(payload, 0, 12));
    }
    assertThat(nonces).hasSize(10_000);
    assertThat(stored).hasSize(10_000);
  }

  @Test
  void aCipherWithoutTheStoredKidRefusesWithUnknownKey() {
    AesGcmSecretCipher otherKeyOnly = new AesGcmSecretCipher(TestKeys.other(), List.of());

    assertReason(() -> otherKeyOnly.decrypt(KAT_STORED, CONTEXT), Reason.UNKNOWN_KEY);
  }

  @Test
  void aDifferentContextFailsAuthentication() {
    String stored = cipher.encrypt("pw", CONTEXT);

    assertReason(
        () -> cipher.decrypt(stored, SecretContext.databaseConnectionPassword("conn-43")),
        Reason.AUTHENTICATION_FAILED);
    assertReason(
        () -> cipher.decrypt(stored, new SecretContext("other.purpose", "conn-42")),
        Reason.AUTHENTICATION_FAILED);
    assertThat(cipher.decrypt(stored, SecretContext.databaseConnectionPassword("conn-42")))
        .isEqualTo("pw");
  }

  @Test
  void rotationDecryptsOldValuesAndReencryptsWithTheCurrentKey() {
    MasterKey a = TestKeys.kat();
    MasterKey b = TestKeys.other();
    AesGcmSecretCipher underA = new AesGcmSecretCipher(a, List.of());
    AesGcmSecretCipher rotated = new AesGcmSecretCipher(b, List.of(a));
    String oldValue = underA.encrypt("rotate-me", CONTEXT);

    assertThat(rotated.decrypt(oldValue, CONTEXT)).isEqualTo("rotate-me");
    assertThat(rotated.needsReencryption(oldValue)).isTrue();

    String newValue = rotated.reencrypt(oldValue, CONTEXT);
    assertThat(newValue).startsWith("qh1." + b.kid() + ".");
    assertThat(rotated.needsReencryption(newValue)).isFalse();
    assertThat(rotated.decrypt(newValue, CONTEXT)).isEqualTo("rotate-me");
    assertThat(rotated.encrypt("fresh", CONTEXT)).startsWith("qh1." + b.kid() + ".");
    assertThat(rotated.currentKid()).isEqualTo(b.kid());
    // 이전 키를 뺀 암호기는 옛 값을 더 이상 풀지 못한다.
    assertReason(
        () -> new AesGcmSecretCipher(b, List.of()).decrypt(oldValue, CONTEXT), Reason.UNKNOWN_KEY);
    // reencrypt 도 문맥을 확인한다.
    assertReason(
        () -> rotated.reencrypt(oldValue, SecretContext.databaseConnectionPassword("x")),
        Reason.AUTHENTICATION_FAILED);
  }

  @Test
  void needsReencryptionRefusesMalformedValues() {
    assertReason(() -> cipher.needsReencryption("not-a-secret"), Reason.MALFORMED);
    assertReason(
        () -> cipher.needsReencryption("qh9" + KAT_STORED.substring(3)),
        Reason.UNSUPPORTED_VERSION);
  }

  // ---- P1-08c: keyId (P108-7) 와 복호화 전용 이전 키 ----

  @Test
  void keyIdReturnsTheKidOfTheKnownAnswerValueWithoutDecrypting() {
    assertThat(cipher.keyId(KAT_STORED)).isEqualTo(TestKeys.KAT_KID);
    // 키 목록에 없는 키 ID 도 돌려준다. UNKNOWN_KEY 는 복호화의 이유다.
    AesGcmSecretCipher otherOnly = new AesGcmSecretCipher(TestKeys.other(), List.of());
    assertThat(otherOnly.keyId(KAT_STORED)).isEqualTo(TestKeys.KAT_KID);
    assertReason(() -> otherOnly.decrypt(KAT_STORED, CONTEXT), Reason.UNKNOWN_KEY);
    // 본문을 바꾼 값도 형식이 맞으면 키 ID 를 읽는다. 인증은 복호화가 한다.
    int index = KAT_STORED.length() - 5;
    String tampered = replaceAt(KAT_STORED, index, KAT_STORED.charAt(index) == 'A' ? 'B' : 'A');
    assertThat(cipher.keyId(tampered)).isEqualTo(TestKeys.KAT_KID);
    assertReason(() -> cipher.decrypt(tampered, CONTEXT), Reason.AUTHENTICATION_FAILED);
  }

  /**
   * AC3: keyId 는 needsReencryption 과 같은 값에서 같은 이유로 실패하고, 같은 값에서 성공한다. 머리말의 모든 한 글자 변경, 모든 잘림, 그리고
   * 따로 고른 값을 본다.
   */
  @Test
  void keyIdRefusesExactlyWhereNeedsReencryptionRefuses() {
    List<String> inputs = new ArrayList<>();
    inputs.addAll(
        Arrays.asList(
            null,
            "",
            "not-a-secret",
            "qh1",
            "qh1.",
            "qh1..",
            "qh2" + KAT_STORED.substring(3),
            "qh9" + KAT_STORED.substring(3),
            "QH1" + KAT_STORED.substring(3),
            KAT_STORED.replace(TestKeys.KAT_KID, TestKeys.KAT_KID.toUpperCase(Locale.ROOT)),
            KAT_STORED + ".x",
            KAT_STORED + "=",
            " " + KAT_STORED,
            "qh1." + TestKeys.KAT_KID + ".AAAA",
            KAT_STORED.replace('-', '+'),
            KAT_STORED,
            KAT_STORED.replace(".a4f1", ".b4f1")));
    String alphabet = BASE64URL + ".=+/ ";
    int bodyStart = KAT_STORED.lastIndexOf('.') + 1;
    for (int i = 0; i < bodyStart; i++) {
      for (char replacement : alphabet.toCharArray()) {
        if (replacement != KAT_STORED.charAt(i)) {
          inputs.add(replaceAt(KAT_STORED, i, replacement));
        }
      }
    }
    for (int length = 0; length < KAT_STORED.length(); length++) {
      inputs.add(KAT_STORED.substring(0, length));
    }

    Set<Reason> seen = EnumSet.noneOf(Reason.class);
    int accepted = 0;
    for (String stored : inputs) {
      Optional<Reason> fromKeyId = reasonOf(() -> cipher.keyId(stored));
      Optional<Reason> fromNeeds = reasonOf(() -> cipher.needsReencryption(stored));
      assertThat(fromKeyId).as("%s", stored).isEqualTo(fromNeeds);
      if (fromKeyId.isPresent()) {
        assertThat(fromKeyId.get()).isIn(Reason.MALFORMED, Reason.UNSUPPORTED_VERSION);
        seen.add(fromKeyId.get());
      } else {
        accepted++;
        String kid = cipher.keyId(stored);
        assertThat(kid).matches("[0-9a-f]{16}");
        assertThat(stored).startsWith("qh1." + kid + ".");
        assertThat(cipher.needsReencryption(stored)).isEqualTo(!kid.equals(TestKeys.KAT_KID));
      }
    }
    assertThat(seen).containsExactlyInAnyOrder(Reason.MALFORMED, Reason.UNSUPPORTED_VERSION);
    assertThat(accepted).as("키 ID 만 다른 16진수로 바꾼 값은 형식이 맞다").isGreaterThan(2);
  }

  /**
   * AC3, AC12 (암호기 부분): 이전 키 P 로 봉인한 값은 AesGcmSecretCipher(현재 N, 복호화 전용 [P]) 로 풀린다. 새 값은 언제나 N 이다.
   */
  @Test
  void aValueSealedUnderThePreviousKeyDecryptsWithTheDecryptOnlyRing() {
    MasterKey current = TestKeys.kat();
    MasterKey previous = TestKeys.other();
    String underPrevious =
        new AesGcmSecretCipher(previous, List.of()).encrypt("previous-pw", CONTEXT);
    AesGcmSecretCipher ring = new AesGcmSecretCipher(current, List.of(previous));

    assertThat(ring.keyId(underPrevious)).isEqualTo(previous.kid());
    assertThat(ring.needsReencryption(underPrevious)).isTrue();
    assertThat(ring.decrypt(underPrevious, CONTEXT)).isEqualTo("previous-pw");
    assertThat(ring.decryptChars(underPrevious, CONTEXT))
        .containsExactly("previous-pw".toCharArray());
    assertReason(
        () -> ring.decrypt(underPrevious, SecretContext.databaseConnectionPassword("conn-43")),
        Reason.AUTHENTICATION_FAILED);

    // 이전 키는 복호화에만 쓴다: 새 값과 다시 암호화한 값은 현재 키 N 이다.
    String fresh = ring.encrypt("fresh", CONTEXT);
    String reencrypted = ring.reencrypt(underPrevious, CONTEXT);
    for (String value : List.of(fresh, reencrypted)) {
      assertThat(ring.keyId(value)).isEqualTo(current.kid());
      assertThat(ring.needsReencryption(value)).isFalse();
    }
    assertThat(ring.decrypt(reencrypted, CONTEXT)).isEqualTo("previous-pw");
    assertReason(
        () -> new AesGcmSecretCipher(previous, List.of()).decrypt(fresh, CONTEXT),
        Reason.UNKNOWN_KEY);
    // 이전 키가 없으면 P 의 값은 풀리지 않는다.
    assertReason(
        () -> new AesGcmSecretCipher(current, List.of()).decrypt(underPrevious, CONTEXT),
        Reason.UNKNOWN_KEY);
    assertThat(ring.currentKid()).isEqualTo(current.kid());
  }

  /** AC3, AC12 (암호기 부분): 현재 키도 이전 키도 아닌 세 번째 키 ID 의 값은 UNKNOWN_KEY 다. 키를 차례로 시험하지 않는다. */
  @Test
  void aValueUnderAThirdKidIsUnknownKeyForTheRing() {
    MasterKey current = TestKeys.kat();
    MasterKey previous = TestKeys.other();
    MasterKey third = TestKeys.third();
    assertThat(Set.of(current.kid(), previous.kid(), third.kid())).hasSize(3);
    String underThird = new AesGcmSecretCipher(third, List.of()).encrypt("third-pw", CONTEXT);
    AesGcmSecretCipher ring = new AesGcmSecretCipher(current, List.of(previous));

    assertThat(ring.keyId(underThird)).isEqualTo(third.kid());
    assertThat(ring.needsReencryption(underThird)).isTrue();
    assertReason(() -> ring.decrypt(underThird, CONTEXT), Reason.UNKNOWN_KEY);
    assertReason(() -> ring.decryptChars(underThird, CONTEXT), Reason.UNKNOWN_KEY);
    assertReason(() -> ring.reencrypt(underThird, CONTEXT), Reason.UNKNOWN_KEY);
    // 머리말의 키 ID 만 이전 키로 바꾼 값은 이전 키로도 인증되지 않는다 (AAD).
    String relabelled = underThird.replace(third.kid(), previous.kid());
    assertReason(() -> ring.decrypt(relabelled, CONTEXT), Reason.AUTHENTICATION_FAILED);
  }

  @Test
  void duplicateKidsInTheRingAreRefused() {
    assertThatThrownBy(() -> new AesGcmSecretCipher(TestKeys.kat(), List.of(TestKeys.kat())))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(TestKeys.KAT_KID);
    assertThatThrownBy(
            () ->
                new AesGcmSecretCipher(TestKeys.kat(), List.of(TestKeys.other(), TestKeys.other())))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void toStringAndMessagesContainNoKeyPlaintextOrStoredValue() {
    AesGcmSecretCipher ring = new AesGcmSecretCipher(TestKeys.kat(), List.of(TestKeys.other()));
    String plaintext = "leak-check-plaintext-7f3a";
    String stored = ring.encrypt(plaintext, CONTEXT);
    List<String> texts = new ArrayList<>();
    texts.add(ring.toString());
    texts.add(TestKeys.kat().toString());
    texts.add(
        catchThrowableOfType(
                SecretCipherException.class,
                () -> ring.decrypt(stored, SecretContext.databaseConnectionPassword("x")))
            .toString());
    texts.add(
        catchThrowableOfType(
                SecretCipherException.class,
                () -> ring.decrypt(stored.substring(0, stored.length() - 3), CONTEXT))
            .toString());
    texts.add(
        catchThrowableOfType(
                SecretCipherException.class, () -> ring.encrypt(plaintext.repeat(200), CONTEXT))
            .toString());
    texts.add(
        catchThrowableOfType(
                SecretCipherException.class,
                () -> ring.decryptChars(stored, SecretContext.databaseConnectionPassword("x")))
            .toString());
    texts.add(
        catchThrowableOfType(
                SecretCipherException.class,
                () -> ring.encrypt((plaintext + "\uDC00").toCharArray(), CONTEXT))
            .toString());
    texts.add(
        catchThrowableOfType(
                SecretCipherException.class, () -> ring.encrypt(plaintext + "\uD800", CONTEXT))
            .toString());
    texts.add(
        catchThrowableOfType(
                IllegalArgumentException.class,
                () -> new AesGcmSecretCipher(TestKeys.kat(), List.of(TestKeys.kat())))
            .getMessage());

    assertThat(ring.toString())
        .isEqualTo(
            "AesGcmSecretCipher[current="
                + TestKeys.KAT_KID
                + ", decryptOnly=["
                + TestKeys.other().kid()
                + "]]");
    String body = stored.substring(stored.lastIndexOf('.') + 1);
    for (String text : texts) {
      MasterKeyTest.assertNoKeyHex(text, TestKeys.KAT_KEY_HEX);
      MasterKeyTest.assertNoKeyHex(text, TestKeys.OTHER_KEY_HEX);
      assertThat(text).doesNotContain(plaintext).doesNotContain(body).doesNotContain(stored);
    }
  }

  @Test
  void isSafeToUseFromManyThreads() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Callable<Boolean>> jobs = new ArrayList<>();
      for (int t = 0; t < 8; t++) {
        int thread = t;
        jobs.add(
            () -> {
              for (int i = 0; i < 300; i++) {
                String plaintext = "pw-" + thread + "-" + i;
                SecretContext context = SecretContext.databaseConnectionPassword("c" + thread);
                if (!cipher
                    .decrypt(cipher.encrypt(plaintext, context), context)
                    .equals(plaintext)) {
                  return false;
                }
              }
              return true;
            });
      }
      for (Future<Boolean> result : pool.invokeAll(jobs, 60, TimeUnit.SECONDS)) {
        assertThat(result.get()).isTrue();
      }
    } finally {
      pool.shutdownNow();
    }
  }

  private static AesGcmSecretCipher fixedNonceCipher() {
    return new AesGcmSecretCipher(
        TestKeys.kat(),
        List.of(),
        nonce -> System.arraycopy(HexFormat.of().parseHex(KAT_NONCE_HEX), 0, nonce, 0, 12));
  }

  private Reason refusedReason(String stored, Set<Reason> allowed) {
    return refusedReason(cipher, stored, allowed);
  }

  private static Reason refusedReason(
      AesGcmSecretCipher cipher, String stored, Set<Reason> allowed) {
    SecretCipherException e =
        catchThrowableOfType(SecretCipherException.class, () -> cipher.decrypt(stored, CONTEXT));
    assertThat(e).as("평문을 돌려주면 안 된다: %s", stored).isNotNull();
    assertThat(allowed).as("%s", stored).contains(e.reason());
    assertThat(e.getMessage()).isEqualTo(e.reason().message());
    return e.reason();
  }

  /** 호출이 던진 SecretCipherException 의 이유. 던지지 않으면 빈 값. */
  private static Optional<Reason> reasonOf(ThrowingCallable call) {
    SecretCipherException e = catchThrowableOfType(SecretCipherException.class, call);
    if (e == null) {
      return Optional.empty();
    }
    assertThat(e.getMessage()).isEqualTo(e.reason().message());
    return Optional.of(e.reason());
  }

  private static void assertReason(ThrowingCallable call, Reason reason) {
    SecretCipherException e = catchThrowableOfType(SecretCipherException.class, call);
    assertThat(e).as("SecretCipherException 이어야 한다").isNotNull();
    assertThat(e.reason()).isEqualTo(reason);
    assertThat(e.getMessage()).isEqualTo(reason.message());
  }

  private static void assertStoredShape(String stored) {
    assertThat(stored).matches(STORED_PATTERN).startsWith("qh1." + TestKeys.KAT_KID + ".");
    byte[] payload = Base64.getUrlDecoder().decode(stored.substring(stored.lastIndexOf('.') + 1));
    assertThat(payload.length).isGreaterThanOrEqualTo(28);
  }

  private static String replaceAt(String text, int index, char replacement) {
    return text.substring(0, index) + replacement + text.substring(index + 1);
  }
}
