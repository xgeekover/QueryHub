# QueryHub 테스트 계획

테스트 계층, 게이트 스크립트와 거짓 통과 방어, CI 워크플로와 그 실행 결과, 지금까지의 테스트 수, 명세 12절 기준의 Phase 배치, 미검증 플랫폼, 문서 점검 절차를 적는다. 게이트가 결과를 직접 판정한다는 결정은 [ADR-019](ADR/ADR-019-gate-scripts-judge-results.md)에 있다.

## 테스트 계층

| 계층 | 도구 | 위치 | 상태 |
|---|---|---|---|
| domain·application 단위 | JUnit 5, AssertJ | `runtime/domain/src/test`, `runtime/application/src/test` | 구현됨 (P0-A) |
| adapter 단위·슬라이스 | JUnit 5, Spring Boot Test(MockMvc), 실제 SQLite 파일(`@TempDir`, P1-06) | `runtime/adapter-web/src/test`, `runtime/adapter-metadata/src/test` | 구현됨 (P0-A, P0-B, P1-06) |
| 조립·설정 | Spring Boot Test (오류 형식, CORS, 프로파일, Metadata 저장소 설정과 기동 거부, 부모 감시) | `runtime/app/src/test` | 구현됨 (P0-A, P0-B, P0-C) |
| 아키텍처 | ArchUnit R1-R8 과 고의 위반 픽스처 | `runtime/app/src/test/java/com/queryhub/architecture/` ([ARCHITECTURE.md](ARCHITECTURE.md)) | 구현됨 (P0-A, P0-B) |
| 통합 | 실제 SQLite 저장소 파일(컨텍스트마다 임시 데이터 디렉터리), 실행 JAR 하위 프로세스(`BootJarIntegrationTest`, `DesktopParentWatchIntegrationTest`). P1-05 까지는 Testcontainers + 실제 MariaDB(`mariadb:12.3`) | `runtime/app/src/integrationTest` | 구현됨 (P0-B, P0-C, P1-06) |
| UI 단위 | Vitest, Testing Library, jsdom | `desktop/src/**/*.test.ts(x)` | 구현됨 (P0-C) |
| Rust 셸 | `cargo test` (가짜 자식과 임시 HTTP 서버) | `desktop/src-tauri/src/**` | 구현됨 (P0-C) |
| 사람의 인수 확인 | 화면 확인 절차 | 태스크 보고 | P0-C 에서 수행 |
| E2E | Playwright | | 계획 (Phase 6) |
| 업무 DB 통합 | Testcontainers, DB 4종 | | 계획 (Phase 1) |
| 성능 | 아래 「명세 12절」 Performance Test | | 계획 (Phase 8) |

- 사람의 인수 확인(P0-C AC-19): 개발 모드 앱과 서명 없는 디버그 번들에서 「실행 중」, health 정상, 런타임 정보 카드(가동 시간 증가), 중지·시작·재시작, 잘못된 DB 포트로 띄웠을 때 비밀번호 없는 실패 카드를 확인했다. 번들에서는 이것으로 `tauri://localhost` 의 CSP 와 CORS 가 WKWebView 에서 동작함을 확인했다. 클릭은 사람의 지시로 자동화 도구가 했고 사람이 캡처를 검토했다.
- 단위 테스트는 Docker 없이 돈다. 테스트 JVM 은 셸의 `QUERYHUB_*` 환경변수를 물려받지 않는다(`runtime/build.gradle`). 그래서 `deploy/.env` 를 source 한 셸에서도 결과가 같다.

## 게이트 스크립트

저장소 루트에서 실행한다(스크립트는 어느 cwd 에서 실행해도 저장소 루트 기준으로 동작한다). 모두 성공하면 exit 0 이다.

```sh
bash scripts/gate/build.sh        # main·test·integrationTest 를 -Xlint:all -Werror 로 컴파일하고 실행 JAR 을 만든다
                                  # (assemble testClasses integrationTestClasses)
bash scripts/gate/test.sh         # 단위 테스트를 실제로 실행하고 JUnit XML 로 판정한다 (Docker 불필요)
bash scripts/gate/lint.sh         # 게이트 스크립트 문법(bash -n), 문서 점검(docs-check.sh), 워크플로 점검(workflow-check.sh),
                                  # Spotless 형식 검사, 컴파일 (spotlessCheck compileJava compileTestJava compileIntegrationTestJava)
bash scripts/gate/integration.sh  # 통합 테스트(실제 SQLite 파일, 실행 JAR 자식 프로세스)를 실행하고 JUnit XML 로 판정한다 (Docker 사전 점검이 있어 Docker 필요)
```

팩토리 게이트 명령은 위 네 줄 그대로다(인자 없음). `build.sh`, `test.sh`, `lint.sh` 는 선택 인자 `--desktop-only` 하나를 받는다(아래 「게이트 범위」).

판정기는 `scripts/gate/junit-check.sh`(JUnit XML), `scripts/gate/cargo-test-check.sh`(cargo test 출력)이고, `scripts/gate/selftest.sh` 가 픽스처로 판정기 자체를 먼저 검증한다. 공통 함수(범위 선택, Docker 사전 점검 포함)는 `scripts/gate/lib.sh` 에 있다. `scripts/gate/docs-check.sh` 와 `scripts/gate/workflow-check.sh` 는 lint 의 저장소 단계다(P0-D).

### test.sh 의 거짓 통과 방어 (구현됨, P0-A)

`test.sh` 는 종료 코드만 보는 게이트가 거짓으로 통과하지 않도록 다음을 막는다.

- 먼저 `selftest.sh` 로 판정기(`junit-check.sh`) 자체를 검증한다. 실패하면 중단한다. root 로 돌면 권한 000 파일을 읽을 수 있어 일부 시나리오가 SKIP 된다. P1-07a 부터 깨진 심볼릭 링크를 만들지 못하는 환경(예: 네이티브 링크를 만들지 못하는 Git Bash)에서는 i6 도 SKIP 된다(아래 「CI」의 「root 아님과 `--no-skip`」). `selftest.sh --no-skip` 은 건너뛴 시나리오가 하나라도 있으면 그 수를 말하고 exit 1 이다. `test.sh` 와 `integration.sh` 는 인자 없이 부르고, CI 의 `gates` 작업이 root 가 아닌지 확인한 뒤 `--no-skip` 으로 따로 실행한다(2026-11-23 부터 실행). 판정기의 합계 형식 거부 분기(`junit-check.sh` 의 `valid_counts`)는 진짜 awk 로는 닿지 않으므로, PATH 맨 앞의 가짜 awk 가 틀린 합계(빈 출력, 앞자리 0, 숫자가 아닌 글자, 값 5 개, 음수, 공백 두 칸)를 찍게 한 시나리오 (i8) 이 `[INVALID]` 와 그 분기의 메시지를 요구하고, 같은 장치의 올바른 합계는 통과해야 한다. 형식이 틀린 `tests` 속성(빈 값, 숫자가 아님)은 (i7) 이 다룬다([BACKLOG.md](BACKLOG.md) P0A-N1 완료).
- `runtime/` 아래 `build.gradle` 을 가진 모든 모듈을 찾는다(모든 깊이의 `build/`, `.gradle/` 은 건너뛴다). 탐색(`find`)이 실패하거나 모듈이 하나도 없으면 테스트를 실행하기 전에 실패한다. `settings.gradle` 에 include 된 프로젝트에 자기 `build.gradle` 이 없으면 모듈 의존 규칙이 빌드를 실패시키므로, 탐색에서 빠지는 모듈이 없다. 새 모듈도 자동으로 포함된다. 심볼릭 링크인 모듈 디렉터리는 탐색에서 빠진다(P0A-N2).
- `cleanTest test --continue --no-build-cache` 로 항상 테스트를 다시 실행한다. `cleanTest` 는 UP-TO-DATE 로 0건 실행이 되는 일을, `--no-build-cache` 는 사용자 홈이나 CI 에서 빌드 캐시를 켜 두었을 때 Test 태스크를 캐시에서 복원(FROM-CACHE)해 실행 없이 결과 XML 이 생기는 일을 막는다.
- 모듈마다 실행된 테스트가 1건 이상인지 확인한다.
- 실패·오류가 있으면, 건너뛴 테스트(`@Disabled` 등)가 하나라도 있으면, 이번 실행보다 오래된 결과 파일이 있으면, 읽거나 해석할 수 없는 결과 파일(`[INVALID]`: 읽기 권한 없음, 일반 파일이 아님, `tests` 속성 없음이나 형식이 틀린 `tests` 값, 닫히지 않은 태그, XML 이 아님, 음이 아닌 정수 6 개가 아닌 합계)이 있으면 실패한다.
- 성공하면 모듈마다 한 줄(`tests`, `executed`, `skipped`, `failures`, `errors`)과 합계 줄을 출력하고, 마지막 줄은 `GATE PASS: test` 다.

### integration.sh (구현됨, P0-B)

`runtime/app/src/integrationTest` 의 통합 테스트만 실행한다(단위 테스트는 실행하지 않는다). **Docker 가 필요하고, Docker 가 없으면 건너뛰지 않고 실패한다.** P1-06 에서 P1-07 전까지는 통합 테스트 자체가 Docker 를 쓰지 않았고 사전 점검은 다음 DB Provider 태스크를 위해 그대로 두었다([ADR-026](ADR/ADR-026-sqlite-embedded-metadata-store.md) 결정 14). P1-07 부터 업무 DB 통합 시험(Testcontainers 2.0.5, `mariadb:12.3`, `postgres:16-alpine`)이 Docker 를 다시 쓴다.

- `test.sh` 와 같은 판정을 쓴다: `selftest.sh` 먼저, `cleanIntegrationTest integrationTest --continue --no-build-cache`, 그리고 `junit-check.sh --require-each --newer`(0건, 실패·오류, 건너뜀, 오래된 결과, 해석할 수 없는 결과를 거부한다).
- `src/integrationTest` 가 있는 모듈을 자동으로 찾는다. 하나도 없거나 `runtime/app` 이 없으면 실패한다.
- Gradle 을 실행하기 전에 `lib.sh` 의 `docker_preflight` 가 `docker info` 로 데몬을 확인한다(최대 60 초). 서버 버전은 stdout 에서만 읽고 숫자로 시작하는 한 줄이어야 한다. stderr 는 trap 으로 지우는 임시 파일에 두었다가 실패 때 보인다. 성공하면 `Docker 서버 버전: <버전>` 을 출력한다. `selftest.sh` 가 가짜 docker 로 stderr 경고만 있는 exit 0, exit 1, stdout `WARNING: x`, 두 줄을 거부하고 `29.5.2` 를 받는 것을 확인한다([BACKLOG.md](BACKLOG.md) P0B-R4 완료). `integration.sh` 는 인자를 받지 않는다.
- P1-06 부터 Spring 컨텍스트마다 자기 임시 데이터 디렉터리를 쓴다(`queryhub.lock` 때문에 두 컨텍스트가 한 디렉터리를 함께 쓸 수 없다). 같은 디렉터리에서 다시 시작하는 시험은 앞 컨텍스트를 먼저 닫는다. sqlite-jdbc 는 JVM 마다 네이티브를 한 번 불러오므로, 네이티브를 푸는 위치는 실행 JAR 자식 프로세스에서만 확인한다. 공유 컨텍스트의 `queryhub-it-*` 임시 디렉터리는 실행 뒤 남는다([BACKLOG.md](BACKLOG.md) P106-5). P1-05 까지의 MariaDB 컨테이너(Testcontainers, 서버 기본값 latin1 / +09:00)는 P1-06 에서 없어졌다(P0B-R6 닫힘).
- 걸리는 시간: P1-06 의 개발 머신에서 33 초였다(P1-05 까지는 컨테이너 기동을 포함해 1 분 안팎). Gradle 태스크 제한은 10 분이다. 마지막 줄은 `GATE PASS: integration (..., <초>s)` 다.
- **Testcontainers 의 Ryuk (P1-08a, [BACKLOG.md](BACKLOG.md) P107-11 완료):** 2026-11-24 이 머신(macOS 27.2, Docker 29.5.2, Testcontainers 2.0.5, `testcontainers/ryuk:0.14.0`)에서 MariaDB 통합 시험 한 번을 돌리며 세션의 모든 컨테이너를 `docker inspect` 로 보았다. Ryuk 는 8080/tcp 를 `0.0.0.0` 과 `::`(호스트 포트 60844)에 열었고 DB 컨테이너는 127.0.0.1 뿐이었다. 이 한 번의 관찰(Testcontainers 2.0.5, ryuk 0.14.0)은 P1-07 부터의 통합 시험에 해당한다: 기본 설정이었으므로 P1-07 부터 P1-08a 전까지는 이 머신의 QueryHub 통합 시험이 도는 동안 Docker 자원을 지우는 Ryuk 의 끝점이 모든 인터페이스에 열려 있었다. 그 전 태스크는 더 오래된 Testcontainers 를 썼고 확인하지 않았다. LAN 에서 닿는지(호스트 방화벽)도 확인하지 않았다(P1-08a 리뷰 1회차 R2). Testcontainers 2.0.5 에는 Ryuk 의 바인딩을 바꾸는 설정이 없어서 `runtime/app/build.gradle` 의 `integrationTest` 가 `TESTCONTAINERS_RYUK_DISABLED=true` 로 Ryuk 를 끈다. 정리는 JUnit 의 컨테이너 수명과 Testcontainers 의 `JVMHookResourceReaper`(JVM 이 정상으로 끝날 때)가 맡는다. 이 설정은 `build.gradle` 에 있으므로 CI 의 `gates` 작업에도 적용된다(P1-08a 를 push 한 뒤의 실행 45341111870 에서 처음 돌았고, 세션 검사를 포함한 통합 54 건이 Linux 에서 통과했다). 남은 위험: 이 설정은 QueryHub 의 Ryuk 만 끈다. 같은 Docker 데몬에서 다른 프로젝트의 Testcontainers 실행은 여전히 자기 Ryuk 를 `0.0.0.0`·`::` 에 연다. 머신 수준의 설정(예: `~/.testcontainers.properties` 의 `ryuk.disabled`, 또는 방화벽 규칙)은 이 프로젝트 밖의 사람의 결정이다([BACKLOG.md](BACKLOG.md) P108A-R2). 세션 검사는 Ryuk 를 이름으로만 찾는다(P108A-R4).
- **세션 검사:** 공통 기반 `DatabaseProviderContainerTest` 의 `everyContainerOfTheSessionPublishesOnLoopbackOnlyAndRyukIsOff`(MariaDB·PostgreSQL 클래스 모두)가 Testcontainers 의 docker 클라이언트로 세션의 컨테이너를 찾는다. 라벨 `org.testcontainers.sessionId` 가 `DockerClientFactory.SESSION_ID` 인 컨테이너와, Ryuk 에는 그 라벨이 없으므로 이름 `testcontainers-ryuk-<SESSION_ID>` 인 컨테이너다. 그 가운데 Ryuk 가 없고 모든 `NetworkSettings.Ports` 의 HostIp 가 127.0.0.1 이어야 한다. 출력 줄 `[P1-08a] <DB> session <id> containers (name=HostIps): …` 에 세션 id 와 HostIp 가 찍힌다. 기존 `containerPortsArePublishedOnLoopbackOnly` 는 그대로 통과한다. 설정을 뺀 임시 실행에서 이 검사는 `/testcontainers-ryuk-<id>` 로 실패했다(run A1, 파일은 바이트 그대로 되돌렸다). 실행 앞뒤의 `docker images` 는 같았고(받은 이미지 없음), 실행 뒤 세션 컨테이너와 Ryuk 컨테이너는 남지 않았다.
- **강제로 죽은 실행의 정리 (사람이 한다):** Ryuk 가 없으므로 시간 초과나 SIGKILL 로 죽은 실행은 컨테이너를 남길 수 있다. 사람이 먼저 Testcontainers 컨테이너를 세션 id 와 함께 보고, 죽은 세션의 컨테이너만 지운다. 다른 세션이나 다른 프로젝트의 컨테이너는 지우지 않는다(`docker system prune`, `docker container prune` 을 쓰지 않는다. 이 머신에는 QueryHub 와 상관없는 컨테이너도 돈다). 에이전트는 컨테이너를 지우지 않는다.

  ```sh
  docker ps -a --filter label=org.testcontainers=true --format '{{.ID}} {{.Names}} {{.Label "org.testcontainers.sessionId"}} {{.Status}}'
  docker rm -f $(docker ps -aq --filter label=org.testcontainers.sessionId=<SESSION_ID>)
  ```

