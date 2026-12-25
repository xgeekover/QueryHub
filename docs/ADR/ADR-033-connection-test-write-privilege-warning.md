# ADR-033 연결 시험의 쓰기 권한 경고: 경고만, 데이터·스키마를 바꾸는 권한, Provider 의 고정 쿼리

- 상태: 승인됨 (사람의 승인 2026-12-19, 아래 「근거」)
- 날짜: 2026-12-09
- 구현: 구현됨 (P1-12c (78eb16b (2026-12-11))) — 네 Provider 모두. 실행해 본 곳은 macOS arm64 로컬의 단위 시험과 로컬 이미지 `mariadb:12.3`(MariaDB 12.3), `postgres:16-alpine`(PostgreSQL 16.15), `gvenzl/oracle-free:23-slim`(Oracle 23 Free)의 통합 시험이다(개발 2회차 run 1 의 전체 통합 실행 155 건). SQL Server 는 쿼리의 글과 Provider 연결만 단위 시험이 고정하고 실제 서버로는 미검증이다(사람의 결정 AR-3 「Oracle만, MSSQL은 테스트 생략」, BACKLOG P112C-10). P1-12c 코드의 CI 실행 48742701194(공개 저장소의 2f5c0c9 = 78eb16b, 2026-12-11 UTC)는 1회차에 모두 성공했다: `gates (ubuntu-24.04)` 의 runtime 단위 2567(JUnit 파일 111 개), vitest 44, cargo test 79, 통합 155(파일 12 개, 213 초), `desktop` windows-2025·macos-15 성공([TEST_PLAN.md](../TEST_PLAN.md) 「CI」)

## 맥락

- SELECT 전용 정책은 파서, 실행 때의 읽기 전용 트랜잭션, 읽기 전용 계정 권장의 3중 방어다([ADR-004](ADR-004-select-only-defense.md)). 층 3 은 P1-12b 까지 문서의 권장뿐이었다(BACKLOG P107-4).
- 조회 경로의 트랜잭션으로 막지 못하는 쓰기가 남는다: Oracle 의 DDL(P112B-1)과 PL/SQL 안의 COMMIT(P112B-10), PostgreSQL 의 여러 문장(P112B-11), MariaDB 의 겹친 `SET STATEMENT` DDL(P112B-12), SQL Server 의 호출 안 COMMIT(P112C-1)과 트랜잭션 밖의 부수 효과(P112B-6, P112C-4). SQL Server 는 서버가 쓰기를 거부하지 않고 마지막 rollback 이 되돌릴 뿐이다([ADR-032](ADR-032-read-only-query-path.md) 결정 8). 이 길을 서버 쪽에서 막는 것은 읽기 전용 계정이다.
- 사람의 결정 AR-8 Q6 「경고만 (권장)」(2026-12-08): 연결 시험 응답에 경고 항목을 더하고 시험을 실패시키지 않는다. DB 마다 가능한 범위에서 권한을 조회한다. 응답 형식이 바뀌고, SQL Server 쪽은 실제 서버가 없어 검증하지 못한다.
- P1-12c Planner 가 무엇을 「쓰기 권한」으로 볼지 물었다(C1).
- 리뷰 1회차(두 리뷰어 모두 승인, 보안 PASS)의 A-R1(medium): 서버 프로그램을 돌리거나 서버 파일을 쓸 수 있는 계정이 경고를 받지 않았다. PostgreSQL 의 `COPY … TO PROGRAM`·`COPY … TO '<file>'` 과 MariaDB 의 `SELECT … INTO OUTFILE` 은 읽기 전용 트랜잭션이 거부하지 않는다(BACKLOG P112C-11, P112C-12). Queen 이 경고의 목적에 닿는 빈틈이라 개발로 되돌렸다.

## 결정

