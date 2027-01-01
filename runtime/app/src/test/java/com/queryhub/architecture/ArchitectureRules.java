package com.queryhub.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.queryhub.adapter.dbprovider.HikariConnectionPools;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.query.QueryExecutor;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;

/**
 * 아키텍처 규칙 R1~R14 (P0-A FR-04, P0-B 가 R8 을, P1-03 이 R9 를, P1-04 가 R10 을, P1-07 이 R11 과 R8 의 Boot
 * JDBC·Flyway 패키지를, P2-04 가 R12 를, P2-05 가 R13 을, P2-06b 가 R14 를 더했다).
 *
 * <p>루트 패키지를 받는다. 운영 코드에는 {@code com.queryhub} 를, 자기 검사(ArchitectureRulesSelfTest)에는 고의 위반 클래스가 있는
 * {@code com.queryhub.archfixture} 를 넣어 같은 규칙을 적용한다. 그래서 규칙이 실제로 실패할 수 있음을 증명할 수 있다.
 *
 * <p>Gradle 모듈 선언이 금지된 import 를 이미 컴파일에서 막으므로, 운영 코드에 대한 실행만으로는 규칙이 비어 있지 않다는 증거가 되지 않는다. 자기 검사가 그
 * 증거다.
 */
public final class ArchitectureRules {

  private static final String DOMAIN = "Domain";
  private static final String APPLICATION = "Application";
  private static final String ADAPTER = "Adapter";
  private static final String APP = "App";

  private final String root;

  public ArchitectureRules(String root) {
    this.root = Objects.requireNonNull(root, "root");
  }

  /**
   * R1 계층: App 은 아무도 접근하지 않고, Adapter 는 App 만, Application 은 Adapter 와 App 만, Domain 은 세 계층만 접근한다.
   */
  public ArchRule r1LayeredArchitecture() {
    return layeredArchitecture()
        .consideringOnlyDependenciesInLayers()
        // 아직 클래스가 없는 계층(예: 자기 검사의 App)이 있어도 된다.
        .withOptionalLayers(true)
        .layer(DOMAIN)
        .definedBy(domain())
        .layer(APPLICATION)
        .definedBy(application())
        .layer(ADAPTER)
        .definedBy(adapter())
        .layer(APP)
        .definedBy(app())
        .whereLayer(APP)
        .mayNotBeAccessedByAnyLayer()
        .whereLayer(ADAPTER)
        .mayOnlyBeAccessedByLayers(APP)
        .whereLayer(APPLICATION)
        .mayOnlyBeAccessedByLayers(ADAPTER, APP)
        .whereLayer(DOMAIN)
        .mayOnlyBeAccessedByLayers(APPLICATION, ADAPTER, APP)
        .because("R1: 의존은 바깥(app, adapter)에서 안쪽(application, domain)으로만 향한다");
  }

  /** R2 어댑터끼리는 서로 의존하지 않는다 (root.adapter.(*).. 단위). */
  public ArchRule r2AdaptersDoNotDependOnEachOther() {
    return slices()
        .matching(root + ".adapter.(*)..")
        .should()
        .notDependOnEachOther()
        .because("R2: 어댑터는 서로를 모르고 application 의 포트로만 연결된다");
  }

  /** R3 domain 은 java.. 와 domain 자신에만 의존한다. */
  public ArchRule r3DomainDependsOnlyOnJavaAndItself() {
    return classes()
        .that()
        .resideInAPackage(domain())
        .should()
        .onlyDependOnClassesThat()
        .resideInAnyPackage("java..", domain())
        .because("R3: domain 은 어떤 프레임워크에도 의존하지 않는다");
  }

