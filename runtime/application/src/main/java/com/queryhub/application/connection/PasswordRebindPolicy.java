package com.queryhub.application.connection;

import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.TlsModeOrder;
import java.util.Objects;
import java.util.Optional;

/**
 * 새 비밀번호 없이 접속 정보를 고칠 때 저장된 비밀번호를 어떻게 할지 정한다 (P1-08b F11 (5), 사람의 결정 Q1).
 *
 * <p>저장된 비밀번호는 접속 대상 필드(종류, 호스트, 포트, 데이터베이스 이름, 사용자, 옵션)에 묶여 암호화되어 있다 ({@link
 * ConnectionSecretContexts}). 비교는 다음 순서이고, 앞의 조건이 이긴다.
 *
 * <ol>
 *   <li>{@link Decision#PASSWORD_REQUIRED}: 종류, 호스트, 포트, 사용자 중 하나가 다르다. 호스트는 저장된 문자열 그대로 비교하므로
 *       대소문자나 IPv6 표기만 바뀌어도 다르다. 또는 종류가 같고 TLS 모드가 약해졌다 (Provider 가 정한 {@link TlsModeOrder} 의
 *       {@link TlsModeOrder#strengthOf} 가 작아졌다). 옵션을 지우면 드라이버 기본값으로, 옵션을 더하면 기본값과 비교한다.
 *   <li>{@link Decision#REENCRYPT}: 그 밖의 묶인 필드가 다르다 (데이터베이스 이름, TLS 가 아닌 옵션, 같거나 강한 TLS 모드. 옵션이 없던
 *       것을 명시한 기본값으로 바꾼 것도 여기다). 옛 문맥으로 복호화해 새 문맥으로 암호화한다.
 *   <li>{@link Decision#KEEP}: 묶인 필드가 하나도 다르지 않다 (이름, 접속 제한 시간, 풀 크기, 사용 여부만 바뀌었다). 저장 값을 바이트 그대로
 *       두고 복호화하지 않으므로 지금 키 목록에 없는 키로 암호화한 값도 그대로 남는다.
 * </ol>
 *
 * <p>새 비밀번호가 있으면 이 정책을 쓰지 않는다: 카탈로그가 새 비밀번호를 새 문맥으로 암호화한다. 이 클래스는 값만 비교하고 복호화, 저장, 로그를 하지 않는다.
 */
public final class PasswordRebindPolicy {

  /** 저장된 비밀번호를 어떻게 할지. */
  public enum Decision {
    /** 저장 값을 그대로 둔다. 복호화도 암호화도 하지 않는다. */
    KEEP,
    /** 옛 문맥으로 복호화해 새 문맥으로 다시 암호화한다. */
    REENCRYPT,
    /** 새 비밀번호가 있어야 고칠 수 있다. 아무것도 쓰지 않는다. */
    PASSWORD_REQUIRED
  }

  private PasswordRebindPolicy() {}

  /**
   * 저장된 설정과 새 설정을 비교한다.
   *
   * @param stored 저장된 행에서 다시 만든(검사를 마친) 설정
   * @param requested 고친 뒤의(검사를 마친) 설정
   * @param tlsModeOrder 새 설정의 DB 종류의 TLS 모드 순서. 빈 값이면 그 종류에는 TLS 모드 옵션이 없다. 종류가 다르면 보지 않는다
   * @throws NullPointerException 인자가 null 이면
   * @throws IllegalArgumentException TLS 모드 옵션 값이 순서 목록에 없으면 ({@link TlsModeOrder#strengthOf}). 두
   *     설정이 Provider 의 허용 목록 검사를 통과했다면 일어나지 않는다
   */
  public static Decision decide(
      ConnectionSettings stored,
      ConnectionSettings requested,
      Optional<TlsModeOrder> tlsModeOrder) {
    Objects.requireNonNull(stored, "stored");
    Objects.requireNonNull(requested, "requested");
    Objects.requireNonNull(tlsModeOrder, "tlsModeOrder");
    if (stored.type() != requested.type()
        || !stored.host().equals(requested.host())
        || stored.port() != requested.port()
        || !stored.username().equals(requested.username())) {
      return Decision.PASSWORD_REQUIRED;
    }
    if (tlsModeOrder.isPresent()) {
      TlsModeOrder order = tlsModeOrder.get();
      if (order.strengthOf(requested.options()) < order.strengthOf(stored.options())) {
        return Decision.PASSWORD_REQUIRED;
      }
    }
    if (!stored.databaseName().equals(requested.databaseName())
        || !stored.options().equals(requested.options())) {
      return Decision.REENCRYPT;
    }
    return Decision.KEEP;
  }
}
