package com.queryhub.app.config.secret;

import com.queryhub.adapter.crypto.AesGcmSecretCipher;
import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.application.secret.SecretCipher;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * 기동할 때 읽은 마스터 키 목록 (P1-08c F2, K1): 현재 키 하나와 복호화 전용 이전 키 0 또는 1 개. {@link
 * SecretCipherConfiguration} 이 빈으로 만들고, 암호기 빈은 이 목록으로 만든 {@link AesGcmSecretCipher} 하나다.
 *
 * <p>밖에서는 키 ID 와 이전 키가 있는지만 본다. 기동 때의 재암호화(K1)는 {@link #hasPreviousKey()} 로 돌지 정한다. 키 값은 암호기 안에만 있고
 * 이 객체는 키를 따로 들고 있지 않다. {@link #toString()} 은 키 ID 만 보여 준다. 키 ID 는 비밀이 아니다 (ADR-024 결정 3).
 */
public final class MasterKeyRing {

  private final AesGcmSecretCipher cipher;
  private final String currentKid;
  private final @Nullable String previousKid;

  /**
   * @param current 암호화와 복호화에 쓰는 현재 키
   * @param previous 복호화에만 쓰는 이전 키. {@link MasterKeySource#loadPrevious} 가 현재 키와 다른 것을 확인했다.
   */
  MasterKeyRing(MasterKey current, Optional<MasterKey> previous) {
    Objects.requireNonNull(current, "current");
    Objects.requireNonNull(previous, "previous");
    this.cipher = new AesGcmSecretCipher(current, previous.map(List::of).orElse(List.of()));
    this.currentKid = current.kid();
    this.previousKid = previous.map(MasterKey::kid).orElse(null);
  }

  /** 현재 키의 ID. */
  public String currentKid() {
    return currentKid;
  }

  /** 복호화 전용 이전 키의 ID. 이전 키가 없으면 빈 값. */
  public Optional<String> previousKid() {
    return Optional.ofNullable(previousKid);
  }

  /** 이전 키(QUERYHUB_MASTER_KEY_PREVIOUS 또는 _FILE)가 설정되었는지. */
  public boolean hasPreviousKey() {
    return previousKid != null;
  }

  /** 이 목록의 암호기 (빈 하나가 쓴다). */
  SecretCipher cipher() {
    return cipher;
  }

  @Override
  public String toString() {
    return "MasterKeyRing[current="
        + currentKid
        + ", previous="
        + (previousKid == null ? "none" : previousKid)
        + "]";
  }
}
