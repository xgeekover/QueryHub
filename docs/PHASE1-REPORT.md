# Phase 1 보고

Phase 1(DB 연결)의 결과, 통과 기준과 근거, 태스크별 요약, 테스트 수의 변화, 사람의 결정, 남은 문제, 미검증 항목, 다음 단계를 적는다(명세 13절). [Phase 0 보고](PHASE0-REPORT.md)와 같은 순서다. 날짜는 커밋 날짜(`git log -1 --format=%cs <커밋>`)다. 「공개 커밋」은 공개 저장소(github.com/xgeekover/QueryHub)에 올린 같은 변경의 커밋이다. 테스트 수는 각 태스크의 마지막 게이트 실행에서 센 값이고 [CHANGELOG.md](../CHANGELOG.md), [TEST_PLAN.md](TEST_PLAN.md)의 수와 같다. 다만 시험 코드를 바꾸지 않은 P1-12e1, P1-12e2, P1-12e3, P1-12g 의 줄은 앞 태스크의 수를 옮긴 것이다([TEST_PLAN.md](TEST_PLAN.md) 「테스트 수」의 표 아래 주). P1-12g 줄은 P1-08c 의 수를 옮겼고, P1-12g 코드의 CI 실행 50290338350 의 수(runtime 단위 2790, 통합 233, vitest 44, cargo test 79)와 같다. CI 실행의 세부는 [BACKLOG.md](BACKLOG.md) CI-1 과 [TEST_PLAN.md](TEST_PLAN.md) 「CI」에 있다. 「추론」이라고 적은 것은 확인하지 않은 것이다.

## 요약