1. **경고만 (AR-8 Q6).** 권한 확인은 연결 시험의 결과를 바꾸지 않는다. 성공은 성공이고 경고 목록만 붙는다. 실패한 시험에는 경고가 없다. 연결을 저장하거나 풀을 열거나 조회하는 길은 권한을 보지 않는다(경고는 연결 시험에만).
2. **무엇을 세나 (사람의 결정 C1 「데이터·스키마 변경 (권장)」, 2026-12-09).** 데이터나 스키마를 바꿀 수 있는 권한이다: 보이는 아무 표·뷰의 INSERT·UPDATE·DELETE(와 그 갈래), 가진 표, CREATE·ALTER·DROP 류의 권한, 슈퍼유저·관리 역할. EXECUTE 와 임시 표의 권한은 세지 않는다. 그래서 만들기만 할 수 있는 계정도 경고를 받는다(남는 위험 가운데 Oracle 의 DDL 과 MariaDB 의 `SET STATEMENT` 는 CREATE 가 있어야 한다).
   - **C1 의 범위: 서버 프로그램과 서버 파일 (Queen 의 정함, 리뷰 1회차 A-R1 뒤, 2026-12-09).** 사람의 결정은 C1 「데이터·스키마 변경 (권장)」 이고, 아래는 사람의 결정이 아니라 Queen 의 읽기다. Queen 은 C1 을 「계정이 사실상 읽기 전용이 아니면 경고한다」로 읽어, 조회로 데이터베이스 밖을 바꾸는 권한(서버 프로그램 실행, 서버 파일 쓰기)도 센다. 이 권한들은 데이터·스키마 변경보다 강하고 기본으로 주어지지 않으므로, 사람이 「SELECT 밖의 모든 권한」을 고르지 않은 까닭인 소음을 더하지 않는다. 세는 것: PostgreSQL 의 `pg_execute_server_program`·`pg_write_server_files` 의 구성원(MEMBER), MariaDB 의 `FILE`. 세지 않는 것: PostgreSQL 의 `pg_read_server_files`(읽기만), EXECUTE(그대로).
3. **경고 두 가지, 코드와 고정 메시지.** 도메인 `ConnectionTestWarning`:
   - `WRITE_PRIVILEGE`: 「이 계정에는 쓰기 권한이 있습니다. 읽기 전용 계정을 쓰기를 권장합니다.」
   - `PRIVILEGE_CHECK_FAILED`: 「계정의 쓰기 권한을 확인하지 못했습니다. 읽기 전용 계정을 쓰기를 권장합니다.」
   `ConnectionTestResult` 의 경고 목록은 null 이 아니고 바꿀 수 없으며 순서가 있다. null 원소와 같은 경고 두 번은 거부하고, 실패 결과에 경고를 주면 거부한다(Queen 의 정함 4). 기존 생성자와 `success`·`failure`·`optionRejected` 는 그대로이고 빈 목록을 준다.