- **pgjdbc 의 클라이언트 인증서 시험은 단위 시험뿐이다 (P1-08a):** `PostgreSqlClientCertificateTest` 는 JDK keytool 로 시험 중에 만든 `.postgresql/postgresql.crt` 를 `@TempDir` 의 `user.home` 에 두고(시험 동안만 바꾸고 finally 에서 되돌린다, `@Isolated`), 고정 속성과 `sslmode=require` 로 pgjdbc 의 `LibPQFactory` 를 만들어 키 관리자가 별칭과 인증서 사슬을 내지 않는지(null) 본다. 대조 시험은 두 속성 없이 별칭 `user` 와 만든 인증서를 받는다. 통합 시험의 `postgres:16-alpine` 은 서버 SSL 없이 돌아 pgjdbc 가 `LibPQFactory` 를 만들지 않으므로, 통합 시험은 이것을 확인하지 않는다. 인증서를 요청하는 실제 TLS 서버로는 확인하지 않았다(P107-6). 이 시험은 `@DisabledOnOs(WINDOWS)` 다(아래 「미검증 플랫폼」).
- 통합 테스트가 다루는 것(P1-06): 새 저장소의 기동과 파일 권한, 재시작 때 같은 파일의 재사용, 풀 연결의 PRAGMA, 저장소 왕복, 기동 실패(포트를 열지 않음), Flyway 고정, 실행 JAR 하위 프로세스(네이티브 위치, 외부 설정 파일, Java 17 기동 줄, 클래스 버전). 아래 「테스트 수」의 P1-06 항목.

### 게이트의 desktop 단계 (구현됨, P0-C)

| 게이트 | runtime 단계 뒤에 더한 단계 |
|---|---|
| `build.sh` | 필수 도구(node, pnpm, cargo), desktop 존재 확인, `pnpm --dir desktop install --frozen-lockfile`, `pnpm --dir desktop run build`(tsc --noEmit, vite build) 와 `dist/index.html` 확인, `cargo build --locked` |
| `test.sh` | 필수 도구, 존재 확인, 설치, vitest(이전 XML 을 지우고 실행, `junit-check.sh --require-each --newer` 로 판정), `cargo test --locked`(출력을 임시 파일에 담아 `cargo-test-check.sh --require-lib` 로 판정). 앞 단계가 실패해도 모든 단계를 실행하고, 모든 종료 코드가 0 일 때만 마지막 줄이 `GATE PASS: test` 다 |
| `lint.sh` | (runtime 단계 앞에 저장소 단계 `docs-check.sh`, `workflow-check.sh` 를 모든 범위에서 실행한다, P0-D) 필수 도구, 존재 확인, Tauri 버전 고정 검사, 설치, `pnpm --dir desktop run typecheck`, `pnpm --dir desktop run lint`(eslint `--max-warnings 0`), `cargo fmt --check`, `cargo clippy --locked --all-targets -- -D warnings` |

desktop 단계의 거짓 통과 방어:

- desktop 이 없거나 도구가 없으면 건너뛰지 않고 실패한다.
- vitest: 0 건, 실패, `it.skip`(skipped), 이전 실행의 XML 은 `junit-check.sh` 가 거부한다. `it.only` 는 Vitest 설정 `allowOnly: false` 가, 테스트 파일이 하나도 없으면 `passWithNoTests: false` 가 실패시킨다(`desktop/vite.config.ts`).
- cargo test: `cargo-test-check.sh` 가 결과 없음 `[NO_RESULTS]`, 0 건 `[ZERO_TESTS]`, 실패 `[FAILURES]`, `#[ignore]` `[IGNORED]`, 이름 필터 `[FILTERED]`, lib 단위 테스트 없음 `[LIB_WITHOUT_TESTS]`(lib 블록은 `unittests src/lib.rs` 와, P1-07c 부터 Windows 형식 `unittests src\lib.rs`), 해석할 수 없는 출력이나 결과 없이 끝난 바이너리 `[INVALID]` 를 거부한다. `selftest.sh` 가 시나리오마다 픽스처로 이 판정기를 먼저 검증한다.
- 잠금 파일: `--frozen-lockfile` 과 `cargo --locked` 는 잠금 파일과 어긋나면 실패한다. `Cargo.lock` 은 검증된 다른 프로젝트(NexTerm)의 잠금 파일에서 복사했다. `cargo update` 나 `cargo generate-lockfile` 은 실행하지 않는다.
- Tauri 버전 고정 검사: `@tauri-apps/api`·`@tauri-apps/cli` 가 정확한 2.11.x 이고, `Cargo.toml` 이 `tauri = "=2.11.5"`, `tauri-build = "=2.6.3"` 이고, `Cargo.lock` 의 tauri 가 2.11.5 하나이며 npm 패키지와 major.minor 가 같아야 한다. 어기면 그 항목을 말하고 실패한다(Tauri CLI 는 major.minor 가 다르면 거부하고, 새로 해석하면 2.12 크레이트가 섞인다).
- 셸 감독 테스트는 가짜 자식(sh 스크립트, 경로에 표식 `queryhub-fake-runtime`)과 임시 포트의 작은 HTTP 서버를 쓴다. 실제 런타임과 DB 가 필요 없다. 테스트가 끝난 뒤 `pgrep -fl queryhub-fake-runtime` 은 아무것도 출력하지 않아야 한다. 포트 확인(`launch::port_is_free`)의 단위 테스트 (a)-(f)는 연결을 시간 초과·거부로 바꿔 끼워 기계 부하와 상관없이 판정을 확인한다(P1-02, P101-T1): 0.0.0.0·[::]·127.0.0.1 리스너는 사용 중, 빈 포트와 서버 쪽 TIME_WAIT 만 남은 포트는 비어 있다, 자기 연결은 비어 있다(P0C-C2-1). 0.0.0.0·[::] 시험과 TIME_WAIT 시험은 `#[cfg(not(windows))]` 이고 Linux 에서는 미검증이다(CI-1). `java -version` 사전 점검의 환경은 P1-03 부터 가짜 java 가 남긴 환경 파일로 확인한다(관리자 토큰, 부모 PID, P1-06 부터 데이터 디렉터리가 없다. P1-05 까지는 Metadata DB 비밀번호. P0C-C2-2 닫힘).
- 비용: `desktop/src-tauri/target` 은 작업 트리마다 수 GB 다. 처음 cargo build 는 Tauri 의존성을 컴파일한다.

### 게이트 범위 `--desktop-only` (구현됨, P0-D)

| 호출 | 범위 |
|---|---|
| `bash scripts/gate/build.sh` (인자 없음, 팩토리 명령) | 모든 단계. 출력과 마지막 줄 `GATE PASS: <이름>` 의 형식은 P0-D 전과 같다 |
| `bash scripts/gate/build.sh --desktop-only` (`test.sh`, `lint.sh` 도 같다) | runtime(Gradle) 단계만 뺀다. `==> [gate] runtime:` 줄이 없고, 시작 안내는 `게이트 범위: desktop-only, runtime(Gradle) 단계는 실행하지 않았다 (runtime 단계까지 실행하려면 인자 없이 실행한다)`, 마지막 줄은 `GATE PASS: <이름> (desktop-only, runtime(Gradle) 단계는 실행하지 않았다…)` 다 |
| 그 밖의 인자(`--bogus`, 인자 둘 이상, 대소문자가 다른 값, 빈 문자열) | 어떤 도구도 실행하기 전에 `GATE FAIL: <이름>: 받을 수 없는 인자 …` 로 exit 2 |
| `bash scripts/gate/integration.sh` 에 인자를 주면 | 인자를 받지 않으므로 exit 2 |

- 범위는 인자로만 고른다. 환경변수 `GATE_SCOPE` 를 내보내도 인자 없는 실행은 모든 단계다.
- `test.sh --desktop-only` 는 실행하지 않은 gradle 과 junit-check 를 판정에서 빼고 마지막 줄에 `gradle=not run`, `junit-check=not run` 을 적는다. 0 으로 세지 않는다.
- `selftest.sh` 가 파서(인자 없음은 all, `--desktop-only` 는 desktop-only, 그 밖은 오류)와 잘못된 인자에서 가짜 도구가 한 번도 불리지 않는 것을 확인한다.

### lint 의 저장소 단계 (구현됨, P0-D)

| 단계 (lint 출력의 이름) | 점검 | 실패 닫힘 |
|---|---|---|
| `docs: docs-check.sh (명세 원문 해시, 상대 링크)` | 아래 「문서 점검 절차」 1-2: `docs/REQUIREMENTS.md` 의 표시 사이 블록(689줄, SHA-256 기준값)과 `README.md`, `CHANGELOG.md`, `docs/**/*.md` 의 상대 인라인 링크(펜스 블록과 인라인 코드 밖, `#` 앞 경로가 링크한 파일 기준으로 있어야 한다). 링크는 저장소 루트 안에 갇힌다(P1-01): 글자 그대로 정리해(`..` 은 한 조각을 뺀다) 루트 위로 올라가면 그 파일이 있어도 깨진 링크다. 깨진 링크마다 `file:line: target`(루트 밖이면 뒤에 `(저장소 루트 밖)`) | 파일이 없거나 `sha256sum` 과 `shasum` 이 모두 없으면 실패 |
| `ci: workflow-check.sh (SHA 고정, 권한, 금지 표현, 팩토리 명령)` | `.github/workflows/*.yml`·`*.yaml`: `uses:` 는 40자 SHA 와 `# 태그` 주석, 최상위 `permissions` 의 `contents: read` 와 쓰기 권한 없음, 작업별 권한 없음, `pull_request_target`·`secrets.`·`github.event.`·`github.head_ref` 없음, 모든 checkout 의 `persist-credentials: false`, `-latest` 러너 없음, 팩토리 명령 네 줄(인자 없음). P1-01 부터: 줄 단위로 다룰 수 없는 YAML 문법 없음, 모든 줄(블록 내용과 주석 포함)에 LF 가 아닌 줄바꿈 문자(줄 끝 CRLF 의 CR 말고 남은 CR, U+0085, U+2028, U+2029)·탭이 아닌 제어 문자·NUL 없음(`UNSUPPORTED_SYNTAX`), 따옴표로 감싼 write 도 `PERMISSIONS_WRITE`, `persist-credentials: false` 는 checkout 단계(owner/repo 의 대소문자 무시)의 `with:` 바로 아래만 센다(`CHECKOUT_PERSIST`), `continue-on-error:` 없음(`CONTINUE_ON_ERROR`), `if:` 없음(`IF_CONDITION`), `shell:` 은 `bash` 만(`SHELL_NOT_BASH`), `run:` 은 단계(`jobs.<job>.steps` 의 항목)의 키로 하나만 두고 단계 밖에는 `defaults:` 아래의 값이 빈 `run:` 만 둔다(`RUN_KEY`), 단계의 run 값에 `${{` 없음(`RUN_EXPR`), 팩토리 명령은 단계의 한 줄짜리 `run: bash scripts/gate/<이름>.sh` 만 센다(`FACTORY_COMMAND_MISSING`). P1-01 리뷰 2회차(C2-R1-R3)부터: 블록 스칼라 내용 밖의 줄은 허용 목록(`키:`, `키: 값`, `- 키:`, `- 키: 값`, `- 값`, `-`)과 들여쓰기 구조로 본다. 값이 있는 키나 `- 값` 다음의 더 깊은 줄(여러 줄에 걸친 평범한 스칼라), 열린 블록의 열과 맞지 않는 들여쓰기, 키가 없는 줄, 탭, `- - x`, 평범한 값을 시작할 수 없는 문자, 평범한 값 안의 `: `, 닫는 따옴표 뒤의 글자, BOM, 블록 스칼라 내용 열보다 덜 들여 쓴 줄은 `UNSUPPORTED_SYNTAX`, 같은 매핑의 같은 키(대소문자 무시)는 `DUPLICATE_KEY`, 빈 조각·끝의 `/`·`.`·`..` 가 든 `uses:` 경로는 `USES_NOT_SHA`. P1-01 리뷰 3회차(C3-R1, C3-R3)부터: 대문자가 든 키는 `KEY_NOT_LOWERCASE`(워크플로·job·단계 `env:` 바로 아래 변수 이름 말고), `pull_request_target`·`secrets.`·`github.event.`·`github.head_ref`·`-latest` 는 대소문자 무시, 블록 스칼라 내용 밖의 빈 줄·주석 줄의 들여쓰기 자리의 탭은 `UNSUPPORTED_SYNTAX`. P1-02(P1-01 리뷰 5회차 C5-R1, C5-R2, C5-R4)부터: 워크플로·job·단계 `env:` 바로 아래의 셸·로더·러너 시작 변수 이름(대소문자 무시: bash 로 시작하는 이름(`BASH_ENV`, `BASHOPTS`, `BASH_FUNC_*` 등), `LD_`·`DYLD_`·`GITHUB_`·`RUNNER_`·`ACTIONS_`·`MSYS` 로 시작하는 이름, `ENV`, `SHELLOPTS`, `POSIXLY_CORRECT`, `PS4`, `IFS`, `CDPATH`, `GLOBIGNORE`, `EXECIGNORE`, `PATH`, `PATHEXT`, `COMSPEC`)과 한 줄 `env:` 값은 `FORBIDDEN_ENV`, 식별자 `secrets`(주석 포함)와 표현식 범위 안에서 허용 속성이 바로 뒤따르지 않는 `github` 는 `FORBIDDEN_EXPR`, 블록 스칼라 안의 공백·탭만 있는 줄에서 내용 열 앞의 탭과 첫 내용 줄 앞 빈 줄의 탭은 `UNSUPPORTED_SYNTAX` | 워크플로 파일이 하나도 없으면 건너뛰지 않고 실패. 다루지 않는 문법은 받지 않고 거부한다. awk 가 실패해도 실패 |

