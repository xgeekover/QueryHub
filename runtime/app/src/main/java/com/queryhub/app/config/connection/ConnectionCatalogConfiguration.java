package com.queryhub.app.config.connection;

import com.queryhub.adapter.metadata.connection.JdbcConnectionRepository;
import com.queryhub.adapter.metadata.sqldefinition.JdbcSqlDefinitionRepository;
import com.queryhub.adapter.metadata.store.OpenedMetadataStore;
import com.queryhub.app.config.metadata.MetadataDatabaseAutoConfiguration;
import com.queryhub.app.config.secret.MasterKeyRing;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionPools;
import com.queryhub.application.connection.ConnectionRepository;
import com.queryhub.application.connection.TestConnectionUseCase;
import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.query.RunReadOnlyQueryUseCase;
import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.application.sqldefinition.SqlDefinitionCatalog;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.boot.transaction.autoconfigure.TransactionManagerCustomizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 업무 DB 접속 정보 저장 조립 (P1-08b F4-F11, ADR-028): 저장소 어댑터, Metadata 저장소 풀의 트랜잭션 관리자, 접속 정보 유스케이스, 기동할
 * 때의 저장된 비밀번호 키 보고, 저장된 접속 정보로 하는 읽기 전용 조회 유스케이스 (P1-12b F12), SQL 정의의 저장소와 유스케이스 (P2-06b).
 *
 * <ul>
 *   <li>트랜잭션 관리자는 앱에 하나뿐이다: {@link JdbcConnectionRepository#transactionManager} 가 만드는 관리자다.
 *       sqlite-jdbc 3.53.4.0 은 BEGIN IMMEDIATE 가 실패하면(busy_timeout 뒤 SQLITE_BUSY) 연결의 autocommit
 *       표시를 꺼 둔 채 남기므로, Boot 가 만드는 보통의 JdbcTransactionManager 를 이 풀에 쓰면 그 연결의 다음 트랜잭션이 BEGIN 없이
 *       문장마다 커밋된다. 이 빈이 있으면 Boot 의 DataSourceTransactionManagerAutoConfiguration 은
 *       물러나고({@code @ConditionalOnMissingBean(TransactionManager)}), Boot 가 만드는 TransactionTemplate
 *       과 나중의 {@code @Transactional} 도 이 관리자를 쓴다. Boot 의
 *       TransactionManagerCustomizers(spring.transaction.* 설정)는 Boot 의 관리자처럼 적용한다. 이 관리자의 연결은 커밋이
 *       실패하면 롤백한다(P2-06b): 커밋할 때의 외래 키 검사가 실패하면 트랜잭션과 쓰기 잠금이 풀 연결에 남기 때문이다.
 *   <li>저장소의 TransactionTemplate 은 위 관리자로 만든다. JdbcClient 는 Boot 가 같은 DataSource 로 만든 것이다.
 *   <li>유스케이스는 기존 빈을 쓴다: 암호기(SecretCipherConfiguration), Provider 등록부와 업무 DB
 *       풀(DatabaseProviderConfiguration).
 *   <li>조회 유스케이스({@link RunReadOnlyQueryUseCase}, P1-12b F12)는 이 구성의 카탈로그와
 *       DatabaseProviderConfiguration 의 SQL 검사기({@link SqlInspector}, P2-05), 조회 실행기({@link
 *       QueryExecutor})로 만든다. 카탈로그가 필요해서 여기에 있다 (Metadata 저장소가 없으면 빠진다). 내부 전용이다: HTTP 엔드포인트가 없다
 *       (사람의 결정 Q1 「내부 전용 (권장)」).
 *   <li>SQL 정의의 저장소({@link SqlDefinitionRepository}, P2-06b)는 연결 저장소와 같은 관리자, 같은 JdbcClient, 같은 시계를
 *       쓴다. 유스케이스({@link SqlDefinitionCatalog})는 그 저장소, 이 구성의 카탈로그(정의가 쓸 연결), 조회와 같은 SQL 검사기로 만든다.
 *       만들 때 저장소를 읽지 않으므로 기동은 정의를 읽지 않는다. HTTP 엔드포인트는 아직 없다 (P2-08).
 *   <li>{@link StoredPasswordKeyReport}: 모든 싱글톤(Metadata 저장소 기동 검사와 마이그레이션 포함)을 만든 뒤, 웹 서버가 포트를 열기
 *       전에 돈다. 복호화 전용 이전 키({@link MasterKeyRing#hasPreviousKey()})가 있으면 저장된 비밀번호를 현재 키로 다시 암호화하고
 *       (P1-08c, 사람의 결정 K1. 관리 엔드포인트는 없다), 그다음 키 보고를 한 줄 남긴다. 어느 쪽도 기동을 멈추지 않는다 (K4).
 * </ul>
 *
 * <p>Metadata 저장소 자동 구성 뒤에, Boot 의 트랜잭션 관리자 자동 구성 앞에 처리한다. 저장소({@link OpenedMetadataStore} 빈)가 없으면
 * (단위 테스트의 WithoutMetadataDatabase) 이 구성 전체가 빠진다. META-INF/spring/...AutoConfiguration.imports 에
 * 등록되어 있어 컴포넌트 스캔에서는 빠진다.
 */
@AutoConfiguration(
    after = MetadataDatabaseAutoConfiguration.class,
    before = {
      DataSourceTransactionManagerAutoConfiguration.class,
      TransactionAutoConfiguration.class
    })
@ConditionalOnBean(OpenedMetadataStore.class)
public class ConnectionCatalogConfiguration {

  /** Metadata 저장소 풀(앱의 유일한 DataSource)의 트랜잭션 관리자. 연결 감싸기가 BEGIN 의 실패를 되돌리고, 커밋이 실패하면 롤백한다. */
  @Bean
  public JdbcTransactionManager transactionManager(
      DataSource dataSource, ObjectProvider<TransactionManagerCustomizers> customizers) {
    JdbcTransactionManager manager = JdbcConnectionRepository.transactionManager(dataSource);
    customizers.ifAvailable(present -> present.customize(manager));
    return manager;
  }

  @Bean
  public ConnectionRepository connectionRepository(
      JdbcClient jdbcClient, JdbcTransactionManager transactionManager, Clock clock) {
    return new JdbcConnectionRepository(
        jdbcClient, new TransactionTemplate(transactionManager), clock);
  }

  @Bean
  public ConnectionCatalog connectionCatalog(
      ConnectionRepository connectionRepository,
      SecretCipher secretCipher,
      TestConnectionUseCase testConnectionUseCase,
      ConnectionPools connectionPools) {
    return new ConnectionCatalog(
        connectionRepository, secretCipher, testConnectionUseCase, connectionPools);
  }

  /** 읽기 전용 조회 유스케이스 (P1-12b F12, 검사기는 P2-05). 만들 때 복호화하거나 업무 DB 에 접속하지 않는다. */
  @Bean
  public RunReadOnlyQueryUseCase runReadOnlyQueryUseCase(
      ConnectionCatalog connectionCatalog, SqlInspector sqlInspector, QueryExecutor queryExecutor) {
    return new RunReadOnlyQueryUseCase(connectionCatalog, sqlInspector, queryExecutor);
  }

  @Bean
  public SqlDefinitionRepository sqlDefinitionRepository(
      JdbcClient jdbcClient, JdbcTransactionManager transactionManager, Clock clock) {
    return new JdbcSqlDefinitionRepository(
        jdbcClient, new TransactionTemplate(transactionManager), clock);
  }

  /** SQL 정의 유스케이스 (P2-06b). 만들 때 저장소를 읽지 않는다. */
  @Bean
  public SqlDefinitionCatalog sqlDefinitionCatalog(
      SqlDefinitionRepository sqlDefinitionRepository,
      ConnectionCatalog connectionCatalog,
      SqlInspector sqlInspector) {
    return new SqlDefinitionCatalog(sqlDefinitionRepository, connectionCatalog, sqlInspector);
  }

  /** 기동 때: 이전 키가 있으면 다시 암호화하고(P1-08c, K1), 그다음 키 보고. 포트를 열기 전이고 기동을 멈추지 않는다. */
  @Bean
  @Lazy(false)
  public StoredPasswordKeyReport storedPasswordKeyReport(
      ConnectionCatalog connectionCatalog, MasterKeyRing masterKeyRing) {
    return new StoredPasswordKeyReport(connectionCatalog, masterKeyRing);
  }
}