4. **Provider 의 고정 쿼리.** SPI 의 새 메서드 `JdbcProviderSpi.writePrivilegeQuery()` 는 기본 구현이 없다(`readOnlyMode()` 처럼 Provider 마다 정한다). 글은 Provider 의 상수이고 사용자 입력이나 설정 값이 들어가지 않는다(Provider 마다 단위 시험이 확인한다). 한 행 한 열의 정수, 쓰기 가능한 권한의 수를 돌려준다. 권한의 이름은 서버 밖으로 나오지 않는다. DB 마다의 쿼리(요약, 자세한 것과 관찰은 [DATABASE_SUPPORT.md](../DATABASE_SUPPORT.md) 「연결 시험의 쓰기 권한 경고」):
   - **MariaDB:** `information_schema` 의 USER_, SCHEMA_, TABLE_, COLUMN_PRIVILEGES(열은 INSERT·UPDATE 만)에서 쓰기 권한 형식의 행을 센다. `FILE` 도 센다(Queen 의 C1 범위). 행은 GRANTEE 로 거른다(로그인한 계정이나 계정이 쓸 수 있는 역할, `information_schema.APPLICABLE_ROLES`). 0 이고 쓸 수 있는 역할이 있으면 -1(「알 수 없음」)이다. 2회차부터 켜진 역할(`ENABLED_ROLES`)이 아니라 APPLICABLE_ROLES 를 보므로, 받았지만 기본 역할이 아닌(켜지지 않은) 역할도 -1, 곧 `PRIVILEGE_CHECK_FAILED` 다(리뷰 B-R1: 1회차에는 그런 계정이 0 으로 경고 없이 성공했다. 계정은 `SET ROLE` 뒤에 쓸 수 있다).
   - **PostgreSQL:** `pg_roles` 의 rolsuper·rolcreaterole·rolcreatedb, 데이터베이스의 CREATE, 사용자 스키마마다의 CREATE, 사용자 스키마의 표·분할 표·뷰·외부 표에 INSERT·UPDATE·DELETE·TRUNCATE·TRIGGER 나 열의 INSERT·UPDATE 가 하나라도 있는지, 그리고 2회차부터 `pg_has_role(current_user, 'pg_execute_server_program', 'MEMBER')` 와 `pg_has_role(current_user, 'pg_write_server_files', 'MEMBER')`(각 1, Queen 의 C1 범위). pg_catalog, information_schema, pg_toast, 임시 스키마는 뺀다. **USAGE 가 아니라 MEMBER 인 까닭:** `WITH INHERIT FALSE` 로 받은 구성원은 USAGE 가 false 지만 `SET ROLE` 로 그 역할이 될 수 있다. 조회 경로는 한 호출의 문장을 모두 실행한 뒤에야 거부하므로 한 호출의 `SET ROLE …; COPY …` 도 돌 것이다(**추론**이다: pgjdbc 가 여러 문장의 호출을 `execute()` 안에서 모두 실행하고 커밋까지 했다는 P112B-11 의 관찰에 기댄 것이고, `SET ROLE …; COPY …` 의 꼴 자체는 시험하지 않았다). MEMBER 는 두 경우를 모두 덮는다. 값: INHERIT FALSE 이고 SET FALSE 인 드문 구성원도 경고를 받는다(안전한 쪽).
   - **Oracle:** `session_privs` 의 CREATE·ALTER·DROP 류(CREATE SESSION, ALTER SESSION 제외), `INSERT|UPDATE|DELETE ANY`, `GRANT ANY`, BECOME USER, `user_tab_privs`·`user_col_privs`·`role_tab_privs` 의 쓰기 객체 권한, `user_tables` 의 임시가 아닌 표, 그리고 2회차부터 `role_sys_privs` 의 같은 쓰기 시스템 권한(리뷰 A-R2). `session_privs` 는 켜진 역할의 권한만 보이지만, `role_sys_privs` 는 받았지만 켜지지 않은 역할(`DEFAULT ROLE NONE`)과 역할 안의 역할(한 단계 관찰)의 권한도 보인다. 익명 블록이 `DBMS_SESSION.SET_ROLE` 로 역할을 켜고 DDL(암묵 커밋)을 돌릴 수 있으므로 센다. `user_role_privs` 로 거르지 않는다: 거르면 역할 안의 역할을 놓친다. 19c 에 있는 뷰만 쓴다. PUBLIC 의 객체 권한은 세지 않는다.
   - **SQL Server (미검증):** `IS_SRVROLEMEMBER`(sysadmin, dbcreator, securityadmin), `IS_ROLEMEMBER`(db_owner, db_datawriter, db_ddladmin), `fn_my_permissions(NULL,'DATABASE')` 의 쓰기·CREATE·`ALTER ANY` 권한, 스키마마다 `HAS_PERMS_BY_NAME`, 사용자 표·뷰의 쓰기 권한.
5. **실행 자리와 판정.** `JdbcDatabaseProvider.attempt` 는 검증 쿼리와 `DatabaseMetaData` 뒤 같은 시험 연결에서 `createStatement` → `setQueryTimeout(querySeconds(connectTimeout))` → `setMaxRows(1)` → `executeQuery` → `getBigDecimal(1)` 로 확인한다(2회차부터, 리뷰 A-R3·B-R2. 형식 없는 `getObject` 는 부르지 않으므로 드라이버 객체가 생기지 않는다). 판정은 `signum()` 이다.
   - 0 보다 큰 수 → `WRITE_PRIVILEGE`. 드라이버가 수로 바꾸는 숫자 글(예: `"2"`)도 센다(1회차는 숫자 형식만 셌다).
   - 0 → 경고 없음.
   - `SQLException`·`RuntimeException`(드라이버가 수로 바꾸지 못하는 값, 예: 숫자가 아닌 글이나 NaN 이면 드라이버가 던진다), 행 없음, null, 음수(「알 수 없음」, Queen 의 정함 1), 비었거나 없는 쿼리 → `PRIVILEGE_CHECK_FAILED`.
   - 결과는 언제나 SUCCESS 다. 로그인·검증·메타데이터가 실패했거나 기한이 이미 지났으면 확인은 돌지 않는다.