- `selftest.sh` 가 두 점검기를 픽스처로 먼저 검증한다: docs-check 는 바뀐 바이트 하나, END 없음, BEGIN 두 번, END 가 BEGIN 앞, 깨진 링크, 저장소 루트에서만 풀리는 링크를 거부하고 펜스 블록 안의 링크, https 링크, 있는 파일의 `#` 조각 링크를 받는다. workflow-check 는 `@v4` 태그 고정, 7자 SHA, `# 태그` 없는 SHA, 최상위 권한 없음, 쓰기 권한, `pull_request_target`, `secrets.`, `${{ github.event.`, persist-credentials 없는 checkout, 빠진 팩토리 명령을 거부하고 깨끗한 픽스처를 받는다.
- P1-01 은 시나리오 134개를 더했다(P0-D 리뷰 R1-R5 에 33개, P1-01 리뷰 1회차 R1, R2, R4 에 17개, 2회차 C2-R1-R3, C2-R5 와 YAML 문법 전수 점검에 67개, 3회차 C3-R1, C3-R3 에 17개). docs-check (d13)-(d15): 루트 밖의 있는 파일(`../../outside.md`)과 옆 픽스처의 README 로 가는 링크를 거부하고, 루트 안의 `..`, `./`, `a/../b`, 심볼릭 링크 디렉터리를 받는다. workflow-check (w18)-(w47): `"uses":`, job 수준 `"permissions": {"contents": "write"}`, 작은따옴표 키, 목록 항목인 흐름 매핑, `[main, 'v*']`, 앵커와 별칭, `<<:`, `!!str`, `---`, `uses :`, `? `/`: `, `|2`, 줄을 넘기는 따옴표 문자열, 큰따옴표 안의 `\` 이스케이프, 들여쓰기의 탭을 `UNSUPPORTED_SYNTAX` 로, `contents: 'write'` 를 `PERMISSIONS_WRITE` 로, `with:` 를 `env:` 로 바꾼 checkout 과 `with: |` 안의 persist 를 `CHECKOUT_PERSIST` 로, 단계와 job 의 `continue-on-error`·`if:` 를, `shell: sh` 를, `run: |` 블록 안(`set +e` 뒤)에만 있는 팩토리 명령을, run 줄·run 블록·run 블록의 주석 모양 줄에 있는 `${{ github.ref_name }}` 를 거부한다. 받는 픽스처는 `with:` 의 다른 입력 뒤의 persist, 따옴표 값·평범한 흐름 시퀀스·run 밖의 표현식·키 모양 셸 문장이 든 run 블록(w46), 저장소 `ci.yml` 의 바이트 사본(w47)이다. workflow-check (w48)-(w64)(P1-01 리뷰 1회차): CR 뒤에 숨은 단계의 `continue-on-error`, job 의 `if: false`, checkout 의 `with: #<CR>` 뒤의 `env:`, `run: |` 블록 안의 CR 뒤에 숨은 `if: false`, U+2028·U+0085·U+2029 뒤에 숨은 `continue-on-error`, NUL 과 CR 뒤의 `if: false`, 공백 자리의 `\v`, 콜론이 바로 붙은 따옴표 키를 `UNSUPPORTED_SYNTAX` 로, 단계 `env:` 아래의 `run:`, `defaults:` 아래의 값이 있는 `run:`, 한 단계의 둘째 `run:` 을 `RUN_KEY` 로, action 입력 `with: run:` 에만 있는 팩토리 명령을 `FACTORY_COMMAND_MISSING` 으로, `with:` 없는 `Actions/Checkout` 을 `CHECKOUT_PERSIST` 로 거부한다. 받는 픽스처는 모든 줄이 CRLF 로 끝나는 픽스처(w57)와, `steps:` 와 같은 열의 `- ` 항목·키 없는 `-` 다음 줄의 `run:`·워크플로와 job 의 `defaults: run: shell: bash`·`run:` 앞의 `env:` 가 든 픽스처(w63)다. workflow-check (w65)-(w131)(P1-01 리뷰 2회차와 YAML 문법 전수 점검): 워크플로 defaults·job defaults·단계의 `shell: bash` 다음 줄 `-c true {0}`, 팩토리 run 줄 다음 줄의 `2>/dev/null || true`·`--desktop-only`·`- …`·`"" || true`, 빈 줄이나 주석 줄 뒤의 이음 줄, 목록 항목과 최상위 값의 이음 줄, 닫는 따옴표 뒤의 글자, 블록 스칼라 내용 열보다 덜 들여 쓴 줄과 그보다 공백이 많은 앞쪽 빈 줄, 들여 쓴 `---`·`%YAML`, 파일 맨 앞과 값 안의 BOM, `- - main`, 맨 `-` 아래의 목록, 허용 목록 밖의 키 이름(`if#x`, `my key`, `if:`, `-if`), `@`·백틱·`%`·`,`·`]`·`}` 로 시작하는 값, 값 자리의 `- `·`? `·`: `·`-`, 콜론 뒤와 값 안의 탭, 평범한 값 안의 `: ` 와 끝의 `:`, 키가 없는 줄, 맞지 않는 들여쓰기, 값이 있는 키 다음의 같은 열 `- x`, 목록 열의 키, 0 열이 아닌 최상위와 목록인 최상위를 `UNSUPPORTED_SYNTAX` 로, 블록 내용 열보다 덜 들여 쓰거나 키 열에 둔 주석 뒤의 `continue-on-error`·`if: false` 를 `CONTINUE_ON_ERROR`·`IF_CONDITION` 으로(주석이 블록을 끝낸다), `actions//checkout`·`actions/checkout/@`·`/.@`·`/../` 를 `USES_NOT_SHA` 로, 두 번째 `jobs:`·`steps:`·`with:`·`persist-credentials:`·같은 이름의 job·`defaults:`·`name:`, 대소문자만 다른 `Runs-On`, 같은 열의 steps 목록 뒤의 두 번째 `steps:` 를 `DUPLICATE_KEY` 로 거부한다. 받는 픽스처는 `defaults.run` 의 `working-directory: ${{ github.ref_name }}`(w129, C2-R5), 이 점검기가 다루는 모양을 모은 픽스처(w130)와 저장소 `ci.yml` 의 CRLF 사본(w131)이다. 새 거부 시나리오마다 d0b0f0f 의 점검기((w48)-(w64) 는 P1-01 1회차, (w65)-(w128) 은 2회차, (w132)-(w147) 은 3회차의 점검기)나 그 규칙을 끈 사본에서는 그 시나리오가 실패한다(물림 확인). workflow-check (w132)-(w148)(P1-01 리뷰 3회차 C3-R1, C3-R3): job 의 `Continue-On-Error: true`·`CONTINUE-ON-ERROR: true`, 단계의 `If: false`, `defaults.run` 의 `Shell: true {0}`, `with:` 없는 `Uses: actions/checkout@v4`, 단계의 `Run: echo ${{ github.ref_name }}`, job 의 `Permissions: read-all`, 이름이 `env` 인 job 의 `If: false` 를 `KEY_NOT_LOWERCASE` 로, `on:` 의 키와 목록 값 `Pull_Request_Target` 을 `FORBIDDEN_TRIGGER` 로, job `env:` 의 `${{ Secrets.TOKEN }}`·`${{ GitHub.Event.pull_request.title }}`·`${{ github.HEAD_REF }}` 를 `FORBIDDEN_EXPR` 로, `ubuntu-LATEST` 를 `LATEST_RUNNER` 로, 탭으로 시작하는 주석 줄과 공백·탭만 있는 줄을 `UNSUPPORTED_SYNTAX` 로 거부한다. 3회차 점검기는 이 거부 픽스처 16개를 모두 받는다. 받는 픽스처는 워크플로·job·단계 `env:` 의 대문자 변수 이름, 이름이 `env` 인 job 의 `env:`, 블록 스칼라 내용 안의 탭으로 시작하는 줄이 든 픽스처(w148)다.
- P1-02 는 시나리오 52개를 더했다((w149)-(w200), P1-01 리뷰 5회차 C5-R1, C5-R2, C5-R4). `FORBIDDEN_ENV` 거부 28개: 워크플로·job·단계 `env:` 의 `BASH_ENV`(워크플로의 것은 리뷰어가 재현한 `$(printf ... > "$RUNNER_TEMP/n.sh"; echo ...)` 값), 단계 `env:` 의 소문자 `bash_env` 와 `ENV`, `SHELLOPTS`, `POSIXLY_CORRECT`, `PS4`, `IFS`, `CDPATH`, `GLOBIGNORE`, `EXECIGNORE`, `PATH`, `BASHOPTS`, `LD_PRELOAD`, `DYLD_INSERT_LIBRARIES`, `GITHUB_ENV`, `RUNNER_TEMP`, `ACTIONS_ALLOW_UNSECURE_COMMANDS`, `MSYS`, 대소문자가 섞인 `Path`, 워크플로·job·단계의 한 줄 `env: ${{ fromJSON(...) }}`, 단계의 `PATHEXT`·`COMSPEC`, job 의 `ComSpec`, 워크플로의 `PathExt`. `FORBIDDEN_EXPR` 거부 16개: job `env:` 값의 `secrets['GITHUB_TOKEN']`, `github['event']['pull_request']['title']`, `github . event . pull_request . title`, `toJSON(github)`, `github['head_ref']`, `toJSON(secrets)`, `toJSON(github.*)`, `github.token`, `toJSON(github.event)`, `format('{0}', github)`, `github.actor`, 재사용 워크플로 job 의 `secrets: inherit`, `|` 블록에서 두 줄에 걸친 `${{ toJSON(` / `github) }}`, 한 줄의 둘째 표현식, 큰따옴표 값 안의 표현식, 빈 줄을 사이에 둔 `>-` 블록의 표현식. `UNSUPPORTED_SYNTAX` 거부 5개: `run: |` 블록(내용 열 10)의 0 열 탭만 있는 줄과 공백 네 개와 탭만 있는 줄, 첫 내용 줄 앞 빈 줄의 0 열·4 열·10 열 탭. 받는 픽스처 3개: 금지 이름을 품기만 한 env 이름과 주석만 붙은 `env:`(w173), 허용 속성의 `github` 표현식과 표현식 밖의 GitHub·`https://github.com`·`$GITHUB_OUTPUT`·`.github/`(w190), `PATHEXT_X`·`MY_COMSPEC`·`COMSPECS`, 공백만 있는 앞쪽 빈 줄, 내용 열의 탭(w200). 99040c0 의 점검기는 새 거부 픽스처 49개를 모두 받는다(exit 0, 물림 확인). `PATHEXT`·`COMSPEC` 과 첫 내용 줄 앞 빈 줄의 탭 규칙을 더하기 전의 점검기는 (w193)-(w199) 를 받는다. 새 규칙마다 그 규칙만 끈 사본에서는 그 규칙의 시나리오만 실패한다.
- 한계: docs-check 는 인라인 링크만 보고(참조형 링크는 보지 않는다) 앵커를 확인하지 않는다. 루트 가두기는 글자 그대로의 정리라서 루트 밖을 가리키는 저장소 안의 심볼릭 링크는 잡지 못한다(지금 저장소에는 심볼릭 링크가 없다). workflow-check 는 줄 단위 점검이고 YAML 파서가 아니다. 다루지 않는 문법은 거부하므로 워크플로는 블록 형식의 평범한 키와 값으로 쓰고 줄은 LF 나 CRLF 로만 끝내야 한다. 그 때문에 이름이 `run` 인 action 입력처럼 문제없는 입력도 거부한다(실패 닫힘). 허용 목록은 YAML 의 작은 부분집합이라 올바른 YAML 도 거부한다(점이 든 키, 탭, 여러 줄 값, 흐름 매핑 등). action 입력 이름, 표현식의 뜻, 러너 레이블이 있는지, 트리거와 브랜치 필터, `working-directory`, `FORBIDDEN_ENV` 밖의 env 이름(`HOME`, `TMPDIR`, `LANG`·`LC_*`, `JAVA_TOOL_OPTIONS`·`NODE_OPTIONS`·`GRADLE_OPTS`·`RUSTC_WRAPPER` 같은 도구 옵션 변수)으로 도구를 바꿔치기하는 것과 `container:`·`services:` 의 env 는 확인하지 않는다. 표현식은 `secrets` 와 `github` 문맥만 본다: `inputs`, `vars`, `needs`, `steps`, `matrix`, `env`, `job`, `runner`, `strategy` 문맥의 값은 보지 않는다. 범위 안에서는 문자열 안의 `github` 도 거부하고, 낱말 `secrets` 는 주석과 run 내용에서도 거부한다(실패 닫힘). 단계 명령이 무엇을 하는지도 보지 않는다: 앞 단계가 게이트 스크립트를 고쳐 쓰거나 `$GITHUB_ENV`·`$GITHUB_PATH`·`$GITHUB_OUTPUT` 에 써서(예: `BASH_ENV` 설정) 뒤 단계를 바꾸는 것, `container:` 와 `services:` 는 잡지 못한다(P1-01 리뷰 3회차 C3-R2). GitHub 이 색인·공백 표현식, 한 줄 `env:`, `GITHUB_*` 같은 예약 이름을 어떻게 다루는지는 확인하지 않았다(CI-1. P1-02 의 규칙은 거부만 더한다). 키는 소문자여야 하므로(`KEY_NOT_LOWERCASE`) 대문자 변수 이름은 워크플로·job·단계의 `env:` 바로 아래에만 쓸 수 있다(`container:`·`services:` 의 `env`, 대문자 입력 이름을 쓰는 action 은 거부한다). YAML 을 GitHub 와 같게 읽는지는 확인하지 않았다: 전수 점검은 libyaml 0.2.1(Ruby Psych)과 견준 구성에서만 했다. U+0085 가 아닌 C1 제어 문자와 올바르지 않은 UTF-8 은 보지 않는다. workflow-check 의 awk 는 `LC_ALL=C` 로 돌려 바이트로 비교한다. 두 점검기의 awk 는 macOS `/usr/bin/awk`(BWK 20200816)와 bash 3.2.57 에서만 돌려 봤고 mawk(ubuntu)와 gawk(Git Bash)에서는 CI-1 전까지 미검증이다. BWK 20200816 은 로캘과 상관없이 바이트로 비교하므로 `LC_ALL=C` 가 필요한지는 이 기계에서 확인할 수 없다.

