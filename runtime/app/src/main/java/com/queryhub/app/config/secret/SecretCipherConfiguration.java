package com.queryhub.app.config.secret;

import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.application.secret.SecretCipher;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

/**
 * 비밀 값 암호기 조립 (P1-04, P1-08c, ADR-023, ADR-024). desktop 과 server 두 프로파일 모두 마스터 키가 있어야 한다.
 *
 * <p>두 빈은 지연 초기화(spring.main.lazy-initialization)를 켜도 바로 만든다({@code @Lazy(false)}). 그래서 키나 이전 키 설정이
 * 없거나 틀리면 웹 서버가 포트를 열기 전에 기동이 멈춘다. 로그에는 키 ID 만 남기고 키는 남기지 않는다.
 *
 * <p>키 목록({@link MasterKeyRing})은 현재 키와 복호화 전용 이전 키 0 또는 1 개다. 이전 키는 {@link
 * MasterKeySource#loadPrevious} 가 읽는다(QUERYHUB_MASTER_KEY_PREVIOUS 또는 _FILE, 키 교체 동안만). 이전 키로 암호화한
 * 접속 비밀번호는 복호화되고, 현재 키도 이전 키도 아닌 키 ID 의 값은 그대로 PASSWORD_KEY_UNKNOWN 이다. 기동할 때 저장 값의 키 ID 별 수는
 * {@code com.queryhub.app.config.connection.StoredPasswordKeyReport} 가 로그 한 줄로 알린다.
 */
@Configuration(proxyBeanMethods = false)
public class SecretCipherConfiguration {

  private static final Logger log = LoggerFactory.getLogger(SecretCipherConfiguration.class);

  /** 현재 키와 이전 키를 읽어 키 목록을 만들고, 키 ID 를 INFO 한 줄로 남긴다. 이전 키가 있는지는 이 빈으로 안다 (K1). */
  @Bean
  @Lazy(false)
  public MasterKeyRing masterKeyRing(Environment environment) {
    MasterKey current = MasterKeySource.load(environment);
    Optional<MasterKey> previous = MasterKeySource.loadPrevious(environment, current);
    MasterKeyRing ring = new MasterKeyRing(current, previous);
    if (previous.isPresent()) {
      log.info(
          "마스터 키를 읽었다 (키 ID {}, 복호화 전용 이전 키 ID {}).",
          ring.currentKid(),
          ring.previousKid().orElseThrow());
    } else {
      log.info("마스터 키를 읽었다 (키 ID {}).", ring.currentKid());
    }
    return ring;
  }

  @Bean
  @Lazy(false)
  public SecretCipher secretCipher(MasterKeyRing masterKeyRing) {
    return masterKeyRing.cipher();
  }
}