6. **시간의 경계와 대체 (F18).** 시험의 기한(연결 제한 시간 + 2 초)은 그대로다. 시도는 확인 전에 성공 결과를 저장해 둔다. 그 뒤 바깥 기한이 지나거나, 확인 중에 `Error` 가 나거나, 부르는 스레드가 인터럽트되면(Queen 의 정함 2) 결과는 TIMEOUT 이 아니라 SUCCESS + `PRIVILEGE_CHECK_FAILED` 다. 이때 걸린 시간은 전체 시간이다(Queen 의 정함 3). 확인 전의 `Error` 는 그대로 CONNECTION_FAILED 다.
7. **로그.** 연결 시험의 INFO 한 줄에 경고 코드만 붙는다: `업무 DB 접속 테스트: type=…, outcome=…, kind=…, warnings=[CODES], elapsedMs=…`. 확인이 실패하면 DEBUG 한 줄(DB 종류, 까닭, 안전한 SQLState, 벤더 코드, 예외 클래스)을 남긴다. 까닭은 다섯 가지다(`JdbcDatabaseProvider.writePrivilegeWarnings`): `noQuery`(Provider 의 쿼리가 비었거나 없다), `noRow`(행이 없다), `nullValue`(값이 null), `negative`(음수, 「알 수 없음」), `exception`(`SQLException`·`RuntimeException`: 쿼리가 실패했거나 드라이버가 값을 수로 바꾸지 못했다). 1회차의 `notANumber` 는 없어졌다. 단위 시험 `JdbcDatabaseProviderTest` 가 다섯 까닭을 모두 DEBUG 줄로 확인한다(P1-12e, C2A-R2). 권한의 행, 권한 글, 드라이버 메시지, SQL 은 어떤 수준에도 없다.
8. **API (덧붙이기만).** `ConnectionTestResponse` 에 아홉째 키 `warnings` 가 생긴다: 늘 있는 배열이고(실패와 경고 없음은 `[]`), 항목은 정확히 `{code, message}` 다. 앞의 여덟 키는 그대로다([API_SPECIFICATION.md](../API_SPECIFICATION.md) 「연결 리소스」의 시험 결과).

## 검토한 대안

- **AR-8 Q6 의 다른 선택지:** 쓰기 권한이 있으면 시험을 실패시키기, 경고 없이 문서의 권장만 두기. 사람의 결정은 경고만이다.
- **C1 의 다른 선택지:** DML 만 세기(CREATE 만 있는 계정은 경고 없음, 그러나 DDL 의 남는 위험은 CREATE 가 있어야 한다), SELECT 밖의 모든 권한(EXECUTE 포함, 읽기 전용 계정에도 경고가 많아진다).
- **서버 프로그램·서버 파일을 세지 않기(1회차).** 그런 계정은 조회 경로로 OS 명령을 돌리거나 서버 파일을 쓸 수 있는데 경고가 없었다(리뷰 A-R1). Queen 이 C1 의 범위로 넣었다(결정 2).
- **PostgreSQL 의 USAGE.** INHERIT FALSE 구성원의 `SET ROLE` 을 놓친다(결정 4).
- **Oracle 에서 `user_role_privs` 로 역할을 거르기.** 역할 안의 역할을 놓친다(결정 4).
- **수를 `getObject(1)` 로 읽고 `Number` 인지 보기(1회차).** 드라이버가 고른 객체를 만들고, `toString` 에서 BigDecimal 로 바꾸는 길이 NaN·Infinity 를 더했다(리뷰 A-R3, B-R2). `getBigDecimal` 로 바꿨다.
- **경고 하나의 표지(`writable: true`).** 확인 실패를 따로 말할 수 없다. 코드의 목록과 고정 메시지를 골랐다(Planner 의 제안, Queen 이 받아들임).
- **권한 이름을 돌려주기.** 서버 구성이 응답과 로그에 나간다. 수만 센다.
- **PUBLIC·pg_catalog 까지 세기.** 관찰한 이미지에서 모든 계정에 경고가 뜬다(PostgreSQL 의 `pg_settings` UPDATE 가 PUBLIC 에, Oracle 의 PUBLIC 에 Oracle 이 관리하는 DML 권한 97 개). 경고가 뜻을 잃는다.
- **확인 실패를 시험 실패로.** AR-8 Q6(시험을 실패시키지 않는다)에 어긋난다.

## 결과

- 좋아지는 점: 쓰기 가능한 계정으로 연결을 시험하면 관리자가 바로 경고를 본다. 통합 시험에서 세 DB 의 쓰기 가능한 시험 계정은 `WRITE_PRIVILEGE`, SELECT 만 있는 계정(MariaDB 의 전역 `SELECT ON *.*`, PostgreSQL 의 `pg_read_all_data`, Oracle 의 `SELECT ANY TABLE`)은 경고 없음이다. 관찰한 수(개발 2회차 run 1, 시험이 찍은 값. 자세한 것은 [DATABASE_SUPPORT.md](../DATABASE_SUPPORT.md) 「연결 시험의 쓰기 권한 경고」):