- Phase 1 은 28 태스크(P1-01 … P1-12h)로 했고 **완료됐다**: 마지막 P1-12h(이 보고)는 c1fc824 (2026-12-19)로 커밋됐다(공개 커밋 e96f53e). 사람은 그 커밋 때 SQL Server 의 줄, 쓰기 거부(d), 로그의 비밀번호 평문(f)이 부분 충족인 채로 Phase 1 을 닫는 것을 받아들였다(사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」, 2026-12-19, 아래 「사람의 결정」과 「다음 단계」 1). Phase 0 의 P0-D 처럼, 그 커밋 표시는 다음 태스크 P2-01 이 적었다.
- Phase 1 의 범위([ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 계획」: Provider 4종, 연결 CRUD·시험, 풀, 비밀번호 암호화, 관리자 토큰)는 모두 구현됐다. 범위 밖에서 리뷰 후속, 사람의 결정, CI 실패 때문에 더 한 일: P0-D·P1-01 리뷰 후속(P1-01, P1-02), Java 17 기준선(P1-05), 내장 SQLite Metadata 저장소(P1-06), CI 실패의 수정(Windows 의 P1-07a, P1-07b, P1-07c, P1-12e1, P1-12e2, P1-12e3, Oracle 이미지의 P1-10a, Linux 감독 시험의 P1-12a1), 설정 경화(P1-12e), 원격 Docker 데몬의 통합 시험(P1-12f), server 의 마스터 키 교체(P1-08c), Gradle 의존성 검증(P1-12g).
- 통과 기준(아래 표): MariaDB·PostgreSQL·Oracle 은 실제 컨테이너에서 연결, SELECT, 타입 변환, 단일 쓰기 문장의 거부를 확인했다. **SQL Server 는 부분 충족**이다: 사람의 결정 AR-3 「Oracle만, MSSQL은 테스트 생략」에 따라 실제 서버 시험이 없고, 근거는 단위 시험과 가짜 TDS 서버 시험뿐이다. **쓰기 거부(d)도 부분 충족**이다: 한 호출이 쓰기를 커밋하는 길이 남는다. 비밀번호 평문은 저장소 파일(e)과 응답(g)에 없다. **로그(f)도 부분 충족**이다: 시험한 로그에는 평문이 없지만, Tomcat `org.apache.coyote` 의 TRACE 가 평문 비밀번호와 관리자 토큰이 든 원시 요청 본문을 적는다(P109-1. 애플리케이션 코드로 막을 수 없고 운영 안내만 있다). Spring JDBC 의 TRACE 는 암호문을 적는다(P108-2, 평문은 아니다. 뒤의 P2-06b (b6cd4f6 (2026-12-26))가 그 로거를 고정해 닫았다).
- CI: 2026-11-23 부터 공개 저장소에서 push 로 실행된다. P1-12g 코드의 실행 50290338350 은 세 작업이 모두 성공했다. P1-12h 코드의 실행 50378650705(2026-12-18 UTC)은 1회차의 `gates` 가 Checkout 단계에서 「Failed to connect to github.com port 443」으로 실패했고(러너의 네트워크. 빌드와 시험은 돌지 않았다), 그 작업만 다시 돌린 2회차에 성공했다(runtime 단위 2790, 통합 233, vitest 44, cargo test 79). desktop 두 작업은 1회차에 성공했다(P2-01 에서 적음). Windows 작업은 desktop 단계만 돌아 Windows 의 런타임은 미검증이다(PLAT-1).
- 테스트(P0-D → P1-12g): runtime 단위 300 → 2790, 통합 23 → 233, vitest 30 → 44, cargo test 32 → 79.
- 남은 문제는 열린 BACKLOG 항목 121 개다(medium 7, low 13, info 101, high·critical 0). Phase 1 에서 BACKLOG 「완료」 표로 옮긴 행은 44 개다(P108-8 (1)–(5) 의 받아들임 포함).
- ADR 은 Phase 1 에서 ADR-021..ADR-035 의 15 건이 늘어 모두 35 건이다. 그 가운데 15 건이 제안 상태다(아래 「사람의 결정」). 그 15 건은 2026-12-19 에 사람이 모두 승인했다([REQUIREMENTS.md](REQUIREMENTS.md) AR-15, P2-02 에서 적음).

## 통과 기준과 근거

설계 §9 의 Phase 1 통과 기준([ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 계획」: 「4개 DB 실제 컨테이너에서 연결·SELECT·타입 변환·쓰기 거부 통과. 비밀번호 평문이 DB·로그·응답에 없음」)과 명세 11절의 Phase 1 항목, 12절의 Database Test 다. 시험 이름은 `runtime/` 의 시험 클래스와 메서드다. `DatabaseProviderContainerTest` 는 `MariaDbProviderIntegrationTest`, `PostgreSqlProviderIntegrationTest`, `OracleProviderIntegrationTest` 가 상속하는 통합 시험이고 `mariadb:12.3`, `postgres:16-alpine`, `gvenzl/oracle-free:23-slim` 컨테이너로 돈다. 「확인됨」은 macOS arm64 로컬의 게이트와 CI 의 Linux(`gates (ubuntu-24.04)`)에서 통과했다는 뜻이다.

| # | 통과 기준 | 근거 (시험, 커밋, CI) | 상태 |
|---|---|---|---|
| a | 4개 DB 실제 컨테이너에서 연결 | `DatabaseProviderContainerTest` 의 `successReportsProductNameAndVersionWithoutLeakingThePassword`, `wrongPasswordIsAuthenticationFailedAndThePasswordAppearsNowhere`. MariaDB·PostgreSQL 은 P1-07 (bb0cd8c), Oracle 은 P1-10 (a2b6c39). CI 에서는 P1-10a 코드의 실행 47817723214 부터 세 이미지로 돈다(통합 수로 본 것이다, CI-1). SQL Server 는 `SqlServerJdbcProviderTest` 와 가짜 TDS 서버의 `SqlServerWireTest`(P1-11 (720bb64)) | MariaDB·PostgreSQL·Oracle 확인됨. **SQL Server 부분 충족**: 실제 서버 시험은 사람의 결정 AR-3 「Oracle만, MSSQL은 테스트 생략」으로 생략했다. 가짜 서버는 로그인 성공(LOGINACK)을 흉내 내지 않는다(P111-5) |
| b | SELECT | `DatabaseProviderContainerTest` 의 `queryPathReadsEveryMappedTypeAndNullsThroughTheRealUseCase`(내부 조회 경로 `RunReadOnlyQueryUseCase`), `poolServesSelectAndRefusesWrites`. P1-12b (48fd558), 그 코드의 CI 실행 48223312919. 조회의 HTTP 는 없다(사람의 결정 AR-8 Q1 「내부 전용 (권장)」, HTTP 는 Phase 2). SQL Server 의 조회 틀은 `JdbcQueryExecutorTest`·`SqlServerJdbcProviderTest`(P1-12c (78eb16b)) | MariaDB·PostgreSQL·Oracle 확인됨(내부 경로). **SQL Server 부분 충족**: 호출 순서 단위 시험과 javap 뿐이고 실제 서버로는 미검증(P112C-5, AR-3) |
| c | 타입 변환 | `queryPathReadsEveryMappedTypeAndNullsThroughTheRealUseCase`(형식마다의 값과 NULL), 관찰한 형식 표는 [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md) 「조회 경로와 형식 변환」. P1-12b (48fd558), 사람의 결정 AR-9 B1(바꾸지 않는 형식은 자리 표시, LOB 은 읽음) | MariaDB·PostgreSQL·Oracle 확인됨. **SQL Server 부분 충족**: 형식 표는 드라이버 상수의 반사 시험뿐(P112C-5, AR-3) |
| d | 쓰기 거부 | `DatabaseProviderContainerTest` 의 `queryPathRefusesEveryWriteWithReadOnlyViolation`(단일 INSERT·UPDATE·DELETE, Oracle 은 MERGE 도), `poolServesSelectAndRefusesWrites`, 실행 틀의 `JdbcQueryExecutorTest`(늘 rollback). P1-12b (48fd558), SQL Server 는 P1-12c (78eb16b)의 늘 롤백하는 트랜잭션(AR-8 Q2). 연결 시험이 쓰기 권한이 있는 계정을 경고한다([ADR-033](ADR/ADR-033-connection-test-write-privilege-warning.md)) | **부분 충족**. 단일 쓰기 문장은 세 DB 모두 거부된다. 한 호출이 쓰기를 커밋하는 길이 남는다: Oracle 의 DDL(P112B-1)과 PL/SQL 안의 COMMIT(P112B-10), PostgreSQL 의 여러 문장(P112B-11), MariaDB 의 겹친 `SET STATEMENT` DDL(P112B-12), PostgreSQL 의 `COPY … TO PROGRAM`·`COPY … TO '<file>'`(P112C-11), MariaDB 의 `SELECT … INTO OUTFILE`(P112C-12), SQL Server 의 호출 안 COMMIT 등(P112C-1–P112C-4, 실제 서버 미검증 P112C-5, AR-3). 방어는 읽기 전용 계정과 Phase 2 의 SQL 검사기다([ADR-004](ADR/ADR-004-select-only-defense.md)) |
| e | 비밀번호 평문이 DB 에 없음 | `ConnectionPasswordLeakTest.plaintextPasswordsNeverReachTheTraceOutputTheResponsesOrTheStoreFiles`(저장소 파일), `SqliteConnectionRepositoryTest`, `DatabaseProviderContainerTest` 의 `catalogStoresTestsUpdatesAndDeletesAConnectionAgainstTheRealServer`. AES-256-GCM `qh1`([ADR-024](ADR/ADR-024-secret-cipher-format-and-rotation.md), P1-04 (037385b)), 접속 대상에 묶은 저장([ADR-028](ADR/ADR-028-connection-storage.md), P1-08b (1b04434)), 키 교체 P1-08c (e8d358a) | 확인됨. 암호문을 푸는 마스터 키는 desktop 에서 파일 권한만 지키고(P104-2), 교체 동안에는 이전 키도 런타임 프로세스에 있다(P108C-1) |
| f | 비밀번호 평문이 로그에 없음 | `ConnectionPasswordLeakTest.plaintextPasswordsNeverReachTheTraceOutputTheResponsesOrTheStoreFiles`(시험이 켠 TRACE 출력), `MasterKeyLeakTest`(마스터 키). 남는 위험을 고정하는 시험: `ConnectionPasswordLeakTest.residualRiskTomcatCoyoteTraceLogsTheRawRequestBody`. P1-09 (caf7a72) | **부분 충족**: 시험한 로그에서는 확인됨. 남는 위험 둘: P109-1(Tomcat `org.apache.coyote` 의 TRACE 가 받은 원시 요청 본문을 적는다. 평문 비밀번호와 관리자 토큰이 든다. 애플리케이션 코드로 막을 수 없고 운영 안내만 있다), P108-2(Spring JDBC 의 TRACE 가 저장하는 암호문을 적는다. 평문은 아니다) |
| g | 비밀번호 평문이 응답에 없음 | `ConnectionPasswordLeakTest.plaintextPasswordsNeverReachTheTraceOutputTheResponsesOrTheStoreFiles`(응답), `ConnectionAdminApiTest`, `DatabaseProviderContainerTest` 의 `connectionLifecycleOverRealHttpAgainstTheRealServer`, `queryPathLeaksNeitherThePasswordNorTheDriverMessage`. P1-09 (caf7a72), P1-12b (48fd558) | 확인됨 |
| §11 | 4개 DB Driver 연결 | 위 a | MariaDB·PostgreSQL·Oracle 확인됨, SQL Server 부분 충족(AR-3) |
| §11 | Connection CRUD | `ConnectionAdminApiTest`, `catalogStoresTestsUpdatesAndDeletesAConnectionAgainstTheRealServer`, `connectionLifecycleOverRealHttpAgainstTheRealServer`. P1-08b (1b04434), P1-09 (caf7a72), [ADR-029](ADR/ADR-029-connection-admin-api.md) | 확인됨(관리 API. 연결 화면은 Phase 6) |
| §11 | Connection Test | `successReportsProductNameAndVersionWithoutLeakingThePassword`, `wrongPasswordIsAuthenticationFailedAndThePasswordAppearsNowhere`, SQL Server 는 `SqlServerWireTest`. 쓰기 권한 경고는 P1-12c (78eb16b) | MariaDB·PostgreSQL·Oracle 확인됨, SQL Server 부분 충족(가짜 서버, P111-5, P112C-10, AR-3) |
| §11 | Connection Pool | `poolServesSelectAndRefusesWrites`, `HikariConnectionPoolsTest`. P1-07 (bb0cd8c), 풀 경화 P1-12a (c1d7884) | MariaDB·PostgreSQL·Oracle 확인됨. SQL Server 의 풀 동작은 미검증(P111-5, AR-3) |
| §11 | DB별 통합 테스트 | `MariaDbProviderIntegrationTest`, `PostgreSqlProviderIntegrationTest`, `OracleProviderIntegrationTest`(`integration.sh` 의 통합 233 건에 든다) | **부분 충족**: SQL Server 의 통합 시험은 없다(AR-3) |
| §12 | Database Test: MSSQL·Oracle·MariaDB·PostgreSQL 연결 및 SELECT | 위 a, b | Oracle·MariaDB·PostgreSQL 확인됨. **MSSQL 부분 충족**(단위·가짜 서버만, 실제 서버 미검증. AR-3, P111-5, P112C-5) |

- 명세 14절은 Mock 테스트만으로 실제 DB 호환성을 통과 처리하지 않는다고 한다. 그래서 SQL Server 줄은 「확인됨」이 아니다. 사람이 고른 것은 AR-3 「Oracle만, MSSQL은 테스트 생략」(2026-11-23, P1-07 진행 중)이고, 그것은 SQL Server 의 통합 시험을 생략한다는 결정이다. 그 결정을 Phase 1 통과 기준 「4개 DB 실제 컨테이너」의 SQL Server 부분 충족을 받아들인 것으로 읽는 것은 Queen 의 정함이고 추론이다. 사람에게 다시 묻지 않았다([REQUIREMENTS.md](REQUIREMENTS.md) AR-3, AR-14 의 「Queen 의 정함」(Planner 의 가정)).
- 쓰기 거부(d)를 「부분 충족」으로 둔 채 Phase 1 을 닫는 근거로 저장소에 있는 것:
  - 사람의 결정 AR-9 B6 「남은 위험으로 기록 (권장)」(2026-12-09): MariaDB 의 겹친 `SET STATEMENT` DDL(P112B-12)을 남는 위험으로 적고 Oracle 의 DDL 암묵 커밋(P112B-1)과 같은 묶음에 둔다. 방어는 읽기 전용 계정 권장과 Phase 2 의 SQL 검사기다.
  - 사람의 결정 AR-8 Q1 「내부 전용 (권장)」(2026-12-08): Phase 1 의 조회 경로는 런타임 안의 포트와 어댑터뿐이고, 조회의 HTTP 는 Phase 2 의 SQL 저장소·시험 실행과 함께 만든다. 그래서 Phase 1 에서는 코드와 시험만 조회 경로에 SQL 을 준다.
  - 승인된 [ADR-004](ADR/ADR-004-select-only-defense.md)(SELECT 전용 3중 방어): 층 1 의 파서와 `SqlInspector` 는 Phase 2 계획이다.
  - 같은 꼴의 사람의 결정이 둘 더 있다: AR-9 B5 「사후 감지+기록 (권장)」(한 호출의 여러 문장과 호출 안의 COMMIT, P112B-10·P112B-11)과 AR-10 C2 「기록 + NOCOUNT 되돌리기 (권장)」(SQL Server 의 한 호출의 여러 문장, P112C-1).
  - 남은 길을 남는 위험으로 적는 결정은 AR-9 B6, AR-9 B5, AR-10 C2 셋이다. AR-8 Q1 은 Phase 1 의 조회 경로를 내부 전용으로 둔 범위의 결정이고, ADR-004 는 Phase 2 의 방어 계획이다. 이것들을 통과 기준 d 를 부분 충족인 채 Phase 1 을 닫는 받아들임으로 읽는 것은 이 보고의 추론이고, 사람에게 따로 묻지 않았다. 사람은 P1-12h 를 커밋할 때 d 를 부분 충족인 채로 닫는 것을 받아들였다(사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」, 2026-12-19, P2-01 에서 적음, 아래 「다음 단계」 1).
- 로그의 비밀번호 평문(f)을 「부분 충족」으로 둔 채 Phase 1 을 닫는 근거로 저장소에 있는 것:
  - P109-1 은 [BACKLOG.md](BACKLOG.md) 에 남는 위험(info)으로 적혀 있고, 운영 안내만 있다: 「애플리케이션 코드로 막을 수 없는 남는 위험이므로, 실제 비밀번호나 토큰이 오가는 곳에서는 이 로거를 TRACE 로 켜지 않는다」(목표 「Tomcat 을 올리는 태스크 (다시 확인)」). [SECURITY.md](SECURITY.md) 「알려진 빈 곳」과 [DEPLOYMENT.md](DEPLOYMENT.md) 의 로그 수준 줄도 같은 안내다.
  - [ADR-029](ADR/ADR-029-connection-admin-api.md) 는 「결과」에 이것을 남는 위험으로 적지만 상태가 제안이다(Phase 1 을 닫을 때. 2026-12-19 에 사람이 승인했다, [REQUIREMENTS.md](REQUIREMENTS.md) AR-15). ADR-029 의 사람의 결정 Q1–Q5(CORS 쓰기 메서드, 거부된 CORS 의 본문, 원시 JDBC URL, Provider 인증 제한, MariaDB `allow`)는 P109-1 을 다루지 않는다.
  - 이 보고를 쓸 때 P109-1 을 받아들이는 사람의 결정은 저장소에 없었다. 사람은 P1-12h 를 커밋할 때 f 를 부분 충족인 채로 닫는 것도 받아들였다(사람의 결정 A1, 2026-12-19, P2-01 에서 적음, 아래 「다음 단계」 1). P109-1 은 그대로 열린 항목이다.

## 태스크별 요약

| 태스크 | 내용 | 팩토리 태스크 | 커밋 | 공개 커밋 | 날짜 | 그 코드의 CI 실행 |
|---|---|---|---|---|---|---|
| P1-01 | P0-D 리뷰 후속 R1–R7: `workflow-check.sh`·`docs-check.sh` 의 실패 닫힘 | T-20261120-201859-48d5 | 99040c0 | f4c377c | 2026-11-21 | 공개 전, CI 없음 |
| P1-02 | P1-01 리뷰 후속, 워크플로 점검의 시작 env 이름, 데스크톱 셸의 포트 확인(P101-T1) | T-20261121-212628-12b7 | 9fc70db | c8b405e | 2026-11-22 | 공개 전, CI 없음 |
| P1-03 | 관리자 토큰(Bearer), desktop 의 루프백·Host 허용 목록 | T-20261122-093948-3537 | 2698115 | 4873b9f | 2026-11-22 | 공개 전, CI 없음 |
| P1-04 | 마스터 키와 `SecretCipher`(AES-256-GCM, `qh1`) | T-20261122-234625-5340 | 037385b | daafec6 | 2026-11-23 | 공개 전, CI 없음 |
| P1-05 | Java 17 기준선(Boot 4.1.2 유지) | T-20261123-092353-8e1d | 6ceef51 | facc934 | 2026-11-23 | 공개 전, CI 없음 |
| P1-06 | Metadata 저장소를 내장 SQLite 로 | T-20261123-103009-16f8 | 39c90e1 | c73f43d | 2026-11-23 | 45135537429(첫 CI 실행): `gates`·macOS 성공, Windows 실패 |
| MIT 라이선스 (태스크 번호 없음) | `LICENSE` 와 README 의 「라이선스」 절 | — | 319c8ee | fe1ba5b | 2026-11-23 | 45139240703: `gates`·macOS 성공, Windows 실패 |
| P1-07 | `adapter-dbprovider`, MariaDB·PostgreSQL Provider | T-20261123-164312-7774 | bb0cd8c | 83282cb | 2026-11-23 | 45194878756: 1회차 `gates` 실패(Maven Central 429, 코드 문제 아님), macOS 취소(러너 없음). 실패한 작업만 다시 돌린 2회차에 `gates`·macOS 성공. Windows 는 두 회차 모두 실패(selftest i6) |
| P1-07a | Windows CI 의 selftest i6 | T-20261123-234733-7f09 | 1bcf01b | de110e2 | 2026-11-24 | 45262721122: Windows 실패(selftest d11). `gates` 1회차 실패(cargo test 1 건 `PortInUse`), 다시 돌린 2회차 성공. macOS 성공 |
| P1-07b | Windows CI 의 selftest d11 과 감독 시험 | T-20261124-070034-0f4a | 019a9b8 | 1a37405 | 2026-11-24 | 45291231932: `gates`·macOS 성공, Windows 실패(cargo-test-check `lib=0`) |
| P1-08a | P1-07 리뷰 후속 R1–R7, 통합 시험의 Ryuk 끄기 | T-20261124-054704-a729 | 5bd3315 | e1ae6fb | 2026-11-24 | 45341111870: `gates`·macOS 성공, Windows 실패(같은 자리) |
| P1-07c | Windows CI 의 cargo-test-check(`src\lib.rs`), P1-08a 리뷰 후속 | T-20261124-153252-6be6 | e842b66 | 04807f1 | 2026-11-28 | 46079919055: 세 작업 모두 성공(처음) |
| P1-08b | 연결 저장(저장소 V2, 접속 대상에 묶은 암호화 비밀번호) | T-20261128-080107-692d | 1b04434 | 9b65886 | 2026-12-06 | 47635943964: 세 작업 모두 성공 |
| P1-09 | 관리 API 의 연결 리소스, CORS 쓰기 메서드 | T-20261206-190802-7617 | caf7a72 | fdffdaa | 2026-12-07 | 47720014539: 세 작업 모두 성공 |
| P1-10 | Oracle Provider | T-20261207-090631-62a8 | a2b6c39 | 164904e | 2026-12-07 | 47789847400: `gates` 실패(`integration.sh`, Oracle 이미지를 받지 않았다), desktop 두 작업 성공 |
| P1-10a | Oracle 통합 시험의 이미지를 CI 에서만 받기 | T-20261207-183558-5f50 | 1b30d29 | 8a6f4fc | 2026-12-07 | 47817723214: 세 작업 모두 성공 |
| P1-11 | MSSQL(SQL Server) Provider(통합 시험 없음) | T-20261207-212402-bede | 720bb64 | e69810b | 2026-12-08 | 47959311733: 세 작업 모두 성공 |
| P1-12a | 풀 경화와 P1-11 후속 | T-20261208-162612-c633 | c1d7884 | 6475bcd | 2026-12-08 | 48053561937: 1회차 `gates` 실패(cargo test 1 건, ETXTBSY). 실패한 작업만 다시 돌린 2회차 성공 |
| P1-12a1 | desktop 감독 시험의 ETXTBSY 경쟁(테스트 코드) | T-20261208-224737-d4af | b1e3abe | 7292c07 | 2026-12-09 | 48150372807: `gates`·Windows 성공. macOS 는 러너가 없어 취소, 2회차 성공 |
| P1-12b | MariaDB·PostgreSQL·Oracle 의 내부 읽기 전용 조회 경로 | T-20261209-051001-b4c8 | 48fd558 | 39409ef | 2026-12-09 | 48223312919: 1회차 세 작업 모두 성공 |
| P1-12c | SQL Server 의 늘 롤백하는 조회, 연결 시험의 쓰기 권한 경고 | T-20261209-130945-1253 | 78eb16b | 2f5c0c9 | 2026-12-11 | 48742701194: 1회차 세 작업 모두 성공 |
| P1-12e | 설정 경화(기동 설정 검사, desktop 바인딩 가드) | T-20261211-171232-8d06 | 4904c35 | cd39286 | 2026-12-11 | 48787264910: 결론 실패. Windows 실패(selftest d11, 러너 이미지 갱신 뒤), `gates`·macOS 성공 |
| P1-12e1 | Windows CI 의 selftest d11 함수 심 | T-20261211-221806-938a | 7ba3e45 | d8666db | 2026-12-12 | 48815485289: 결론 실패. Windows 실패(selftest PASS 뒤 exit 1). macOS 는 러너가 없어 취소, 다시 돌려 성공. `gates` 성공 |
| P1-12e2 | d11 진단 빼기 | T-20261212-063136-a7a1 | 86d33d4 | b19d71b | 2026-12-12 | 48908786281: 결론 실패. Windows 실패(같은 증상), `gates`·macOS 성공 |
| P1-12e3 | selftest EXIT trap 의 chmod 를 돕는 단계로 | T-20261212-101444-2ecc | 0210516 | 4394667 | 2026-12-12 | 48926434405: 세 작업 모두 성공 |
| P1-12f | 원격 Docker 데몬의 통합 시험과 샌드박스 규칙 | T-20261213-074506-20e2 | 10144eb | 09c9eaa | 2026-12-13 | 49053275598: 세 작업 모두 성공 |
| P1-08c | server 의 마스터 키 교체 | T-20261212-171619-e389 | e8d358a | 3e33207 | 2026-12-13 | 49076251358: 세 작업 모두 성공 |
| P1-12g | Gradle 의존성 검증(CI-2) | T-20261213-153929-2adf | e2a4c3f | 8dea39e | 2026-12-18 | 50290338350: 세 작업 모두 성공(Gradle 캐시는 정확한 키로 복원) |
| P1-12h | Phase 1 보고와 마무리(이 보고) | T-20261218-211004-8ecb | c1fc824 | e96f53e | 2026-12-19 | 50378650705: 1회차 `gates` 실패(Checkout 에서 github.com 에 연결하지 못했다. 러너의 네트워크이고 빌드와 시험은 돌지 않았다), desktop 두 작업 성공. 실패한 작업만 다시 돌린 2회차에 `gates` 성공(P2-01 에서 적음) |

- MIT 라이선스 커밋(319c8ee)은 Phase 1 태스크 번호가 없고, 저장소에 팩토리 태스크 ID 가 적혀 있지 않다. 코드와 시험은 바뀌지 않았다([CHANGELOG.md](../CHANGELOG.md) 「MIT 라이선스」).
- P1-01 부터 P1-05 까지는 저장소를 공개하기 전에 커밋했다. 첫 CI 실행은 공개한 날(2026-11-23)의 P1-06 코드에서 돌았다.
- CI 실행의 「1회차」·「2회차」는 같은 커밋을 다시 돌린 것이다. 실패와 다시 돌림의 원인은 [BACKLOG.md](BACKLOG.md) CI-1 에 있다. Windows 작업은 P1-06 부터 P1-08a 까지 실패했고(selftest i6, d11, cargo-test-check 의 차례), P1-07c 코드에서 처음 성공했다. 러너 이미지가 바뀐 뒤 P1-12e·P1-12e1·P1-12e2 코드에서 다시 실패했고 P1-12e3 코드에서 다시 성공했다. 그 원인의 일부(어느 픽스처에서 chmod 가 실패하는지)는 확인하지 않은 추론이다(PLAT-1).
- 태스크마다의 변경과 남은 것은 [CHANGELOG.md](../CHANGELOG.md), Phase 1 태스크 표는 [ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 1 태스크」에 있다.

## 테스트 수의 변화

[TEST_PLAN.md](TEST_PLAN.md) 「테스트 수」의 Phase 1 줄을 그대로 옮겼다. 모두 통과, 건너뜀 0 이다. P0-D 의 수는 runtime 단위 300, 통합 23, vitest 30, cargo test 32 였다.

| 태스크 | 커밋 | runtime 단위 | 통합 | vitest | cargo test |
|---|---|---|---|---|---|
| P1-01 | 99040c0 | 300 | 23 | 30 | 32 |
| P1-02 | 9fc70db (2026-11-22) | 300 | 23 | 30 | 38 |
| P1-03 | 2698115 (2026-11-22) | 703 | 24 | 42 | 50 |
| P1-04 | 037385b (2026-11-23) | 868 | 26 | 43 | 68 |
| P1-05 | 6ceef51 (2026-11-23) | 871 | 28 | 43 | 71 |
| P1-06 | 39c90e1 (2026-11-23) | 894 | 33 | 44 | 79 |
| P1-07 | bb0cd8c (2026-11-23) | 1093 | 52 | 44 | 79 |
| P1-08a | 5bd3315 (2026-11-24) | 1146 | 54 | 44 | 79 |
| P1-07c | e842b66 (2026-11-28) | 1146 | 54 | 44 | 79 |
| P1-08b | 1b04434 (2026-12-06) | 1537 | 58 | 44 | 79 |
| P1-09 | caf7a72 (2026-12-07) | 1913 | 60 | 44 | 79 |
| P1-10 | a2b6c39 (2026-12-07) | 2069 | 76 | 44 | 79 |
| P1-10a | 1b30d29 (2026-12-07) | 2069 | 86 | 44 | 79 |
| P1-11 | 720bb64 (2026-12-08) | 2310 | 95 | 44 | 79 |
| P1-12a | c1d7884 (2026-12-08) | 2366 | 102 | 44 | 79 |
| P1-12a1 | b1e3abe (2026-12-09) | 2366 | 102 | 44 | 79 |
| P1-12b | 48fd558 (2026-12-09) | 2487 | 140 | 44 | 79 |
| P1-12c | 78eb16b (2026-12-11) | 2567 | 155 | 44 | 79 |
| P1-12e | 4904c35 (2026-12-11) | 2718 | 159 | 44 | 79 |
| P1-12e1 | 7ba3e45 (2026-12-12) | 2718 | 159 | 44 | 79 |
| P1-12e2 | 86d33d4 (2026-12-12) | 2718 | 159 | 44 | 79 |
| P1-12e3 | 0210516 (2026-12-12) | 2718 | 159 | 44 | 79 |
| P1-12f | 10144eb (2026-12-13) | 2718 | 230 | 44 | 79 |
| P1-08c | e8d358a (2026-12-13) | 2790 | 233 | 44 | 79 |
| P1-12g | e2a4c3f (2026-12-18) | 2790 | 233 | 44 | 79 |
| P1-12h | c1fc824 (2026-12-19) | 2790 | 233 | 44 | 79 |

- P1-06 은 MariaDB Metadata DB 를 내장 SQLite 로 바꿨으므로 통합 시험의 기반이 바뀌었다. P1-07 부터 업무 DB 의 Testcontainers 시험이 통합에 든다. P1-12f 부터 통합 시험은 원격 Docker 데몬에서도 돌고, CI 는 로컬 방식이다(P112F-4).
- CI 의 Windows 작업의 cargo test 는 41 이다. unix 전용 시험은 Windows 에서 컴파일되지 않는다(CI-1).
- P1-12h 는 코드와 시험을 바꾸지 않았다. P1-12h 의 줄은 이 태스크의 개발 단계에서 게이트를 돌려 센 값이다(macOS arm64 로컬, 통합은 원격 Docker 데몬에서 493 초). 첫 `integration.sh` 시도는 다른 작업의 샌드박스 컨테이너가 쥔 한도에 새 2 GiB 를 더하면 공유 메모리 예산(4 GiB)을 넘어 MariaDB·PostgreSQL·Oracle 컨테이너가 거부됐다(139 건 실행, 3 건 실패. 환경의 일이고 결함이 아니다, BACKLOG P112F-3). 예산이 빈 뒤 한 번 더 돌린 실행의 수다. 그 수는 P1-12h 코드의 CI 실행 50378650705 의 2회차 `gates` 의 수(runtime 단위 2790, JUnit 파일 115 개, 통합 233, 파일 15 개, vitest 44, cargo test 79)와 같다(P2-01 에서 적음).

## 사람의 결정

모두 사람이 내린 결정이다. 인용 부호 안은 사람이 고른 글자 그대로다. 커밋이나 병합의 승인은 그 코드의 승인이고, ADR 에 적은 결정의 승인으로 치지 않는다([ADR 목록](ADR/README.md)의 상태 규칙).

| 날짜 | 결정 | 저장소의 근거 |
|---|---|---|
| 2026-11-23 | Java 17 기준선(「1. 진행」), 내장 SQLite Metadata 저장소(「2. SQLite 내장」), kid 방식은 나중에(「4. 병합 및 승인 (키ID 방식은 나중에 도입)」) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-2 |
| 2026-11-23, 2026-11-24 | P1-07 의 결정: PostgreSQL 드라이버 내려받기, CI-2 「Phase 1 마무리로 미룸」, 「Oracle만, MSSQL은 테스트 생략」, MIT 라이선스, Windows CI 의 작은 태스크(P1-07a, P1-07b, P1-07c), 릴리스는 Phase 8 | [REQUIREMENTS.md](REQUIREMENTS.md) AR-3 |
| 2026-11-24 | 연결 저장(Q1 「계획안 + TLS 약화 시 재입력 (권장)」), 키 교체는 나중에(Q2 「나중에 (권장)」) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-4 |
| 2026-12-06 | 관리 API 의 연결 리소스 Q1–Q5(예: Q3 원시 URL 「받지 않음 (권장)」) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-5 |
| 2026-12-07 | Oracle Provider Q1–Q4(예: Q3 「P1-12의 조회에서 트랜잭션으로 (권장)」) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-6 |
| 2026-12-07, 2026-12-08 | SQL Server Provider (a)–(e), Q-A1, Q-A2 | [REQUIREMENTS.md](REQUIREMENTS.md) AR-7 |
| 2026-12-08 | P1-12 Q1–Q8(예: Q1 「내부 전용 (권장)」, Q2 「늘 롤백하는 트랜잭션 (권장)」, Q8 「권장안대로 (권장)」의 하위 태스크 분할) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-8 |
| 2026-12-09 | 조회 경로 B1–B6 | [REQUIREMENTS.md](REQUIREMENTS.md) AR-9 |
| 2026-12-09 | SQL Server 의 조회와 쓰기 권한 경고 C1, C2 | [REQUIREMENTS.md](REQUIREMENTS.md) AR-10 |
| 2026-12-11 | 설정 경화 E1–E4 | [REQUIREMENTS.md](REQUIREMENTS.md) AR-11 |
| 2026-12-13 | 마스터 키 교체 K1–K4(K3 「서버 LAN 주소로 열기」는 권장안이 아니었다) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-12 |
| 2026-12-13, 2026-12-18 | Gradle 의존성 검증 Q1–Q3(Q3 「빈 홈에서 다시 생성 (권장)」이 Q1 의 생성 방법을 대체) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-13 |
| 2026-12-18 | Phase 1 마무리: Q1 「받아들이고 기록 (권장)」(P108-8 (1)–(5)), Q2 「조건만 남김 (권장)」, Q3 「이름만 빼고 고침 (권장)」, Q3a 「5곳 모두 (권장)」 | [REQUIREMENTS.md](REQUIREMENTS.md) AR-14 |
| 2026-12-19 | P1-12h 의 품질 게이트와 커밋: E1 「변경 없이 다시 (권장)」(게이트 3회차에서 한 번 실패한 desktop 시험의 경쟁 때문에 바꾸지 않고 다시 돌린다. 경쟁은 다음 태스크가 BACKLOG 에 적고 고친다), A1 「받아들이고 커밋·병합·push (권장)」(SQL Server 의 줄, 쓰기 거부 d, 로그의 비밀번호 평문 f 가 부분 충족인 채로 Phase 1 을 닫는 것을 받아들이고 커밋·병합·push 를 승인한다. P2-01 에서 적음) | [REQUIREMENTS.md](REQUIREMENTS.md) AR-14 |

- **사람의 검토를 기다리는 ADR (제안 상태 15 건):** ADR-015, ADR-018, ADR-020, ADR-022, ADR-023, ADR-024, ADR-027, ADR-028, ADR-029, ADR-030, ADR-031, ADR-032, ADR-033, ADR-034, ADR-035. 사람이 받아들이면 승인됨으로 바꾼다([ADR 목록](ADR/README.md)). A1 의 커밋 승인으로는 바뀌지 않는다(위 규칙). 2026-12-19 에 사람이 15 건을 모두 승인했다([REQUIREMENTS.md](REQUIREMENTS.md) AR-15, P2-02 에서 적음. ADR-022 는 결정 8 을 고친 뒤).
- **사람이 고를 것 (이 보고는 정하지 않는다):** P108C-3(Oracle 조회 제한 시간의 분류, 세 길), P112G-6(복원한 캐시의 Gradle 이 만든 데이터, 세 길), CI-3(보호 파일 `selftest.sh` 의 남은 네 가지를 고치는 동의), P112F-1(원격 Docker 데몬의 LAN 노출, K3 를 다시 볼 때), P108A-R2(머신 수준의 Ryuk 노출, 프로젝트 밖). 2026-12-19 에 사람이 다섯 모두 권장안대로 정했다([REQUIREMENTS.md](REQUIREMENTS.md) AR-15, P2-02 에서 적음): P108C-3 은 다시 일어나면 예외 연쇄 전체를 남긴다, P112G-6 은 받아들인다, CI-3 은 동의(P2-02 에서만), P112F-1 은 그대로 둔다(K3 유지), P108A-R2 는 프로젝트 밖의 일로 기록만 유지한다.

## 남은 문제

열린 [BACKLOG.md](BACKLOG.md) 항목 121 개를 목표별로 묶었다(P1-12h 의 정리 뒤). 목표는 계획이며 바뀔 수 있다. 심각도는 medium 7, low 13, info 101 이고 high·critical 은 없다.

| 목표 | 수 | 항목 |
|---|---|---|
| Phase 2 (SQL 검사기·파서) | 13 | [P112A-4](BACKLOG.md), [P112B-1](BACKLOG.md), [P112B-4](BACKLOG.md), [P112B-6](BACKLOG.md), [P112B-10](BACKLOG.md), [P112B-11](BACKLOG.md), [P112B-12](BACKLOG.md), [P112B-17](BACKLOG.md), [P112C-1](BACKLOG.md), [P112C-2](BACKLOG.md), [P112C-3](BACKLOG.md), [P112C-11](BACKLOG.md), [P112C-12](BACKLOG.md) |
| Phase 4·5 (데이터 API, 출력 형식) | 5 | [P0A-I2](BACKLOG.md), [P112B-8](BACKLOG.md), [P112B-13](BACKLOG.md), [P112B-14](BACKLOG.md), [P112E-4](BACKLOG.md) |
| Phase 6 (Desktop UI, 연결 화면) | 10 | [P0C-R5](BACKLOG.md), [P0C-R7](BACKLOG.md), [P103-2](BACKLOG.md), [P103-3](BACKLOG.md), [P104-5](BACKLOG.md), [P106-7](BACKLOG.md), [P108-8](BACKLOG.md), [P108C-2](BACKLOG.md), [P109-2](BACKLOG.md), [P110-5](BACKLOG.md) |
| Phase 8 또는 CI 의 Windows 작업 | 8 | [P0C-R6](BACKLOG.md), [P0C-C2-3](BACKLOG.md), [P103-7](BACKLOG.md), [P104-7](BACKLOG.md), [P106-3](BACKLOG.md), [PLAT-1](BACKLOG.md), [CI-1](BACKLOG.md), [P107-8](BACKLOG.md) |
| 계기가 생길 때 (모듈 추가, 라이브러리·드라이버 올리기, 첫 기능, 첫 CI 실행 등) | 21 | [P0A-N2](BACKLOG.md), [P0A-N3](BACKLOG.md), [P0A-N4](BACKLOG.md), [P0B-R3](BACKLOG.md), [P103-5](BACKLOG.md), [P103-6](BACKLOG.md), [P104-R6](BACKLOG.md), [P105-R3](BACKLOG.md), [P108A-R4](BACKLOG.md), [P108-4](BACKLOG.md), [P108-6](BACKLOG.md), [P109-1](BACKLOG.md), [P112A-1](BACKLOG.md), [P112A-2](BACKLOG.md), [P112B-9](BACKLOG.md), [P112E-2](BACKLOG.md), [P112E-3](BACKLOG.md), [P112F-4](BACKLOG.md), [P112F-7](BACKLOG.md), [P112G-2](BACKLOG.md), [P112G-4](BACKLOG.md) |
| 사람의 결정이나 동의 | 5 | [CI-3](BACKLOG.md), [P108A-R2](BACKLOG.md), [P108C-3](BACKLOG.md), [P112F-1](BACKLOG.md), [P112G-6](BACKLOG.md) |
| 정하지 않음 (「나중에」, 「필요할 때」 포함) | 59 | [P103-4](BACKLOG.md), [P104-1](BACKLOG.md), [P104-2](BACKLOG.md), [P104-8](BACKLOG.md), [P104-R2](BACKLOG.md), [P104-R3](BACKLOG.md), [P104-R4](BACKLOG.md), [P104-R5](BACKLOG.md), [P104-R7](BACKLOG.md), [P105-R4](BACKLOG.md), [P105-R5](BACKLOG.md), [P105-R7](BACKLOG.md), [P106-1](BACKLOG.md), [P106-2](BACKLOG.md), [P106-4](BACKLOG.md), [P106-5](BACKLOG.md), [P106-8](BACKLOG.md), [P106-9](BACKLOG.md), [CI-4](BACKLOG.md), [P107-6](BACKLOG.md), [P107-7](BACKLOG.md), [P107-9](BACKLOG.md), [P107-10](BACKLOG.md), [P108-2](BACKLOG.md), [P108C-1](BACKLOG.md), [P109-3](BACKLOG.md), [P110-2](BACKLOG.md), [P110-3](BACKLOG.md), [P110-4](BACKLOG.md), [P110-6](BACKLOG.md), [P110-7](BACKLOG.md), [P111-3](BACKLOG.md), [P111-4](BACKLOG.md), [P111-5](BACKLOG.md), [P111-6](BACKLOG.md), [P112A-5](BACKLOG.md), [P112A-6](BACKLOG.md), [P112B-2](BACKLOG.md), [P112B-3](BACKLOG.md), [P112B-5](BACKLOG.md), [P112B-7](BACKLOG.md), [P112B-15](BACKLOG.md), [P112B-16](BACKLOG.md), [P112C-4](BACKLOG.md), [P112C-5](BACKLOG.md), [P112C-6](BACKLOG.md), [P112C-7](BACKLOG.md), [P112C-8](BACKLOG.md), [P112C-9](BACKLOG.md), [P112C-10](BACKLOG.md), [P112E-1](BACKLOG.md), [P112E-5](BACKLOG.md), [P112F-2](BACKLOG.md), [P112F-3](BACKLOG.md), [P112F-5](BACKLOG.md), [P112F-6](BACKLOG.md), [P112G-1](BACKLOG.md), [P112G-3](BACKLOG.md), [P112G-5](BACKLOG.md) |

- medium 7 개는 모두 위 「쓰기 거부」의 남은 길이고 목표는 Phase 2 의 SQL 검사기다: P112B-1, P112B-10, P112B-11, P112B-12, P112C-1, P112C-11, P112C-12.
- 목표가 「Phase 1」이거나 「P1-12h 에서 정한다」인 열린 항목은 없다(사람의 결정 AR-14 Q1, Q2).
- P2-02 뒤의 주 (2026-12-19, P2-02 에서 적음): 위 표는 Phase 1 을 닫을 때의 것이고 고치지 않았다. 「사람의 결정이나 동의」 다섯은 사람이 정했다([REQUIREMENTS.md](REQUIREMENTS.md) AR-15). CI-3 은 P2-02 가 고쳐 닫혔고 P112G-6 은 받아들임으로 닫혔다. 그래서 열린 항목은 119 개다(medium 7, low 12, info 100). P108C-3 의 목표는 Phase 2 (SQL 시험 실행)가 되었고, P112F-1 과 P108A-R2 는 결정을 적은 채 사람(K3 를 다시 볼 때, 프로젝트 밖)으로 남는다.
- P1-12h 의 품질 게이트 3회차에서 한 번 실패한 desktop 감독 시험(`java_17_passes_the_version_check_and_spawns_the_runtime` 의 경쟁)은 Phase 1 안에서 고치지 않고 다음 태스크 P2-01 로 넘겼다(사람의 결정 E1 「변경 없이 다시 (권장)」, 2026-12-19). 그래서 위 열린 항목 121 개에 들어 있지 않다. P2-01 이 이를 BACKLOG 완료 표의 P112H-T1 로 적고 닫는다(P2-01 에서 적음).

## 미검증

아래는 고른 것이다. 나머지 미검증 항목은 열린 [BACKLOG.md](BACKLOG.md) 항목과 각 ADR 의 「미검증」 줄에 있다.

- **Windows:** CI 의 Windows 작업은 `--desktop-only` 라 런타임(Gradle) 단계를 돌리지 않는다. Windows 의 런타임, 데이터 디렉터리와 키 파일의 권한(P104-7), 실제 앱 실행·번들·서명은 확인하지 않았다(PLAT-1). Linux 의 앱 실행·번들도 확인하지 않았다.
- **SQL Server:** 실제 서버로 아무것도 확인하지 않았다. 로그인 성공, TLS 인증서 확인, 조회 경로, 형식 표, 쓰기 권한 쿼리, 풀 동작이 그렇다(P111-5, P112C-5, P112C-10, 사람의 결정 AR-3).
- **실제 TLS 서버:** pgjdbc 의 `root.crt`·`sslrootcert`(P107-6), pgjdbc 가 클라이언트 인증서와 키를 읽지 않게 하는 고정 속성 `sslcert=""`·`sslkey=""`([ADR-027](ADR/ADR-027-database-provider.md) 결정 4. 근거는 단위 시험 `PostgreSqlClientCertificateTest` 뿐이고 그 시험은 Windows 에서 건너뛴다), Oracle 의 TCPS(P110-3). 통합 시험의 서버는 TLS 가 꺼져 있다.
- **MariaDB 의 `permitRedirect=false`:** 고정 속성이지만 다른 호스트로 보내는 서버를 만들지 않아 통합 시험이 없다(P107-7).
- **PostgreSQL 의 응답 없는 서버:** 연결 시험이 TIMEOUT 까지 2.0 초 또는 4.0 초가 걸렸다(시험의 connectTimeout 2 초, 모두 시험 한도 안). 원인은 확인하지 않았다(P107-9).
- **원격 Docker 데몬의 청소와 재시도:** 시작 청소가 실제로 컨테이너를 지운 일과 바인딩 충돌 재시도는 실제 데몬에서 일어나지 않았다. 예산 거부는 실제 데몬에서 일어났다: P1-08c 의 테스터 1회차와 이 태스크의 첫 `integration.sh` 시도(P112F-3).
- **로컬 Docker 데몬:** P1-12f 의 샌드박스 코드가 로컬 방식으로 실제로 돈 기록은 CI 의 실행(49053275598, 49076251358, 50290338350, 50378650705 의 2회차)뿐이다. CI 밖의 로컬 Docker 데몬에서 돈 기록은 없고, 청소가 실제로 지운 컨테이너도 없다(`swept=0`, P112F-4).
- **P1-12a1 의 ETXTBSY 수정:** desktop 감독 시험의 Linux 경쟁(ETXTBSY)을 고친 것은 「Text file busy」 줄이 없다고 기록한 Linux 녹색 실행들(P1-12a1 코드의 실행 48150372807 부터)로만 뒷받침된다. 녹색 실행은 경쟁이 없어졌다는 증명이 아니다(CI-1).
- **다른 서버 버전:** 시험한 것은 MariaDB 12.3.3, PostgreSQL 16, Oracle 23.26.4(로컬 이미지)뿐이다(P107-8). CI 는 Oracle 의 움직이는 태그를 받는다(P110-6).
- **SQLite 네이티브:** sqlite-jdbc 의 네이티브 20 개 가운데 Mac/aarch64 와 Linux/x86_64 만 실행했다(P106-3).
- **빈 Gradle 캐시의 CI:** 실행 50290338350 은 Gradle 캐시를 정확한 키로 복원했다. 실행 50378650705 의 2회차도 Gradle 캐시를 복원했다(P2-01 에서 적음). 빈 캐시에서 모두 받는 CI 실행은 아직 없다(P112G-2).
- **Oracle 조회 제한 시간의 분류:** 원격 Docker 데몬에서 한 번 `TIMEOUT` 대신 `QUERY_FAILED` 였다. 원인은 확인하지 않았다(P108C-3).
- **사람의 인수 확인:** macOS 에서만 했다.

## 다음 단계

1. (완료) 사람이 A1 로 커밋·병합·push 를 승인했고, P1-12h 는 c1fc824 (2026-12-19)로 커밋됐다. 사람은 그때 SQL Server 의 줄(위 표의 a, b, c 와 명세 11·12절의 SQL Server 항목), 쓰기 거부(d), 로그의 비밀번호 평문(f)이 **부분 충족**인 채로 Phase 1 을 닫는 것을 받아들였다(사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」, 2026-12-19). 위 「통과 기준과 근거」의 두 읽기(SQL Server, d)는 그대로 추론이고, A1 이 세 부분 충족의 받아들임이다. Phase 1 이 끝났다. 그 커밋 표시와 push 뒤의 CI 실행은 다음 태스크 P2-01 이 적었다.
2. (완료) A1 에 따라 병합하고 push 했다(공개 커밋 e96f53e). 그 CI 실행 50378650705 은 1회차의 `gates` 가 Checkout 에서 러너의 네트워크로 실패했고 그 작업만 다시 돌린 2회차에 성공했다(위 「요약」의 CI, [BACKLOG.md](BACKLOG.md) CI-1). 이 태스크는 `ci.yml` 의 주석 줄만 바꿨다(AR-14 Q3a).
3. (완료) 사람이 제안 상태의 ADR 15 건을 검토하고, 위 「사람이 고를 것」의 다섯 가지를 정한다. 2026-12-19 에 사람이 모두 권장안대로 정했고([REQUIREMENTS.md](REQUIREMENTS.md) AR-15), P2-02 가 그 결정을 문서에 적었다.
4. Phase 2(SQL 저장소)를 계획한다. 범위는 SQL CRUD, 파라미터 파서·정의, SELECT 전용 검증, 테스트 실행, 버전 이력이고, 통과 기준은 명세 12절 Parameter Test 7 종, 4개 DB 에서 인젝션 문자열이 값으로만 바인딩됨, DML·DDL·다중문 거부다([ARCHITECTURE.md](ARCHITECTURE.md) 「Phase 계획」). 조회의 HTTP 는 Phase 2 의 SQL 저장소·시험 실행과 함께 만든다(사람의 결정 AR-8 Q1). 목표가 Phase 2 인 BACKLOG 항목 13 개(위 표, medium 7 개 포함)를 함께 본다.