  /** R4 application 은 웹, HTTP, JDBC, Boot, 서블릿, SQL, 어댑터, app 에 의존하지 않는다. */
  public ArchRule r4ApplicationIsFreeOfDeliveryAndInfrastructure() {
    return noClasses()
        .that()
        .resideInAPackage(application())
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "org.springframework.web..",
            "org.springframework.http..",
            "org.springframework.jdbc..",
            "org.springframework.boot..",
            "jakarta.servlet..",
            "java.sql..",
            "javax.sql..",
            adapter(),
            app())
        .because("R4: 유스케이스는 전달 방식과 저장 기술을 모른다");
  }

  /** R5 관리 API(admin)와 데이터 API(api)는 서로 의존하지 않는다. */
  public ArchRule r5AdminAndDataApiAreIndependent() {
    String admin = root + ".adapter.web.admin..";
    String api = root + ".adapter.web.api..";
    return CompositeArchRule.of(
            noClasses()
                .that()
                .resideInAPackage(admin)
                .should()
                .dependOnClassesThat()
                .resideInAPackage(api))
        .and(
            noClasses()
                .that()
                .resideInAPackage(api)
                .should()
                .dependOnClassesThat()
                .resideInAPackage(admin)
                // 데이터 API 패키지는 Phase 3/4 에서 생긴다. 그 전에는 검사할 클래스가 없다.
                .allowEmptyShould(true))
        .because("R5: 관리 API 와 데이터 API 는 보안 경계가 달라 서로를 참조하지 않는다");
  }

  /** R6 JDBC 드라이버 패키지는 root.adapter.dbprovider.provider.. 만 쓴다. */
  public ArchRule r6OnlyProvidersUseJdbcDrivers() {
    return noClasses()
        .that()
        .resideOutsideOfPackage(root + ".adapter.dbprovider.provider..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            // P1-11: mssql-jdbc 13.4.0.jre11 의 최상위 패키지 전부 (jar tf: com.microsoft.sqlserver 411,
            // microsoft.sql 5, mssql 42 클래스).
            "com.microsoft.sqlserver..",
            "microsoft.sql..",
            "mssql..",
            // P1-10: ojdbc17 23.26.3.0.0 의 최상위 패키지 전부 (run A 의 jar 조사).
            "oracle.core..",
            "oracle.jdbc..",
            "oracle.jpub..",
            "oracle.net..",
            "oracle.security..",
            "oracle.sql..",
            "org.mariadb.jdbc..",
            "org.postgresql..",
            // P1-06: Metadata 저장소의 SQLite 드라이버도 코드에서 참조하지 않는다(URL 과 클래스 이름 문자열로만 쓴다).
            "org.sqlite..")
        .because("R6: DB 별 차이는 provider 모듈 안에 가둔다");
  }

  /**
   * R8 JDBC, Flyway, javax.sql, 커넥션 풀(Hikari), Spring Boot 의 JDBC·Flyway
   * 지원(org.springframework.boot.jdbc.., org.springframework.boot.flyway.., P1-07 이 P0B-R5 로 더했다)은
   * root.adapter.metadata.., root.adapter.dbprovider.., root.app.. 만 쓴다. java.sql 은 허용한다.
   *
   * <p>Gradle 모듈 규칙은 어떤 adapter-* 든 spring-jdbc 를 선언하게 둔다. 이 규칙이 저장 기술을 메타데이터 저장소와 DB Provider, 조립
   * 지점에 가두는 두 번째 방어선이다.
   */
  public ArchRule r8OnlyPersistenceAdaptersAndAppUseJdbc() {
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .and()
        .resideOutsideOfPackages(
            root + ".adapter.metadata..", root + ".adapter.dbprovider..", app())
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "org.springframework.jdbc..",
            "org.flywaydb..",
            "javax.sql..",
            "com.zaxxer.hikari..",
            "org.springframework.boot.jdbc..",
            "org.springframework.boot.flyway..")
        .because("R8: 저장 기술(JDBC, Flyway, 커넥션 풀)은 메타데이터 저장소, DB Provider, app 조립에만 둔다");
  }

  /**
   * R9 관리자 토큰 비교기(root.adapter.web.admin.security.. 의 이름이 TokenVerifier 로 끝나는 클래스)는 {@code
   * MessageDigest.isEqual(byte[], byte[])} 를 부르고, 내용에 따라 일찍 끝나는 비교(String.equals, equalsIgnoreCase,
   * contentEquals, compareTo, compareToIgnoreCase, regionMatches, Objects.equals,
   * Arrays.equals/compare/mismatch)는 부르지 않는다.
   *
   * <p>상수 시간은 단위 테스트로 잴 수 없으므로 구조로 증명한다. 대상 클래스가 하나도 없으면 ArchUnit 이 실패한다(빈 should 금지).
   */
  public ArchRule r9TokenVerifierComparesInConstantTime() {
    DescribedPredicate<JavaClass> verifier =
        DescribedPredicate.describe(
            "admin token verifiers",
            javaClass ->
                javaClass.getPackageName().startsWith(root + ".adapter.web.admin.security")
                    && javaClass.getSimpleName().endsWith("TokenVerifier"));
    DescribedPredicate<JavaMethodCall> earlyExitComparison =
        DescribedPredicate.describe(
            "an early-exit comparison (String, Objects or Arrays)",
            call -> {
              String owner = call.getTargetOwner().getName();
              String name = call.getName();
              return (owner.equals(String.class.getName()) && STRING_COMPARISONS.contains(name))
                  || (owner.equals(Objects.class.getName()) && name.equals("equals"))
                  || (owner.equals(Arrays.class.getName()) && ARRAY_COMPARISONS.contains(name));
            });
    ArchRule callsIsEqual =
        classes()
            .that(verifier)
            .should()
            .callMethod(MessageDigest.class, "isEqual", byte[].class, byte[].class);
    ArchRule noEarlyExit = noClasses().that(verifier).should().callMethodWhere(earlyExitComparison);
    return CompositeArchRule.of(callsIsEqual)
        .and(noEarlyExit)
        .because("R9: 관리자 토큰은 상수 시간(SHA-256 다이제스트와 MessageDigest.isEqual)으로만 비교한다");
  }

  private static final Set<String> STRING_COMPARISONS =
      Set.of(
          "equals",
          "equalsIgnoreCase",
          "contentEquals",
          "compareTo",
          "compareToIgnoreCase",
          "regionMatches");

  private static final Set<String> ARRAY_COMPARISONS = Set.of("equals", "compare", "mismatch");

  /**
   * R10 JDK 암호 API(javax.crypto..)는 root.adapter.crypto.. 만 쓴다 (P1-04).
   *
   * <p>키를 다루는 코드를 한 모듈(adapter-crypto)에 가두어 검토할 곳을 좁힌다. 다른 곳은 application 의 SecretCipher 포트만 쓴다.
   */
  public ArchRule r10OnlyTheCryptoAdapterUsesJavaxCrypto() {
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .and()
        .resideOutsideOfPackage(root + ".adapter.crypto..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("javax.crypto..")
        .because("R10: 암호 기본 요소(javax.crypto)는 adapter-crypto 에만 둔다");
  }

  /**
   * R11(가) DB 별 Provider 패키지(root.adapter.dbprovider.provider.(*)..)는 서로 의존하지 않는다 (P1-07).
   *
   * <p>Provider 모듈은 Gradle 규칙상 서로를 선언할 수 없지만, 같은 패키지 뿌리 아래에 있어 R2 의 어댑터 단위 검사는 둘을 한 조각으로 본다. 이 규칙이
   * DB 별 차이를 각 Provider 안에 가둔다. Provider 가 아직 없는 동안에는 검사할 조각이 없다.
   */
  public ArchRule r11ProvidersDoNotDependOnEachOther() {
    return slices()
        .matching(dbprovider() + ".provider.(*)..")
        .should()
        .notDependOnEachOther()
        .allowEmptyShould(true)
        .because("R11: DB 별 Provider 는 서로를 모르고 공통 SPI(adapter.dbprovider)만 쓴다");
  }

  /**
   * R11(나) DB Provider 공통 코드(root.adapter.dbprovider.. 중 provider.. 밖)는 Provider 패키지에 의존하지 않는다
   * (P1-07).
   *
   * <p>공통 코드는 SPI(JdbcProviderSpi)만 알고, 어떤 DB 의 구현도 이름으로 참조하지 않는다. 그래서 Provider 를 더해도 공통 코드를 고치지
   * 않는다.
   */
  public ArchRule r11CommonDbProviderCodeDoesNotDependOnProviders() {
    return noClasses()
        .that()
        .resideInAPackage(dbprovider() + "..")
        .and()
        .resideOutsideOfPackage(dbprovider() + ".provider..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage(dbprovider() + ".provider..")
        .because("R11: DB Provider 공통 코드는 SPI 로만 Provider 를 쓴다");
  }

  /**
   * R12 SQL 파서(net.sf.jsqlparser..)는 root.adapter.sql.. 만 쓴다 (P2-04, ADR-036).
   *
   * <p>SQL 검사기의 구현을 한 모듈(adapter-sql)에 가두어, 파서의 판단(문장 구조)이 다른 곳으로 새지 않게 한다. 다른 곳은 application 의
   * SqlInspector 포트만 쓴다. 실행하는 SQL 은 원문에서 주석만 뺀 글이며 파서가 다시 찍어 낸 글이 아니다.
   */
  public ArchRule r12OnlyTheSqlAdapterUsesJsqlparser() {
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .and()
        .resideOutsideOfPackage(root + ".adapter.sql..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("net.sf.jsqlparser..")
        .because("R12: SQL 파서(JSqlParser)는 adapter-sql 에만 둔다");
  }

  /**
   * R13 업무 DB 로 SQL 을 보내는 길은 조회 유스케이스 하나다 (P2-05). 규칙이 보는 것은 다음 세 메서드의 호출과 메서드 참조뿐이다.
   *
   * <ul>
   *   <li>조회 실행기({@link QueryExecutor#execute})와 조회용 풀 열기({@link
   *       ConnectionCatalog#openPoolForQuery})는 조회 유스케이스
   *       (root.application.query.RunReadOnlyQueryUseCase)만 부른다. 실행기는 SQL 을 검사하지 않는다.
   *   <li>열린 풀의 연결을 그대로 주는 {@link HikariConnectionPools#getConnection} 은 root.adapter.dbprovider 와
   *       그 아래 패키지만 부른다 (cycle 2): 그 연결에는 검사도, 읽기 전용 트랜잭션도, 따옴표 모드의 고정도 없다.
   * </ul>
   *
   * <p>보지 않는 것: root.adapter.dbprovider 안의 코드 (접속 시험과 실행기가 연결을 직접 쓴다), 리플렉션, {@link
   * HikariConnectionPools} 를 거치지 않는 연결 (드라이버와 JDBC 를 쓰는 자리는 R6, R8 이 정한다).
   *
   * <p>구현 클래스의 이름으로 부르는 것과 메서드 참조도 잡는다. 대상 형식은 문자열이 아니라 클래스로 적어서 이름을 바꾸면 컴파일이 실패한다 (규칙이 조용히 비지
   * 않는다).
   */
  public ArchRule r13OnlyTheQueryUseCaseRunsQueries() {
    String queryUseCase = root + ".application.query.RunReadOnlyQueryUseCase";
    DescribedPredicate<JavaAccess<?>> uninspectedPath =
        DescribedPredicate.describe(
            "QueryExecutor.execute or ConnectionCatalog.openPoolForQuery outside "
                + queryUseCase
                + ", or HikariConnectionPools.getConnection outside "
                + dbprovider(),
            access -> {
              JavaClass owner = access.getTargetOwner();
              JavaClass caller = access.getOriginOwner();
              boolean runsAQuery =
                  (access.getName().equals("execute") && owner.isAssignableTo(QueryExecutor.class))
                      || (access.getName().equals("openPoolForQuery")
                          && owner.isAssignableTo(ConnectionCatalog.class));
              boolean takesAConnection =
                  access.getName().equals("getConnection")
                      && owner.isAssignableTo(HikariConnectionPools.class);
              return (runsAQuery && !caller.getName().equals(queryUseCase))
                  || (takesAConnection && !isDbprovider(caller.getPackageName()));
            });
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .should()
        .accessTargetWhere(uninspectedPath)
        .because("R13: SQL 검사를 거치지 않고 조회를 실행하는 길을 두지 않는다");
  }

  /**
   * R14 SQL 정의를 저장하는 길은 저장 유스케이스 하나다 (P2-06b). 정의 저장소의 {@link SqlDefinitionRepository#create} 와
   * {@link SqlDefinitionRepository#update} 는 root.application.sqldefinition.SqlDefinitionCatalog 만
   * 부른다.
   *
   * <p>저장소는 SQL 을 검사하지 않고, 부른 쪽이 넘긴 DB 종류로 이미 검사했다고 믿는다. 다른 코드가 바로 부르면 검사기를 거치지 않은 SQL 이 공개한 버전이
   * 된다. 읽기와 삭제는 보지 않는다.
   *
   * <p>보지 않는 것: 저장소를 구현하는 root.adapter.metadata 와 그 아래 패키지, 시험 코드, 리플렉션. 구현 클래스의 이름으로 부르는 것과 메서드
   * 참조도 잡는다. R13 처럼 대상 형식은 클래스로 적었다.
   */
  public ArchRule r14OnlyTheDefinitionUseCaseSavesDefinitions() {
    String definitionUseCase = root + ".application.sqldefinition.SqlDefinitionCatalog";
    DescribedPredicate<JavaAccess<?>> uninspectedSave =
        DescribedPredicate.describe(
            "SqlDefinitionRepository.create or update outside " + definitionUseCase,
            access ->
                (access.getName().equals("create") || access.getName().equals("update"))
                    && access.getTargetOwner().isAssignableTo(SqlDefinitionRepository.class)
                    && !access.getOriginOwner().getName().equals(definitionUseCase));
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .and()
        .resideOutsideOfPackage(root + ".adapter.metadata..")
        .should()
        .accessTargetWhere(uninspectedSave)
        .because("R14: SQL 검사를 거치지 않고 정의를 저장하는 길을 두지 않는다");
  }

  private boolean isDbprovider(String packageName) {
    return packageName.equals(dbprovider()) || packageName.startsWith(dbprovider() + ".");
  }

  /** R7 루트 아래의 모든 클래스는 domain, application, adapter, app 중 한 곳에 있다. */
  public ArchRule r7EveryClassResidesInAKnownLayer() {
    return classes()
        .that()
        .resideInAPackage(root + "..")
        .should()
        .resideInAnyPackage(domain(), application(), adapter(), app())
        .because("R7: 계층 밖에 놓인 클래스는 R1~R6 의 검사를 피해 간다");
  }

  private String dbprovider() {
    return root + ".adapter.dbprovider";
  }

  private String domain() {
    return root + ".domain..";
  }

  private String application() {
    return root + ".application..";
  }

  private String adapter() {
    return root + ".adapter..";
  }

  private String app() {
    return root + ".app..";
  }
}