### 개발 중 실행과 산출물

개발 중에는 필요한 모듈만 실행한다.

```sh
sh runtime/gradlew -p runtime spotlessApply            # 형식 자동 수정 (google-java-format)
sh runtime/gradlew -p runtime :domain:test             # 한 모듈의 테스트
sh runtime/gradlew -p runtime :app:test --tests 'com.queryhub.architecture.*'
```

빌드·테스트 산출물은 모두 git 이 무시하는 경로(`runtime/.gradle/`, 각 모듈의 `build/`, `desktop/node_modules`, `desktop/dist`, `desktop/src-tauri/target`)에 생긴다. 게이트 뒤 `git status --short` 가 바뀌지 않아야 한다. 게이트 스크립트와 테스트 설정은 품질 판정 기준이므로, 계획되지 않은 변경은 리뷰에서 범위 위반으로 다룬다. ArchUnit 자체 검증의 빈 곳(R5 의 api→admin 방향, R6)은 P0A-I2 다.

**파일에 대한 근거 (P1-07 리뷰 R6):** `git grep` 은 추적한 파일만 찾는다. 아직 커밋하지 않은 새 모듈이나 파일에 대한 근거(예: 「운영 코드에 `DriverManager` 가 없다」)를 `git grep` 으로 남기면 코드와 상관없이 늘 빈 결과가 된다. P1-07 의 근거 하나가 이렇게 남았고 리뷰어가 `grep -rn` 으로 다시 확인했다. 추적하지 않은 파일이 있을 수 있는 근거는 `git grep --untracked -n` 이나 `grep -rn` 으로 남긴다.

### 새 사본 검사의 읽는 법 (P0B-R7)

설계 §9 의 Phase 0 통과 기준은 「새 clone 에서 build·test·lint 가 exit 0」이다.

- **로컬 새 사본 (지금의 근거):** 커밋할 파일(`git ls-files -z --cached --others --exclude-standard`)을 빈 디렉터리에 복사하고 `git init -q`, `git add -A` 만 한 사본(커밋하지 않음)에서 네 게이트를 차례로 돌린다. 이 사본에서는 `git status --short` 가 staged `A` 줄을 늘 보여 준다. **`A` 줄 말고 아무것도 없어야 통과다**(`??` 나 ` M` 줄이 생기면 게이트가 추적되지 않는 산출물을 남긴 것이다).
- **CI 의 새 clone (P0-D, 2026-11-23 부터 실행):** `gates` 작업이 새 checkout 에서 네 게이트를 인자 없이 돌린 뒤 `git status --porcelain --untracked-files=all` 을 출력하고, 비어 있지 않으면 실패한다. 커밋된 checkout 이라 `A` 줄이 없고 출력이 비어야 한다. 이 단계가 처음 실행될 때까지 로컬 새 사본이 기준이다([BACKLOG.md](BACKLOG.md) P0B-R7 완료, CI-1).

## CI (P0-D, 2026-11-23 부터 실행)

`.github/workflows/ci.yml` 은 P0-D 에서 정의했고, 2026-11-23 부터 공개 저장소(github.com/xgeekover/QueryHub)에서 push 로 실행된다. push 는 사람이 한다. 결정과 이유는 [ADR-020](ADR/ADR-020-ci-runs-gate-scripts.md)(제안)에 있다. P1-07c(e842b66 (2026-11-28), 공개 저장소의 04807f1) 코드를 돌린 실행 46079919055(2026-11-27 UTC)의 결과는 다음과 같다. 세 작업이 모두 성공한 첫 실행이다(Queen 이 GitHub 작업 로그로 확인, [BACKLOG.md](BACKLOG.md) CI-1, PLAT-1).

| 작업 | 결과 |
|---|---|
| `gates (ubuntu-24.04)` | 성공. selftest `--no-skip` PASS(c-w1–c-w4 포함), `build.sh` PASS, `test.sh` PASS(runtime 단위 junit-check `TOTAL … tests=1146 executed=1146 skipped=0 failures=0`, vitest 44, cargo test 79 passed, cargo-test-check `lib=79` OK), `lint.sh` PASS, `integration.sh` PASS(junit-check `tests=54 executed=54 skipped=0 failures=0`, 94 초). 모두 `GATE PASS` |
| `desktop (macos-15, --desktop-only)` | 성공. `build.sh`, `test.sh`(selftest PASS, vitest 44, cargo test 79 passed, cargo-test-check `lib=79` OK), `lint.sh` 모두 PASS |
| `desktop (windows-2025, --desktop-only)` | 성공. `build.sh` PASS, `test.sh` PASS(selftest PASS, 건너뛴 시나리오 2 개, c-w1–c-w4 PASS. vitest 의 junit-check `tests=44`, `cargo test --locked` 41 건 통과, cargo-test-check `passed=41 … lib=41` OK), `lint.sh` PASS. Windows 에서 `lint.sh` 가 돈 첫 실행이다. runtime(Gradle) 단계는 `--desktop-only` 라서 돌지 않았다 |

앞선 실행: P1-08a(5bd3315, 공개 저장소의 e1ae6fb) 코드를 돌린 실행 45341111870 의 결과는 다음과 같다(Queen 이 GitHub 작업 로그로 확인).

| 작업 | 결과 |
|---|---|
| `gates (ubuntu-24.04)` | 성공. selftest `--no-skip` PASS, `build.sh` PASS, `test.sh` PASS(runtime 단위 junit-check `TOTAL … tests=1146 executed=1146 skipped=0 failures=0`, vitest 44, cargo test 79 passed, cargo-test-check exit 0), `lint.sh` PASS, `integration.sh` PASS(junit-check `tests=54 executed=54 skipped=0 failures=0`, 109 초). CI 의 통합 시험이 `TESTCONTAINERS_RYUK_DISABLED=true` 로 돈 첫 실행이고, 세션 검사(Ryuk 없음, 127.0.0.1 만)가 54 건에 들어 Linux 에서 통과했다 |
| `desktop (macos-15, --desktop-only)` | 성공 |
| `desktop (windows-2025, --desktop-only)` | 실패. 실행 45291231932 와 같은 자리다: `build.sh` PASS, selftest PASS(SKIP 은 i1·c-i4 둘, d11 PASS), vitest 의 junit-check `tests=44` OK, `cargo test --locked` 41 건 통과, 그 뒤 `cargo-test-check.sh --require-lib` 이 `lib=0` 으로 `[LIB_WITHOUT_TESTS]`(Windows 형식 머리 줄 `unittests src\lib.rs`). `lint.sh` 는 Windows 에서 아직 돌지 않았다 |

