# QueryHub

SQL 기반 API 데이터 서비스 및 데이터 추출 데스크톱 플랫폼.

SQL 을 저장하고 API 엔드포인트와 연결해, 외부 시스템이 HTTP API 로 데이터를 조회할 수 있게 한다. 단순한 SQL 클라이언트가 아니라
데이터웨어하우스(DW)의 조회 API 서버로 쓸 수 있는 독립형 제품이다. 하나의 런타임(Spring Boot 실행 JAR)이 두 가지 모드로 동작한다.

- **desktop**: Tauri 데스크톱 앱이 런타임을 자식 프로세스로 띄운다. 루프백(127.0.0.1)에만 바인딩한다.
- **server**: `java -jar` 로 서버에서 실행한다(Docker 이미지는 계획, Phase 8). 모든 인터페이스에 바인딩한다.

이 README 는 입구다. 자세한 내용은 아래 [문서](#문서)의 각 파일에 있다.

## 현재 상태: Phase 1 완료, Phase 2 진행 중 (P2-07a 커밋 전)

Phase 1(DB 연결)은 마지막 태스크 P1-12h(Phase 1 보고와 마무리)의 커밋(c1fc824, 2026-12-19)으로 완료됐다. 사람은 그 커밋 때 SQL Server, 쓰기 거부, 로그의 비밀번호 평문이 부분 충족인 채로 Phase 1 을 닫는 것을 받아들였다(사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」, 2026-12-19, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-14). 결과, 통과 기준과 근거, 태스크별 커밋과 CI 실행, 사람의 결정, 미검증 항목은 [Phase 1 보고](docs/PHASE1-REPORT.md)에 있다. Phase 2(SQL 저장소)는 P2-03 부터 진행 중이다. 그 전의 P2-01 은 P1-12h 의 후속(커밋 표시, CI 실행, P1-12h 의 게이트에서 한 번 실패한 desktop 감독 시험의 기다림)이고 caf7407 (2026-12-19)로 커밋됐다(공개 저장소의 04b57db). 보고의 「다음 단계」 3 이 사람에게 맡긴 것(제안 상태였던 ADR 15 건과 「사람이 고를 것」 다섯 가지)은 2026-12-19 에 사람이 모두 권장안대로 정했다([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-15). 지금 제안 상태인 ADR 은 없다. P2-02 는 그 결정을 문서에 적고 보호 파일 `scripts/gate/selftest.sh` 의 남은 네 가지(BACKLOG CI-3)를 고친 후속이고 1441bba (2026-12-19)로 커밋됐다(공개 저장소의 7dbc16e). Phase 2 의 계획(태스크 P2-03–P2-11)과 결정 R0–R15 는 2026-12-19 에 사람이 모두 권장안대로 정했다([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-16, 태스크 표는 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 「Phase 2 태스크」). 첫 태스크 P2-03 은 이름 있는 파라미터(`:name`)의 렉서와 JDBC `?` 변환이고([docs/ADR/ADR-037-named-parameters-and-binding.md](docs/ADR/ADR-037-named-parameters-and-binding.md)) dd24487 (2026-12-19)로 커밋됐다(공개 저장소의 9862d74). 둘째 태스크 P2-04 는 SQL 원문이 SELECT 한 문장인지 보는 SQL 검사기이고([docs/ADR/ADR-036-sql-inspector-select-only-rules.md](docs/ADR/ADR-036-sql-inspector-select-only-rules.md)) 927352a (2026-12-23)로 커밋됐다(공개 저장소의 b1cd218). 첫 코드 리뷰가 찾은 우회 때문에 JSqlParser 는 원문이 아니라 렉서가 만든 파서용 글을 읽는다(사람의 결정 Q3, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-17). 셋째 태스크 P2-05 (57ab428 (2026-12-24))는 그 검사기를 조회 경로에 연결한다: 조회 유스케이스가 모든 실행 전에, 비밀번호의 복호화와 풀보다 먼저 검사하고, 서버의 세션 따옴표 모드를 조회마다 고정한다(사람의 결정 「조회마다 고정 (권장)」, AR-18). 첫 코드 리뷰가 PostgreSQL 의 열 표기로 금지 함수를 부르는 우회를, 두 번째와 세 번째 코드 리뷰가 SQL Server 에서 구분자 없는 둘째 문장이 숨는 우회를 찾아 닫았다(뒤의 것의 시험은 단위 시험만이고, SQL Server 2022 에서 한 번 확인했다). 넷째 태스크 P2-06(SQL 정의의 저장)은 둘로 나눴다. P2-06a (361b21b (2026-12-25))는 저장하는 SQL 정의의 도메인 규칙([docs/ADR/ADR-038-sql-definition-domain-rules.md](docs/ADR/ADR-038-sql-definition-domain-rules.md))과, 여러 줄이나 탭으로 쓴 SQL 을 한 줄로 쓴 것과 같게 검사하는 고침, P2-05 의 후속이고 공개 저장소의 b1a7696 이다. P2-06b (b6cd4f6 (2026-12-26))는 스키마 V3, 저장소, 저장할 때의 SQL 검사, 바뀌지 않는 버전, 정의가 쓰는 연결의 409 이고([docs/ADR/ADR-039-sql-definition-storage.md](docs/ADR/ADR-039-sql-definition-storage.md)) 공개 저장소의 ee552cd 다. 다섯째 태스크 P2-07(파라미터 값의 검증과 바인딩)도 둘로 나눴고 앞쪽 P2-07a 는 커밋 전이다. 검사한 SQL 과 JDBC 드라이버가 보내는 SQL 을 같게 하고(드라이버가 주석을 코드로 만들어 검사를 비켜 가던 길을 닫았다. 주석은 이제 빼고 보낸다, 사람의 결정 「주석을 빼고 보내기 (권장)」, AR-20), 부를 때 준 파라미터의 값을 정의에 대어 본다([docs/ADR/ADR-040-parameter-values-and-binding.md](docs/ADR/ADR-040-parameter-values-and-binding.md)). 값을 DB 로 보내는 것은 P2-07b 다. SQL 정의를 저장하거나 실행하는 HTTP 엔드포인트는 아직 없다.

Phase 0 은 마지막 태스크 P0-D 의 커밋(d0b0f0f, 2026-11-20)으로 완료됐다. Phase 1 의 첫 태스크 P1-01(P0-D 리뷰 후속, 99040c0, 2026-11-21)은 게이트의 두 점검기가 다루지 못하는 입력을 거부하게 했다. 둘째 태스크 P1-02(P1-01 리뷰 5회차 후속, 9fc70db (2026-11-22))는 워크플로 점검이 셸 시작 env 이름과 더 많은 표현식 모양을 거부하게 하고, 데스크톱 셸의 포트 확인이 macOS 에서 연결 시간에 기대지 않게 했다(P101-T1). CI 워크플로는 2026-11-23 부터 공개 저장소(github.com/xgeekover/QueryHub)에서 push 로 실행된다. 늘 통과하지는 않았다: Linux `gates` 작업은 P1-10 코드(실행 47789847400)에서 실패해 P1-10a 가 고쳤고, 1회차만 실패하고 다시 돌려 통과한 실행도 있다. Windows 작업(desktop 단계만 돈다)은 P1-07c 코드에서 처음 통과했고, 러너 이미지가 바뀐 뒤 P1-12e–P1-12e2 코드에서 다시 실패했다가 P1-12e3 코드(실행 48926434405)부터 다시 통과한다. P1-12g 코드의 실행 50290338350 은 세 작업이 모두 성공했다. P1-12h 코드의 실행 50378650705 은 1회차의 `gates` 가 Checkout 단계에서 러너의 네트워크로 실패한 뒤(빌드와 시험은 돌지 않았다) 그 작업만 다시 돌린 2회차에 성공했다(desktop 두 작업은 1회차에 성공). P2-01 코드의 실행 50413954535, P2-02 코드의 실행 50442509840, P2-03 코드의 실행 50494732360, P2-04 코드의 실행 51282989719 도 1회차에 세 작업이 모두 성공했다. P2-05 코드의 실행 51590883734 은 1회차에 macOS 작업이 러너를 받지 못했고(작업은 돌지 않았다) 그 작업만 다시 돌린 2회차에 세 작업이 모두 성공했다(Linux 와 Windows 는 1회차에 성공). P2-06a 코드는 풀 리퀘스트 #3 의 실행 51728935548 이 1회차에 세 작업이 모두 성공했고, main 의 실행 51730958338 은 1회차와 2회차에 macOS 작업이 러너를 받지 못해(작업은 돌지 않았다) 3회차에 세 작업이 모두 성공했다(Linux 와 Windows 는 1회차에 성공). P2-06b 코드는 풀 리퀘스트 #4 의 실행 51895029319 와 main 의 실행 51897288575 이 모두 1회차에 세 작업이 성공했다. 실행마다의 결과는 [Phase 1 보고](docs/PHASE1-REPORT.md) 「태스크별 요약」과 [docs/BACKLOG.md](docs/BACKLOG.md) CI-1 에 있다.

셋째 태스크 P1-03(2698115 (2026-11-22))은 Phase 1 본래 범위의 첫 태스크로, 관리 API 에 관리자 토큰(Bearer)과 desktop 의 루프백 전용·Host 허용 목록을 더했다.

넷째 태스크 P1-04(037385b (2026-11-23))는 업무 DB 비밀번호를 암호화할 마스터 키와 `SecretCipher`(AES-256-GCM)를 더했다. desktop 은 OS 키체인 대신 셸이 만드는 키 파일을 쓴다(2026-11-23 사용자 결정, [ADR-023](docs/ADR/ADR-023-master-key-delivery.md)).

다섯째 태스크 P1-05(6ceef51 (2026-11-23))는 Spring Boot 4.1 을 그대로 두고 런타임을 OpenJDK 17 에서 컴파일·테스트·실행하게 했다(2026-11-23 사용자 결정, [ADR-025](docs/ADR/ADR-025-java-17-baseline.md)). 빌드는 로컬에 설치된 JDK 17 만 쓰고 JDK 를 내려받지 않는다. 데스크톱 셸은 Java 17 이상을 받는다.

여섯째 태스크 P1-06(39c90e1 (2026-11-23))은 MariaDB Metadata DB 를 두 모드 모두 내장 SQLite 저장소로 바꿨다(2026-11-23 사용자 결정 「2. SQLite 내장」, [ADR-026](docs/ADR/ADR-026-sqlite-embedded-metadata-store.md)). 런타임은 데이터 디렉터리(`QUERYHUB_DATA_DIR`) 안의 `queryhub.db` 를 쓰고, 데스크톱 앱은 환경변수 없이 시작한다. 외부 DB 와 개발용 compose 가 필요 없다. 로컬에서는 macOS arm64, CI 에서는 Linux 에서 실행했다.

일곱째 태스크 P1-07(bb0cd8c (2026-11-23))은 업무 DB 연결의 첫 부분이다. 공통 모듈 `adapter-dbprovider` 와 MariaDB·PostgreSQL Provider 가 검사한 필드로 URL 을 만들고, TLS 모드 말고는 드라이버 옵션을 거부하고, `Driver.connect` 로 연결을 시험하고, 연결마다 읽기 전용 풀을 연다([ADR-027](docs/ADR/ADR-027-database-provider.md)). P1-06 리뷰 후속 N1–N7 로 Metadata 저장소의 롤백 저널 안내, 파일 규칙, `open_mode=2`, UNC 실제 경로 검사도 고쳤다.

그 뒤의 태스크도 끝났다(아래 표). P1-07a(1bcf01b (2026-11-24))·P1-07b(019a9b8 (2026-11-24))·P1-07c(e842b66 (2026-11-28))는 Windows CI 의 실패를 고쳤고(P1-07c 는 P1-08a 리뷰 후속도 했다), P1-08a(5bd3315 (2026-11-24))는 P1-07 리뷰 후속, P1-08b(1b04434 (2026-12-06))는 연결 저장, P1-09(caf7a72 (2026-12-07))는 관리 API 의 연결 리소스, P1-10(a2b6c39 (2026-12-07))은 Oracle Provider, P1-10a(1b30d29 (2026-12-07))는 Oracle 통합 시험의 이미지를 CI 에서만 받기, P1-11(720bb64 (2026-12-08))은 MSSQL(SQL Server) Provider 다. P1-12(Phase 1 마무리)는 한 태스크로는 커서 P1-12a → P1-12b → P1-12c → P1-12e → P1-12f → P1-08c → P1-12g → P1-12h 순서의 하위 태스크로 나눴다(P1-12f 는 2026-12-13 에 들어갔다). P1-12a(c1d7884 (2026-12-08))는 풀 경화와 P1-11 후속이다. P1-12a1(b1e3abe (2026-12-09))은 Linux CI 에서 한 번 실패한 desktop 감독 시험(ETXTBSY)을 테스트 코드에서 고쳤다. 그 코드의 CI 실행 48150372807 은 성공했다(macOS 작업은 러너가 배정되지 않아 다시 돌렸다. Linux 의 녹색 실행 한 번이고 경쟁이 없어졌다는 증명은 아니다, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1). P1-12b(48fd558 (2026-12-09))는 MariaDB·PostgreSQL·Oracle 의 내부 읽기 전용 조회 경로다([ADR-032](docs/ADR/ADR-032-read-only-query-path.md)). 그 코드의 CI 실행 48223312919 는 1회차에 세 작업이 모두 성공했다(Linux 의 「Text file busy」 없는 녹색 실행이 하나 더 늘었다. 증명은 아니다, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1). P1-12c (78eb16b (2026-12-11))는 SQL Server 의 조회를 늘 롤백하는 트랜잭션으로 열고(실제 서버로는 미검증), 연결 시험이 쓰기 권한이 있는 계정에 경고를 더한다([ADR-033](docs/ADR/ADR-033-connection-test-write-privilege-warning.md)). 그 코드의 CI 실행 48742701194 는 1회차에 세 작업이 모두 성공했다(Linux 의 「Text file busy」 없는 녹색 실행이 하나 더 늘었다. 증명은 아니다, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1).

P1-12e (4904c35 (2026-12-11))는 설정 경화다. 새 기동 설정 검사([ADR-034](docs/ADR/ADR-034-startup-configuration-guard.md))가 설정을 모두 읽은 뒤, 저장소를 열고 포트를 열기 전에 받지 않는 설정을 거부한다: 운영 설정에서 온 `spring.autoconfigure.exclude`, 런타임이 쓰지 않는 Metadata 저장소 접속 설정 여섯 개(`spring.datasource.url`·`username`·`password`, `spring.flyway.url`·`user`·`password`), 허용 목록 밖의 `spring.datasource.hikari.*`. desktop 프로파일은 루프백이 아닌 `server.address` 로 기동하지 않는다(Tomcat 커넥터 검사가 두 번째 방어선이다). server 프로파일은 Phase 4 까지 모든 인터페이스에 바인딩한다(사람의 결정 E1–E4, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-11). 앞 태스크의 리뷰 후속(시험 셋, Javadoc 하나, 문서)도 함께 했다.

| 구분 | 내용 |
|---|---|
| 구현됨 (P0-A) | Gradle 멀티 모듈 빌드(`runtime/`), 모듈 의존 규칙(Gradle 선언 검사 + ArchUnit), 공통 응답·오류 형식, X-Request-Id, health 엔드포인트, 런타임 상태 관리 API, 프로파일(desktop/server), 게이트 스크립트(`scripts/gate/`) |
| 구현됨 (P0-B) | Metadata DB(MariaDB, P1-06 에서 내장 SQLite 로 바뀌었다) 연결과 기동 검사, Flyway 마이그레이션 V1(`app_setting`), `AppSettingRepository` 포트와 JDBC 구현(`adapter-metadata`), ArchUnit R8, Testcontainers 통합 테스트와 통합 테스트 게이트(`integration.sh`), 개발용 compose(`deploy/compose.dev.yml`, P1-06 에서 지웠다) |
| 구현됨 (P0-C) | Tauri 2.11 데스크톱 셸(`desktop/`): 런타임 JAR 을 자식 프로세스로 자동 시작·중지·재시작, 상태 화면(React 19 + shadcn/ui), 앱 종료 시 런타임 정지, 런타임의 부모 프로세스 감시(`QUERYHUB_DESKTOP_PARENT_PID`), desktop 프로파일의 관리 API CORS, 게이트의 desktop 단계(vitest, cargo test 판정기 `cargo-test-check.sh`, Tauri 버전 고정 검사) |
| 문서 기준선 (51141df) | `docs/` 의 요구사항, 아키텍처, ADR 19건, ERD, API 명세, DB 지원, 보안, 배포, 테스트 계획, 백로그와 루트의 `CHANGELOG.md` |
| 구현됨 (P0-D, d0b0f0f) | CI 워크플로 `.github/workflows/ci.yml`(P0-D 에서는 정의만 했고 2026-11-23 부터 실행된다, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md)), 게이트의 `--desktop-only`, 문서 점검 `docs-check.sh`, 워크플로 점검 `workflow-check.sh`, `selftest.sh --no-skip`, stdout 만 읽는 Docker 사전 점검, Windows `Path` 처리(미검증), ADR 은 모두 20건, [Phase 0 보고](docs/PHASE0-REPORT.md) |
| 구현됨 (P1-01, 99040c0) | P0-D 리뷰 후속 R1–R7. `workflow-check.sh` 는 YAML 파서가 아니므로 줄 단위로 다룰 수 없는 문법, 허용 목록 밖의 줄 모양, 여러 줄에 걸친 평범한 스칼라와 LF 가 아닌 줄바꿈 문자를 거부하고(`[UNSUPPORTED_SYNTAX]`), 같은 매핑의 같은 키(`[DUPLICATE_KEY]`), 대문자가 든 키(`[KEY_NOT_LOWERCASE]`, `env:` 변수 이름 말고), `continue-on-error`, `if:`, bash 가 아닌 `shell:`, 단계 밖의 `run:`(`[RUN_KEY]`), run 값 안의 `${{ }}` 를 거부하며, checkout 의 `persist-credentials: false` 는 그 단계의 `with:` 바로 아래만 센다. `docs-check.sh` 는 저장소 루트 밖으로 나가는 상대 링크를 깨진 링크로 센다. 두 점검기가 잡는 것과 잡지 못하는 것은 [SECURITY.md](docs/SECURITY.md)와 [TEST_PLAN.md](docs/TEST_PLAN.md)에 있다 |
| 구현됨 (P1-02, 9fc70db (2026-11-22)) | P1-01 리뷰 5회차 후속 C5-R1–R4 와 P101-T1, P0C-C2-1. `workflow-check.sh` 는 워크플로·job·단계 `env:` 의 셸·로더·러너 시작 변수 이름과 Windows 명령 찾기 변수(`BASH_ENV`, `PATH`, `PATHEXT`, `COMSPEC` 등)와 한 줄 `env:` 값(`[FORBIDDEN_ENV]`), 식별자 `secrets` 와 허용 속성 밖의 `github` 표현식(`[FORBIDDEN_EXPR]`), 블록 스칼라 안 빈 줄의 내용 열 앞 탭(`[UNSUPPORTED_SYNTAX]`)을 거부한다. 데스크톱 셸의 포트 확인(`launch::port_is_free`)은 macOS 에서 0.0.0.0·[::] 리스너를 바인딩만 하는 시험으로 찾고, TCP 자기 연결은 비어 있다로 본다(Windows 는 자기 연결 예외만 바뀌었고 미검증이다, PLAT-1). 남은 한계는 [SECURITY.md](docs/SECURITY.md)와 [TEST_PLAN.md](docs/TEST_PLAN.md)에 있다 |
| 구현됨 (P1-03, 2698115 (2026-11-22)) | 관리자 토큰([ADR-021](docs/ADR/ADR-021-admin-token-bearer.md), [ADR-022](docs/ADR/ADR-022-admin-token-implementation.md)). `/admin/**` 와 health 세 경로 밖의 `/actuator/**` 는 `Authorization: Bearer <토큰>` 을 요구한다(없거나 틀리면 401 `UNAUTHORIZED`, `WWW-Authenticate: Bearer`). 토큰이 없으면 런타임은 기동을 거부한다. 데스크톱 셸은 실행마다 OS 난수 생성기로 토큰을 만들어 런타임에는 환경변수 `QUERYHUB_ADMIN_TOKEN` 으로, UI 에는 Tauri 커맨드 `admin_token` 으로 넘긴다. server 는 `QUERYHUB_ADMIN_TOKEN` 이나 `QUERYHUB_ADMIN_TOKEN_FILE` 로 받는다. desktop 의 관리 요청은 소켓 원격 주소가 루프백이고 Host 가 허용 목록에 있을 때만 받는다(아니면 403 `FORBIDDEN`). Windows·Linux 의 셸은 미검증이다(PLAT-1). 남은 한계는 [SECURITY.md](docs/SECURITY.md)에 있다 |
| 구현됨 (P1-04, 037385b (2026-11-23)) | 마스터 키와 비밀 값 암호([ADR-023](docs/ADR/ADR-023-master-key-delivery.md), [ADR-024](docs/ADR/ADR-024-secret-cipher-format-and-rotation.md)). 런타임은 두 프로파일 모두 16진수 64 자의 마스터 키가 없으면 기동을 거부한다. server 는 `QUERYHUB_MASTER_KEY` 나 `QUERYHUB_MASTER_KEY_FILE` 로 받는다. desktop 셸은 첫 실행에 앱 로컬 데이터 디렉터리의 `secrets/master.key` 를 만들고(unix 0700/0600, 있는 파일은 덮어쓰지 않는다) 시작마다 읽어 환경변수로 넘긴다. 키 파일은 파일 권한만 지킨다([SECURITY.md](docs/SECURITY.md) 「마스터 키」). 새 모듈 `adapter-crypto` 의 AES-256-GCM 과 저장 형식 `qh1`. 비밀번호를 저장하는 연결 기능은 다음 태스크다. Windows·Linux 의 셸은 미검증이다(PLAT-1) |
| 구현됨 (P1-05, 6ceef51 (2026-11-23)) | Java 17 기준선([ADR-025](docs/ADR/ADR-025-java-17-baseline.md)). Spring Boot 4.1.2 는 그대로다. Gradle toolchain 은 정확히 17 이고 로컬에 설치된 JDK 만 자동 감지한다(foojay 없음, `runtime/gradle.properties` 의 `org.gradle.java.installations.auto-download=false`). 단위·통합 테스트와 통합 테스트가 띄우는 실행 JAR 이 Java 17 에서 돈다. 테스트가 테스트 JVM 의 버전, 모듈마다 클래스 파일 버전(61), 실행 JAR 안의 모든 클래스 버전을 확인한다. 데스크톱 셸은 Java 17 이상을 받고 16 이하는 `java_too_old` 로 거부한다. CI 는 Temurin 17 을 준비한다(2026-11-23 부터 실행). 더 높은 Java 버전에서는 이 변경 뒤에 다시 시험하지 않았다. Windows·Linux 는 미검증이다(PLAT-1) |
| 구현됨 (P1-06, 39c90e1 (2026-11-23)) | 내장 SQLite Metadata 저장소([ADR-026](docs/ADR/ADR-026-sqlite-embedded-metadata-store.md), ADR-009·ADR-011·ADR-017 을 대체). `org.xerial:sqlite-jdbc` 3.53.4.0(BOM 관리, Apache-2.0)과 Flyway core 의 SQLite 지원. 데이터 디렉터리 `QUERYHUB_DATA_DIR`(환경변수, 외부 설정 파일 또는 명령행, 두 프로파일 필수)의 `queryhub.db`. 디렉터리 0700·파일 0600, 심볼릭 링크·다른 소유자·느슨한 권한 거부, 알려진 네트워크 파일 시스템 거부, `queryhub.lock` 으로 런타임 하나, 네이티브 라이브러리는 `java.io.tmpdir` 대신 `<data-dir>/native`(`QUERYHUB_SQLITE_NATIVE_DIR` 로 옮긴다), SQLite 머리글·`quick_check`·PRAGMA 검사. 모두 포트를 열기 전에 실패 닫힘. `QUERYHUB_METADATA_DB_*`, MariaDB 드라이버, `flyway-mysql`, Testcontainers, `deploy/compose.dev.yml` 은 지웠다. 데스크톱 셸은 `<앱 로컬 데이터 디렉터리>/data` 를 준비해 넘기고(`data_dir_unavailable`), 앱은 환경변수 없이 시작한다. 로컬은 macOS arm64, CI 는 Linux x86_64 에서 실행했다. 다른 SQLite 네이티브와 Windows 는 미검증이다(PLAT-1). 백업·복구는 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) |
| 구현됨 (P1-07, bb0cd8c (2026-11-23)) | 업무 DB Provider([ADR-027](docs/ADR/ADR-027-database-provider.md)): 공통 모듈 `adapter-dbprovider`, `provider-mariadb`(Connector/J 3.5.11), `provider-postgresql`(pgjdbc 42.7.14). 검사한 필드로 만든 URL, TLS 모드 하나만 받는 옵션 허용 목록, 이기는 고정 속성(MariaDB `allowLocalInfile=false`·`readOnlyPropagatesToServer=true`·`permitRedirect=false`, PostgreSQL `readOnlyMode=always`), `DriverManager` 없는 `Driver.connect`, connectTimeout + 2 초 마감, 고정 한국어 메시지, 연결마다 읽기 전용 Hikari 풀(Spring 빈 아님, DataSource 빈은 하나). 저장과 API 는 아직 없다. 통합 시험은 로컬 `mariadb:12.3`·`postgres:16-alpine` 컨테이너(127.0.0.1 에만 바인딩)로 돈다. Oracle·MSSQL 은 P1-10·P1-11 이 더했다(아래). P1-06 리뷰 후속 N1–N7(Metadata 저장소) 포함 |
| 구현됨 (P1-08a, 5bd3315 (2026-11-24)) | P1-07 리뷰 후속 R1–R7: 옵션 값의 허용 목록, pgjdbc 의 클라이언트 인증서, 통합 시험의 Ryuk 끄기 |
| 구현됨 (P1-07c, e842b66 (2026-11-28)) | Windows CI 의 cargo-test-check(`src\lib.rs`)와 P1-08a 리뷰 후속 |
| 구현됨 (P1-08b, 1b04434 (2026-12-06)) | 연결 저장([ADR-028](docs/ADR/ADR-028-connection-storage.md)): 저장소 V2 `database_connection`, 접속 대상에 묶은 암호화 비밀번호, 새 비밀번호 없는 수정의 정책, 기동 때의 키 보고 |
| 구현됨 (P1-09, caf7a72 (2026-12-07)) | 관리 API 의 연결 리소스와 CORS 쓰기 메서드([ADR-029](docs/ADR/ADR-029-connection-admin-api.md)): 목록·만들기·읽기·고치기·지우기·시험, 오류 코드 22개, Provider 인증 제한 |
| 구현됨 (P1-10, a2b6c39 (2026-12-07)) | Oracle Provider([ADR-030](docs/ADR/ADR-030-oracle-provider.md)): 서비스 이름 URL, Provider 가 해석하는 TLS 옵션 `sslMode`, TNS 관리 디렉터리의 파일을 막는 고정 속성, 따옴표 없는 사용자 이름. 연결 시험과 풀까지이고 쓰기 거부는 P1-12b |
| 구현됨 (P1-10a, 1b30d29 (2026-12-07)) | Oracle 통합 시험의 이미지를 CI 에서만 받기 |
| 구현됨 (P1-11, 720bb64 (2026-12-08)) | MSSQL(SQL Server) Provider([ADR-031](docs/ADR/ADR-031-mssql-provider.md)): 드라이버만, 상수 URL 과 고정 속성, TLS 옵션 `sslMode` 기본 verify-full, 역슬래시 사용자 이름 거부, 통합 시험 없음 |
| 구현됨 (P1-12a1, b1e3abe (2026-12-09)) | desktop 감독 시험의 ETXTBSY 경쟁(테스트 코드)과 P1-12a 후속 |
| 구현됨 (P1-12b, 48fd558 (2026-12-09)) | 내부 읽기 전용 조회 경로([ADR-032](docs/ADR/ADR-032-read-only-query-path.md)): MariaDB·PostgreSQL·Oracle 의 SELECT, JDK 형식의 값(바꾸지 않는 형식은 자리 표시), 조회 제한 시간, 최대 행 수와 잘림, 조회마다 읽기 전용 트랜잭션과 늘 rollback(단일 INSERT·UPDATE·DELETE 는 세 DB 모두 거부, Oracle 포함), 여러 결과의 호출(`MULTIPLE_STATEMENTS`)의 감지, 실패한 조회의 연결 내보내기(성공한 조회만 풀로 돌아간다). 한 호출이 쓰기를 커밋하는 길(Oracle 의 DDL·PL/SQL 안의 COMMIT, PostgreSQL 의 여러 문장, MariaDB 의 겹친 `SET STATEMENT` DDL)은 남는 위험이다([docs/BACKLOG.md](docs/BACKLOG.md) P112B-1, P112B-10–P112B-12). HTTP 는 없다. SQL Server 는 P1-12c 부터 조회한다 |
| 구현됨 (P1-12c, 78eb16b (2026-12-11)) | SQL Server 의 조회 경로(사람의 결정 AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」, [ADR-032](docs/ADR/ADR-032-read-only-query-path.md) 결정 8): 조회마다 autoCommit 끔과 늘 rollback, `SET TRANSACTION READ ONLY` 없음, 조회마다 `SET NOCOUNT OFF`(C2 「기록 + NOCOUNT 되돌리기 (권장)」), 여러 결과의 확인은 행 뒤, HY008 은 제한 시간. 실제 서버로는 미검증이다(단위 시험과 javap 만, P111-5). 연결 시험의 쓰기 권한 경고(AR-8 Q6 「경고만 (권장)」, C1 「데이터·스키마 변경 (권장)」, [ADR-033](docs/ADR/ADR-033-connection-test-write-privilege-warning.md)): 응답 `data.warnings`(`WRITE_PRIVILEGE`, `PRIVILEGE_CHECK_FAILED`), 시험은 실패하지 않는다. 서버 프로그램·서버 파일의 권한(PostgreSQL 의 서버 역할, MariaDB 의 FILE)도 센다(리뷰 뒤 Queen 의 정함). 조회 경로의 `COPY … TO PROGRAM`·`INTO OUTFILE` 은 거부되지 않는다. 남는 위험은 [docs/BACKLOG.md](docs/BACKLOG.md) P112C-1–P112C-12 |
| 구현됨 (P1-12e, 4904c35 (2026-12-11)) | 기동 설정 검사([ADR-034](docs/ADR/ADR-034-startup-configuration-guard.md)): `META-INF/spring.factories` 에 등록한 EnvironmentPostProcessor 라 `spring.autoconfigure.exclude` 로 뺄 수 없고, 설정을 모두 읽은 뒤 저장소·잠금·풀·포트보다 먼저 돈다. 운영 설정(명령행, `-D`, 환경변수, `SPRING_APPLICATION_JSON`, 설정 파일)의 `spring.autoconfigure.exclude`(E1 「운영 설정에서 오면 거부 (권장)」), 어느 출처의 `spring.datasource.url`·`username`·`password`·`spring.flyway.url`·`user`·`password`(E2 「출처와 상관없이 기동 거부 (권장)」), 허용 목록 밖의 `spring.datasource.hikari.*`(E3 「허용 목록 (권장)」)를 거부한다. `server.servlet.context-parameters` 로 넘긴 같은 키도 거부하고, 풀을 쓰기 전에 지금의 환경을 다시 본다(리뷰 1회차 A-R1). desktop 프로파일은 `server.address` 가 루프백이어야 하고 Tomcat 커넥터도 포트를 열기 전에 확인한다(E4 「데스크톱만 (권장)」). 메시지는 설정 이름과 출처를 말하고 값은 말하지 않는다(바인딩 주소만 값을 보인다). server 프로파일은 그대로 모든 인터페이스다. 잘못된 설정을 막는 검사이고 악의적인 운영자는 막지 않는다. 남는 것은 [docs/BACKLOG.md](docs/BACKLOG.md) P112E-1–P112E-5 |
| 구현됨 (P1-12e1, 7ba3e45 (2026-12-12)) | Windows CI 의 selftest d11 픽스처(Git Bash 에서만 export 한 함수 심, 진단 줄 `INFO (d11-diag)`). 그 코드의 CI 실행 48815485289 의 Windows 에서 d11 은 함수 심으로 통과했지만 selftest 가 PASS 뒤 exit 1 로 끝났다(원인은 추론, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1) |
| 구현됨 (P1-12e2, 86d33d4 (2026-12-12)) | Windows CI 의 selftest d11 진단(`INFO (d11-diag)`)을 뺐다(함수 심은 그대로). 그 코드의 CI 실행 48908786281 의 Windows 에서도 selftest 가 PASS 뒤 exit 1 로 끝났다(진단은 원인에서 빠진다. 원인은 추론, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1) |
| 구현됨 (P1-12e3, 0210516 (2026-12-12)) | Windows CI 의 selftest EXIT trap: chmod 는 돕는 단계다(실패하면 그 오류와 경고 한 줄을 남기고 정리를 계속한다). `rm -rf` 가 실패하면 selftest 는 그대로 실패한다. 그 코드의 CI 실행 48926434405 는 세 작업이 모두 성공했다(Windows 에서 chmod 는 실패하고 경고 줄 뒤 `rm -rf` 가 성공했다, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1) |
| 구현됨 (P1-12f, 10144eb (2026-12-13)) | 업무 DB 통합 시험을 다른 작업과 함께 쓰는 원격 Docker 데몬에서도 돌린다(사람의 결정 K3 「서버 LAN 주소로 열기」, 권장안이 아니었다). Testcontainers 의 호스트 주소(`TESTCONTAINERS_HOST_OVERRIDE`, 또는 `docker.host`/`DOCKER_HOST=tcp://…`)가 사설 IPv4 리터럴이면 컨테이너 포트를 그 LAN 주소의 18000-18999 에 열고, 그 밖에는 그대로 127.0.0.1 이다. 두 방식 모두 샌드박스 이름 `sbx-queryhub-it-<db>-<16진 8 자>`, 라벨 `sandbox=claude`, 2 GiB/CPU 2 개 한도, 메모리 예산 12 GiB, 시작 청소, 게이트 출력의 방식 줄 `[it-docker] mode=…` 이다. 원격 방식에서는 시험이 도는 동안 같은 LAN 의 누구나 시험 DB 에 닿을 수 있다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「integration.sh」, [docs/BACKLOG.md](docs/BACKLOG.md) P112F-1–P112F-7). 그 코드의 CI 실행 49053275598 은 세 작업이 모두 성공했고, 로컬 방식이 처음 실제로 돌았다(통합 230, [docs/BACKLOG.md](docs/BACKLOG.md) P112F-4) |
| 구현됨 (P1-08c, e8d358a (2026-12-13)) | server 의 마스터 키 교체([ADR-024](docs/ADR/ADR-024-secret-cipher-format-and-rotation.md) 결정 8): 복호화 전용 이전 키 `QUERYHUB_MASTER_KEY_PREVIOUS` 나 `QUERYHUB_MASTER_KEY_PREVIOUS_FILE`(없거나 하나, 현재 키와 같은 규칙에 현재 키와 같지 않음). 이전 키가 있으면 기동 때 포트를 열기 전에 저장된 접속 비밀번호를 현재 키로 다시 암호화한다(사람의 결정 K1 「기동 때 자동 (권장)」, 관리 엔드포인트 없음). 행마다 `row_version` 과 저장 값을 확인하는 UPDATE 하나(버전 + 1, `updated_at` 그대로)이고, 줄은 수와 키 ID 만이며 기동을 멈추지 않는다(K4 「기동은 막지 않음 (권장)」). 포트 `SecretCipher.keyId`(P108-7). 절차는 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) 「키 교체」. desktop 은 그대로다(P104-5). 남은 위험은 [docs/BACKLOG.md](docs/BACKLOG.md) P108C-1, P108C-2. 앞 태스크(P1-12e, P1-12f)와 selftest EXIT trap 연쇄의 리뷰 후속도 함께 했다. 그 코드의 CI 실행 49076251358 은 세 작업이 모두 성공했다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1) |
| 구현됨 (P1-12g, e2a4c3f (2026-12-18)) | Gradle 의존성 검증([ADR-035](docs/ADR/ADR-035-gradle-dependency-verification.md), BACKLOG CI-2): Gradle 이 만든 `runtime/gradle/verification-metadata.xml`(sha256, 엄격 모드, 서명은 보지 않음). 게이트와 CI 의 Gradle 이 해석하는 jar·POM·`.module` 을 그 기록과 대조하고, 다르거나 기록에 없으면 실패한다. 빈 Gradle 홈에서 만들었고(사람의 결정 Q3 「빈 홈에서 다시 생성 (권장)」, 2026-12-18. 이 머신의 캐시로 만든 Q1 의 파일은 빈 캐시가 읽는 메타데이터가 빠져 바꿨다), 체크섬은 그날 받은 파일의 처음 쓸 때 믿기다(공개 체크섬과 대조하지 않았다, P112G-1). 의존성을 바꿀 때마다 빈 홈에서 다시 만든다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「Gradle 의존성 검증」). `ci.yml` 은 머리 주석만 고쳤다(Q2 「주석만 고침 (권장)」). P1-08c 의 문서 후속(커밋 표시, CI 실행, 리뷰 2회차 C2-R1–C2-R3, Oracle 제한 시간 분류의 관찰 P108C-3)도 함께 했다. 그 코드의 CI 실행 50290338350 은 세 작업이 모두 성공했고 「Dependency verification failed」 줄이 없었다. 그 실행의 Gradle 캐시는 정확한 키로 복원됐다. 의존성 캐시가 빈 채로(wrapper 캐시만 복원) 처음 돈 CI 실행은 P2-04 코드의 51236373268(풀 리퀘스트)과 51282989719(main)이고 둘 다 통과했다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, P112G-2 완료) |
| 완료 (P1-12h, c1fc824 (2026-12-19)) | Phase 1 보고와 마무리: [Phase 1 보고](docs/PHASE1-REPORT.md), BACKLOG 정리(P108-8 (1)–(5) 의 받아들임, 목표가 「Phase 1」인 행의 조건만 남김), P1-12g 의 커밋 표시와 CI 실행, P1-12g 리뷰 후속 L1·I1·I3, `Cargo.lock` 을 복사해 온 다른 프로젝트의 이름 빼기(`ci.yml`·`Cargo.toml` 은 주석 줄만). 사람의 결정 Q1–Q3a, E1, A1 은 [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-14. 코드와 시험은 바꾸지 않았다. 사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」(2026-12-19)으로 세 부분 충족을 받아들이고 Phase 1 을 닫았다. 그 코드의 CI 실행 50378650705 은 1회차의 `gates` 가 Checkout 에서 러너의 네트워크로 실패했고(빌드와 시험 전), 그 작업만 다시 돌린 2회차에 성공했다(runtime 단위 2790, 통합 233, vitest 44, cargo test 79. [docs/BACKLOG.md](docs/BACKLOG.md) CI-1) |
| 완료 (P2-01, caf7407 (2026-12-19)) | P1-12h 의 후속: P1-12h 의 커밋 표시와 CI 실행 50378650705, 사람의 결정 E1·A1 의 기록, P1-12h 의 품질 게이트에서 한 번 실패한 desktop 감독 시험의 기다림(`tests.rs` 만, [docs/BACKLOG.md](docs/BACKLOG.md) P112H-T1), P1-12h 리뷰의 info 지적. Phase 2 의 범위 작업이 아니다 |
| 완료 (P2-02, 1441bba (2026-12-19)) | Phase 2 전의 사람 결정(2026-12-19, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-15)의 기록: 제안 상태였던 ADR 15 건의 승인(ADR-022 는 결정 8 을 고친 뒤), ADR 사이의 어긋남 7 건, BACKLOG 의 결정 B-1–B-5(P112G-6 은 받아들임으로 닫힘), 사람의 동의 B-3 에 따른 보호 파일 `scripts/gate/selftest.sh` 의 네 가지(CI-3), P2-01 의 커밋 표시와 CI 실행 50413954535, P2-01 리뷰의 R1·R2. runtime·desktop 의 제품 코드와 시험 코드는 바꾸지 않았다. Phase 2 의 범위 작업이 아니다. 그 코드의 CI 실행 50442509840 은 1회차에 세 작업이 모두 성공했고, 바뀐 selftest 가 Windows 에서도 통과했다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, CI-3) |
| 완료 (P2-03, dd24487 (2026-12-19)) | Phase 2 의 첫 범위 태스크: 이름 있는 파라미터(`:name`)의 렉서와 JDBC `?` 변환(domain 의 `com.queryhub.domain.sql`, [ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md)). DB 종류마다 문자열·따옴표 식별자·주석·PostgreSQL 달러 따옴표·Oracle q-따옴표 안의 `:`·`?`·`;` 를 건너뛰고, 위치 `?`, `:1` 꼴 등은 발견 사항으로 알린다. 컬렉션은 `IN (:ids)` 의 유일한 항목일 때만 `?, ?, …` 로 펼친다(컬렉션마다 1,000 개, 한 호출에 2,000 개). 서버와 pgjdbc 가 따옴표를 다르게 읽을 수 있는 곳은 렉서 오류다. 단위 시험 224 건(실제 pgjdbc 와 비교하는 차분 시험 3 건 포함), 실제 DB 시험은 없다. 저장할 때의 거부는 P2-06b, 값의 바인딩은 P2-07b 다. Phase 2 결정 R0–R15 의 기록([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-16), P2-02 의 커밋 표시와 CI 실행 50442509840, P2-02 리뷰의 C2-R1·C2-R2, P2-01 에서 넘어온 문구도 함께 했다. 그 코드의 CI 실행 50494732360 은 1회차에 세 작업이 모두 성공했다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1) |
| 완료 (P2-04, 927352a (2026-12-23)) | Phase 2 의 둘째 범위 태스크: SQL 검사기([docs/ADR/ADR-036-sql-inspector-select-only-rules.md](docs/ADR/ADR-036-sql-inspector-select-only-rules.md)). application 의 포트 `SqlInspector` 와 새 모듈 `adapter-sql`(JSqlParser 5.4)이 SQL 원문이 SELECT 한 문장인지 보고, 아니면 고정된 이유 코드 열넷 중 하나로 거부한다. 규칙은 길이(100,000 자), 렉서의 발견 사항, 여러 문장(끝의 `;` 하나도), 파싱 제한 시간(5 초), SELECT 가 아닌 문장, 데이터를 바꾸는 WITH, INTO, 잠금 절, DB 별 금지 함수다. JSqlParser 는 렉서가 만든 파서용 글(DB 의 주석은 공백, 문자열은 자리표)을 읽고, 실행하는 SQL 은 원문 그대로였다(P2-07a 부터는 주석을 뺀 글이다). P2-03 리뷰의 후속(짝이 맞지 않는 서로게이트는 모든 DB 에서 렉서 오류), Gradle 의존성 검증 파일의 재생성, ArchUnit R12, P2-03 의 커밋 표시와 CI 실행 50494732360 도 함께 했다. 그 태스크에서는 단위 시험만이었다. 검사기를 조회 경로에 연결한 것은 P2-05(다음 행), 저장할 때의 검사는 P2-06b(아래)다. 그 코드의 CI 실행 51282989719 은 1회차에 세 작업이 모두 성공했다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1) |
| 완료 (P2-05, 57ab428 (2026-12-24)) | Phase 2 의 셋째 범위 태스크: SQL 검사기를 읽기 전용 조회 경로에 연결했다([docs/ADR/ADR-032-read-only-query-path.md](docs/ADR/ADR-032-read-only-query-path.md) 결정 12, [docs/ADR/ADR-036-sql-inspector-select-only-rules.md](docs/ADR/ADR-036-sql-inspector-select-only-rules.md)). 거부는 분류 `SQL_REJECTED`(HTTP 400 에 대응, 오류 코드 23개)와 이유 코드 하나이고, 비밀번호를 복호화하거나 풀을 열기 전이다. 조회마다 PostgreSQL 의 `standard_conforming_strings` 와 MariaDB 의 `sql_mode` 의 따옴표 모드를 맞춘다. 금지 함수 목록을 늘리고 PostgreSQL 의 목록을 실제 서버의 `pg_proc` 와 대조했다. 첫 코드 리뷰가 찾은 우회(PostgreSQL 이 `x.f` 도 함수 호출로 읽는다)를 닫았고, 그 값으로 PostgreSQL 에서는 `nextval` 이나 `lo_` 로 시작하는 이름처럼 목록에 맞는 열을 한정해서 쓴 SELECT 도 거부한다. 두 번째 코드 리뷰가 찾은 우회(SQL Server 는 구분자 없이 다음 문장을 이을 수 있는데, JSqlParser 만 연산자로 읽는 `DIV`, `LIMIT` 같은 낱말이 그것을 가렸다)도 닫았고, 그 값으로 SQL Server 에서는 T-SQL 의 SELECT 에 있는 낱말과 절만 받는다. 세 번째 코드 리뷰가 찾은 우회(`SELECT 1.5EDELETE FROM t` 처럼 숫자에 붙은 낱말, 파서만 `SELECT` 로 읽는 `SEL`)도 네 DB 에서 닫았다. 사람의 결정에 따라 SQL Server 2022 를 한 번 임시로 띄워 이 우회들이 사실이었고 지금은 거부된다는 것을 확인했다. JDBC 드라이버가 실행한 SQL 을 로그로 남기지 않게 로거의 수준을 고정했다. Phase 1 에서 쓰기나 부수 효과가 남던 SQL(BACKLOG 의 medium 7 건)은 거부되고, MariaDB·PostgreSQL·Oracle 의 통합 시험이 표·행·파일도 서버 세션도 없음을 본다. SQL Server 의 시험은 단위 시험만이다. 파서 우회의 남는 위험과 사용자 정의 함수는 남으므로 읽기 전용 계정을 권장한다([docs/BACKLOG.md](docs/BACKLOG.md) P112B-4, P112B-6, P205-1, P205-2). 그 코드의 CI 실행 51590883734 은 macOS 작업이 러너를 받지 못한 1회차 뒤 2회차에 세 작업이 모두 성공했다(CI-1) |
| 완료 (P2-06a, 361b21b (2026-12-25)) | Phase 2 의 넷째 범위 태스크 P2-06 의 앞쪽. (1) 저장하는 SQL 정의의 도메인 규칙(domain 의 `com.queryhub.domain.sqldefinition`, [docs/ADR/ADR-038-sql-definition-domain-rules.md](docs/ADR/ADR-038-sql-definition-domain-rules.md)): 파라미터의 데이터 형식 아홉, 검증 규칙과 정해진 걸음 안에 끝나는 자체 정규식 검사기, SQL 정의의 값과 상한, SQL 의 파라미터와 정의의 일치. 저장 유스케이스는 P2-06b 가 더했다. (2) SQL 검사기의 고침: 빈 줄 둘이나 `GO`·`/` 만 있는 줄이 든 보통의 SELECT 와 뒤에 공백이 오는 16 진 글(`X'0A' AND …`)을 더는 거부하지 않고, 탭으로 나눈 시퀀스의 다음 값, 파서가 말없이 버리는 마지막 글자, SQL Server 의 `X'…'` 를 모든 자리에서 거부한다([docs/ADR/ADR-036-sql-inspector-select-only-rules.md](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 10·12). (3) P2-05 의 후속: 파서의 형 이름도 훑고 토큰 종류의 목록을 고정한 단위 시험, 실제 서버에서 본 것과 맞지 않던 주석, ADR-036 의 한눈에 보는 표와 자동 견줌의 한계, P2-05 와 P2-06 의 사람 결정([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-18·AR-19), P2-05 의 커밋 표시와 CI 실행. 그 코드의 풀 리퀘스트 #3 의 실행 51728935548 은 1회차에 세 작업이 모두 성공했다(CI-1) |
| 완료 (P2-06b, b6cd4f6 (2026-12-26)) | Phase 2 의 넷째 범위 태스크 P2-06 의 뒤쪽: SQL 정의의 저장([docs/ADR/ADR-039-sql-definition-storage.md](docs/ADR/ADR-039-sql-definition-storage.md)). (1) Flyway V3 의 테이블 셋. 저장할 때마다 버전이 하나 늘고, 저장된 버전은 데이터베이스의 트리거가 바꾸지 못하게 한다. (2) 저장 유스케이스 `SqlDefinitionCatalog`: 만들기와 고치기마다 값의 규칙, 연결의 DB 종류, SQL 검사기, 파라미터의 일치를 차례로 보고 하나라도 걸리면 아무것도 쓰지 않는다. (3) 정의가 쓰는 연결은 지우거나 DB 종류를 바꿀 수 없다(409 `CONNECTION_IN_USE`). (4) 정의 하나의 기본값과 규칙의 글은 합쳐서 65,536 자까지다. (5) 저장하는 값을 TRACE 에서 적던 Spring JDBC 의 로거를 고정했다. P2-06a 의 코드 리뷰 후속과 커밋 표시도 함께 했다. **HTTP 엔드포인트는 아직 없어서(P2-08) 떠 있는 앱에서 정의를 저장할 수는 없다.** 저장소는 처음 시작할 때 V3 으로 올라가고 되돌리는 기능은 없으므로 먼저 백업한다([docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) 「V3 으로 올리기」). 그 코드의 풀 리퀘스트 #4 의 실행 51895029319 는 1회차에 세 작업이 모두 성공했다(CI-1) |
| 커밋 전 (P2-07a) | Phase 2 의 다섯째 범위 태스크 P2-07 의 앞쪽. (1) P2-06b 의 후속: 저장소를 `temp_store=MEMORY` 로 열어 지우는 SQL 을 임시 파일에 쓰지 않고, 커밋이 어떻게 실패하든 롤백하고, 테이블을 새로 만드는 법과 지운 글을 없애는 법 등 문서를 바로잡았다. (2) 검사한 SQL 과 JDBC 드라이버가 보내는 SQL 을 같게 했다: 드라이버가 주석을 코드로 만들어 검사를 비켜 가던 길(SQL Server, Oracle, MariaDB)을 닫았다. 주석은 빼고 보내고(사람의 결정 Q11. 힌트는 남기고, 저장한 SQL 은 그대로다. DB 의 로그에는 주석이 보이지 않는다), 실행 바로 앞에 한 번 더 확인한다([docs/ADR/ADR-036-sql-inspector-select-only-rules.md](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 13). 그 값으로 전에 받던 맞는 SQL 몇 가지는 거부한다: 목록과 피하는 법은 [CHANGELOG.md](CHANGELOG.md) P2-07a 의 「이제 거부하는 맞는 SQL」에 있다. (3) 부를 때 준 파라미터의 값을 데이터 형식, 검증 규칙, 상한, DB 의 한계에 대어 보고 까닭과 이름이 있는 오류로 거부한다([docs/ADR/ADR-040-parameter-values-and-binding.md](docs/ADR/ADR-040-parameter-values-and-binding.md), [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「파라미터 값의 한계」). **아직 이 검사를 부르는 곳이 없다**: 값을 묶어 실행하는 것은 P2-07b, 관리 API 는 P2-08, 시험 실행은 P2-09 다. SQL Server 의 드라이버는 클래스로만 보았고 서버로 해 보지 않았다 |
| 계획 | SQL 저장소(Phase 2 의 남은 태스크 P2-07b–P2-11), API 관리(Phase 3), API 런타임·API Key(Phase 4), Export(Phase 5), Desktop UI·운영 지표 화면(Phase 6), 모니터링과 운영 지표 수집(Phase 7), 배포·Dockerfile(Phase 8) |

Phase 별 범위와 통과 기준은 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#phase-계획), 태스크별 변경과 테스트 수는 [CHANGELOG.md](CHANGELOG.md), 남은 문제는 [docs/BACKLOG.md](docs/BACKLOG.md), Phase 0 의 결과·사람의 결정·미검증 항목은 [docs/PHASE0-REPORT.md](docs/PHASE0-REPORT.md), Phase 1 의 것은 [docs/PHASE1-REPORT.md](docs/PHASE1-REPORT.md)에 있다.

## 저장소 구조

```
.
├─ runtime/                Gradle 루트 (settings.gradle, build.gradle, gradlew, gradle/libs.versions.toml)
│  ├─ domain/              오류 어휘(ErrorCode, QueryHubException), 실행 모드(RuntimeMode), 연결과 조회의 값, SQL 렉서(sql/),
│  │                       저장하는 SQL 정의의 규칙(sqldefinition/, P2-06a)
│  ├─ application/         유스케이스와 포트 (연결 connection/, 조회 query/, SQL 검사 sql/, SQL 정의의 저장 sqldefinition/ …)
│  ├─ adapter-web/         관리 REST, 공통 응답 형식, 요청 ID 필터, 오류 매핑
│  ├─ adapter-metadata/    Metadata 저장소(내장 SQLite): 저장소 열기와 검사(store/), JdbcAppSettingRepository, 연결 저장(connection/), SQL 정의 저장(sqldefinition/), Flyway 마이그레이션(db/migration)
│  ├─ adapter-crypto/      마스터 키와 SecretCipher(AES-256-GCM, 저장 형식 qh1, P1-04)
│  ├─ adapter-dbprovider/  업무 DB 연결의 공통 JDBC 코드(Provider SPI, Driver.connect, 옵션 허용 목록, 읽기 전용 풀, P1-07)
│  ├─ provider-mariadb/    MariaDB Provider(Connector/J 3.5.11, P1-07)
│  ├─ provider-postgresql/ PostgreSQL Provider(pgjdbc 42.7.14, P1-07)
│  ├─ provider-oracle/     Oracle Provider(ojdbc17 23.26.3.0.0, P1-10)
│  ├─ provider-mssql/      SQL Server Provider(mssql-jdbc 13.4.0.jre11, P1-11. 통합 시험 없음)
│  └─ app/                 Spring Boot 조립, 프로파일, Metadata 저장소 설정, 실행 JAR, 아키텍처 테스트, 통합 테스트(src/integrationTest)
├─ desktop/                Tauri 데스크톱 셸 (pnpm 프로젝트: package.json, pnpm-lock.yaml, vite.config.ts, components.json)
│  ├─ src/                 UI: App.tsx, components/RuntimePanel.tsx, components/ui/(shadcn), runtime/(shell.ts, adminApi.ts …)
│  └─ src-tauri/           Rust 크레이트 queryhub-desktop: Cargo.toml, Cargo.lock(검증된 다른 Tauri 프로젝트에서 복사), tauri.conf.json,
│                          capabilities/, icons/, src/(lib.rs, commands.rs, runtime/: supervisor, launch, java, health, output, master_key, data_dir, private_dir)
├─ deploy/                 java -jar 실행용 환경변수 예시 (env.example)
├─ docs/                   요구사항, 아키텍처, ADR/, ERD, API 명세, DB 지원, 보안, 배포, 테스트 계획, 백로그, Phase 보고
├─ scripts/gate/           build · test · lint · integration 게이트 스크립트, JUnit 결과 판정기, cargo test 결과 판정기,
│                          문서 점검(docs-check.sh), 워크플로 점검(workflow-check.sh), 판정기 자체 검사(selftest.sh)
├─ .github/workflows/      CI 워크플로 ci.yml (2026-11-23 부터 실행, 팩토리 게이트와 같은 스크립트를 부른다)
├─ .editorconfig  .gitattributes  .gitignore
├─ CHANGELOG.md
├─ LICENSE
└─ README.md
```

의존은 한 방향이다: `app → adapter-* → application → domain`. Gradle 선언 검사와 ArchUnit R1-R10 이 두 겹으로 강제한다.
규칙 전체는 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)의 「모듈과 의존 규칙」에 있다.

## 빠른 시작

준비물 (자세한 내용과 네트워크·셸 조건은 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md)):

- **빌드**: 로컬에 설치된 JDK 17(Gradle toolchain 은 정확히 17 이고 JDK 를 내려받지 않는다). Gradle 9.7.1 은 wrapper 가 내려받는다. 실행(`java -jar`)에는 Java 17 이상이 필요하다.
- **Metadata 저장소**: 외부 DB 가 필요 없다. 런타임은 데이터 디렉터리(`QUERYHUB_DATA_DIR`) 안의 내장 SQLite 파일을 쓴다. desktop 앱은 셸이 데이터 디렉터리를 정한다.
- **Docker**: `integration.sh` 에 필요하다. 업무 DB 통합 시험이 MariaDB·PostgreSQL·Oracle 컨테이너를 띄운다(SQL Server 는 통합 시험이 없다). 원격 Docker 데몬도 쓸 수 있다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「integration.sh」).
- **Desktop**: Node 24, pnpm 11.9.0, Rust(rustfmt·clippy), Xcode Command Line Tools(macOS), JDK 17 이상(`QUERYHUB_DESKTOP_JAVA`).

게이트 (저장소 루트에서, 모두 성공하면 exit 0. 판정과 거짓 통과 방어는 [docs/TEST_PLAN.md](docs/TEST_PLAN.md)):

```sh
bash scripts/gate/build.sh        # main·test·integrationTest 를 -Xlint:all -Werror 로 컴파일하고 실행 JAR 을 만든다
                                  # (assemble testClasses integrationTestClasses)
bash scripts/gate/test.sh         # 단위 테스트를 실제로 실행하고 JUnit XML 로 판정한다 (Docker 불필요)
bash scripts/gate/lint.sh         # 게이트 스크립트 문법(bash -n), 문서 점검, 워크플로 점검, Spotless 형식 검사, 컴파일
                                  # (spotlessCheck compileJava compileTestJava compileIntegrationTestJava)
bash scripts/gate/integration.sh  # 통합 테스트(실제 SQLite 파일, 실행 JAR 자식 프로세스, MariaDB·PostgreSQL·Oracle
                                  # 컨테이너)를 실행하고 JUnit XML 로 판정한다 (Docker 필요)
```

`build.sh`, `test.sh`, `lint.sh` 에 `--desktop-only` 를 주면 runtime(Gradle) 단계를 빼고 실행한다(Java 가 없는 CI 의 macOS·Windows 작업용). 팩토리 게이트와 CI 의 `gates` 작업은 인자 없이 실행한다.

런타임 실행 (desktop 기본 프로파일, `127.0.0.1:18580`). `deploy/.env` 에서 `QUERYHUB_DATA_DIR`(절대 경로, 로컬 디스크), `QUERYHUB_ADMIN_TOKEN`, `QUERYHUB_MASTER_KEY` 줄의 주석을 풀고 값을 정한다. 비밀 값은 환경변수로만 넘긴다:

```sh
cp deploy/env.example deploy/.env       # 그리고 세 줄의 주석을 풀고 값을 정한다 (deploy/.env 는 git 이 무시한다)
bash scripts/gate/build.sh
(set -a; . deploy/.env; set +a; java -jar runtime/app/build/libs/queryhub-runtime.jar)
```

Desktop 셸 (개발 모드. 앱이 런타임을 자동으로 시작한다. 환경변수와 `deploy/.env` 가 필요 없다):

```sh
sh runtime/gradlew -p runtime :app:bootJar              # 런타임 JAR (build.sh 도 만든다)
export QUERYHUB_DESKTOP_JAVA="/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home/bin/java"   # JDK 17 이상의 bin/java
pnpm --dir desktop install
pnpm --dir desktop tauri dev
```

데이터 디렉터리 하나는 런타임 하나만 쓴다. desktop 앱과 손으로 실행한 런타임을 함께 돌리려면 서로 다른 데이터 디렉터리를 쓴다. 저장소(`queryhub.db`)와 마스터 키는 함께 백업한다([docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) 「백업·복구」).

관리 API 는 관리자 토큰을 요구한다(P1-03). desktop 프로파일은 루프백이 아닌 바인딩 주소로 기동하지 않는다(P1-12e, [docs/ADR/ADR-034-startup-configuration-guard.md](docs/ADR/ADR-034-startup-configuration-guard.md)). 데이터 API 의 API Key(Phase 4)가 아직 없고 바인딩 가드는 `server` 프로파일을 보지 않으므로(사람의 결정 E4, [docs/BACKLOG.md](docs/BACKLOG.md) P112E-4) `server` 프로파일(`SPRING_PROFILES_ACTIVE=server`, `0.0.0.0:8080`)은 신뢰할 수 있는 네트워크에서만 실행한다([docs/SECURITY.md](docs/SECURITY.md)).

## 문서

| 문서 | 내용 |
|---|---|
| [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) | 명세 원문(2026-11-15, 그대로 보존)과 승인된 추가 요구사항(AR-0..AR-14: AR-0 설계 결정 D1–D4, AR-1 런타임 운영 지표, AR-2 Java 17 과 내장 SQLite, AR-3..AR-14 Phase 1 태스크의 사람 결정) |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 전체 구조, 단일 포트, Desktop 과 Runtime(셸의 감독, 상태와 버튼, 멈추는 방식), 모듈 규칙, 기술 스택, Phase 계획, 위험, 설계와 다른 구현 |
| [docs/ADR/README.md](docs/ADR/README.md) | 아키텍처 결정 기록 ADR-001..ADR-037, 상태 규칙과 템플릿 |
| [docs/ERD.md](docs/ERD.md) | Metadata 저장소의 파일 배치와 테이블(`app_setting`, SQLite DDL), ERD 초안, 마이그레이션 규칙 |
| [docs/API_SPECIFICATION.md](docs/API_SPECIFICATION.md) | 엔드포인트, 공통 응답 형식, 오류 코드와 HTTP 상태, X-Request-Id, 관리 API CORS, 계획된 데이터·관리 API |
| [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) | Metadata 저장소(내장 SQLite: 드라이버, 라이선스, 크기, 연결 설정, 네이티브 20개와 검증 상태)와 업무 DB 4종(MariaDB, PostgreSQL, Oracle, SQL Server: 드라이버, 연결 동작, TLS 모드, 시험한 이미지. 네 Provider 모두 연결 시험과 풀이 구현됐다. MariaDB·PostgreSQL·Oracle 의 조회 경로와 관찰한 형식 표는 P1-12b, SQL Server 의 조회 틀(미검증)과 연결 시험의 쓰기 권한 경고는 P1-12c) |
| [docs/SECURITY.md](docs/SECURITY.md) | 명세 9절 정책과 상태, 구현된 통제, 관리자 토큰, 마스터 키, Metadata 저장소 파일 규칙과 백업의 민감도, 자식 환경 허용 목록, 알려진 빈 곳 |
| [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) | 준비물, 데이터 디렉터리(설정 파일, 네이티브 디렉터리, 로컬 디스크, 런타임 하나), 백업·복구, 런타임 실행, 관리자 토큰, 마스터 키, Desktop 셸 실행과 변수, 서명 없는 번들 |
| [docs/TEST_PLAN.md](docs/TEST_PLAN.md) | 테스트 계층, 게이트 스크립트와 거짓 통과 방어, 게이트 범위, CI 와 그 실행 결과, 테스트 수, 명세 12절 기준, 문서 점검 절차 |
| [docs/BACKLOG.md](docs/BACKLOG.md) | 리뷰에서 넘어온 후속 과제와 목표 Phase |
| [docs/PHASE0-REPORT.md](docs/PHASE0-REPORT.md) | Phase 0 보고: 통과 기준과 근거, 태스크별 요약, 사람의 결정, 남은 문제, 미검증 항목, 다음 단계 |
| [docs/PHASE1-REPORT.md](docs/PHASE1-REPORT.md) | Phase 1 보고: 통과 기준과 근거, 태스크별 커밋·공개 커밋·CI 실행, 테스트 수의 변화, 사람의 결정, 남은 문제, 미검증 항목, 다음 단계 |
| [CHANGELOG.md](CHANGELOG.md) | 태스크별 변경, 테스트 수, 남은 문제 |

## 라이선스

QueryHub 는 MIT 라이선스로 배포한다(2026-11-23 사용자 결정). 전문과 저작권 표시(`Copyright (c) 2026 xgeekover`)는 저장소 루트의 [LICENSE](LICENSE)에 있다.

서드파티 의존성은 MIT 가 아니라 각자의 라이선스를 따른다. Metadata 저장소 드라이버 `sqlite-jdbc` 의 라이선스(Apache-2.0, 번들된 SQLite 는 public domain)와 업무 DB 드라이버 4종(pgjdbc, MariaDB Connector/J, ojdbc17, mssql-jdbc)의 라이선스는 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md)에 있다. SQL 검사기가 쓰는 JSqlParser 5.4 는 LGPL-2.1 과 Apache-2.0 의 이중 라이선스이고, QueryHub 는 Apache-2.0 쪽으로 쓴다([docs/ADR/ADR-036-sql-inspector-select-only-rules.md](docs/ADR/ADR-036-sql-inspector-select-only-rules.md)).