| DB | 계정과 수 |
|---|---|
| MariaDB 12.3 | 읽기 사용자 4, SELECT 만 0, 역할로만 쓰는 계정 -1, FILE 을 가진 계정 1, 켜지지 않은 쓰기 역할을 가진 계정 -1 |
| PostgreSQL 16.15 | 읽기 사용자 2, SELECT 만 0, 역할로만 쓰는 계정 1, `pg_execute_server_program` 구성원 1, `pg_write_server_files` 구성원 1 |
| Oracle 23 Free | 읽기 사용자 4, SELECT 만 0, 역할로만 쓰는 계정 1, 켜지지 않은 DDL 역할(CREATE ANY TABLE)을 가진 계정 1, 그 역할을 역할 안에 가진 계정 1 |
| SQL Server | 미검증 |

  수가 1 이상이면 `WRITE_PRIVILEGE`, 0 이면 경고 없음, -1 이면 `PRIVILEGE_CHECK_FAILED` 다. 1회차의 수는 FILE·서버 역할의 계정이 0, Oracle 의 켜지지 않은 역할이 시스템 권한 0(역할 안의 역할은 전체 0)이었다.
- 치르는 값: 연결 시험마다 쿼리 하나가 는다(같은 연결, 시험의 제한 시간 안). 응답의 키가 아홉이 된다(덧붙이기만).
- 남는 빈 곳([BACKLOG](../BACKLOG.md)):
  - **P112C-6 MariaDB 의 역할과 PUBLIC.** 역할로만 받은 권한은 계정에 보이지 않아, 쓸 수 있는 역할(APPLICABLE_ROLES, 켜지지 않은 것 포함)이 있으면 `PRIVILEGE_CHECK_FAILED` 다. PUBLIC 의 권한(10.11 부터)도 아마 보이지 않는다(평범한 계정에 PUBLIC 행은 보이지 않았다). READ_ONLY ADMIN 은 세지 않는다.
  - **P112C-7 PostgreSQL 14 이하.** PUBLIC 의 스키마 public CREATE 때문에 모든 계정에 경고가 뜬다. 11 전에는 미리 정의된 역할이 없어 `pg_has_role` 이 오류를 내므로 `PRIVILEGE_CHECK_FAILED` 다(관찰하지 않았다).
  - **P112C-8 PostgreSQL 의 NOINHERIT·`SET ROLE`·기본 권한·시퀀스.** 표의 권한은 상속하는 역할만 따르므로 세지 않는다. 서버 역할 둘은 MEMBER 로 센다(보수적).
  - **P112C-9 Oracle.** 켜지지 않은 역할의 시스템 권한은 이제 센다(한 단계의 역할 안의 역할까지 관찰). 더 깊은 역할과 PUBLIC 에 준 역할은 관찰하지 않았다. 사이트가 PUBLIC 에 준 객체 권한, Oracle 23 의 스키마 권한, 표가 아닌 가진 객체는 세지 않는다.
  - **P112C-10 SQL Server.** 미검증이다.
  - **P112C-11, P112C-12 조회 경로의 서버 프로그램·서버 파일 (P2-05 (57ab428 (2026-12-24))에서 닫음: 조회 유스케이스의 SQL 검사가 실행 전에 거부한다).** 경고는 그런 계정을 알리고, 조회 유스케이스는 PostgreSQL 의 `COPY … TO PROGRAM`·`COPY … TO '<file>'` 과 MariaDB 의 `SELECT … INTO OUTFILE` 을 `SQL_REJECTED` 로 거부한다. 읽기 전용 트랜잭션만으로는 막히지 않는다: 검사기를 건너뛴 실행기 수준에서는 지금도 실행된 뒤 `NOT_A_QUERY` 이고, 통합 시험이 그 대조를 고정한다.
  - 경고는 권고일 뿐이다. 경고가 없어도 계정이 쓸 수 없다는 증명이 아니다([SECURITY.md](../SECURITY.md)).
- 미검증: SQL Server 전체(P112C-10, P111-5), 시험한 세 이미지 밖의 서버 버전(P107-8).
- 남은 문제: P112C-6–P112C-10. P112C-11, P112C-12 는 P2-05 (57ab428 (2026-12-24))에서 닫혔다. P107-4 는 P1-12c (78eb16b (2026-12-11))에서 닫혔다.

