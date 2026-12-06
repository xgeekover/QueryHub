package com.queryhub.app.config.secret;

import com.queryhub.adapter.crypto.AesGcmSecretCipher;
import com.queryhub.adapter.crypto.MasterKey;
import com.queryhub.application.secret.SecretCipher;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

/**
 * 비밀 값 암호기 조립 (P1-04, ADR-023, ADR-024). desktop 과 server 두 프로파일 모두 마스터 키가 있어야 한다.
 *
 * <p>빈은 지연 초기화(spring.main.lazy-initialization)를 켜도 바로 만든다({@code @Lazy(false)}). 그래서 키가 없거나 틀리면 웹
 * 서버가 포트를 열기 전에 기동이 멈춘다. 로그에는 키 ID 만 남기고 키는 남기지 않는다.
 *
 * <p>이전 키(복호화 전용) 입력은 아직 없다: 암호기는 이전 키 없이({@code List.of()}) 만든다 (P1-08b Q2). 입력은 BACKLOG P104-4 가
 * 맡는다 (Phase 1 마무리 전). 그때까지 다른 키로 암호화한 접속 비밀번호는 복호화되지 않아 PASSWORD_KEY_UNKNOWN 이고, 비밀번호를 다시 입력해 저장해야
 * 한다. 기동할 때 그런 행의 수와 키 ID 는 {@code com.queryhub.app.config.connection.StoredPasswordKeyReport} 가 로그
 * 한 줄로 알린다.
 */
@Configuration(proxyBeanMethods = false)
public class SecretCipherConfiguration {

  private static final Logger log = LoggerFactory.getLogger(SecretCipherConfiguration.class);

  @Bean
  @Lazy(false)
  public SecretCipher secretCipher(Environment environment) {
    MasterKey key = MasterKeySource.load(environment);
    log.info("마스터 키를 읽었다 (키 ID {}).", key.kid());
    return new AesGcmSecretCipher(key, List.of());
  }
}
