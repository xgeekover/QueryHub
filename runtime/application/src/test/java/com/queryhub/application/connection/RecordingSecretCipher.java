package com.queryhub.application.connection;

import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.secret.SecretCipherException;
import com.queryhub.application.secret.SecretCipherException.Reason;
import com.queryhub.application.secret.SecretContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 호출을 기록하는 {@link SecretCipher} (테스트용, 진짜 암호는 없다). 저장 값은 {@code qh1.<kid>.<무작위 토큰>} 이고 평문과 문맥은 이 객체
 * 안의 표에만 있다. 복호화 규칙은 진짜 암호기와 같다: 형식이 틀리면 MALFORMED, 다른 버전은 UNSUPPORTED_VERSION, 키 목록에 없는 키는
 * UNKNOWN_KEY, 표에 없는 값(변조)이나 다른 문맥은 AUTHENTICATION_FAILED. 키 목록은 현재 키 {@link #CURRENT_KID} 와 복호화 전용
 * 이전 키 {@link #PREVIOUS_KID} 다 (P1-08c). {@link #keyId} 와 {@link #needsReencryption} 은 형식만 보고 같은
 * 값에서 같은 이유로 실패한다.
 *
 * <p>char[] 경로만 기록한다: 암호화에 받은 배열과 복호화로 돌려준 배열을 참조 그대로 남기므로, 테스트가 호출 뒤 그 배열이 0 으로 덮였는지 볼 수 있다.
 * String 경로(encrypt(String), decrypt, reencrypt)는 수만 센다. 카탈로그는 그 경로를 쓰지 않아야 한다.
 *
 * <p>조회 유스케이스 시험(application.query, P1-12b)도 쓰므로 그 시험이 부르는 것만 public 이다.
 */
public final class RecordingSecretCipher implements SecretCipher {

  static final String CURRENT_KID = "00000000000000c1";

  /** 복호화 전용 이전 키 (QUERYHUB_MASTER_KEY_PREVIOUS 를 흉내 낸다, P1-08c). 암호화에는 쓰지 않는다. */
  static final String PREVIOUS_KID = "00000000000000b7";

  /** 키 목록에 없는 키 (다른 마스터 키로 만든 값을 흉내 낸다). */
  static final String UNKNOWN_KID = "00000000000000f9";

  private record Sealed(String kid, SecretContext context, char[] plaintext) {}

  private final Map<String, Sealed> sealed = new HashMap<>();
  private final Set<String> knownKids = new HashSet<>(Set.of(CURRENT_KID, PREVIOUS_KID));
  private final List<SecretContext> encryptContexts = new ArrayList<>();
  private final List<char[]> encryptInputs = new ArrayList<>();
  private final List<SecretContext> decryptContexts = new ArrayList<>();
  private final List<char[]> decryptOutputs = new ArrayList<>();
  private final List<String> produced = new ArrayList<>();
  private final Consumer<String> events;
  private int stringPathCalls;
  private int needsReencryptionCalls;
  private int keyIdCalls;
  private Reason failEncrypt;
  private Reason failDecrypt;

  public RecordingSecretCipher(Consumer<String> events) {
    this.events = Objects.requireNonNull(events, "events");
  }

  @Override
  public String encrypt(char[] plaintext, SecretContext context) {
    Objects.requireNonNull(plaintext, "plaintext");
    Objects.requireNonNull(context, "context");
    events.accept("cipher.encrypt");
    encryptContexts.add(context);
    encryptInputs.add(plaintext);
    if (failEncrypt != null) {
      Reason reason = failEncrypt;
      failEncrypt = null;
      throw new SecretCipherException(reason);
    }
    return seal(CURRENT_KID, plaintext, context);
  }

  @Override
  public char[] decryptChars(String stored, SecretContext context) {
    Objects.requireNonNull(context, "context");
    events.accept("cipher.decryptChars");
    decryptContexts.add(context);
    if (failDecrypt != null) {
      Reason reason = failDecrypt;
      failDecrypt = null;
      throw new SecretCipherException(reason);
    }
    Sealed entry = open(stored, context);
    char[] out = entry.plaintext().clone();
    decryptOutputs.add(out);
    return out;
  }

  @Override
  public boolean needsReencryption(String stored) {
    needsReencryptionCalls++;
    return !kidOf(stored).equals(CURRENT_KID);
  }

  @Override
  public String keyId(String stored) {
    keyIdCalls++;
    return kidOf(stored);
  }

  @Override
  public String encrypt(String plaintext, SecretContext context) {
    stringPathCalls++;
    return seal(CURRENT_KID, plaintext.toCharArray(), context);
  }

  @Override
  public String decrypt(String stored, SecretContext context) {
    stringPathCalls++;
    return new String(open(stored, context).plaintext());
  }

  @Override
  public String reencrypt(String stored, SecretContext context) {
    stringPathCalls++;
    return seal(CURRENT_KID, open(stored, context).plaintext(), context);
  }

  // ---- 테스트 도우미 ----

  /** 이 키 ID 로 만든 저장 값 (호출 기록에 남지 않는다). 키 목록에 없는 키 ID 도 된다. */
  String seal(String kid, char[] plaintext, SecretContext context) {
    String stored = "qh1." + kid + "." + UUID.randomUUID().toString().replace("-", "");
    sealed.put(stored, new Sealed(kid, context, plaintext.clone()));
    produced.add(stored);
    return stored;
  }

  /** 저장 값의 평문 (검증용). */
  String plaintextOf(String stored) {
    return new String(Objects.requireNonNull(sealed.get(stored), "sealed").plaintext());
  }

  /** 저장 값을 만들 때 쓴 문맥 (검증용). */
  SecretContext contextOf(String stored) {
    return Objects.requireNonNull(sealed.get(stored), "sealed").context();
  }

  /** 복호화 전용 이전 키를 키 목록에서 뺀다 (키 교체를 마치고 QUERYHUB_MASTER_KEY_PREVIOUS 를 지운 런타임을 흉내 낸다). */
  void forgetPreviousKey() {
    knownKids.remove(PREVIOUS_KID);
  }

  /** 다음 encrypt(char[]) 하나를 이 이유로 실패시킨다. */
  void failNextEncrypt(Reason reason) {
    failEncrypt = reason;
  }

  /** 다음 decryptChars 하나를 이 이유로 실패시킨다. */
  void failNextDecrypt(Reason reason) {
    failDecrypt = reason;
  }

  List<SecretContext> encryptContexts() {
    return List.copyOf(encryptContexts);
  }

  public List<SecretContext> decryptContexts() {
    return List.copyOf(decryptContexts);
  }

  /** encrypt(char[]) 가 받은 모든 배열 (참조 그대로, 비우지 않는다). */
  List<char[]> encryptInputs() {
    return List.copyOf(encryptInputs);
  }

  /** decryptChars 가 돌려준 모든 배열 (참조 그대로, 비우지 않는다). */
  public List<char[]> decryptOutputs() {
    return List.copyOf(decryptOutputs);
  }

  /** 이 객체가 만든 모든 저장 값. */
  List<String> produced() {
    return List.copyOf(produced);
  }

  public int stringPathCalls() {
    return stringPathCalls;
  }

  int needsReencryptionCalls() {
    return needsReencryptionCalls;
  }

  int keyIdCalls() {
    return keyIdCalls;
  }

  /** 호출 기록(문맥, needsReencryption 과 keyId 수)을 비운다. 배열 기록은 남긴다: 테스트 끝의 0 덮기 검사가 모든 배열을 본다. */
  void clearCalls() {
    encryptContexts.clear();
    decryptContexts.clear();
    needsReencryptionCalls = 0;
    keyIdCalls = 0;
  }

  private Sealed open(String stored, SecretContext context) {
    String kid = kidOf(stored);
    if (!knownKids.contains(kid)) {
      throw new SecretCipherException(Reason.UNKNOWN_KEY);
    }
    Sealed entry = sealed.get(stored);
    if (entry == null || !entry.context().equals(context)) {
      throw new SecretCipherException(Reason.AUTHENTICATION_FAILED);
    }
    return entry;
  }

  private static String kidOf(String stored) {
    if (stored == null) {
      throw new SecretCipherException(Reason.MALFORMED);
    }
    String[] parts = stored.split("\\.", -1);
    if (parts.length != 3) {
      throw new SecretCipherException(Reason.MALFORMED);
    }
    if (!parts[0].equals("qh1")) {
      throw new SecretCipherException(
          parts[0].matches("qh[0-9]{1,9}") ? Reason.UNSUPPORTED_VERSION : Reason.MALFORMED);
    }
    if (!parts[1].matches("[0-9a-f]{16}")) {
      throw new SecretCipherException(Reason.MALFORMED);
    }
    return parts[1];
  }
}