## 근거

- 사람의 승인 (2026-12-19, P2-02 에서 적음): Queen 이 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」라고 물었고 사람이 「네. 시작해주세요」라고 답했다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-15). 이 ADR 은 A-2 에서 따로 봤고 권장안은 「승인 (확장도 함께 받아들임)」이었다. Queen 이 넓힌 C1 의 범위(PostgreSQL 의 서버 프로그램 실행·서버 파일 쓰기 역할, MariaDB 의 FILE 권한)도 함께 승인했다. 승인 전 상태 줄의 괄호는 「AR-8 Q6 은 사람의 결정 2026-12-08, C1 은 P1-12c 의 사람의 결정 2026-12-09. 서버 프로그램·서버 파일까지 넓힌 C1 의 범위는 리뷰 1회차 뒤 Queen 의 정함 2026-12-09」였다.
- 앞선 사람의 결정: AR-8 Q6 「경고만 (권장)」(2026-12-08, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-8).
- P1-12c 의 사람의 결정 (2026-12-09, T-20261209-130945-1253 의 Planner 질문, Queen 이 물었고 권장 선택지, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-10): C1 쓰기 경고의 기준 「데이터·스키마 변경 (권장)」(결정 2).
- Planner 가 제안하고 Queen 이 받아들인 것: 경고는 코드의 목록과 고정 메시지, 새 ADR-033.
- 리뷰 1회차 뒤 Queen 의 정함(2026-12-09, 팩토리 보고서 `failure-1.md`, `p1-12c-decisions.md`): C1 의 범위에 서버 프로그램·서버 파일을 넣는다(결정 2, 사람의 결정이 아니다). 같은 회차의 후속: A-R2(Oracle 의 켜지지 않은 역할), B-R1(MariaDB 의 APPLICABLE_ROLES), A-R3·B-R2(`getBigDecimal`).
- 개발 중 Queen 의 정함(2026-12-09, AR-8 Q6 와 C1 안): (1) 음수는 「알 수 없음」이고 `PRIVILEGE_CHECK_FAILED`(MariaDB 의 역할), (2) 확인 전 성공의 대체는 바깥 기한에 더해 확인 중의 `Error` 와 인터럽트에도, (3) 대체의 걸린 시간은 전체 시간, (4) 도메인의 경고는 엄격하다(null 목록·null 원소·중복 없음, 실패에는 경고 없음).
- 관찰한 제외(run B, 실제 컨테이너): MariaDB 는 GRANTEE 로 거른다(전역 SELECT 가 있는 계정은 모든 계정의 행을 본다), PostgreSQL 은 pg_catalog 를 뺀다(`pg_settings` 의 UPDATE 가 PUBLIC 에 있다), Oracle 은 PUBLIC 의 객체 권한을 세지 않는다(Oracle 이 관리하는 97 개).
- 증거 (팩토리 보고서 `runtime/reports/T-20261209-130945-1253/`, 저장소 밖): `p1-12c-decisions.md`, 개발 run B 의 보고(DB 마다의 쿼리와 관찰한 수, 제외의 까닭), `review-combined.json`(리뷰 1회차), `failure-1.md`, 개발 2회차 run 1 의 보고(서버 역할의 MEMBER·USAGE·SET 관찰, APPLICABLE_ROLES, Oracle 의 `role_sys_privs`, 조회 경로의 COPY·INTO OUTFILE).
- 시험: `runtime/domain/src/test/java/com/queryhub/domain/connection/ConnectionTestResultTest.java`, `runtime/adapter-dbprovider/src/test/java/com/queryhub/adapter/dbprovider/JdbcDatabaseProviderTest.java`(수, 실패, 기한, 인터럽트, 로그), 네 Provider 시험의 `theWritePrivilegeQueryIsAFixedConstantWithoutSettingsValues`, `runtime/adapter-web/src/test/java/com/queryhub/adapter/web/admin/connection/ConnectionResponseTest.java`(아홉 키), `runtime/app/src/integrationTest/java/com/queryhub/app/it/dbprovider/DatabaseProviderContainerTest.java` 와 세 하위 클래스(쓰기 가능한 계정, SELECT 만 있는 계정, 역할로만 쓰는 계정. 2회차: PostgreSQL 의 서버 역할 둘, MariaDB 의 FILE 과 켜지지 않은 역할, Oracle 의 켜지지 않은 DDL 역할과 역할 안의 역할).