- **P1-07c (e842b66 (2026-11-28)):** 사람의 결정(2026-11-24) 「작은 태스크 P1-07c (권장)」에 따라 보호 파일 `cargo-test-check.sh` 의 lib 블록 줄만 고쳐 `src` 와 `lib.rs` 사이에 `/` 나 `\` 한 글자를 받는다. `selftest.sh` 에는 Windows 형식 시나리오 c-w1(통과), c-w2(lib 0 건 거부), c-w3(닮은꼴 `src_lib.rs`), c-w4(역슬래시 두 개)를 더했다(283 시나리오). 새 정규식은 macOS 의 BWK awk 에서만 확인했다(이 머신에 gawk·mawk 가 없다). 45291231932 의 Windows 로그(타임스탬프만 뗀 것)를 새 판정기에 주면 `lib=41` 로 OK 다. push 뒤의 실행 46079919055 에서 ubuntu 와 Windows(Git Bash)의 selftest 가 c-w1–c-w4 를 통과했고 Windows 의 cargo-test-check 가 `lib=41` 로 OK 였다. 그다음 Windows 단계인 `lint.sh` 도 그 실행에서 처음 돌아 통과했다(위 표).

앞선 실행: P1-07b(019a9b8, 공개 저장소의 1a37405) 코드를 돌린 실행 45291231932 의 결과는 다음과 같다(Queen 이 gh 로 확인).

| 작업 | 결과 |
|---|---|
| `gates (ubuntu-24.04)` | 성공 |
| `desktop (macos-15, --desktop-only)` | 성공 |
| `desktop (windows-2025, --desktop-only)` | 실패. `build.sh` 는 통과했다. `test.sh` 의 selftest 는 통과했다: d11 은 `PASS (d11) sha256sum 과 shasum 이 모두 없음: expected reject [[NO_SHA256_TOOL]], exit 1` 이고 요약은 `selftest: PASS (… 건너뛴 시나리오 2 개)` 다(2 개는 Windows 에서 예상한 i1 과 c-i4). 그래서 P1-07a 의 i6 와 P1-07b 의 d11 수정은 Windows CI 에서 확인되었다. vitest 와 그 junit-check 도 통과했다. `cargo test --locked` 는 exit 0 이고 lib 시험 41 건이 통과했다(unix 전용 시험은 Windows 에서 컴파일되지 않아 79 가 아니다). 그 뒤 `cargo-test-check.sh --require-lib` 이 exit 1 이었다: `[LIB_WITHOUT_TESTS] unittests src/lib.rs 블록이 없거나 통과한 테스트가 0 건이다`, 요약 줄 `passed=41 failed=0 ignored=0 filtered=0 binaries=3 lib=0`. 원인(Queen 이 확인): Windows 의 cargo 는 `Running unittests src\lib.rs (desktop\src-tauri\target\debug\deps\…exe)` 처럼 역슬래시로 찍는데 `cargo-test-check.sh:62` 는 `^unittests src\/lib\.rs` 만 맞춘다. 다음 막힘이었고, 보호 파일이라 사람이 정했다: 「작은 태스크 P1-07c (권장)」(2026-11-24, 위). `lint.sh` 는 Windows 에서 아직 돌지 않았다 |

그보다 앞선 실행: P1-07a(1bcf01b, 공개 저장소의 de110e2) 코드를 돌린 실행 45262721122 의 결과는 다음과 같다. 1회차는 2026-11-23 UTC 이고, 2회차는 `gates` 만 다시 돌렸다.

| 작업 | 결과 |
|---|---|
| `gates (ubuntu-24.04)` | 1회차 실패: `test.sh` 의 cargo test 에서 78건 통과, 1건 실패. 감독 시험 `a_symlinked_non_directory_or_open_data_dir_gives_data_dir_unavailable_and_spawns_nothing` 의 `file` 경우가 포트 27699 에서 `DataDirUnavailable` 대신 `PortInUse` 를 받았다(아래 「흔들리던 감독 시험」). 2회차 성공 |
| `desktop (macos-15, --desktop-only)` | 1회차 성공 |
| `desktop (windows-2025, --desktop-only)` | 1회차 실패. `build.sh` 는 통과했다. `test.sh` 의 selftest 에서 i6 는 `PASS (i6) 깨진 심볼릭 링크인 TEST-link.xml: expected reject [INVALID], exit 1`(P1-07a 의 네이티브 링크), i1 과 c-i4 는 예상대로 SKIP 이었고, 기대와 다른 시나리오는 d11 하나였다: `docs-check.sh: line 22: /lib.sh: No such file or directory`. d11 의 `NO_SHA_BIN` 에 복사된 도구가 MSYS 런타임 DLL(`msys-2.0.dll` 등)을 찾지 못해 시작하지 못한 것으로 본다(Windows 에서 확인하지 않았다). 사람의 결정(2026-11-24) 「작은 태스크 P1-07b (권장)」에 따라 P1-07b(019a9b8, 2026-11-24)가 `selftest.sh` 의 d11 픽스처만 고쳤다: Git Bash 에서만(`uname -s` 가 `MINGW*`·`MSYS*`) 링크한 도구의 디렉터리에 있는 `msys-*.dll` 을 `NO_SHA_BIN` 에 복사한다. `sha256sum` 과 `shasum` 은 여전히 없고 d11 의 기대는 그대로다. 실행 45291231932 에서 d11 은 통과했다(위 표) |

더 앞선 실행: P1-07(bb0cd8c) 코드를 돌린 실행 45194878756 의 결과는 다음과 같다. 2회차는 실패한 작업만 다시 돌렸다(2026-11-23). 그보다 앞선 두 실행(P1-06 39c90e1 의 45135537429, MIT 라이선스 319c8ee 의 45139240703)도 `gates` 와 macOS 는 성공, Windows 는 같은 i6 에서 실패였다.

| 작업 | 결과 |
|---|---|
| `gates (ubuntu-24.04)` | 1회차 실패: `build.sh` 에서 Gradle 이 플러그인 클래스패스(예: `spring-boot-buildpack-platform:4.1.2`)를 받는 중에 Maven Central 이 `429 Too Many Requests` 로 답했다(코드 문제가 아니다). 2회차 성공(약 19분): 네 게이트 전체(selftest `--no-skip`, build, test, lint, integration. integration 에는 P1-07 의 MariaDB·PostgreSQL Testcontainers 시험이 든다)와 새 사본 검사 |
| `desktop (macos-15, --desktop-only)` | 1회차는 러너가 배정되지 않아 15분 뒤 취소(실행한 단계 0개). 2회차 성공 |
| `desktop (windows-2025, --desktop-only)` | 두 회차 모두 실패. `test.sh` 가 junit-check 자체 검증 i6 에서 멈췄다: `ln: failed to create symbolic link '/tmp/queryhub-junit-selftest.*/i6-dangling-link/TEST-link.xml': No such file or directory`(bb0cd8c 의 `selftest.sh:92`). Git Bash 의 `ln -s` 는 기본으로 대상을 복사하므로 대상이 없는 링크를 만들지 못한다. 사람의 결정(2026-11-23) 「별도 작은 태스크 (권장)」에 따라 P1-07a(1bcf01b, 2026-11-24)가 `selftest.sh` 의 i6 줄만 고쳤다: 그 `ln -s` 에만 `MSYS=winsymlinks:native` 를 주고, 그래도 깨진 링크를 만들지 못하면 이유를 적고 i6 를 SKIP 한다(아래 「root 아님과 `--no-skip`」). 점검기 규칙은 그대로이고, run 명령 안에 설정을 넣는 모양은 점검기의 빈 곳으로만 통과하므로 쓰지 않는다. 실행 45262721122 에서 i6 는 통과했다(위 표) |

단계 구성은 다음과 같다.

| 작업 | 러너 | 단계 (차례대로) |
|---|---|---|
| `gates` | `ubuntu-24.04` | checkout(`persist-credentials: false`), `test "$(id -u)" -ne 0`, WebKitGTK 패키지(`libwebkit2gtk-4.1-dev libgtk-3-dev libayatana-appindicator3-dev librsvg2-dev patchelf`), Temurin 17, pnpm 11.9.0, Node 24.16.0, rustup 1.97.1(rustfmt, clippy), cargo registry 캐시, `bash scripts/gate/selftest.sh --no-skip`, `bash scripts/gate/build.sh`, `bash scripts/gate/test.sh`, `bash scripts/gate/lint.sh`, `bash scripts/gate/integration.sh`, 깨끗한 작업 트리 확인 |
| `desktop` | matrix `macos-15`, `windows-2025` (`fail-fast: false`, 셸 bash) | checkout, pnpm, Node, rustup, cargo registry 캐시, `bash scripts/gate/build.sh --desktop-only`, `bash scripts/gate/test.sh --desktop-only`, `bash scripts/gate/lint.sh --desktop-only`. Java, Gradle, Docker 단계는 없다 |

- **같은 명령:** `gates` 작업의 네 줄은 팩토리 게이트 명령과 글자 그대로 같고 인자가 없다. 게이트 스크립트 밖에서 gradle, pnpm, cargo 를 부르지 않는다. 그러므로 junit-check, cargo-test-check, selftest 의 거짓 통과 방어도 로컬과 같다. `workflow-check.sh` 가 이 네 줄이 단계의 한 줄짜리 run 값으로 있는지(다음 줄에 이어지는 더 깊은 줄 없이), 그리고 `continue-on-error`, `if:`, bash 가 아닌 `shell:`, 단계 밖의 `run:`, 같은 매핑의 같은 키가 없는지 lint 단계에서 확인한다(P1-01).
- **통합 테스트는 Linux 에서만:** `integration.sh` 는 Docker 사전 점검을 한다. macOS 러너에는 Docker 가 없고 Windows 러너는 Windows 컨테이너만 돌린다. 그래서 `integration.sh` 는 `gates` 작업에만 있다. P1-05 까지는 `mariadb:12.3`(Metadata DB), P1-07 부터는 업무 DB 컨테이너(`mariadb:12.3`, `postgres:16-alpine`, Linux 컨테이너)가 이유다. CI 는 이 이미지를 받게 된다.
- **root 아님과 `--no-skip`:** `gates` 작업은 root 가 아닌지 먼저 확인하고 selftest 를 `--no-skip` 으로 돌린다. `desktop` 작업은 `test.sh` 안의 인자 없는 selftest 만 돌리므로, Git Bash 에서 권한 000 시나리오가 SKIP 되어도 막히지 않는다(미검증). P1-07a 부터 깨진 심볼릭 링크 시나리오 i6 도 같다: 링크를 만들지 못하면(`[ -L ]` 가 거짓) `SKIP (i6)` 줄을 찍고 건너뛴 시나리오로 센다. 그래서 Windows 에서는 SKIP 으로 지나갈 수 있고, Linux 의 `gates` 작업(`--no-skip`)에서는 실패한다. macOS 로컬에서는 i6 가 그대로 돈다(SKIP 0. P1-07a 때 279 시나리오, P1-07c 부터 283). 링크를 만들지 못하게 한 임시 사본에서 인자 없이는 SKIP 1 로 exit 0, `--no-skip` 은 exit 1 이었다(2026-11-24, macOS).
- **흔들리던 감독 시험 (P1-07b):** 실행 45262721122 의 `gates` 1회차에서 desktop 감독 시험 `a_symlinked_non_directory_or_open_data_dir_gives_data_dir_unavailable_and_spawns_nothing` 의 `file` 경우가 `DataDirUnavailable` 대신 `PortInUse`(포트 27699)를 받았다. 같은 커밋의 2회차는 성공했다. 감독의 사전 점검은 java, JAR, 포트, 데이터 디렉터리, 마스터 키 차례다(`supervisor.rs` 의 `preflight`). 그 시험은 `free_port()` 가 실제 포트 확인(`launch::port_is_free`)으로 고른 포트를 감독에게 주었고, 감독도 같은 실제 확인을 했다. 그 사이에 무엇이 27699 를 잡았는지는 로그로 알 수 없다. `free_port()` 의 범위(20000-31999)는 Linux 의 기본 임시 포트 범위(32768-60999) 밖이지만 러너의 범위는 로그에 찍지 않았고, 다른 프로세스가 잡았을 수도 있다. 고친 것: 포트가 주제가 아닌 감독 시험은 포트 확인으로 `always_free` 를 넣는다. 감독에서 `PortInUse` 는 그 확인이 거짓일 때만 생기므로, 이 시험들은 포트 경쟁으로 주제와 다른 실패를 낼 수 없다. 실제 확인은 포트가 주제인 두 시험(`a_bound_port_gives_port_in_use_without_spawning`, `a_wildcard_listener_gives_port_in_use_without_spawning`)만 거치고, 그 둘은 자기가 잡은 리스너의 포트를 쓴다. `free_port()` 는 가짜 자식과 readiness 확인이 쓸, 아무도 듣지 않는 포트 번호를 고를 뿐이다. 제품 코드는 바꾸지 않았다. 남은 같은 종류의 노출: `launch.rs` 에서 임시 포트를 잡았다 놓은 바로 뒤 그 포트가 비었다고 단언하는 시험 셋, `port_is_free_sees_loopback_and_wildcard_listeners`(:674), `a_free_port_is_free_when_the_connect_times_out_or_is_refused`(:733), `a_port_with_only_a_server_side_time_wait_is_free`(:760)는 그 사이에 다른 시험 스레드의 나가는 연결이나 포트 0 바인딩이 그 포트를 받으면 실패할 수 있다(드물다. P1-07b 는 `tests.rs` 만 바꿨다. P1-07b 리뷰 R2, [BACKLOG.md](BACKLOG.md) CI-4).
- **캐시:** 의존성 캐시뿐이고 빌드 산출물은 없다. Gradle(`setup-java` 의 `cache: gradle`), pnpm store(`setup-node` 의 `cache: pnpm`, `cache-dependency-path: desktop/pnpm-lock.yaml`), `~/.cargo/registry/index`, `~/.cargo/registry/cache`, `~/.cargo/git/db`(키: `runner.os`, `1.97.1`, `Cargo.lock` 해시). `target`, `node_modules`, `dist`, `build`, `test-results` 는 캐시하지 않으므로 매 실행이 새 빌드다. 다만 `cache: gradle` 은 `~/.gradle/caches` 와 `~/.gradle/wrapper` 를 담고, 그 안에는 Gradle 이 만든 데이터(transforms, 컴파일된 빌드 스크립트)도 있다. 복원한 캐시는 검증하지 않는다(Gradle 의존성 검증이 없다, [BACKLOG.md](BACKLOG.md) CI-2).
- **트리거와 권한:** main 의 push·pull_request 와 수동 실행(`workflow_dispatch`). 최상위 권한 `contents: read` 하나, 비밀 값 없음([SECURITY.md](SECURITY.md)).
- **첫 실행(2026-11-23)에서 확인한 것:** 세 러너 레이블, action 입력 이름, Linux WebKitGTK 빌드, ubuntu 의 awk(mawk)에서 새 awk 코드(gates 의 selftest). **실행 45262721122 에서 확인한 것:** Windows 의 `build.sh --desktop-only`, i6 의 네이티브 링크와 junit-check 의 `[INVALID]` 거부(P1-07a), d11 을 뺀 Windows 의 selftest 시나리오(SKIP 인 것은 빼고). **실행 45291231932 에서 확인한 것:** Windows 의 selftest 전체(d11 의 DLL 복사, SKIP 은 i1·c-i4 둘), vitest 와 그 junit-check, `cargo test --locked`(lib 시험 41 건 통과). **실행 45341111870 에서 확인한 것:** Linux CI 의 통합 시험이 Ryuk 없이 돌고 세션 검사가 통과한다. **실행 46079919055 에서 확인한 것:** Windows 의 `cargo-test-check.sh` 판정(`lib=41` OK, P1-07c 의 수정)과 Windows 의 `lint.sh --desktop-only`(첫 실행, PASS). 세 작업이 모두 성공했다. **아직 모르는 것:** Windows 의 runtime(Gradle) 단계는 CI 에서 돌지 않는다(PLAT-1). 41 건에 `#[cfg(windows)]` 시험이 들었는지는 이름별로 확인하지 않았다.

## 테스트 수

각 태스크의 마지막 게이트 실행에서 센 값이다. 모두 통과, 건너뜀 0. 같은 수가 [CHANGELOG.md](../CHANGELOG.md)에 있다.

| 태스크 | 커밋 | runtime 단위 | 통합 | vitest | cargo test |
|---|---|---|---|---|---|
| P0-A | ee00165 | 107 (adapter-web 29, app 63, application 4, domain 11) | 게이트 없음 | — | — |
| P0-B | f913239 | 234 | 21 | — | — |
| P0-C | f84c628 | 300 | 23 | 30 | 30 |
| 문서 기준선 | 51141df | 코드 변경 없음 | 코드 변경 없음 | 코드 변경 없음 | 코드 변경 없음 |
| P0-D | d0b0f0f | 300 | 23 | 30 | 32 |
| P1-01 | 99040c0 | 300 | 23 | 30 | 32 |
| P1-02 | 9fc70db (2026-11-22) | 300 | 23 | 30 | 38 |
| P1-03 | 2698115 (2026-11-22) | 703 | 24 | 42 | 50 |
| P1-04 | 037385b (2026-11-23) | 868 | 26 | 43 | 68 |
| P1-05 | 6ceef51 (2026-11-23) | 871 | 28 | 43 | 71 |
| P1-06 | 39c90e1 (2026-11-23) | 894 | 33 | 44 | 79 |
| P1-07 | bb0cd8c (2026-11-23) | 1093 | 52 | 44 | 79 |
| P1-08a | 5bd3315 (2026-11-24) | 1146 | 54 | 44 | 79 |
| P1-07c | e842b66 (2026-11-28) | 1146 | 54 | 44 | 79 |
| P1-08b | 커밋 전 | 1537 | 58 | 44 | 79 |

