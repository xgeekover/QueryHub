package com.queryhub.application.secret;

/**
 * 비밀 값(업무 DB 비밀번호 등)을 저장용 문자열로 암호화하고 되돌리는 포트 (P1-04, ADR-024).
 *
 * <p>구현은 adapter-crypto 에 있고 app 이 빈으로 조립한다. 저장 형식은 구현이 정하는 버전 붙은 ASCII 문자열이며, 암호화할 때 쓴 마스터 키의 키 ID
 * 를 담는다. 같은 평문과 문맥이라도 암호화할 때마다 다른 값이 나온다. 형식을 아는 것은 구현뿐이다: 호출한 쪽은 저장 값을 직접 나누지 않고 키 ID 도 {@link
 * #keyId} 로 읽는다 (P108-7).
 *
 * <p>평문은 String 으로도 char[] 로도 넘길 수 있다. 두 경로는 같은 평문을 같은 바이트(UTF-8)로 바꾸므로, nonce 가 같으면 같은 저장 값이 나온다.
 * 비밀번호처럼 오래 메모리에 남기지 않을 값은 char[] 경로({@link #encrypt(char[], SecretContext)}, {@link
 * #decryptChars})를 쓴다. 구현은 자기가 만든 중간 바이트·문자 버퍼를 다 쓰면 0 으로 덮는다. 이것은 최선의 노력이다: JDK 의 Cipher 와
 * CharsetEncoder/Decoder 안에 남는 사본, String 경로의 String 은 지울 수 없다.
 *
 * <p>던지는 예외는 다음이 전부다.
 *
 * <ul>
 *   <li>{@link SecretCipherException}: 값 때문에 암호화하거나 복호화할 수 없다. 이유는 {@link
 *       SecretCipherException.Reason} 이고, 메시지에는 키, 평문, 저장 값이 들어 있지 않다. 저장 값이 null 이면 {@link
 *       SecretCipherException.Reason#MALFORMED} 이다.
 *   <li>{@link NullPointerException}: 평문(String 또는 char[])이나 문맥이 null 이면. 호출한 쪽의 프로그램 오류다.
 *   <li>{@link IllegalStateException}: JDK 에 AES-GCM 이 없거나 키를 받지 않으면 (실행 환경의 문제). 메시지에 값은 없다.
 * </ul>
 *
 * <p>구현은 여러 스레드에서 함께 써도 된다.
 */
public interface SecretCipher {

  /**
   * 현재 마스터 키로 평문을 암호화한다.
   *
   * @param plaintext 0-4096 바이트(UTF-8)의 평문
   * @param context 값이 속한 곳. 복호화할 때 같은 문맥을 넘겨야 한다.
   * @return 저장용 문자열
   * @throws SecretCipherException 평문이 너무 길면 {@link
   *     SecretCipherException.Reason#PLAINTEXT_TOO_LONG}, 짝이 맞지 않는 서로게이트가 있으면 {@link
   *     SecretCipherException.Reason#INVALID_PLAINTEXT}
   * @throws NullPointerException plaintext 나 context 가 null 이면
   * @throws IllegalStateException JDK 에 AES-GCM 이 없으면
   */
  String encrypt(String plaintext, SecretContext context);

  /**
   * 현재 마스터 키로 char[] 평문을 암호화한다. 같은 평문의 {@link #encrypt(String, SecretContext)} 와 같은 바이트를 암호화한다.
   *
   * <p>받은 배열은 읽기만 하고 바꾸지 않는다. 그 배열을 지우는 것은 호출한 쪽의 몫이다. 구현은 평문을 바꾼 중간 버퍼를 0 으로 덮는다.
   *
   * @param plaintext 0-4096 바이트(UTF-8)의 평문
   * @param context 값이 속한 곳. 복호화할 때 같은 문맥을 넘겨야 한다.
   * @return 저장용 문자열
   * @throws SecretCipherException 평문이 너무 길면 {@link
   *     SecretCipherException.Reason#PLAINTEXT_TOO_LONG}, 짝이 맞지 않는 서로게이트가 있으면 {@link
   *     SecretCipherException.Reason#INVALID_PLAINTEXT}
   * @throws NullPointerException plaintext 나 context 가 null 이면
   * @throws IllegalStateException JDK 에 AES-GCM 이 없으면
   */
  String encrypt(char[] plaintext, SecretContext context);

  /**
   * 저장 값을 복호화한다. 키 목록(현재 키와 복호화 전용 이전 키)에 있는 키 ID 만 받는다.
   *
   * @throws SecretCipherException 형식, 버전, 키 ID 가 맞지 않거나 인증(변조, 다른 문맥)에 실패하면 ({@link
   *     SecretCipherException.Reason#MALFORMED}, {@link
   *     SecretCipherException.Reason#UNSUPPORTED_VERSION}, {@link
   *     SecretCipherException.Reason#UNKNOWN_KEY}, {@link
   *     SecretCipherException.Reason#AUTHENTICATION_FAILED})
   * @throws NullPointerException context 가 null 이면
   * @throws IllegalStateException JDK 에 AES-GCM 이 없으면
   */
  String decrypt(String stored, SecretContext context);

  /**
   * 저장 값을 복호화해 새 char[] 로 돌려준다. 받은 쪽이 다 쓰고 0 으로 덮는다. 구현은 자기 중간 버퍼를 0 으로 덮는다.
   *
   * @return 부를 때마다 새로 만든 배열
   * @throws SecretCipherException {@link #decrypt} 와 같은 경우
   * @throws NullPointerException context 가 null 이면
   * @throws IllegalStateException JDK 에 AES-GCM 이 없으면
   */
  char[] decryptChars(String stored, SecretContext context);

  /**
   * 저장 값이 현재 마스터 키가 아닌 키로 암호화되었는지. 키 ID 만 보므로 복호화하지 않는다.
   *
   * @throws SecretCipherException 형식이나 버전이 맞지 않으면
   */
  boolean needsReencryption(String stored);

  /**
   * 저장 값을 암호화한 마스터 키의 ID (P108-7). 형식만 읽고 복호화하지 않는다. 키 ID 가 키 목록(현재 키와 복호화 전용 이전 키)에 있는지는 보지 않으므로
   * 목록에 없는 키 ID 도 돌려준다. 키 ID 는 비밀이 아니다 (ADR-024 결정 3).
   *
   * @return 키 ID
   * @throws SecretCipherException {@link #needsReencryption} 과 같은 값에서 같은 이유로: 형식이 맞지 않으면 {@link
   *     SecretCipherException.Reason#MALFORMED}, 다른 버전이면 {@link
   *     SecretCipherException.Reason#UNSUPPORTED_VERSION}
   */
  String keyId(String stored);

  /**
   * 저장 값을 복호화해 현재 마스터 키로 다시 암호화한다 (키 교체).
   *
   * @throws SecretCipherException {@link #decrypt} 와 같은 경우
   * @throws NullPointerException context 가 null 이면
   * @throws IllegalStateException JDK 에 AES-GCM 이 없으면
   */
  String reencrypt(String stored, SecretContext context);
}