- P0-D 의 수는 macOS 로컬의 게이트 실행에서 센 값이다. cargo test 의 새 테스트 2건은 모든 플랫폼에서 돈다. `#[cfg(windows)]` 테스트 1건은 macOS 에서 컴파일되지 않아 32 에 들어 있지 않고 미검증이다. `selftest.sh` 는 93 시나리오(P0-D 전 35, 새로 58)를 SKIP 0 으로 통과한다. CI 의 수는 없다(미실행).
- P1-01 의 수도 macOS 로컬의 게이트 실행에서 센 값이다. 게이트 스크립트, 문서와 주석만 바꿨으므로 runtime·통합·vitest·cargo test 수는 P0-D 와 같다. `selftest.sh` 는 227 시나리오(P0-D 의 93, 새로 134)를 SKIP 0 으로 통과한다. CI 의 수는 없다(미실행).
- P1-02 의 수도 macOS 로컬의 게이트 실행에서 센 값이다. cargo test 는 `launch.rs` 의 새 테스트 6건((a)-(f))을 더해 38 이다. (a), (b), (f) 는 `#[cfg(not(windows))]` 이고, 6건 모두 Linux 와 Windows 에서는 실행하지 않았다(CI-1, PLAT-1). runtime·통합·vitest 코드는 바꾸지 않았다. `selftest.sh` 는 279 시나리오(P1-01 의 227, 새로 52)를 SKIP 0 으로 통과한다. CI 의 수는 없다(미실행).
- P1-03 의 수도 macOS 로컬의 게이트 실행에서 센 값이다. runtime 단위는 관리 보안 체인(토큰, 루프백, Host, CORS, 경로, actuator), 토큰 출처, 기동 거부, 누출, ArchUnit R9 시험을 더해 703(리뷰 3회차 후속까지), 통합은 토큰 없는 JAR 이 0 이 아닌 코드로 끝나고 포트를 열지 않는 시험을 더해 24 다. vitest 는 Bearer 헤더, 토큰이 없을 때 요청하지 않음, 401·403 문장, 토큰 훅(한 번, 웹 저장소에 쓰지 않음) 시험을 더해 42, cargo test 는 토큰 형식·가림, 자식 환경과 `java -version` 환경, 두 비밀 값의 출력 가림, 커맨드·capability 일치 시험을 더해 50 이다. 감독 시험의 `free_port()` 는 OS 임시 포트 범위 밖(20000-31999)에서 테스트마다 다른 포트를 고른다(P1-02 리뷰 R4 의 포트 경쟁). 게이트 스크립트는 바꾸지 않았고 `selftest.sh` 는 279 시나리오다. CI 의 수는 없다(미실행).
- P1-03 리뷰 1회차 후속(2회차)의 runtime 단위 25건(603 에서 628): `server.tomcat.remoteip.*` 기동 거부(속성 넷, server 프로파일의 allow-remote=false, allow-remote=true 면 허용), Tomcat 파이프라인 검사(engine·host·context 에 넣은 valve 의 거부와 allow-remote=true 의 허용, 시작하지 않은 컨테이너 트리의 단위 시험, 환경변수 형태와 빈 값), desktop 파이프라인에 RemoteIpValve 가 없고 `X-Forwarded-For` 가 판정을 바꾸지 않음, actuator 기본 경로·관리 포트·서블릿 경로의 기동 거부와 기본값 허용, 매핑 패턴의 템플릿 변수 치환. 새 거부 시험 13건은 1회차의 `AdminAccessConfiguration` 으로 되돌려 실행하면 모두 실패하는 것을 확인했다. vitest 는 기존 시험에 `credentials: "omit"` 확인을 더해 수가 같다(42).
- P1-03 리뷰 2회차 후속(3회차)의 runtime 단위 59건(628 에서 687): 기동 거부 시험 27건(`spring.security.filter.dispatcher-types` 넷과 환경변수 형태, 기본값을 다 적으면 허용, `management.endpoints.web.path-mapping.*` 셋과 환경변수 형태, health 추가 경로 셋과 환경변수 형태, false 면 허용, 접근 로그 패턴의 `Authorization` 셋, 없는 패턴은 허용, `spring.mvc.log-request-details`, 보안 필터 등록을 끈 경우의 필터 매핑 거부, 시험용 `WebSecurityCustomizer` 가 관리 경로를 체인에서 뺐을 때와 시험용 필터가 열린 health 경로에 env 모양 본문을 답할 때 자기 점검이 런타임을 멈추고 포트가 닫히며 readiness 가 ACCEPTING_TRAFFIC 이 되지 않는 것, 정상 기동과 `localhost` 가 없는 `allowed-hosts` 의 server 프로파일에서 자기 점검이 여섯 경로를 확인하는 것. 대부분 두 프로파일), 자기 점검 단위 24건(가짜 서버의 401·403·200·404·깨진 응답·시간 초과·닫힌 포트, health 문서 판정, chunked 본문), 필터 매핑 검사 단위 8건. 새 기동 거부·자기 점검 시험 19건은 바꾸기 전의 코드에서 실패하는 것을 먼저 확인했고, 새 클래스를 쓰는 시험은 검사를 끈 변이(자기 점검이 늘 통과, 필터 매핑 검사가 늘 빈 목록)에서 29건이 실패하는 것을 확인했다. 시험용 `ErrorProbeTestConfiguration` 의 예외 필터는 보안 필터 뒤로 옮겼다(필터 매핑 검사가 앞의 확인되지 않은 필터를 거부한다. 단언은 그대로다).
- P1-03 리뷰 3회차 후속(4회차)의 runtime 단위 16건(687 에서 703): 자기 점검이 응답 본문을 JSON 으로 읽는지(들여쓴 401·403·404 본문 1건, `error.code` 밖의 같은 글자는 체인의 응답이 아님 6건), 답하지 않는 서버를 시간 초과로 구별하는지 1건, 기동 시험 5건(멈춘 health 기여자: 이유가 정리 전에 ERROR 로그에 남고 시간 초과를 따로 말하며 정해진 시간 안에 실패, `spring.jackson.serialization.indent-output=true` 로 두 프로파일 기동, 일회용 키 저장소의 내장 TLS 를 두 프로파일 모두 포트를 열기 전에 거부하고 `server.ssl.enabled=false` 면 시작, Boot 의 `Ssl.isEnabled` 와 같은 조건), 강제 종료 예약 2건(지연 뒤 종료 코드 1, 지연의 범위), 필터 매핑 검사 1건(DelegatingFilterProxy 가 아닌 `springSecurityFilterChain`). 수정을 되돌린 변형으로 새 시험이 실패하는지 확인했다(개발 보고의 변형 실행).
- P1-03 의 수동 확인(AC16, macOS): 앱(`pnpm --dir desktop tauri dev`)의 런타임 패널에 런타임 정보가 보이는지, `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:18580/admin/api/v1/runtime` 이 401 이고 `Host: evil.example` 과 토큰을 함께 보내면 403 인지, `ps -ww -o args= -p <런타임 pid>` 에 64 자 16진수 토큰이 없는지 사람이 확인한다. Windows·Linux 의 같은 확인은 미검증이다(PLAT-1).

- P1-04 의 수도 macOS 로컬의 게이트 실행에서 센 값이다. runtime 단위 868 은 모듈별로 adapter-crypto 77(새 모듈), adapter-metadata 18, adapter-web 249, app 481, application 32, domain 11 이다. app 의 새 시험은 키 출처(`MasterKeySourceTest`), 두 프로파일의 기동 거부(`MasterKeyStartupTest`), 누출(`MasterKeyLeakTest`), ArchUnit R10 과 자체 검증, 중단 알림의 ASCII 표식이다. 통합 26 은 `BootJarIntegrationTest` 의 키 없는 JAR 과 argv 의 키 거부 2건을 더한 수다. vitest 43 은 `master_key_unavailable` 실패 화면 1건을 더한 수다. cargo test 68 은 `master_key.rs` 15건(그중 unix 전용 6건), `launch.rs` 1건, 감독 시험 2건(첫 시작이 키 파일을 한 번 만들고 재시작이 다시 쓴다, 형식이 틀린 키 파일은 자식을 띄우지 않는다)을 더한 수다. 실제 앱 데이터 디렉터리는 쓰지 않는다(모든 시험이 임시 디렉터리의 키 경로를 준다). 게이트 스크립트는 바꾸지 않았고 `selftest.sh` 는 279 시나리오다. CI 의 수는 없다(미실행).
- P1-04 의 수동 확인(AC28, macOS, Queen 이 한다. 대화상자는 없다): 첫 실행 전에 `~/Library/Application Support/com.queryhub.desktop/secrets/master.key` 가 없다. 첫 실행 뒤 런타임이 running 이고 파일이 있으며, 디렉터리는 0700, 파일은 0600 이다(`stat -f '%Sp %i %m'`). 두 번째 실행 뒤 inode 와 수정 시각이 같다(한 번 만들고 다시 쓴다). 런타임의 argv 에 키가 없다(`ps -o args= -p <pid>`).
- P1-05 의 수도 macOS 로컬의 게이트 실행에서 센 값이고, 모든 시험이 Java 17(Temurin 17.0.19)에서 돌았다([ADR-025](ADR/ADR-025-java-17-baseline.md)). runtime 단위 871 은 모듈별로 adapter-crypto 77, adapter-metadata 18, adapter-web 249, app 484, application 32, domain 11 이다. app 의 새 시험 3건은 `JavaBaselineTest`(단위 테스트 JVM 이 17, 모듈마다 main 클래스의 클래스 파일 주 버전 61, 클래스 파일 머리 읽기의 음성 시험)다. 통합 28 은 `BootJarClassVersionIntegrationTest` 2건(실행 JAR 안의 모든 클래스가 61 이하이고 `com/queryhub` 클래스는 61, 검사기의 음성 시험)을 더한 수이고, `BootJarIntegrationTest` 의 정상 기동 시험은 통합 테스트 JVM 이 17 이고 자식의 기동 줄에 `using Java 17.` 이 있는지도 본다. cargo test 71 은 `java.rs` 의 경계 시험 2건과 감독 시험 1건(가짜 java 17.0.19 가 버전 확인을 통과하고 런타임을 띄운다)을 더한 수다. 감독 시험 (9) 의 거부 시험은 이제 16.0.2 를 쓴다. vitest 는 바뀌지 않았다(43). 게이트 스크립트는 바꾸지 않았고 `selftest.sh` 는 279 시나리오다. 더 높은 Java 버전에서는 이 변경 뒤에 다시 돌리지 않았다. CI 의 수는 없다(미실행).
- P1-06 의 수도 macOS 로컬(arm64)의 게이트 실행에서 센 값이다. 마지막 실행은 리뷰 1회차 후속(2회차)의 최종 트리에서 `build.sh`, `test.sh`, `integration.sh`, `lint.sh` 를 한 번씩 돌렸고 모두 `GATE PASS` 였다. 아래 2회차 항목이 1회차 수(runtime 단위 869, 통합 32)에서 늘어난 것을 말한다. 모든 시험이 Java 17(Temurin 17.0.19)에서 돌았다. runtime 단위 869 는 모듈별로 adapter-crypto 77, adapter-metadata 94, adapter-web 249, app 406, application 32, domain 11 이다(P1-05 의 871 에서 2 줄었다). adapter-metadata 94(18 에서)는 새 저장소 시험 `StoreRulesTest` 48(설정 값 검사, 네트워크 파일 시스템 분류기, 값을 넣은 소유자·권한 판정, 네이티브 실패 분류기), `StoreBootstrapTest` 17(새 저장소의 0700/0600, 재시작 재사용, 잠금, 부트스트랩 연결의 PRAGMA, `transaction_mode=IMMEDIATE`, AC8 의 거부 12 가지: 거부 뒤 있던 파일의 내용·권한·링크 대상이 그대로이고 DB 파일이 생기지 않으며 잠금이 풀린다. 0500 쓰기 불가 시험은 root 로 돌면 건너뛴다), `SqliteAppSettingRepositoryTest` 9(JVM 과 `Clock` 을 Asia/Seoul 에 둔 실제 SQLite 에서 `'k'`·`'k '`·`'K'` 구분, 빈 값, 보충 문자를 담은 100 코드 포인트 키와 101 거부, `created_at` 유지, UTC 문자열, 8 스레드 × 50 쓰기, 1 초 잠금 대기와 5 초 넘는 잠금의 `DataAccessException`), `JdbcAppSettingRepositoryTest` 14, `MigrationScriptConventionTest` 6(모든 `CREATE TABLE` 이 STRICT, MariaDB 전용 문법 없음, 검사기 자체 시험)이다. app 406(484 에서)은 MariaDB 변수 검사(`MetadataDatabasePropertiesTest`)와 Metadata 비밀 값 거부 시험을 지우고 `MetadataStorePropertiesTest` 3, `MetadataStartupFailureTest` 16(데이터 디렉터리 없음·빈 값·상대 경로·`?` 를 두 프로파일과 지연 초기화에서 포트를 열기 전에 거부, 같은 데이터 디렉터리의 두 번째 런타임 거부와 닫은 뒤 재시작, `data-source-properties` 의 `journal_mode=DELETE`·`synchronous=OFF`·`busy_timeout=0` 거부, `connection-init-sql` 로 바꾼 PRAGMA 를 Flyway 전 풀 연결에서 거부(Flyway 켬·끔), V1 체크섬이 다른 저장소의 Flyway validate 거부), `MetadataFlywayConnectionTest` 6(다섯 가지 출처의 `spring.flyway.url` 이 다른 SQLite 파일을 가리켜도 검사한 저장소에 마이그레이션하고 그 파일을 만들지 않는다), ArchUnit R6 의 `org.sqlite..` 자체 검증을 더한 수다. P1-03·P1-04 의 시험(`AdminSecurityStartupTest`, `AdminTokenSourceTest`, `MasterKeySourceTest`, `MasterKeyStartupTest`, `AdminTokenLeakTest`, `MasterKeyLeakTest`)은 단언을 바꾸지 않고 통과했다.
- P1-06 리뷰 1회차 후속(2회차)의 runtime 단위 25건(869 에서 894)과 통합 1건(32 에서 33):
  - R1(거부한 저장소를 바꾸지 않는다): `StoreBootstrapTest` 8건(17 에서 25). 살아 있는 WAL 이 있는 손상 저장소의 거부(`-shm` 있음·없음 2건: `queryhub.db` 크기·SHA-256 과 `-wal` 의 SHA-256 이 그대로이고 `-wal` 이 남는다), `-wal` 은 있고 `-shm` 은 없는 건강한 저장소가 열려 WAL 에만 있던 행이 보이고 `-shm` 이 0600 인 것, AC8 표의 새 거부 셋(되돌리지 않은 롤백 저널, 빈 DB 와 데이터가 든 `-wal`, DB 없이 데이터가 든 `-wal`. 모두 있던 파일이 그대로이고 DB 파일이 생기지 않는다). 통합 `MetadataStartupFailureIntegrationTest` 에 살아 있는 WAL 손상 저장소 1건(5 에서 6, 지연·비지연, DB 와 `-wal` 이 그대로).
  - R2(같은 JVM 의 거부가 OS 잠금을 떨어뜨리지 않는다): 위 8건 가운데 2건(다른 경로 표기로 연 두 번째 시도, 잠금을 두 번 닫아도 뒤 잠금이 남는다)과 기존 두 번째 열기 시험에 자식 프로세스 확인을 더했다. 자식 JVM(`LockProbe`)이 거부 뒤에도 `queryhub.lock` 을 잡을 수 없어야 한다. `FileLock.isValid` 는 JVM 안의 표만 보므로 이것을 볼 수 없다.
  - 새 거부 시험 8건(위의 R1·R2 시험, 건강한 저장소 1건은 빼고)은 고치기 전의 1회차 코드에서 먼저 돌려 모두 실패하는 것을 확인했다(25건 중 8건 실패: DB 크기 106496 이 110592 로 바뀜, 거부 없음 3건, 다른 프로세스가 잠금을 잡음 3건).
  - R3(풀 고정): `MetadataPoolConnectionCheckTest` 3건(같은 PRAGMA 를 단 URL 로 다른 SQLite 파일을 연 풀과 메모리 풀의 거부, 상위 디렉터리 링크로 쓴 같은 파일은 허용)과 `MetadataStartupFailureTest` 3건(16 에서 19: `spring.datasource.hikari.jdbc-url` 로 다른 파일을 가리켜도 풀은 검사한 파일을 열고 그 파일은 생기지 않는다, `spring.flyway.enabled=false` 에서 SQLite 가 아닌 저장소를 지연·비지연 모두 포트 전에 거부). `PRAGMA database_list` 확인을 끈 변이에서 다른 파일 시험과 메모리 시험이 실패하는 것을 확인했다.
  - R4(UNC): `StoreRulesTest` 11건(48 에서 59). UNC 뿌리 4가지는 네트워크 메시지로 거부, 드라이브 문자·unix 뿌리 6가지는 받는다, 뿌리 없음과 unix 의 `//` 는 로컬. 순수 분류기만 시험한다(Windows 에서는 실행하지 않았다, PLAT-1).
- P1-06 의 통합 32(28 에서)는 `MetadataStartupIntegrationTest` 10(저장소 파일이 소유자 전용, 4 개 풀 연결의 PRAGMA, desktop 컨텍스트가 쓴 값을 같은 저장소의 server 프로파일이 읽고 같은 inode·V1 한 줄, Flyway 고정), `MetadataStartupFailureIntegrationTest` 5(심볼릭 링크·0750 데이터 디렉터리, SQLite 가 아닌 파일, 손상된 파일, 0755 네이티브 디렉터리가 지연·비지연 모두 포트를 열기 전에 멈추고 파일과 권한이 그대로이며 출력에 토큰·키가 없다), `AppSettingRepositoryIntegrationTest` 5, `BootJarIntegrationTest` 8, `BootJarClassVersionIntegrationTest` 2, `DesktopParentWatchIntegrationTest` 2 다. `MetadataSchemaIntegrationTest`(MariaDB 전용)는 지웠다. `BootJarIntegrationTest` 는 실행 JAR 자식 프로세스로 다음을 본다: `-Djava.io.tmpdir=<빈 디렉터리>` 와 `QUERYHUB_DATA_DIR` 로 띄우면 health 가 UP 이고 `<data-dir>/native`(0700)에 `sqlite-…-libsqlitejdbc.dylib` 와 `.lck` 가 있고 tmpdir 에는 없다. `QUERYHUB_SQLITE_NATIVE_DIR` 을 주면 그곳에 풀리고 `<data-dir>/native` 는 생기지 않는다. 재시작은 같은 inode 를 쓰고 마이그레이션하지 않는다. `--spring.config.additional-location` 의 설정 파일만으로 server 프로파일이 healthy 가 된다. 데이터 디렉터리가 없으면 종료 코드 1 이고 설정 이름을 말한다. 기동 줄은 `using Java 17 with` 와 `using Java 17.0.x with` 를 모두 받는다(P1-05 리뷰 R2). 모든 자식 출력에 관리자 토큰과 마스터 키가 없다. 한계: 설정을 쓰는 API 가 아직 없어서, 자식 프로세스의 재시작 시험은 두 실행 사이에 시험이 직접 `app_setting` 행을 넣고 두 번째 실행이 그것을 지켰는지 본다(「첫 실행이 쓰고 둘째가 읽는다」는 위 in-process 시험이 본다). 네이티브 위치는 새 JVM 에서만 확인할 수 있어 단위·통합 시험 JVM 은 네이티브를 기본 위치에 먼저 불러 둔다.
- P1-06 의 vitest 44(43 에서)는 `data_dir_unavailable` 실패 화면 1건을 더한 수다. cargo test 79(71 에서)는 Metadata 설정 시험 3건을 지우고 11건을 더했다: `data_dir.rs` 7(없으면 0700 으로 만든다, 상대 경로 거부, 있는 디렉터리 재사용, 심볼릭 링크·파일·그룹·기타 비트(0755/0750/0701/0770/0707) 거부와 권한 그대로, 소유자 규칙은 공용 `private_dir` 규칙), `launch.rs` 1(자식 환경의 `QUERYHUB_DATA_DIR` 이 준비한 경로이고 셸의 `QUERYHUB_DATA_DIR`·`QUERYHUB_SQLITE_NATIVE_DIR`·예전 Metadata 변수 다섯 개는 넘어가지 않으며 `QUERYHUB_*` 는 정확히 넷. AC21 의 grep `git grep -n -E 'metadata_settings_missing|MetadataSettings|QUERYHUB_METADATA_DB' -- desktop` 은 비어 있다. 예외(P1-06 리뷰 R7): AC19 를 시험하려고 예전 변수 이름이 시험 코드에 남아 있지만 `concat!("QUERYHUB_", "METADATA_DB_")` 로 만들어 이 grep 에 걸리지 않는다. 자리는 `desktop/src-tauri/src/runtime/launch.rs` 의 `RETIRED_METADATA_PREFIX`·`QUERYHUB_METADATA_DB_PASSWORD` 줄과 `tests.rs` 의 `RETIRED_METADATA_PREFIX` 다. 나중의 grep 감사는 `concat!` 도 찾아야 한다), 감독 시험 3(허용 목록 변수만 있는 셸 환경에서 런타임이 뜨고 데이터 디렉터리가 0700 으로 생기며 재시작이 같은 inode 를 쓴다, 심볼릭 링크·파일·0755·0750 데이터 디렉터리는 `data_dir_unavailable` 이고 아무것도 띄우지 않으며 키 파일도 만들지 않는다, 가림 목록이 정확히 토큰과 키). `master_key.rs` 의 시험 15건은 6ceef51 과 같은 코드로 통과한다(규칙은 `private_dir.rs` 로 옮겼다). 게이트 스크립트 `junit-check.sh`, `cargo-test-check.sh`, `selftest.sh`, `lib.sh` 는 바꾸지 않았고(`integration.sh` 는 주석 줄만) `selftest.sh` 는 279 시나리오를 SKIP 0 으로 통과한다. CI 의 수는 없다(미실행).
- P1-06 의 수동 확인(AC33, macOS arm64, Queen, 2026-11-23): `QUERYHUB_*` 변수 없이(`env -i` 에 `HOME`, `USER`, `LANG` 과 node·pnpm·cargo 만 더한 `PATH`) MariaDB 와 Docker 없이 개발 모드 앱을 시작했다. 첫 실행 뒤 `~/Library/Application Support/com.queryhub.desktop/data` 가 `drwx------`, `queryhub.db` 가 `-rw-------` 이고(`-wal`, `queryhub.lock` 은 0600, `native/` 는 0700) 런타임이 running, health 가 UP 이었다. 앱을 끝내고 다시 시작하자 같은 `queryhub.db`(같은 inode)를 다시 썼고 running 이었다. 런타임의 argv 와 개발 로그에 16진수 64 자 문자열이 없었고 MariaDB·Metadata 변수 이야기도 없었다. 런타임은 `PATH` 의 `/usr/bin/java`(macOS 스텁, 설치된 유일한 JDK 인 Temurin 17.0.19 로 넘겼다)로 떴다. Linux·Windows 의 같은 확인은 미검증이다(PLAT-1).
- P1-07 의 수는 macOS arm64 로컬의 게이트 실행(run D 의 최종 트리, Java 17 toolchain)에서 센 값이다. runtime 단위 1093 은 모듈별로 adapter-crypto 77, adapter-dbprovider 20(새 모듈), adapter-metadata 135, adapter-web 249, app 422, application 35, domain 109, provider-mariadb 20(새 모듈), provider-postgresql 26(새 모듈)이다. P1-06 의 894 에서 199 가 늘었다.
  - run A 23(Metadata 저장소, P1-06 리뷰 N1–N6): adapter-metadata 22(`StoreBootstrapTest` 의 새 저장소 롤백 저널(진짜 저널 머리글, 안내한 대로 옮기면 열린다)과 데이터가 있던 저장소의 안내, 저널 머리글 읽기, 심볼릭 링크 `-journal`, 잠금 채널의 `Error`, 0400 파일 거부, 사라진 DB 를 다시 만들지 않음, `VACUUM INTO` 사본의 WAL 전환, UNC 실제 경로(주입한 뿌리), `StoreRulesTest` 의 소유자 읽기·쓰기 규칙과 `open_mode`), app 1(`open_mode` 거부).
  - run B 125: domain 97(`ConnectionSettingsTest` 88, `ConnectionPasswordTest` 4, `ConnectionTestResultTest` 5), application 3(`TestConnectionUseCaseTest`), adapter-dbprovider 20(`JdbcDatabaseProviderTest` 10, `HikariConnectionPoolsTest` 6, `StandardFailureClassifierTest` 4), app 5(ArchUnit R8·R11 자체 검증 3, R11 운영 검사 2).
  - run C 49: provider-mariadb 20, provider-postgresql 26(정확한 URL, 고정 속성, 허용 목록, 거부되는 옵션 이름 16·22 개, 분류), app 3(`DatabaseProviderConfigurationTest`: DataSource 빈 하나, 기동 때 업무 DB 스레드 없음, 컨텍스트를 닫으면 풀이 닫힌다).
  - run D 2: domain 1(`DATABASE_NOT_FOUND` 메시지가 두 원인을 말한다), app 1(관리 키 거부 메시지의 설정 목록이 `StorePragmas.MANAGED_KEYS` 와 같다. 거부 시험 두 개는 그 목록이 있고 넘긴 값이 없는 것도 확인한다).
- P1-07 의 통합 52(33 에서)는 `MariaDbProviderIntegrationTest` 10 과 `PostgreSqlProviderIntegrationTest` 9 를 더한 수다(공통 기반 `DatabaseProviderContainerTest`). 포트가 127.0.0.1 에만 열린다(`docker inspect` 의 HostIp), 성공과 제품 이름·버전, 틀린 비밀번호의 `AUTHENTICATION_FAILED` 와 결과·풀 예외 사슬·TRACE 로그에 비밀번호 없음, 모르는 DB 의 `DATABASE_NOT_FOUND`(MariaDB 는 root 의 1049 도), 닫힌 포트의 `UNREACHABLE`, 응답 없는 서버의 `TIMEOUT`(드라이버가 소켓을 닫고 시험 스레드가 남지 않는다), 풀의 `SELECT 1` 과 INSERT 거부(25006, 같은 사용자의 일반 연결로는 INSERT 가 된다), `close(id)` 뒤 서버 세션 0, MariaDB 의 LOCAL INFILE 거부, PostgreSQL 의 `.pgpass`·서비스 파일 미사용을 확인한다. `BootJarClassVersionIntegrationTest` 는 새 모듈 JAR 세 개와 두 드라이버 JAR 도 요구한다. vitest 44 와 cargo test 79 는 그대로다(desktop 은 바뀌지 않았다).
- P1-07 의 통합 시험 이미지는 로컬의 `mariadb:12.3`(MariaDB 12.3.3), `postgres:16-alpine`(PostgreSQL 16.15), `testcontainers/ryuk:0.14.0` 이고 받은 것은 없다. 응답 없는 서버의 `TIMEOUT` 은 MariaDB 가 약 2.0 초, PostgreSQL 이 2.0 초 또는 4.0 초였다(run D 의 게이트에서 4.0 초, 원인 미확인, [BACKLOG.md](BACKLOG.md) P107-9). 메모리는 [DATABASE_SUPPORT.md](DATABASE_SUPPORT.md)에 있다.
- **업무 DB 시험의 규칙 (P1-07):** 거부·부정 시험(허용 목록 밖 옵션, 닫힌 포트, 위조한 실패)은 **닫힌 로컬 포트**만 쓰고, 3306·5432 같은 잘 알려진 서비스 포트를 쓰지 않는다. P1-07 개발 중 허용 목록을 일부러 넓힌 확인 실행에서 거부 시험 하나가 127.0.0.1:3306 에서 돌던 실제 로컬 DB 서비스(QueryHub 와 상관없는 것)에 닿아 「access denied」를 받았다. 버려도 되는 비밀번호였고, 그 뒤 거부 시험을 닫힌 포트로 바꿔 허용 목록이 깨져도 살아 있는 서비스에 닿지 않게 했다. 시험의 비밀번호는 실행마다 새 UUID 다. 컨테이너 포트는 127.0.0.1 의 무작위 포트에만 묶는다.
- P1-07 의 거짓 통과 확인: run A, B, C 의 개발자가 새 방어를 하나씩 끄거나 되돌린 트리에서 대상 시험이 의도한 이유로 실패하는 것을 보고 파일을 SHA-256 으로 되돌렸다(허용 목록 넓히기, `allowLocalInfile=true`, `readOnlyPropagatesToServer=false`, `readOnlyMode=transaction`, 기본 포트 바인딩, DataSource 빈 하나 더하기, 마감 없애기 등).
- P1-08a 의 합계는 테스터가 2026-11-24 macOS arm64 에서 돌린 게이트 스크립트 네 개(`build.sh`, `test.sh`, `lint.sh`, `integration.sh`, 모두 exit 0)에서 센 값이다: runtime 단위 1146(P1-07 의 1093 에서 +53, 모두 실행, 건너뜀 0), 통합 54(52 에서 +2), vitest 44, cargo test 79, `selftest.sh` 279 시나리오. 개발 중의 대상 실행(macOS arm64, `--offline`, run A1)에서 센 모듈 수는 adapter-dbprovider 35(P1-07 의 20 에서), provider-mariadb 38(20 에서), provider-postgresql 46(26 에서. `PostgreSqlClientCertificateTest` 2, `PostgreSqlJdbcProviderTest` 44)이고 모두 통과, 건너뜀 0 이었다. 통합은 `MariaDbProviderIntegrationTest` 11(10 에서)과 `PostgreSqlProviderIntegrationTest` 10(9 에서)이고, 늘어난 하나는 둘 다 공통 기반의 세션 검사 `everyContainerOfTheSessionPublishesOnLoopbackOnlyAndRyukIsOff` 다. 다른 모듈과 desktop 의 시험은 바꾸지 않았다.
  - R2(옵션 값): `ConnectionPropertiesTest`(새 파일: 허용 값은 그대로 드라이버에 가고, 값은 대소문자까지 정확히 같아야 하며 거부는 옵션 이름만 말한다, 값 집합이 없거나 빈 허용 옵션은 `IllegalStateException`), `JdbcDatabaseProviderTest`(`sslmode=requir` 는 `testConnection` 과 `pools.open` 모두 드라이버를 부르기 전에 거부되고 값이 결과와 로그에 없다, 거부한 값이 메시지·결과·로그에 없다), 두 Provider 시험(허용 값은 모두 받고, PostgreSQL 은 `requir`·`REQUIRE`·`Prefer`·`Disable`·`VERIFY-FULL`·`verify_full`·`require `·빈 값, MariaDB 는 `allow`·`REQUIRED`·`VERIFY_IDENTITY`·`0`·`true`·`Trust`·`DISABLED`·`false`·`1`·`VERIFY_CA`·`Disable`·`verify_full`·`verify-full `·빈 값을 옵션 이름으로만 거부한다).
  - R1(클라이언트 인증서): `PostgreSqlJdbcProviderTest`(고정 속성에 `sslcert`·`sslkey` 가 빈 값이고 `sslcert`·`SSLCERT`·`sslkey`·`SslKey`·`sslrootcert` 는 이름으로 거부된다)와 `PostgreSqlClientCertificateTest` 2(위 「integration.sh」).
  - 거짓 통과 확인(run A1): `sslcert`·`sslkey` 를 뺀 임시 사본에서 「인증서를 내지 않는다」 시험이 별칭 `user` 로 실패했고, Ryuk 설정을 뺀 임시 사본에서 세션 검사가 Ryuk 컨테이너로 실패했다. 두 파일은 바이트 그대로 되돌렸다.
- P1-08b(커밋 전)의 합계는 개발 run T6 이 2026-11-28 macOS arm64 에서 마지막 트리에 돌린 게이트 스크립트 네 개(`build.sh`, `test.sh`, `lint.sh`, `integration.sh`, 모두 exit 0)에서 센 값이다: runtime 단위 1537(P1-07c 의 1146 에서 +391, 모두 실행, 건너뜀 0), 통합 58(P1-07c 의 54 에서 +4, 9 개 클래스), vitest 44, cargo test 79, `selftest.sh` 283 시나리오(PASS 283). runtime 단위의 모듈 수는 adapter-crypto 90, adapter-dbprovider 56, adapter-metadata 216, adapter-web 249, app 449, application 170, domain 217, provider-mariadb 41, provider-postgresql 49 다. 결정은 [ADR-028](ADR/ADR-028-connection-storage.md).
  - domain: `ConnectionNameTest`(NFC, 1–100 코드 포인트, 제어·서식 문자, 짝 없는 서로게이트, NBSP 같은 앞뒤 공백의 거부, `Locale.ROOT` 키), `TlsModeOrderTest`, `StoredConnectionTest`(비밀번호·암호문 성분이 없고 `toString` 이 옵션 값을 가린다), `ConnectionCatalogExceptionTest`(종류마다 고정 메시지와 임시 ErrorCode, 원인 없음), `ConnectionPasswordTest`·`ConnectionSettingsTest` 의 서로게이트 시험.
  - application·adapter-crypto: `ConnectionCatalogTest`(입력 검증은 저장소·암호 호출 0 번, 다시 읽기의 `STORED_CONNECTION_INVALID`, 이유와 저장소 종류의 매핑, 풀 닫기는 쓰기 성공 뒤에만), `PasswordRebindPolicyTest`(모든 행에서 KEEP 은 레코드 id 가 같을 때뿐), `ConnectionSecretContextsTest`(AAD known-answer 둘), `AesGcmSecretCipherTest` 의 char[] 경로와 `INVALID_PLAINTEXT`.
  - adapter-dbprovider·Provider: `tlsModeOrder()` 의 생성자 검사, 두 드라이버의 기본값 고정(pgjdbc `SslMode.of`, Connector/J `Configuration.parse`).
  - adapter-metadata: `SqliteConnectionRepositoryTest`(CRUD, CHECK, 이름 키, 버전, 캐스케이드, 잠금 중 읽기 0 ms 와 insert·update 의 BUSY 약 5.2–5.3 초, `setReadOnly(true)` 의 `SQLException`), `SqliteTransactionBoundaryTest`(BEGIN 실패 뒤 보통 Spring 관리자에서 자동 커밋 꺼짐이 남는 드라이버 동작의 기록과 BEGIN 을 지키는 관리자의 원자성), `MigrationScriptConventionTest`(V2 의 시각 GLOB 가 V1 과 같다).
  - app: `ConnectionCatalogConfigurationTest`(트랜잭션 관리자 하나와 그 DataSource 가 지키는 `InfrastructureProxy`, 저장소 없는 문맥은 빈이 없다, 직접 SQL 로 묶인 필드를 바꾸면 복호화 실패, 업무 DB 시험 중 Metadata 풀의 활성 연결 0, 카탈로그 WARNING 이 JUL 다리로 Logback WARN 한 줄), `StoredPasswordKeyReportTest`(INFO·WARN 줄, 실패해도 기동한다).
  - 통합: `MetadataV2UpgradeIntegrationTest` 2(V1 만 있는 저장소에 V2 만 적용되고 행이 그대로이며 다시 시작하면 아무것도 적용하지 않는다), `DatabaseProviderContainerTest` 의 연결 저장 순서 1 건씩(MariaDB 12, PostgreSQL 11): 저장, 시험, 같은 세기로 다시 암호화, 약한 TLS 는 `PASSWORD_REQUIRED`. MariaDB 의 기본값 `disable` 이 가장 약하므로 약하게 하는 단계는 먼저 한 단계 강하게 했다가 기본값으로 되돌린다(PostgreSQL `prefer` → `require` → `prefer`, MariaDB `disable` → `trust` → `disable`). 실행마다 새 비밀번호이고 TRACE 로그에 평문이 없는 것을 본다. `MetadataStartupIntegrationTest` 와 `BootJarIntegrationTest` 는 Flyway 기록 `[1, 2]` 를 기대하고, `BootJarIntegrationTest` 는 첫 실행 출력의 키 보고 줄(「저장된 접속 비밀번호의 키 보고: 전체 0, …」)로 새 자동 구성이 실행 JAR 안에 등록된 것을 본다.
  - 거짓 통과 확인(T1–T5): 개발자가 방어를 하나씩 끈 임시 사본(예: 서로게이트 검사, Cf 검사, `Locale.ROOT`, binding 의 포트, 보통 Spring 관리자, 감싼 것을 다시 감싸기, 키 보고가 다시 던지기)에서 대상 시험이 실패하는 것을 보고 SHA-256 으로 되돌렸다.

## 명세 12절 테스트 기준과 Phase

| 명세 12절 | 항목 | Phase | 상태 |
|---|---|---|---|
| Database Test | MSSQL, Oracle, MariaDB, PostgreSQL 연결 및 SELECT (실제 컨테이너, 쓰기 거부와 타입 변환 포함) | 1 | 계획. P0-B 부터 P1-05 까지 통합 테스트가 다룬 MariaDB 12.3 은 Metadata DB 였고 업무 DB 테스트가 아니다. P1-06 부터 Metadata 저장소는 내장 SQLite 다 |
| Parameter Test | 정상, 필수 누락, 잘못된 타입, NULL, 기본값, SQL Injection 시도, 컬렉션 (7종, 인젝션은 4개 DB) | 2 | 계획 |
| API Test | GET, POST, 잘못된 URL, 비활성 API, 인증 실패, 파라미터 검증 실패, SQL 오류, Timeout (8종) | 4 | 계획. 잘못된 URL 의 공통 404 는 P0-A 테스트가 다룬다 |
| Export Test | JSON, XML, CSV, XLSX, HTML, 한글, NULL, 날짜 및 숫자, 대용량 (10만 행, 제한된 힙 예: 256 MB) | 5 | 계획 |
| Performance Test | 1,000건, 10,000건, 100,000건, 동시 요청, Connection Pool 한계, 메모리 사용량, 응답 시간 | 8 | 계획. 결과는 문서로 남긴다 |

- Mock 테스트만으로 실제 DB 호환성을 통과 처리하지 않는다(명세 14절).
- 운영 지표(OM-1..OM-7)의 테스트: 지표와 로그 창에 SQL 원문·파라미터 값·비밀 값이 없음, 태그 수 제한, actuator `metrics`·`prometheus` 미노출(계획, Phase 7, [REQUIREMENTS.md](REQUIREMENTS.md) AR-1).

## 미검증 플랫폼

- Windows·Linux 의 Desktop 셸(빌드, 번들, 자식 환경 허용 목록, 경로 처리)은 macOS 에서 검증할 수 없어 **미검증**이다([BACKLOG.md](BACKLOG.md) PLAT-1, 목표 CI-1 의 Windows 작업 / Phase 8). Linux 는 CI 의 `gates` 작업에서 desktop 의 빌드·vitest·cargo test 가 통과했다(실제 앱 실행은 미검증). Windows 의 `Path` 대소문자 처리는 P0-D 에서 고쳤고(P0C-C2-4), 그 `#[cfg(windows)]` 테스트는 Windows CI 에서만 돈다(미검증).
- Windows·Linux 의 마스터 키 파일(경로, `create_new`, 권한을 확인하지 않는 Windows 의 동작)은 미검증이다(PLAT-1, CI-1). unix 의 권한 시험은 macOS 에서만 실행했다.
- P1-08a 의 `PostgreSqlClientCertificateTest`(2 건)는 `@DisabledOnOs(WINDOWS)` 다. Windows 의 pgjdbc 는 클라이언트 인증서를 `%APPDATA%\postgresql` 에서 찾는데 이 시험은 `user.home` 만 바꾸기 때문이다. `junit-check.sh` 는 건너뛴 시험이 하나라도 있으면 `[SKIPPED]` 로 실패하므로, Windows 에서 runtime 단계까지 `test.sh` 를 돌리면 이 2 건이 게이트를 실패시킨다. Windows CI 는 Java 없이 `--desktop-only` 로만 돌아 지금은 닿지 않는다. 건너뛰기는 그대로 둔다(Queen 결정, 2026-11-24). Windows 에서 runtime 시험을 돌리려면 그때 따로 정한다(예: 시험에서 `%APPDATA%` 를 다룬다. PLAT-1).
- macOS 에서 Windows 타깃으로 Tauri 앱 crate 를 `cargo check` 하면 `llvm-rc` 가 없어 멈춘다. Windows 전용 코드는 로컬에서 검증되지 않는다.
- Metadata 저장소(내장 SQLite)는 macOS arm64(로컬, Mac/aarch64 네이티브)와 CI 의 Linux x86_64(Linux/x86_64 네이티브)에서 실행했다. 나머지 네이티브 18개, Linux 의 `noexec` 마운트, Windows 백신, 실제 네트워크 파일 시스템, Windows 의 데이터 디렉터리(권한을 확인하지 않는다)는 미검증이다([DATABASE_SUPPORT.md](DATABASE_SUPPORT.md), [BACKLOG.md](BACKLOG.md) P106-3, P106-4, PLAT-1).

## 문서 점검 절차

1-2 는 P0-D 부터 `lint.sh` 의 `docs: docs-check.sh (명세 원문 해시, 상대 링크)` 단계가 모든 범위에서 실행한다([BACKLOG.md](BACKLOG.md) DOC-1 완료). 아래 수동 명령은 참고로 남긴다. 3-5 는 문서를 고친 태스크가 직접 확인한다.

1. **명세 원문 보존 (`docs-check.sh`):** `docs/REQUIREMENTS.md` 의 표시 사이 블록이 바뀌지 않았는지 해시로 확인한다. 블록은 689줄이고 해시는 `93a4ef5db049cb03292ea1a95bec174d7b32555cdf99f58582e73be83d3ccc7b` 다. 각 표시는 한 번씩, BEGIN 이 END 보다 앞에 있어야 한다.

   ```sh
   awk '/^<!-- SPEC-VERBATIM-BEGIN -->$/{f=1;next} /^<!-- SPEC-VERBATIM-END -->$/{f=0} f' docs/REQUIREMENTS.md | shasum -a 256
   ```

2. **상대 링크 (`docs-check.sh`):** `README.md`, `CHANGELOG.md`, `docs/**/*.md` 의 상대 링크 대상(`#` 앞 경로)이 링크한 파일의 디렉터리 기준으로 존재하는지 확인한다. 링크는 저장소 루트 안에 갇힌다: 글자 그대로 정리해 루트 위로 올라가는 링크는 그 파일이 있어도 깨진 링크다(P1-01). 인라인 링크만 보고, 한국어 제목의 앵커는 확인하지 않으며, 루트 밖을 가리키는 저장소 안의 심볼릭 링크는 잡지 못한다.
3. **범위:** 문서 태스크라면 `git status --porcelain --untracked-files=all` 에 문서 파일만 있어야 한다.
4. **ID 일관성:** 문서에 나오는 `ADR-0nn` 은 `docs/ADR/` 에 파일이 있고, BACKLOG 형식 ID 는 [BACKLOG.md](BACKLOG.md)에 행이 있으며, ADR 의 `상태` 는 [ADR 목록](ADR/README.md)과 같아야 한다.
5. **비밀 값과 로컬 경로:** 비밀 값, 실제 비밀번호, 로컬 절대 경로, 사용자 이름이 없어야 한다.
