# 변경 이력

이 파일은 [Keep a Changelog 1.1.0](https://keepachangelog.com/en/1.1.0/) 형식을 따른다. 분류 이름은 한국어로 쓴다: 추가, 변경, 삭제, 수정, 보안(삭제는 P1-06 부터 쓴다). 아직 릴리스한 버전이 없으므로 모든 항목은 `[Unreleased]` 아래에 있다. 버전 번호 규칙은 첫 릴리스(Phase 8) 때 정한다.

Phase 마다 구현한 기능, 테스트 결과, 남은 문제를 적는다(명세 13절). 항목은 최신이 위에 온다. 날짜는 커밋 날짜(`git log -1 --format=%cs <커밋>`)다. 테스트 수는 그 태스크의 마지막 게이트 실행에서 센 값이다.

## [Unreleased]

### Phase 2 (진행 중, P2-03 부터)

Phase 2(SQL 저장소)의 범위 작업은 P2-03 부터다. 범위와 통과 기준은 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 「Phase 계획」에, 태스크 분할(P2-03–P2-11)은 같은 문서의 「Phase 2 태스크」에 있다. Phase 2 의 계획은 P2-02 다음에 사람에게 먼저 보였고, 사람이 2026-12-19 에 분할과 결정 R0–R15 를 모두 권장안대로 정했다(「권장안대로 진행해줘.」, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-16). 그 전에 Phase 1 보고 「다음 단계」 3 의 사람의 검토(제안 상태였던 ADR 15 건, 「사람이 고를 것」 다섯)도 2026-12-19 에 사람이 모두 권장안대로 정했다(AR-15). P2-01 과 P2-02 는 Phase 2 의 범위가 아니라 후속이다(P0-D 뒤의 P1-01 과 같다).

#### P2-07a 드라이버가 읽는 SQL, 파라미터 값의 검사 — 커밋 전

태스크 T-20261226-132223-caa0. Phase 2 의 다섯째 범위 태스크 P2-07(파라미터 값의 검증과 바인딩)을 둘로 나눈 앞쪽이다. 셋을 했다: P2-06b 의 마지막 코드 리뷰가 남긴 것, 검사한 SQL 과 JDBC 드라이버가 보내는 SQL 을 같게 하는 것, 부를 때 준 파라미터의 값을 정의에 대어 보는 것. 새 라이브러리와 마이그레이션은 없다.

**아직 없는 것:** 값은 DB 로 가지 않는다. 값의 검사는 코드와 단위 시험뿐이고 부르는 곳이 없다. 값을 묶어 실행하는 것은 P2-07b, SQL 정의의 관리 API 는 P2-08, 시험 실행의 API 는 P2-09 다. 그래서 지금 떠 있는 앱에서 달라지는 것은 저장소를 `temp_store=MEMORY` 로 여는 것과 그 이름을 설정으로 줄 수 없는 것뿐이다. SQL 검사의 변화는 SQL 을 저장하거나 실행하는 HTTP 가 생길 때 보인다.

##### 주석은 이제 DB 로 가지 않는다

실행할 때 SQL 의 주석을 같은 길이의 공백으로 바꿔서 보낸다(사람의 결정 「주석을 빼고 보내기 (권장)」, 2026-12-27). JDBC 드라이버가 주석을 코드로 만드는 일이 있었기 때문이다(아래 「보안」). 저장한 SQL 에는 주석이 그대로 있다. DB 의 로그와, 실행한 문장을 보여 주는 DB 의 뷰에는 주석이 보이지 않는다. 성능 힌트 `SELECT /*+ … */` 는 남긴다. DB 마다의 규칙은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「조회 경로와 형식 변환」의 「주석과 힌트」에 있다.

##### 이제 거부하는 맞는 SQL

P2-06b 까지 받던 SQL 가운데 `LEXICAL_ERROR` 로 거부하게 된, DB 에서는 맞는 글이다. JDBC 드라이버가 이런 글을 서버와 다르게 읽거나 고쳐 써서, 검사한 글과 DB 가 받는 글이 달라질 수 있기 때문이다. 힌트의 두 줄은 까닭이 다르다: 남겨서 보내는 주석은 누구에게나 주석 하나여야 하고, 줄 힌트는 말없이 빼면 안 된다. 까닭과 전체 목록은 [ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 13 과 「결과」에 있다.

| DB | 거부하는 글 | 이렇게 쓴다 |
|---|---|---|
| MariaDB, Oracle, SQL Server | `{fn NOW()}` 같은 JDBC 이스케이프 (PostgreSQL 은 전부터 거부) | `NOW()`(SQL Server 는 `GETDATE()`, Oracle 은 `SYSDATE`) 처럼 이스케이프 없이 |
| SQL Server | 여는 중괄호 바로 뒤에 `limit` 이 오는 문자열과 따옴표 식별자: `'{limit: 5}'`, `'{limits: …}'` | 키를 따옴표로 싼 `'{"limit": 5}'` 는 받는다. 아니면 `'{' + 'limit: 5}'` 로 나눈다 |
| MariaDB, PostgreSQL, Oracle | 내용에 `--`, `/*`, `{`, `}`, 백슬래시, 힌트 안에서 닫히지 않거나 서로 겹친 따옴표(`'`, `"`, `` ` ``)가 있는 힌트: `SELECT /*+ x -- y */ a`, `SELECT /*+ x ' */ a` | 힌트에서 그 글자를 뺀다. 짝이 맞는 따옴표(`INDEX("T" "I")`)는 받는다 |
| Oracle | 줄 힌트 `SELECT --+ INDEX(t i)` | `SELECT /*+ INDEX(t i) */` |
| MariaDB | 글 어딘가에 `{` 가 있을 때 힌트에 붙여 쓴 별표: `SELECT /*+ … */* FROM t WHERE j = '{"a": 1}'` | 띄어 쓴다: `/*+ … */ *` |
| Oracle | `JSON_OBJECT(k : v)`, `JSON_OBJECTAGG('k': v)` | `JSON_OBJECT(k VALUE v)`, `JSON_OBJECTAGG(KEY 'k' VALUE v)`. `JSON_OBJECT('k': v)` 와 `JSON_OBJECT(KEY 'k' : v)` 는 받는다 |
| Oracle | 접두사가 있는 문자열을 키로 쓰고 콜론을 둔 `JSON_OBJECT(N'id': v)`, `JSON_OBJECT(q'[id]': v)`. 드라이버는 `q'[id]'` 뒤의 콜론을 자리표로 센다. `N'id'` 뒤의 것은 바르게 읽지만 함께 거부한다 | `N'id' VALUE v`, `q'[id]' VALUE v`. 접두사가 없는 `'id': v` 는 받는다 |
| Oracle | `JSON_OBJECT` 안에서 따옴표로 싼 함수 뒤에 콜론을 쓰는 둘째 키: `JSON_OBJECT('a' VALUE "f"(x), 'k': v, 'm': w)` | `'m' VALUE w` |
| Oracle | `JSON_OBJECT` 안에서 다른 JSON 을 품은 값(함수나 서브쿼리) 뒤에 콜론을 쓰는 키: `JSON_OBJECT('id': id, 'sum': (SELECT JSON_OBJECT('n': COUNT(*), 'm': MAX(x)) FROM u), 'name': nm)`. 바로 뒤의 첫 키부터 그럴 수 있다 | `'name' VALUE nm` |
| Oracle | JSON 의 괄호 안(열 `json` 과 쉼표 뒤의 괄호도)에서 `AS` 없는 별칭 `j` 와, `j` 바로 뒤의 파라미터: `json, (SELECT :p j FROM dual)`, `JSON(j, :p)` (`js`, `jso`, `json_` 도) | 다른 별칭이나 `AS "J"`. 바로 뒤에 다른 파라미터가 오지 않으면 `:p AS j` 도 받는다(`:p AS j, :q AS b` 는 거부한다). `JSON(t.j, :p)` |
| Oracle | 위와 같은 것이 `JSON_OBJECT('a' VALUE NVL(JSON_OBJECT('b' VALUE UPPER(x)), '{}'))` 처럼 값인 함수 안에 다시 JSON 이 있는 글의 뒤에서: `…, :p j`, `… AS j, :p` | 다른 별칭이나 `AS "J"`. `:p AS j` 는 바로 뒤에 다른 파라미터가 오지 않을 때만 받는다 |
| Oracle | JSON 의 값인 함수의 첫 인자가 열 `analyze` 이고 그 뒤에 파라미터가 있는 글: `JSON_OBJECT('k' VALUE NVL(analyze, :p))` | `"ANALYZE"` |
| Oracle | `N'가'` 에 붙은 따옴표 별칭과 `=:p` | 띄어 쓴다: `N'가' "이름"`, `N'a' = :p` |
| Oracle | 작은따옴표를 구분자로 쓴 `q''abc''` | 다른 구분자를 쓴다: `q'[abc]'` |
| PostgreSQL | 배열 구간 `a[1:n]` (`:n` 이 파라미터의 모양이다) | 띄어 쓴다: `a[1 : n]` |
| PostgreSQL, Oracle, SQL Server | 키와 값을 붙여 쓴 `JSON_OBJECT('k':v)` (`:v` 가 파라미터의 모양이다) | 띄어 쓴다: `'k': v` |
| PostgreSQL, SQL Server | 문자열이 아닌 키의 콜론 뒤에, 다른 자리의 파라미터와 이름이 같은 열: `JSON_OBJECT(k : id) … WHERE a = :id` (Oracle 은 이름과 관계없이 위의 줄이 거부한다) | 열을 한정하거나(`k : e.id`) 파라미터의 이름을 바꾼다(`:p_id`). PostgreSQL 은 `k VALUE id` 도. 키가 문자열인 `JSON_OBJECT('id': id) … WHERE a = :id` 와 `JSON_OBJECTAGG('id': id) … WHERE a = :id` 는 받는다 |
| PostgreSQL, Oracle | 키가 파라미터인 같은 글: `JSON_OBJECT(:k : id) … WHERE a = :id` | `:k VALUE id`, `:k : e.id`, 다른 파라미터 이름 |
| PostgreSQL | 배열 구간의 같은 글: `a[lo : hi] … WHERE b = :hi`, 콜론 앞이 문자열인 `a['1' : hi] … WHERE b = :hi` 도 | `a[lo : t.hi]`, `a['1' : t.hi]`, 다른 파라미터 이름 |

표의 글은 모두 전의 검사기(b6cd4f6)가 받던 것이고 지금은 거부한다. 고쳐 쓴 글은 지금의 검사기가 받고 실제 드라이버의 클래스도 같게 읽는다. DB 에서 맞는 글이라는 것은 문법에 대한 일반 지식이고 서버로 하나씩 실행해 보지는 않았다.

##### 추가

- 부를 때 준 파라미터의 값을 검사하는 `ParameterResolver`(application)와 그 값들(domain 의 `ParameterInput`, `ResolvedParameter`, `ResolvedParameters`, `ParameterValueException`, `DatabaseValueLimits`). 결정과 까닭은 새 [ADR-040](docs/ADR/ADR-040-parameter-values-and-binding.md)에 있다.
  - 받는 값은 글, 수(쓴 글 그대로), 참·거짓, null, 목록이다. 읽는 방법은 정의를 저장할 때와 같은 `ParameterDataType.parse` 하나다.
  - 빠진 값은 기본값을 쓰고, 기본값이 없으면 필수는 오류, 아니면 NULL 이다. 명시적 null 은 기본값을 쓰지 않는다(사람의 결정 R4·Q5).
  - 한 호출에 묶을 값은 2,000 개, 준 글자는 합쳐서 131,072 자까지다. 둘 다 값을 읽거나 규칙에 대어 보기 전에 센다(BACKLOG P206A-1 완료). 상한 안에서 가장 무거운 호출은 0.37 초였다(개발 머신 하나).
  - DB 가 담을 수 있는 것보다 정밀한 값은 거부한다(사람의 결정 Q8 「오류로 알리기 (권장)」): Oracle 과 SQL Server 의 38 자리를 넘는 DECIMAL, MariaDB 의 소수점 아래 39째 자리, 초의 소수(MariaDB 와 PostgreSQL 6 자리, SQL Server 7 자리). 같은 까닭으로 UTC 로 바꾸면 1–9999 년을 벗어나는 TIMESTAMP 와 Oracle 의 TIME(NULL 도)도 거부한다. 이 둘은 사람에게 물은 것이 아니라 계획과 Queen 의 정함이다. Oracle 이 NULL 로 읽는 빈 글은 받는다(이것도 그렇다). 표와 피하는 법은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「파라미터 값의 한계」에 있다. SQL Server 의 한계는 일반 지식이고 서버로 해 보지 않았다.
  - 거부는 언제나 `INVALID_PARAMETER`(400)이고 까닭 13 가지와 파라미터의 이름, 목록이면 원소의 자리를 자료로 나른다. 새 오류 코드는 없다. 메시지, `toString`, 로그에 값이 없다.
- 사람의 결정 넷(Q8–Q11, 2026-12-27)을 [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md)의 새 AR-20 에 적었다: 너무 정밀한 값은 「오류로 알리기 (권장)」, Oracle 의 BOOLEAN 은 「1과 0으로 보내기 (권장)」, MariaDB 의 TIMESTAMP 는 「서버 시간대로 바꾸기 (권장)」, 드라이버가 코드로 만드는 주석은 「주석을 빼고 보내기 (권장)」. Q9 와 Q10 은 P2-07b 가 만든다.

##### 변경

- 실행하는 SQL 은 원문이 아니라 검사한 글이다: 원문에서 주석만 같은 길이의 공백으로 바꾼 것이고, 주석 안의 줄 바꿈은 남는다. 사람의 결정 R1(2026-12-19)의 「실행하는 SQL 은 원문이다」를 Q11 이 바꿨다. 검사기의 결과 `SqlInspection` 이 그 글을 담고(`executableSql()`) 조회 유스케이스는 그것만 실행기에 준다. 저장하는 것은 원문이다([ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 13).
  - `SELECT` 바로 뒤의 힌트 `/*+ … */` 는 남긴다. PostgreSQL 은 글의 맨 앞의 것도 남기고, SQL Server 는 남기지 않는다.
  - 빼면 다르게 읽히는 주석(MariaDB 의 `1--/*c*/2`. 전에도 거부했다), PostgreSQL 에서 빼면 줄 바꿈을 넘어 이어지는 두 문자열 사이의 블록 주석(`'a' /*c*/⏎'b'`. DB 에는 구문 오류인 글이다), 내용에 `--`·`/*`·`{`·`}`·백슬래시·힌트 안에서 닫히지 않거나 서로 겹친 따옴표(`'`, `"`, `` ` ``)가 있는 힌트, Oracle 의 줄 힌트 `--+` 는 거부한다.
- 검사기가 받던 글 일부를 거부한다(`LEXICAL_ERROR`, ADR-036 결정 13). JDBC 드라이버가 서버와 다르게 읽거나 고쳐 쓰는 글이다. 위의 표 말고도 DB 에서 틀리거나 드문 글이 있다. 이미 저장한 정의도 다시 저장하거나 실행할 때 거부된다.
  - 네 DB: 코드의 JDBC 이스케이프. `{fn NOW()}` 는 PostgreSQL 밖에서 받던 글이다(`NOW()` 로 쓴다).
  - SQL Server: 문자열과 따옴표 식별자 안에서 `{` 바로 뒤에 `limit` 이 오는 글. `'{"limit": 5}'` 과 주석 안의 것은 받는다.
  - Oracle: `N'…'` 에 붙은 따옴표와 파라미터, 홀로 선 콜론(`JSON_OBJECT` 에서 접두사 없이 따옴표로 싼 키나 파라미터인 키 바로 뒤의 것은 받는다), JSON 의 괄호 안의 별칭과 열 `j`, 첫 인자 `analyze`.
  - 파서가 파라미터로 읽지 않는 `:이름`: `x:a`, `:a:b`, `1:a`, `FROM t:a`, `a[1:n]`, `:a.f`, `JSON_OBJECT('k':v)`. `LIKE:p` 와 `:a::int` 는 받는다.
- `:이름` 을 `?` 로 바꿀 때 이름이나 문자열이 붙는 자리에 공백 하나를 넣는다. `LIKE:p` 는 `LIKE ?` 가 된다. Oracle 에서는 `?` 바로 뒤에도 공백 하나를 둔다. 드라이버가 번호를 붙일 때 어차피 넣는 공백이다([ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md) 결정 9).
- 실행기는 `prepareStatement` 바로 앞에 드라이버가 글을 바꾸는지 보고, 바꾸면 보내지 않고 `SQL_REJECTED` 로 끝낸다. 그때 연결이 끊겼거나 닫혔으면 `CONNECTION_FAILED` 다. Provider 의 훅은 `JdbcProviderSpi.driverKeepsText` 다.
- 저장소를 `temp_store=MEMORY` 로 연다. 기동할 때 풀 연결마다 확인하고, 다른 값이면 기동을 거부한다. `spring.datasource.hikari.data-source-properties` 로 줄 수 없는 이름에 `temp_store` 가 더해졌다. 대신 SQL 정의를 지우는 동안 지운 이력만큼 네이티브 메모리를 쓴다. 한글 99,000 자인 SQL 의 버전 1 개, 100 개, 1,000 개를 지우는 데 5 ms, 0.2 초, 2.7 초였고 메모리는 1 MB 안팎, 30 MB, 290 MB 가 늘었다(개발 머신 하나, [ADR-039](docs/ADR/ADR-039-sql-definition-storage.md) 결정 6, BACKLOG P206B-3).
- 사람의 결정 Q7 「바꿀 수 있게 (권장)」(2026-12-26)을 [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-19 와 ADR-039 결정 7 에 적었다: 지난 버전만 쓰는 연결은 DB 종류를 바꿀 수 있다. 코드는 그대로다.
- P2-06b 의 커밋 표시: P2-06b 를 b6cd4f6 (2026-12-26)로 적었다. 공개 저장소의 커밋은 ee552cd(풀 리퀘스트 #4, fast-forward 병합)다. CI 실행 51895029319(풀 리퀘스트)와 51897288575(main)를 BACKLOG CI-1, TEST_PLAN 「CI」, README, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md), 아래 P2-06b 의 「남은 것」에 적었다. ARCHITECTURE, ADR 목록, BACKLOG P112F-4 에는 앞의 것만 적었다.

##### 수정

- 저장소의 연결은 커밋이 `SQLException` 이 아닌 것(`RuntimeException`, `Error`)으로 실패해도 롤백한다. 커밋의 실패를 그대로 던지고 롤백의 실패는 거기에 붙인다. 트랜잭션의 시작이 그렇게 실패해도 autocommit 을 되돌린다([ADR-028](docs/ADR/ADR-028-connection-storage.md) 결정 5). 앱에서는 Spring 의 트랜잭션 관리자가 이 갈래에서 이미 롤백하고 있었으므로 답은 달라지지 않는다.
- 문서의 틀린 곳과 빠진 곳(P2-06b 의 코드 리뷰):
  - ADR-039 결정 5 와 [docs/ERD.md](docs/ERD.md): 테이블을 새로 만들어 옮길 때 다른 테이블의 트리거도 먼저 지워야 한다(A3-R3). 외래 키를 켠 채로 `database_connection` 을 옮기면 「실패하고 행을 잃지 않는다」고 적었는데, 정의가 없는 저장소에서는 커밋되고 연결의 옵션이 말없이 모두 지워진다(B3-R2). 둘 다 드라이버로 다시 해 보았다.
  - ADR-039 결정 3, [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) 「SQL 정의를 sqlite3 로 고치기」, BACKLOG P206B-2: 쓴 뒤의 `PRAGMA defer_foreign_keys=OFF` 하나만으로도 V3 이 미루는 검사가 버려진다(B3-R1). V3 은 고치지 않는다.
  - DEPLOYMENT 「지운 글 없애기」와 [docs/SECURITY.md](docs/SECURITY.md): 도구로 지운 값도 `VACUUM` 이 필요하다. 파일이 있는지 먼저 본다(이름이 틀리면 `sqlite3` 가 빈 파일을 만들고 `ok` 라고 답한다). `sqlite3` 3.37 이상이 필요하고, 없는 장비에서 하는 법을 적었다. 정의를 지우는 API 는 P2-08 이 더한다(B3-R3).
  - 아래 P2-06b 의 머리글에 저장소의 설정과 롤백을 더하고(B3-R6), 통합 시험의 시간을 마지막 코드의 것으로 고쳤다(B3-R7).
  - DEPLOYMENT 「방법 1」(도는 중의 백업)의 두 명령 앞에도 `test -f` 를 두었다. 데이터 디렉터리의 경로를 잘못 쓰면 빈 백업을 남기고 성공으로 끝났다(해 보았다).

##### 보안

- **SELECT 전용 검사의 우회를 닫았다 (SQL Server, Oracle, MariaDB).** 검사기는 주석을 지나가는데, JDBC 드라이버가 그 주석의 끝을 다르게 읽고 글을 고쳐 보내면 주석 안의 글이 DB 에서 코드가 된다. 주석을 보내지 않아서 닫았다. 주석을 뺀 글에서 드라이버가 다르게 읽는 것은 검사기가 거부하고, 실행기가 보내기 바로 앞에 드라이버의 답을 한 번 더 본다.
  - SQL Server: 검사기는 `SELECT 1 AS a /* x**{limit 5}/ ; COMMIT; DROP TABLE t --*/` 를 받았는데, mssql-jdbc 13.4.0 은 주석 안의 `{limit 5}` 를 고쳐 쓰며 앞의 `*` 를 지워 `SELECT TOP 5 1 AS a /* x*/ ; COMMIT; DROP TABLE t --*/` 를 보낸다. 뒤의 문장이 코드가 되고, `COMMIT` 이 있으면 rollback 으로도 되돌리지 못한다.
  - Oracle: ojdbc 23.26.3 은 낱말 `JSON`·`JSON_OBJECT` 뒤의 괄호 안에서, 그리고 괄호가 닫혔다고 보지 않는 동안 그 뒤에서도, 파라미터 뒤에 오는 줄 주석의 `--` 를 다음 줄의 앞 공백 수만큼 지우고 보낸다. `JSON(b || :p -- || f(1)` 다음 줄이 공백 둘로 시작하면 `f(1)` 의 호출이 코드가 된다.
  - MariaDB: Connector/J 3.5.11 은 이어 붙은 두 주석과 `{…}` 가 있는 글에서 주석의 끝을 지운다. `/*c*//*⏎{fn *}/ , LOAD_FILE('…') /*x*/` 의 `LOAD_FILE` 이 코드가 된다.
  - 이 우회들은 P2-05 (57ab428 (2026-12-24))에서 검사기가 조회 경로에 붙을 때부터 있었다. 첫째는 P2-07 의 계획이, 나머지는 P2-07a 의 개발과 두 번의 코드 리뷰가 찾았다. SQL 을 받아 실행하는 HTTP 엔드포인트가 아직 없으므로 밖에서 닿을 수 없었다. 서버 없이 드라이버의 클래스로 보았고 실제 서버로는 해 보지 않았다(BACKLOG P207A-3).
- SQL 정의를 지우는 동안 지운 SQL 이 데이터 디렉터리 밖에 평문으로 쓰이던 것(P2-06b 의 코드 리뷰 A3-R1). SQLite 는 되돌리는 데 쓸 옛 페이지를 운영체제의 임시 디렉터리의 파일에 적고, `secure_delete=ON` 이 그 파일을 이력만큼 키웠다. 이제 메모리에만 둔다. 정의를 지우는 길은 떠 있는 앱에 아직 없었으므로(P2-08) 그렇게 나간 SQL 은 없다.

##### 시험

- `SqliteTransactionBoundaryTest`(커밋의 실패 세 갈래의 롤백, 실패한 롤백이 커밋의 실패를 가리지 않음, 시작의 실패 세 갈래), `SqliteSqlDefinitionSchemaTest`(쓴 뒤의 `OFF` 하나로 버려지는 검사를 알려진 한계로 고정), `StoreRulesTest`, `StoreBootstrapTest`, `MetadataPoolConnectionCheckTest`, `MetadataStartupFailureTest`(`temp_store`). `DeletedTextTest` 는 바꾼 비밀번호의 옛 암호문도 SQLite 의 기본 설정에서는 보인다는 것을 확인한다. 전에는 기본 설정에서도 보이지 않아서, 없다는 단언이 아무것도 말하지 않았다(B3-R5).
- 주석을 빼고 보내기: `SqlCommentRemovalTest`(주석을 뺀 글, 힌트, 거부), `RunReadOnlyQueryUseCaseTest`(실행기가 받는 것은 검사한 글이다), `SqlInspectionTest`, `SqlDefinitionCatalogTest`(저장하는 것은 원문이다).
- 드라이버가 읽는 글: `DriverTextCorpusTest`, `SqlLexerDriverTextTest`, `ParameterPlacePropertyTest`(받은 글에서 렉서와 파서의 파라미터의 자리가 같다. 씨앗이 고정된 글 DB 마다 50,000 개), 네 드라이버의 실제 클래스와 견주는 차분 시험(MariaDB, SQL Server, Oracle 은 새 파일. 씨앗이 고정된 글을 MariaDB 와 SQL Server 는 300,000 개씩, PostgreSQL 은 220,000 개, Oracle 은 260,000 개와 JSON 의 자리에 짧은 글을 빠짐없이 늘어놓은 1,143,914 개. 봐주는 예외는 네 DB 모두 없다), `JdbcQueryExecutorTest`(보내기 바로 앞의 확인), `NamedParameterRewriteTest`(넣는 공백).
- 값의 검사: `ParameterResolverTest`, `ParameterValueLimitsTest`(상한을 넘으면 읽은 값이 0 개다), `ParameterValueNoTextTest`, `ParameterValueExceptionTest`.
- Oracle 의 통합 시험에서 고정한 줄 하나가 바뀌었다: 따옴표를 구분자로 쓴 `q''…''` 의 검사 결과가 `FORBIDDEN_FUNCTION` 에서 `LEXICAL_ERROR` 가 됐다. 서버가 한 일은 그대로다.
- 우연히 실패하는 시험 둘을 고쳤다. P1-08b 의 `ConnectionCatalogTest` 는 약 550 번에 한 번 실패했고 2026-12-28 에 그것을 보았다: 목록의 글에 없어야 하는 이름 `b-bad` 가 그 글의 무작위 UUID 안에 나왔다. UUID 에 나올 수 없는 이름으로 바꿨고 단언은 그대로다. 같은 약점을 모든 시험에서 찾아 P1-10 의 `OracleProviderIntegrationTest` 하나를 더 고쳤다: 결과에 없어야 하는 오류 번호가 걸린 시간의 숫자에 나올 수 있어서(어림으로 1,200 번에 한 번, 본 적은 없다) 걸린 시간을 빼고 본다.
- 통합 시험의 메모리 예산(실행 중인 `sandbox=claude` 컨테이너의 한도 합에 새 2 GiB 를 더한 값의 상한)을 4 GiB 에서 12 GiB 로 올렸다(사람의 결정, 2027-01-01). 데몬을 함께 쓰는 작업들의 공동 한도가 늘었는데 시험은 4 GiB 로 세고 있었다. 마지막 회차의 첫 `integration.sh` 는 그래서 exit 1 이었다(141 건 가운데 138 건 통과, 세 DB 시험 클래스는 시작하지 못했다). 예산이 찼을 때의 메시지는 이제 검사하는 상수에서 숫자를 만든다.
- 마지막 코드로 돌린 게이트(2027-01-01, macOS arm64 로컬): `build.sh`, `test.sh`(309 초), `lint.sh`, `integration.sh`(413 초, 제한 780 초) 모두 exit 0. runtime 단위 11376(JUnit 파일 177), 통합 252, vitest 44, cargo test 79. 수의 내역은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」에 있다.

##### 남은 것

- P2-07b: 값의 바인딩과 네 DB 의 시험. BACKLOG P207A-1(Oracle 연결에 저장할 수 있지만 부를 수 없는 TIME 파라미터), P207A-2(해 보지 않은 한계와 이른 날짜), P207A-3(우회와 주석을 뺀 글을 실제 서버로 보지 않음), P207A-4(드라이버를 올릴 때 다시 볼 것), P207A-5(거부를 응답에 싣는 모양), P207A-6(드라이버가 바꾼 자리표의 수를 묶을 자리의 수와 견주기), P207A-7(쓴 그대로 가는 힌트).

#### P2-06b SQL 정의의 저장 — b6cd4f6 (2026-12-26)

태스크 T-20261225-140442-dcc7. P2-06(SQL 정의의 저장)의 뒤쪽이고 P2-06a 의 도메인 규칙을 처음 쓰는 코드다. SQL 정의를 Metadata 저장소에 두고, 저장할 때마다 SQL 을 검사하고, 바뀌지 않는 버전을 하나씩 남긴다. 결정과 까닭은 새 [ADR-039](docs/ADR/ADR-039-sql-definition-storage.md)에 있다. SQL 정의의 HTTP 엔드포인트는 아직 없어서(P2-08) 떠 있는 앱에서 저장을 부르는 곳은 없다. 지금 앱에서 달라지는 것은 스키마 V3, 지운 값의 자리를 덮는 저장소의 설정 `secure_delete=ON`(그 이름을 `spring.datasource.hikari.data-source-properties` 로 주면 기동을 거부한다), 커밋이 실패했을 때의 롤백, 로거의 고정, SQL 검사기의 고침 하나(「수정」), 그리고 정의가 있을 때의 연결 관리 API 의 두 경우다. 새 라이브러리는 없다: adapter-metadata 가 웹 모듈이 이미 싣는 Jackson(`jackson-databind`)을 직접 선언했고, 버전은 Spring Boot 가 정한다.

##### 추가

- Flyway V3 `V3__create_sql_definition.sql`: SQL 정의 `sql_definition`, 저장할 때마다 하나씩 느는 버전 `sql_definition_version`, 버전의 파라미터 `sql_parameter`. 규칙은 데이터베이스가 지킨다. 트리거가 지키는 것은 외래 키의 설정과 관계없이, 런타임이 아닌 도구로 써도 맞다(트리거를 끄거나 지우지 않는 한): 공개한 버전과 그 파라미터는 고치거나 직접 지울 수 없고, 정의가 쓰는 연결은 DELETE 로 지우거나 DB 종류를 바꿀 수 없고, 연결의 ID 는 바뀌지 않는다. 외래 키가 지키는 것은 SQLite 가 그 검사를 할 때만 맞다(ADR-039 결정 3). 런타임은 늘 검사한다. 정의를 지우면 버전과 파라미터도 지워진다. 정의는 파라미터까지 모두 있고 적힌 DB 종류가 연결의 종류와 같은 다음 버전으로만 바뀐다. 대소문자만 다른 코드는 하나만 둔다. V1 과 V2 는 그대로다. 열과 규칙은 [docs/ERD.md](docs/ERD.md)에 있다.
- 저장 유스케이스 `SqlDefinitionCatalog`(application): SQL 정의를 만들고, 읽고, 고치고, 지우고, 버전을 읽는다. 저장은 값의 규칙, (고칠 때) 정의와 버전, 연결과 그 DB 종류, SQL 검사기, 파라미터의 일치, 쓰기의 차례이고 하나라도 걸리면 아무것도 쓰지 않는다. 설명만 바뀌어도 검사하고 버전이 하나 는다. 검사하는 동안 연결의 DB 종류가 바뀌면 새 종류로 한 번 다시 검사하고, 또 바뀌면 503 `STORE_BUSY` 다. 그사이 지워진 연결은 400(필드 `connectionId`)이다.
- SQL 정의의 저장소: 포트 `SqlDefinitionRepository`(application)와 구현 `JdbcSqlDefinitionRepository`(adapter-metadata). 분류할 실패는 모두 쓰기 트랜잭션 안에서 쓰기 전에 본다. 실패하면 아무것도 남지 않는다. 읽기는 트랜잭션 없는 문장 하나이고, 파라미터가 많아도 SQL 원문은 한 번만 읽는다. 정의와 버전의 목록은 SQL 과 파라미터를 읽지 않는다.
- 저장 파일이 밖에서 망가졌을 때: 규칙을 어긴 정의나 버전을 읽으면 필드와 파라미터의 자리만 담은 409 `STORED_SQL_DEFINITION_INVALID` 다. 목록은 그대로 나오고, 보이는 값이 규칙을 어긴 정의만 ID 와 버전만 보인다. 그런 정의도 고치거나 지울 수 있다. 만든 시각을 읽지 못하는 정의만은 저장해도 그 시각이 고쳐지지 않으므로 고치기를 거부하고, 지우는 길만 있다.
- 오류 코드 `CONNECTION_IN_USE`(409). SQL 정의가 쓰는 연결의 삭제와 DB 종류 변경을 거부한다(사람의 결정 R8·Q2, [ADR-029](docs/ADR/ADR-029-connection-admin-api.md) 결정 12). 오류 코드는 25개가 됐다.
- `SqlDefinitionInput`(domain): 검사하지 않은 값에서 `SqlDefinitionContent` 를 만드는 길 하나. 저장하려고 받은 값과 저장소에서 읽은 행이 함께 쓴다. 없거나 맞지 않는 값은 무엇이든 필드가 있는 400 `INVALID_PARAMETER` 이고, 파라미터의 실패에는 자리(1 부터)와 규칙에 맞는 이름이 붙는다. 검증 규칙의 실패(`ValidationRuleException`)도 같다(BACKLOG P206A-3, [ADR-038](docs/ADR/ADR-038-sql-definition-domain-rules.md) 결정 11).
- 정의 하나의 기본값, 패턴, 경계, 허용 값은 합쳐서 65,536 자까지다(코드 포인트). 규칙을 하나도 만들기 전에 본다(BACKLOG P206A-2, ADR-038 결정 12). 구현의 상한이고 나중에 넓힐 수 있다.
- `SqlDefinitionException` 의 분류 일곱: `SQL_REJECTED`(검사기의 거부 이유와 함께), `NOT_FOUND`, `CODE_TAKEN`, `VERSION_CONFLICT`, `STORED_DEFINITION_INVALID`, `STORE_BUSY`, `STORE_FAILED`(ADR-038 결정 10). 이 분류들의 오류 코드는 모두 있던 것이다.
- 검증 규칙의 저장 형식(`ValidationRuleJson`): 있는 키만 정해진 순서로 쓴 JSON 이고, 키가 없으면 NULL 이다. 읽을 때는 모르는 키, 겹친 키, 다른 형식의 값, 뒤에 남은 글, 400,000 자(UTF-16)를 넘는 글을 거부한다.
- 저장소와 유스케이스의 빈(`ConnectionCatalogConfiguration`). 연결 저장소와 같은 트랜잭션 관리자, 같은 시계를 쓰고, SQL 은 조회와 같은 검사기로 본다. 앱은 기동할 때 정의를 읽지 않고, 기동 로그는 그대로다.
- ArchUnit R14: 운영 코드에서 `SqlDefinitionRepository` 의 `create` 와 `update` 는 저장 유스케이스만 부른다(고의 위반 픽스처와 자기 검사 포함). 저장소는 SQL 을 검사하지 않고 부른 쪽을 믿기 때문이다. 저장소를 구현하는 `adapter.metadata` 안의 코드와 리플렉션은 보지 않는다.
- 문서: [ADR-039](docs/ADR/ADR-039-sql-definition-storage.md), ERD 의 세 테이블, [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md)의 「V3 으로 올리기」, 「지운 글 없애기」, 「SQL 정의를 sqlite3 로 고치기」, [docs/SECURITY.md](docs/SECURITY.md)의 「SQL 정의의 저장」.

##### 수정

- SQL 검사기가 콜론 바로 뒤에 접두사가 있는 글을 받던 것(P2-06a 의 코드 리뷰 A2-R1). `SELECT a:X'0A' FROM t` 와 `SELECT a:N'x' FROM t` 를 렉서는 파라미터 `X`·`N` 과 문자열로 읽고 JSqlParser 는 접두사가 있는 글 하나로 읽었다. 해로운 쓰임은 찾지 못했다. 이제 네 DB 모두 `LEXICAL_ERROR` 다([ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 10). JSON 의 키와 값을 붙여 쓴 `json_object('a':N'x')` 도 거부하므로 콜론 뒤를 띄운다. 보통의 파라미터, `:p 'x'`, PostgreSQL 의 `a::text` 의 답은 그대로다.
- Spring JDBC 가 TRACE 에서 묶는 값을 남기던 것(BACKLOG P108-2). `application.yml` 이 `org.springframework.jdbc.core.StatementCreatorUtils` 를 WARN 으로 고정한다. 아래 「보안」에 적었다.
- `ValidationRule` 이 허용 값의 목록을 베낀 뒤에야 100 개를 넘는지 보던 것(A2-R2). 이제 베끼기 전에 거부한다. 베낀 것의 수도 그대로 본다. 답은 바뀌지 않는다.
- 지운 값이 저장소 파일에 남던 것. SQLite 의 기본은 지운 행의 자리를 비우기만 해서, P1-08b 부터 지우거나 바꾼 비밀번호의 암호문이 `queryhub.db` 와 그 뒤의 백업에 남을 수 있었다. 이제 런타임은 저장소를 `secure_delete=ON` 으로 연다. 아래 「보안」에 적었다.
- 저장소의 연결은 커밋이 실패하면 롤백한다. V3 의 미룬 외래 키가 커밋을 거부하면 SQLite 는 트랜잭션을 열어 두고, 그 풀 연결이 쓰기 잠금을 쥔 채 남아 저장소의 모든 쓰기가 실패하게 된다. 지금 코드에는 그런 커밋에 닿는 길이 없다. 커밋의 실패가 내는 답은 그대로다([ADR-028](docs/ADR/ADR-028-connection-storage.md) 결정 5).

##### 변경

- 연결 관리 API(Phase 1): SQL 정의가 쓰는 연결의 `DELETE` 와 `type` 을 바꾸는 `PUT` 은 이제 409 `CONNECTION_IN_USE` 이고 아무것도 쓰지 않는다. 연결의 다른 값은 그대로 바꿀 수 있고, 쓰이지 않는 연결은 전과 같다. 비밀번호 없이 종류를 바꾸는 `PUT` 은 전처럼 400 `PASSWORD_REQUIRED` 가 먼저다([docs/API_SPECIFICATION.md](docs/API_SPECIFICATION.md) 「연결 리소스」).
- 업그레이드: 이 런타임은 처음 시작할 때 저장소를 V3 으로 올린다. 되돌리는 기능은 없고, 이전 런타임은 V3 저장소를 막지 않고 연다. 먼저 백업한다(DEPLOYMENT 「V3 으로 올리기」).
- 사람의 결정 Q5 「허용하기 (권장)」(2026-12-25)을 [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-19 와 ADR-038 결정 8 에 적었다: 필수인 파라미터도 기본값을 가질 수 있다. P2-06a 가 구현의 읽기로 두었던 것이고 코드는 그대로다. AR-16 의 R1–R5·R7·R8·R9 와 AR-19 의 Q1–Q6 의 상태도 이 태스크에 맞췄다.
- P2-06a 의 코드 리뷰 후속(문서): ADR-038 에 나중에 넓힐 수 있는 읽기가 무엇인지 고치고 표시가 없던 더 작은 읽기 셋을 더했다(B2-R1, B2-R4, B2-R6). ADR-036 에 파서가 구문 트리에 남기지 않는 자리에서 SQL Server 의 규칙이 보지 않는 꼴(B2-R3, A2-R3), `*` 뒤에서도 버려지는 마지막 글자(B2-R5), 이름이 글의 접두사와 같은 열에 붙여 쓴 문자열 별칭(`SELECT x'a' FROM t`)의 알려진 잘못된 거부와 피하는 법(B2-R7)을 적었다. 뒤의 둘은 단위 시험도 더했다. 아래 P2-06a 의 글에서 고친 수를 다섯으로 바로잡고, 커밋된 적이 없는 중간 상태를 말하던 반 문장을 뺐다(B2-R2, B2-R8). SQL Server 의 `X'…'` 거부(D-P206-11)를 SECURITY, BACKLOG P205-1, README, ARCHITECTURE 에도 적었다.
- 저장소의 실패를 가르는 코드(BUSY 와 FAILED)를 `StoreFailures` 하나로 옮겼다. 연결 저장소와 SQL 정의의 저장소가 함께 쓴다. 연결 저장소의 답과 로그는 그대로다.
- `spring.datasource.hikari.data-source-properties` 로 줄 수 없는 이름에 `secure_delete` 가 더해졌다.
- 사람의 결정 Q6 「지울 수 있게 (권장)」(2026-12-25)을 AR-19 에 적었다: 지난 버전만 쓰는 연결은 지울 수 있고, 이력에는 그 연결의 ID 만 남는다.
- application 에 `src/testFixtures` 를 두었다(Gradle 의 `java-test-fixtures`). 메모리 저장소와 SQLite 저장소가 같은 계약 시험(`SqlDefinitionRepositoryContract`)을 돌린다. 실행 JAR 에는 들어가지 않는다.
- P2-06a 의 커밋 표시: P2-06a 를 361b21b (2026-12-25)로 적었다. 공개 저장소의 커밋은 b1a7696(풀 리퀘스트 #3, fast-forward 병합)이다. CI 실행 51728935548(풀 리퀘스트)을 BACKLOG CI-1·P112F-4, TEST_PLAN 「CI」, README, ARCHITECTURE, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md), ADR 목록, 아래 P2-06a 의 「남은 것」에 적었다. 병합 뒤 main 의 실행 51730958338 은 3회차에 세 작업이 모두 성공했다(앞의 두 회차에서 macOS 작업이 러너를 받지 못했다). 그 결과는 BACKLOG CI-1, TEST_PLAN 「CI」, README, ADR-020, 아래 P2-06a 의 「남은 것」에 적었다.

##### 보안

- 런타임이 저장한 SQL 은 그 연결의 DB 종류로 SQL 검사기를 지난 것이다. 이것은 저장 유스케이스가 지킨다. 데이터베이스는 버전에 적힌 종류가 연결의 종류와 같은지만 지킨다. 저장된 SQL 을 믿지는 않는다: 실행하기 전의 검사는 그대로다.
- 저장소, WAL, 모든 백업에 SQL 원문, 기본값, 검증 규칙, 설명이 평문으로 있다. 지키는 것은 파일 권한뿐이다. SQL 에 비밀 값을 적지 않는다.
- 지운 SQL 정의의 글과, 지우거나 바꾼 연결의 비밀번호 암호문의 자리를 0 으로 덮는다(`secure_delete=ON`). 기동할 때 풀 연결마다 확인하고, 다른 값이면 기동을 거부한다. 전에 비운 자리, WAL, 전에 만든 백업, SQLite 가 행을 옮기고 남긴 드문 옛 자리는 덮지 않는다. DB 파일에 남은 것은 `VACUUM` 으로 없앤다([docs/SECURITY.md](docs/SECURITY.md) 「SQL 정의의 저장」).
- SQL 정의에 쓴 글은 로그, 예외의 메시지, `toString` 에 없다. 루트나 `org.springframework` 를 TRACE 로 낮춰도 저장하는 비밀번호의 암호문과 SQL 정의의 글이 나오지 않는다(Queen 의 정함 D-P206-3). `StatementCreatorUtils` 의 이름을 적어 직접 낮추면 나온다: 하지 않는다. `ConnectionPasswordLeakTest` 는 암호문이 로그에 있다고 단언하던 것을 없다고 단언하고, 고정을 걷으면 나온다는 것도 본다.
- 저장된 정의를 읽는 시간에 상한이 생겼다(위의 65,536 자). 저장된 규칙의 JSON 은 읽기 전에 길이를 본다.

##### 시험

- 새 단위 시험 클래스 여덟: `SqlDefinitionInputTest`(상한, 차례, 값마다의 거부), `SqliteSqlDefinitionSchemaTest`(Flyway 가 올린 실제 파일에서 SQL 만으로 거부와 되는 길. 외래 키의 검사를 켜고, 미루고, 버리고, 끈 네 설정에서), `SqliteSqlDefinitionRepositoryTest`(왕복, 버전, 두 저장의 경쟁, 저장과 연결의 삭제·종류 변경의 경쟁, 망가진 행), `ValidationRuleJsonTest`, `SqlDefinitionCatalogTest`(저장의 차례, 검사하는 동안의 변화), `SqlDefinitionCatalogStoreTest`(앱의 빈, 실제 검사기, 실제 파일, 네 DB 종류), `SqlDefinitionNoSqlTextTest`, `DeletedTextTest`(지운 글이 DB 파일과 백업 API 의 사본에 없음). 작은 것 둘이 더 있다: `StoreFailuresTest` 와 `InMemorySqlDefinitionRepositoryTest`(계약 시험).
- 새 통합 시험 `MetadataV3UpgradeIntegrationTest`: V2 까지의 저장소를 올린다. 있던 행은 그대로이고, 다시 시작하면 아무것도 적용하지 않고, 올린 저장소에 정의를 저장하고 읽으며, 체크섬이 다른 V3 은 포트를 열기 전에 거부한다.
- `LiteralEndCorpusTest` 가 콜론 뒤의 접두사를 고정한다. `MigrationScriptConventionTest` 는 세미콜론이 든 트리거 본문을 한 문장으로 읽는다. `SqliteTransactionBoundaryTest` 는 쓰기마다 트랜잭션 하나, 읽기마다 문장 하나임을 새 저장소에서도 보고, 커밋이 거부된 뒤에도 저장소에 쓸 수 있음을 본다. `ConnectionAdminApiTest` 는 쓰이는 연결의 409 와 그 순서를 본다.
- 게이트(macOS arm64 로컬, 2026-12-25): `build.sh` exit 0. `test.sh` exit 0: runtime 단위 10606(JUnit 파일 166 개, 건너뜀 0. P2-06a 의 8525 + domain 91 + application 38 + adapter-metadata 928 + adapter-sql 952 + adapter-web 9 + app 63), vitest 44, cargo test 79(`lib=79`). `integration.sh` exit 0: 통합 250(JUnit 파일 16 개, 실패·오류·건너뜀 0), 446 초(제한 780 초. 마지막 코드로 돌린 품질 게이트, 2026-12-26), 원격 방식. `lint.sh` exit 0(spotlessCheck, `docs-check.sh` 포함).

##### 남은 것

- SQL 정의의 관리 API 와 그 설명(P2-08, BACKLOG P206B-1, P206B-4), 요청의 값의 검증과 바인딩(P2-07, P206A-1), 저장된 SQL 의 실행(P2-09). 저장된 SQL 을 실제 업무 DB 에서 실행한 시험은 없다.
- 저장소는 저장할 때마다 커지고 버전을 지우는 길은 정의를 지우는 것뿐이다(P206B-3). 외래 키의 검사를 끄거나 버린 도구가 남긴 것(주인 없는 행, 연결을 잃은 정의, 공개하지 않은 정의)은 런타임이 치우지 않는다(P206B-2). 이전 런타임이 V3 저장소를 여는 것을 막지 않는다(P206B-5).
- 이 태스크는 b6cd4f6 (2026-12-26)로 커밋되어 공개 저장소에 풀 리퀘스트 #4 로 들어갔다(공개 커밋 ee552cd, 2026-12-26, fast-forward 병합). 풀 리퀘스트의 CI 실행 51895029319 는 1회차에 세 작업이 모두 성공했다(gates: runtime 단위 10606(JUnit 파일 166), vitest 44, cargo test 79, 통합 250(16 파일, local, 267 초); macOS vitest 44, cargo test 79; Windows vitest 44, cargo test 41). 병합 뒤 main 의 실행 51897288575 도 1회차에 세 작업이 모두 성공했다(수는 같고 통합 277 초). 그 커밋 표시와 CI 실행은 다음 태스크 P2-07a 가 적었다.

#### P2-06a 저장하는 SQL 정의의 도메인 규칙, SQL 검사기의 줄 바꿈과 탭, P2-05 의 후속 — 361b21b (2026-12-25)

태스크 T-20261224-221404-dd81. Phase 2 의 넷째 범위 태스크 P2-06(SQL 정의의 저장)을 둘로 나눈 앞쪽이다(R0 이 허용한다). P2-06a 는 저장하는 SQL 정의의 도메인 규칙과 P2-05 의 후속이고, P2-06b 는 Flyway V3, 저장소, 저장 유스케이스, 409 다. 「추가」의 도메인 규칙을 부르는 운영 코드는 아직 없다. 지금 있는 조회 경로의 동작은 「수정」의 다섯만 바뀐다. 새 의존성은 없다.

##### 추가

- 새 domain 패키지 `com.queryhub.domain.sqldefinition`. 규칙과 까닭은 새 [ADR-038](docs/ADR/ADR-038-sql-definition-domain-rules.md)에 있다.
- `ParameterDataType`: SQL 파라미터의 데이터 형식 아홉(STRING, INTEGER, LONG, DECIMAL, BOOLEAN, DATE, TIME, DATETIME, TIMESTAMP)과, 형식마다 하나뿐인 엄격한 값 읽기. 오프셋이 있는 DATETIME 과 오프셋이 없는 TIMESTAMP 는 거부한다(사람의 결정 R4). DECIMAL 은 지수를 받지 않고 숫자 65 개까지다.
- `ValidationRule`: 파라미터 하나의 검증 규칙(사람의 결정 R5). STRING 은 minLength·maxLength·pattern·allowedValues, 수는 min·max·allowedValues, 날짜와 시각은 min·max 를 쓰고 BOOLEAN 은 키가 없다. 형식에 맞지 않는 키, 거꾸로 된 범위, 형식에 맞지 않는 경계와 허용 값, 같은 값인 허용 값(DECIMAL 의 `1.0` 과 `1.00`), 다른 키를 어기는 허용 값은 규칙을 만들 때 거부한다(허용 값은 1–100 개). 값은 4,096 자까지이고 글자 수는 코드 포인트로 센다. 만들 수 없는 까닭(`ValidationRuleProblem`)과 값이 어긴 규칙(`ValidationFailure`)은 닫힌 목록이다.
- `BoundedPattern`: 검증 규칙의 정규식을 돌리는 자체 검사기(사람의 결정 「작은 검사기를 직접 만들기 (권장)」, 2026-12-25, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-19 Q4). `java.util.regex` 는 200 자 안의 패턴으로도 끝나지 않을 수 있기 때문이다. 흔한 문법만 받고 뜻은 `java.util.regex` 의 `matches()` 와 같다. 앞뒤 보기, 역참조, 게으른 되풀이 등 나머지는 규칙을 만들 때 까닭과 위치로 거부한다. 되풀이를 펼친 상태는 1,000 개까지이고, 검사의 걸음은 상태의 수 × (글자 수 + 1) 을 넘지 않는다. `BoundedPatternTest` 가 걸음을 세어 상한을 고정하고, 고정한 목록, 모든 코드 포인트, 씨앗이 고정된 무작위 짝 200,000 개(맞음 42,705)에서 자바와 답이 같음을 본다.
- SQL 정의의 값(사람의 결정 R8): `SqlCode`(영문자로 시작하는 64 자, 대소문자를 가리지 않는 키), `SqlDefinitionContent`(이름 1–100 자, 설명 1,000 자까지, SQL 1–100,000 자, 파라미터 100 개까지), 저장된 것을 읽는 `SqlDefinition` 과 `SqlDefinitionVersion`. 이름이 겹친 파라미터는 거부하고, 대소문자만 다른 이름은 다른 파라미터다. SQL 은 받은 그대로 두고, 길이는 검사기의 상한과 같은 UTF-16 문자로 센다.
- `SqlParameterDefinition`: 파라미터 정의. 기본값은 데이터 형식과 검증 규칙에 맞아야 한다. 필수인 파라미터도 기본값을 가질 수 있다(R4 는 빠진 값에 기본값을 먼저 쓴다). 목록 파라미터는 늘 필수이고 기본값이 없다(사람의 결정 「항상 필수로 (권장)」).
- `SqlParameterMatch`: SQL 의 파라미터와 정의를 견준다. 정의가 없는 이름과 쓰이지 않은 이름을 모두 한 번에 알리고, `IN (:ids)`·`NOT IN (:ids)` 밖에 쓴 목록 파라미터(R3)와, 목록의 원소가 하나뿐이어도 한 호출의 상한 2,000 개를 넘는 SQL 을 찾는다.
- `SqlDefinitionException` 과 오류 코드 `STORED_SQL_DEFINITION_INVALID`(HTTP 409, 오류 코드는 24개가 됐다). 규칙을 어긴 정의는 400 `INVALID_PARAMETER` 다. 검증 규칙을 만들 수 없다는 `ValidationRuleException` 도 이 예외라서, 규칙을 만드는 쪽이 따로 바꾸지 않아도 500 이 되지 않는다. 409 를 내는 코드는 P2-06b 가 더한다.

##### 수정

- SQL 검사기가 빈 줄 둘이 이어지거나 `GO` 나 `/` 만 있는 줄이 든 보통의 SELECT 를 거부하던 것(Queen 의 정함 D-P206-4). JSqlParser 5.4 가 그런 줄 바꿈을 문장 구분자로 읽기 때문이었다. 파서용 글(`SqlParserView`)이 코드의 LF 와 CR 을 하나마다 공백 하나로 바꾸므로, 여러 줄로 쓴 SQL 의 답은 한 줄로 쓴 같은 SQL 의 답이다([ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 10). 실행하는 SQL 은 원문이다. 줄을 나눈 `NEXT VALUE FOR` 와 `FOR UPDATE` 는 이제 정확한 이유(`FORBIDDEN_FUNCTION`, `LOCKING_CLAUSE`)로 거부하고, 글 끝에 남은 `/` 나 `GO` 는 이름으로 읽히지 않으면 `PARSE_FAILED` 다. 예외는 `WITH TIES` 를 CRLF, 빈 줄, 탭 둘로 나눈 것(`PARSE_FAILED`)이다.
- SQL 검사기가 탭으로 나눈 시퀀스의 다음 값을 받던 것(Queen 의 정함 D-P206-5). `SELECT NEXT<탭>VALUE<탭>FOR json PATH` 를 JSqlParser 는 열과 `FOR JSON` 절로 읽지만 T-SQL 의 문법으로는 시퀀스의 다음 값이고, 그 값을 쓰는 것은 부수 효과다(서버로 확인하지 않았다). P2-05 의 검사기는 네 DB 모두에서 받았다. 파서용 글이 코드의 탭도 공백 하나로 바꾸므로 이제 공백으로 쓴 글처럼 `FORBIDDEN_FUNCTION` 이다. 탭 하나로 나눈 `WITH TIES` 는 이제 공백 하나로 쓴 것처럼 받는다.
- SQL 검사기가 뒤에 공백이 오는 16 진 글을 거부하던 것(Queen 의 정함 D-P206-8, 첫 코드 리뷰 A1-R1). PostgreSQL, MariaDB, Oracle 에서 `SELECT a FROM t WHERE id = X'0A' AND b = 1` 과 `SELECT X'0A' AS x FROM t` 가 `LEXICAL_ERROR` 였다. JSqlParser 의 16 진 글 토큰이 닫는 따옴표 뒤의 공백까지 담기 때문이다. P2-05 가 검사기를 조회 경로에 연결한 뒤로 한 줄에 쓴 글을 거부했다. 이제 토큰의 끝을 따옴표로 센다. `X'0A',` 와 `(X'0A')` 는 전부터 받았다. 붙여 쓴 `X'0A'AND` 와 이어 쓴 `X'0A' '0B'` 는 그대로 거부하고, SQL Server 는 `X'…'` 를 받지 않는다(`NOT_SELECT`).
- SQL 검사기가 SQL Server 에서 JSqlParser 가 구문 트리에 남기지 않는 자리의 `X'…'` 를 받던 것(Queen 의 정함 D-P206-11). `SELECT f(1).g(X'0A') OVER () FROM t` 와 `SELECT a FROM t ORDER BY X'0A',b ORDER BY a` 를 P2-05 의 검사기는 받았다. T-SQL 의 문법으로는 구문 오류다(서버로 확인하지 않았다). T-SQL 의 16 진 글은 `0x…` 뿐이므로 이제 `X'…'` 토큰이 하나라도 있으면 `NOT_SELECT` 다. `0x0A` 와 다른 세 DB 의 답은 그대로다.
- SQL 검사기가 글의 맨 끝에 있는, 파서가 읽지 못하는 글자 하나를 못 보던 것(Queen 의 정함 D-P206-9, 첫 코드 리뷰 A1-R2). `SELECT a FROM t \` 처럼 이름 뒤에 역슬래시, NUL, U+2603, 전각 세미콜론, NBSP 같은 글자 하나가 남은 글을 네 DB 모두에서 받았다. JSqlParser 가 그 글자를 말없이 버리는데 서버는 읽는다. 해로운 쓰임은 찾지 못했다. 이제 토큰의 앞, 사이, 뒤가 공백뿐이 아니면 `LEXICAL_ERROR` 다. 글의 끝에 남은 NBSP, 전각 공백, VT, FF 도 거부하므로 지워야 한다.
- 새 단위 시험 `LiteralEndCorpusTest` 가 뒤의 세 고침을 고정한다: 접두사가 있는 글의 꼴마다 뒤가 공백, 줄 바꿈, 탭, 주석, 쉼표, 괄호, 글의 끝인 네 DB 의 답, 16 진 글 뒤에 문장이나 금지 함수를 숨긴 글, 파서가 구문 트리에 남기지 않는 자리의 `X'0A'` 와 `0x0A`, 파서가 읽지 못하는 모든 글자(U+3000 까지)로 끝나는 글. `JSqlParserContractTest` 는 끝난 뒤의 공백까지 담는 토큰이 `X'…'` 뿐임을 모든 토큰 종류에서 고정한다.
- 새 단위 시험 `LineBreakCorpusTest` 가 앞의 두 고침을 고정한다: 네 DB 의 사례와, 말뭉치의 공백을 줄 바꿈이나 탭으로 바꾸어도 답이 같다는 성질. `JSqlParserContractTest` 는 파서의 문장 구분자 토큰의 글과, 파서가 건너뛰는 글자가 공백, 탭, LF, CR 뿐임을 고정한다.

##### 변경

- 단위 시험 `SecondStatementSweepTest`(P2-05 의 네 번째 코드 리뷰 B4-R2): 이름이 `K_` 로 시작하지 않지만 글이 낱말인 토큰 종류 여섯도 훑는다. 형의 이름(`DATA_TYPE`, 44 글), 시간대가 붙은 형(`DT_ZONE`, 120 글), 문법에 이름이 없는 전문 검색의 구절 넷이다. SQL Server 의 글은 832,850 개에서 1,071,326 개가 됐고 받는 것은 없다. 클래스의 시간은 같은 머신에서 56 초에서 69 초가 됐다.
- 새 단위 시험 `everyTokenKindThatIsNotSweptHasBeenReviewed`(`ParserReadingCorpusTest`): 훑지 않는 토큰 종류 122 개를 고정한다. 파서를 올려 `K_` 로 시작하지 않는 종류가 생기면 실패한다. 형의 이름과 시간대가 붙은 형의 글도 같은 클래스가 고정한다.
- 주석(B4-R3): 줄 주석이 끝나는 글자를 Oracle(통합 시험)과 SQL Server(2022 에서 한 번 관찰)에서 「확인하지 않았다」고 적던 곳, 그리고 SQL Server 가 이름 안의 서식 문자를 모두 받지 않는다고 적던 `ParserViewGuard` 의 Javadoc 을 본 것에 맞췄다(U+FEFF 는 받고 U+200B 에서는 나눈다). 규칙은 그대로 엄격하다.
- [ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md): 맨 앞에 검사기의 겹 열다섯을 코드의 순서로 적은 표를 두었다(B4-R4). 결정 11 의 실행 계획 방법은 받은 글 201,847 개 가운데 74,117 개에서만 문장의 수를 보았다고 고쳤다(B4-R1. BACKLOG P205-1 과 아래 P2-05 의 「보안」도). 같은 결정에 MariaDB, PostgreSQL, Oracle 과의 한 번의 자동 견줌과, Oracle 23ai 가 D-P205-11 의 두 글을 거부한다는 것을 적었다.
- [ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md) 결정 11: 발견 사항과 파라미터 정의의 잘못이 어떤 코드가 되는지를 지금의 코드에 맞췄다. [ADR-033](docs/ADR/ADR-033-connection-test-write-privilege-warning.md): 조회 경로가 서버 프로그램과 서버 파일을 쓰는 문장을 거부하지 않는다고 남아 있던 글을 고쳤다.
- [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md): AR-18 에 P2-05 뒤의 사람 결정 둘(「넣지 않기」, 「금지 목록 유지 (권장)」), 새 AR-19 에 P2-06 의 사람 결정 넷(「이력도 함께 삭제 (권장)」, 「바꾸지 못하게 (권장)」, 「항상 필수로 (권장)」, 「작은 검사기를 직접 만들기 (권장)」)을 적었다. AR-16 의 R3·R4·R5·R8 은 일부 구현이 됐다.
- P2-05 의 커밋 표시: P2-05 를 57ab428 (2026-12-24)로 적었다. 공개 저장소의 커밋은 c36f50e(풀 리퀘스트 #2)다. CI 실행 51590883734(main)과 51579912581(풀 리퀘스트)을 BACKLOG CI-1, TEST_PLAN 「CI」, 아래 P2-05 의 「남은 것」에 적었고, main 의 실행은 BACKLOG P112F-4, README, ARCHITECTURE 의 미검증 줄, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md), ADR 목록에도 적었다.

##### 보안

- 정규식의 서비스 거부(ReDoS): 사용자가 준 패턴을 `java.util.regex` 로 돌리지 않는다. 자체 검사기는 되돌아가지 않고 정해진 걸음 안에 끝난다.
- SQL, 기본값, 패턴, 허용 값, 설명은 SQL 정의의 예외 메시지와 `toString` 에 없다. 메시지는 고정 문장과 필드 이름뿐이고, 어긋난 파라미터의 이름은 자료로 따로 나른다.
- 탭으로 나눈 시퀀스의 다음 값, 파서가 말없이 버리는 마지막 글자, SQL Server 에서 파서가 구문 트리에 남기지 않는 자리의 `X'…'` 를 받던 것을 닫았다(위 「수정」). SQL 을 받는 HTTP 엔드포인트는 아직 없다.

테스트(macOS arm64 로컬, 2026-12-25): `build.sh` exit 0. `test.sh` exit 0: runtime 단위 8525(JUnit 파일 156 개, 건너뜀 0. P2-05 의 5401 + domain 792 + adapter-sql 2329 + adapter-web 3), vitest 44, cargo test 79(`lib=79`). `integration.sh` exit 0: 통합 248(JUnit 파일 15 개, 실패·오류·건너뜀 0), 443 초(제한 780 초), 원격 방식. `lint.sh` exit 0(spotlessCheck, `docs-check.sh` 포함).

- 남은 것: 저장소, 저장 유스케이스, 저장할 때의 검사, 409(P2-06b), 요청의 값의 검증과 바인딩(P2-07). 목록의 모든 값에 드는 검사의 상한(BACKLOG P206A-1, P2-07), 규칙의 JSON 과 정의 전체의 상한(P206A-2, P2-06b), 규칙의 예외에 파라미터의 이름(P206A-3, P2-06b). 도메인 규칙은 실제 DB 나 저장소로 시험하지 않았다. 이 태스크는 361b21b (2026-12-25)로 커밋되어 공개 저장소에 풀 리퀘스트 #3 으로 들어갔다(공개 커밋 b1a7696, 2026-12-25, fast-forward 병합). 풀 리퀘스트의 CI 실행 51728935548 은 1회차에 세 작업이 모두 성공했다(gates: runtime 단위 8525(JUnit 파일 156), vitest 44, cargo test 79, 통합 248(15 파일, local, 241 초); macOS vitest 44, cargo test 79; Windows vitest 44, cargo test 41). 병합 뒤 main 의 실행 51730958338 은 3회차에 세 작업이 모두 성공했다. Linux 와 Windows 작업은 1회차에 성공했고, macOS 작업은 1회차와 2회차에 러너를 받지 못했다(돌린 단계 0개). 수는 풀 리퀘스트의 실행과 같고 통합은 281 초였다. 그 커밋 표시와 CI 실행은 다음 태스크 P2-06b 가 적었다.

#### P2-05 SQL 검사기를 조회 경로에 연결, 세션 따옴표 모드의 고정, P2-04 의 커밋 표시와 CI 실행 — 57ab428 (2026-12-24)

태스크 T-20261223-182753-f220. Phase 2 의 셋째 범위 태스크다. 사람의 결정 R9 「파서 규칙으로 모두 막는다」(2026-12-19, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-16)에 따라 P2-04 의 SQL 검사기를 읽기 전용 조회 경로에 연결한다: 조회 유스케이스가 모든 실행 전에, 비밀번호의 복호화와 풀보다 먼저 검사한다([ADR-032](docs/ADR/ADR-032-read-only-query-path.md) 결정 12, [ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md)). 계획 중 사람의 결정 「조회마다 고정 (권장)」(2026-12-23, AR-18)을 받아 서버의 세션 따옴표 모드를 조회마다 맞춘다. 연결하기 전에 P2-04 의 네 번째 코드 리뷰가 남긴 C4A-1–C4A-4 를 고쳤다. 개발 1회차의 코드 리뷰(2026-12-24)는 연결한 검사기에서 PostgreSQL 의 열 표기로 금지 함수를 부르는 우회를 찾았고, 2회차가 그것과 리뷰의 나머지 지적을 고쳤다. 2회차의 코드 리뷰(2026-12-24)는 SQL Server 에서 구분자 없는 둘째 문장이 숨는 우회를 찾았고, 3회차가 그것과 나머지 지적을 고쳤다. 3회차의 코드 리뷰(2026-12-24)는 SQL Server 에서 두 갈래(숫자에 붙은 낱말, `SEL`)를 더 찾았고, 사람이 「고치고 계속 (권장)」과 「임시로 띄워 확인 (권장)」을 골라(AR-18) 4회차가 고치고 SQL Server 2022 에서 한 번 확인했다(아래 「보안」). 저장할 때의 검사(P2-06)와 SQL 을 실행하는 HTTP 엔드포인트(P2-08, P2-09)는 아직 없다. 새 의존성은 없고 게이트 스크립트, `.github/`, desktop, deploy, `runtime/gradle` 은 바꾸지 않았다.

##### 추가

- 조회 유스케이스 `RunReadOnlyQueryUseCase(catalog, inspector, executor)`: 행 검사 뒤, 복호화 앞에 그 행의 DB 종류로 SQL 원문을 검사한다. 거부하면 복호화, 풀, 실행기, 소비자에 닿지 않는다. 버전이 바뀐 다시 하기에서는 새 행의 종류로 다시 검사한다. 실행기에 가는 SQL 은 검사한 원문 그대로다.
- 분류 `QueryFailureKind.SQL_REJECTED`(고정 메시지)와 `QueryFailedException.rejectionReason()`(이유 코드 열넷 가운데 하나), 오류 코드 `SQL_REJECTED`(HTTP 400, 오류 코드는 23개가 됐다). 예외와 로그에 SQL 이 없다. 이 400 을 내는 엔드포인트는 아직 없다.
- `DatabaseProviderConfiguration` 의 `SqlInspector` 빈. `application.yml` 의 `logging.level.net.sf.jsqlparser: "off"`(지금 검사기의 길에서 파서가 남기는 줄은 0 이다. 로그 수준을 낮추거나 파서를 올릴 때를 위한 대비다). 네 JDBC 드라이버의 로거 `org.mariadb.jdbc`, `org.postgresql`, `oracle`, `com.microsoft.sqlserver.jdbc` 는 WARN 으로 고정한다(2회차): 루트를 TRACE 로 낮춰도 드라이버가 실행한 SQL 을 로그로 남기지 않는다.
- ArchUnit R13: 운영 코드에서 `QueryExecutor.execute` 와 `ConnectionCatalog.openPoolForQuery` 는 조회 유스케이스만, `HikariConnectionPools.getConnection` 은 `adapter.dbprovider` 만 부른다(뒤의 것은 2회차. 고의 위반 픽스처와 자기 검사 포함). 그 패키지 안의 코드, 리플렉션, 풀을 거치지 않는 연결은 보지 않는다.
- 세션 따옴표 모드의 고정(사람의 결정 「조회마다 고정 (권장)」): PostgreSQL 은 조회마다 `SET standard_conforming_strings = on`, MariaDB 는 세션 `sql_mode` 에서 `ANSI_QUOTES`, `NO_BACKSLASH_ESCAPES` 와 `ANSI_QUOTES` 를 함께 켜는 묶음 모드 여섯을 뺀다. 두 DB 에서 조회마다 왕복이 하나 는다. SQL Server 의 `QUOTED_IDENTIFIER` 는 기록만 했다.
- 통합 시험: 세 DB 에서 Phase 1 의 여섯 우회 SQL 을 유스케이스에 보내 거부와 부수 효과 없음(표·행·파일 없음, 풀 닫힘, 서버 세션 0)을 보고, 따옴표 모드를 바꾼 서버에서 고정이 있을 때와 없을 때를 견주고, 검사기의 가정을 서버의 답과 나란히 고정하고, PostgreSQL 의 금지 목록을 `pg_proc` 의 volatile 함수(contrib 포함 313 이름, 이름마다 호출 표기와 두 열 표기)와 대조한다. 2회차는 열 표기를 실제 PostgreSQL 에서 보는 시험 둘, MariaDB 의 `<시퀀스>.nextval`, 세 DB 에서 받은 SQL 이 로그에 없음을 보는 시험을 더했다([docs/TEST_PLAN.md](docs/TEST_PLAN.md)).
- SQL Server 의 낱말과 모양 규칙 `SqlServerSelectRules`(3회차, [ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 12, Queen 의 정함 D-P205-7): 다른 규칙이 모두 받은 뒤에 T-SQL 의 SELECT 하나에 있는 예약어, 연산자, 절만 받고 나머지는 `NOT_SELECT` 다. 막는 목록이 아니라 허용 목록이고, 파서를 올려 노드나 필드가 늘면 시험이 실패한다. 단위 시험 `SecondStatementSweepTest` 는 파서의 모든 키워드의 모든 글 뒤에, 그리고 숫자에 붙여서(4회차) T-SQL 문장을 놓은 글 832,850 개에서 받는 것이 없음을 본다. 이 시험 때문에 `adapter-sql` 의 단위 시험은 약 1 분 길어졌다.
- 네 DB 모두에서 도는 토큰 규칙 둘(4회차, ADR-036 결정 2·10): 숫자에 빈틈없이 붙은 낱말은 `LEXICAL_ERROR`(D-P205-12. MariaDB 에서는 낱말 바로 뒤의 `.5` 도, D-P205-15), 파서가 `SELECT` 로 읽은 `SEL` 은 `NOT_SELECT`(D-P205-13). 새 시험 `ParserReadingCorpusTest`.

##### 변경

- `ConnectionCatalog.openPoolForQuery` 는 필수 인자 `Consumer<DatabaseType> beforeDecryption` 을 받는다. 인자 둘짜리 형태는 없앴다(검사 없이 풀을 여는 길을 두지 않는다). 이유 enum `SqlRejectionReason` 은 `com.queryhub.domain.sql` 로 옮겼다(상수와 순서는 그대로).
- 실행기는 SQL 을 검사한 DB 종류의 풀에서만 연결을 빌린다(`HikariConnectionPools.lease(id, type)`, 2회차, Queen 의 정함 D-P205-4). 검사와 실행 사이에 행의 종류가 바뀌어 다른 종류의 풀이 열렸으면 연결을 쓰지 않고 `CONNECTION_FAILED` 로 끝낸다.
- 금지 함수 목록: PostgreSQL 45 → 74, Oracle 5 → 11, SQL Server 5 → 8, MariaDB 11 → 14 항목. 앞부분은 C4A-2·C4A-3·C4A-4(`spider_*`, `mroonga_command`, `heap_force_*`, `fn_get_audit_file`, `olap_table` 등), PostgreSQL 의 19 개는 `pg_proc` 대조가 찾은 것(`pg_read_file_old`, `pg_hba_file_rules`, `pg_export_snapshot`, `lowrite` 등), Oracle 의 `urifactory` 와 `bfilename` 은 서버의 관찰이 찾은 것이다. `bfilename` 을 더하고(D-P205-1) `setseed`·`set_limit`·`bt_index_parent_check` 를 두는 것(D-P205-2)은 Queen 의 정함이고 사람의 결정이 아니다. 3회차가 여섯을 더했다(`wsrep_sync_wait_upto_gtid`, `olap_condition`, `olap_expression`, `ftpuritype`, `run_command_on_*`, `query_export_to_s3`. D-P205-9, 하는 일은 일반 지식이고 관찰하지 않았다).
- Phase 1 의 조회 고정 시험 가운데 검사기가 거부하는 SQL 은 검사기를 일부러 건너뛰는 실행기 수준으로 옮겼다. 기대값은 바꾸지 않았다: 실행 틀(층 2)만의 동작을 보이는 증거이고 위 통합 시험의 대조다.
- 새 잘못된 거부: 더한 항목과 이름이 같은 사용자 함수, 씨앗을 정한 표본 추출(`setseed`), BFILE 위치를 만드는 조회, ORACLE·MSSQL 에서 유니코드의 다른 십진 숫자로 시작하는 이름. 2회차부터 PostgreSQL 에서 목록에 맞는 이름의 열을 한정해서 쓴 것(`t.nextval`, `l.lo_orderkey`. 한정하지 않은 이름, 열 별칭 목록, 부분 질의에서 이름 바꾸기는 받는다)과 `COLLATE <스키마>.<목록의 이름>`, 네 DB 에서 목록의 이름을 열 목록이 있는 CTE 의 이름으로 쓴 것(`WITH sleep(a) AS …`)도 거부한다. 3회차부터 SQL Server 에서 파서가 다른 DB 의 연산자나 절로 읽는 이름을 쓴 글 일부(`ORDER BY interval DESC`, `prior + 1`, `FROM only x`, `FROM t final`, `AS` 없는 별칭 `isnull`. 대괄호나 `AS` 를 쓰면 받는다)와 Oracle 에서 이름이 `nextval` 인 표나 속성을 한정해서 쓴 것, 한 부분이 `dbms_`·`utl_` 로 시작하는 표나 스키마의 이름을 점으로 이어 쓴 것(`FROM app.dbms_log`, `FROM dbms_app.t`, `dbms_log.*`)도 거부한다. SQL Server 에서 받던 다른 DB 의 문법(`LIMIT`, `DIV`, `::`, `NATURAL JOIN` 등)도 이제 거부한다. 4회차부터 네 DB 모두 숫자에 붙여 쓴 낱말(`1.5a`, `1.5AS x`, `1.5FROM t`, Oracle 의 `1.5f`·`1.5d`. 띄어 쓰면 받는다)과 이름이 `sel` 인 한정한 열과 파라미터(`t.sel`, `:sel`)도 거부한다. P2-04 부터 있었지만 적지 않았던 둘도 적었다: SQL Server 의 `FROM t LEFT MERGE JOIN u`(`OUTER` 나 표의 별칭을 쓰면 받는다)와 네 DB 의 `CURRENT_DATE()`·`CURRENT_TIMESTAMP()`(괄호를 빼면 받는다)(ADR-036 「결과」).
- [docs/BACKLOG.md](docs/BACKLOG.md): medium 7 건(P112B-1, P112B-10, P112B-11, P112B-12, P112C-1, P112C-11, P112C-12)과 P112C-2, P112C-3, P112G-2 를 완료로 옮겼다. SQL Server 의 세 건은 시험이 단위 시험만이다(P112C-1 의 구분자 없는 꼴은 SQL Server 2022 에서 한 번 보았다). P112B-4 와 P112B-6 은 사용자 정의 함수 등으로 좁혀 열어 두었다. 새 행은 P205-1(파서 우회의 남는 위험과 서버로 보지 않았거나 한 번만 본 가정)과 P205-2(Oracle·MariaDB·SQL Server 의 목록을 서버의 카탈로그와 대조하는 시험이 없다)다. 3회차는 P112C-1 의 근거를 채우고, P112B-4 에 `LAST_INSERT_ID(n)` 을, P205-1 에 세 번째 갈래의 차이를, P205-2 에 읽기만 해도 계수기를 지우는 MariaDB 의 표와 이름 몇을 적었다. 4회차는 P205-1 의 차이를 다섯 갈래로 정리하고 SQL Server 에서 본 것과 보지 않은 것을 나눠 적었다. 열린 항목은 119 에서 111 이다. P112B-16(풀과 행 버전의 경쟁)은 버전의 경쟁이 남아 열어 두고, 다른 종류의 DB 로 가는 결과만 닫았다고 적었다.
- P112G-2(Gradle 의존성 검증이 의존성 캐시가 빈 CI 에서 통과하는가)를 닫았다: P2-04 가 빌드 파일을 바꿔 캐시 키가 바뀌었고, 풀 리퀘스트의 실행 51236373268 과 main 의 실행 51282989719 의 `gates` 가 `gradle cache is not found` 뒤에 의존성을 모두 받아 검증을 켠 채 통과했다. 비어 있던 것은 의존성 캐시이고 Gradle wrapper 의 캐시는 복원됐다. ADR-020, ADR-035, ADR 목록, README, TEST_PLAN 의 「아직 없다」를 고쳤다. 앞선 실행의 기록과 Phase 1 보고는 그때의 상태로 두었다.
- P2-04 의 커밋 표시: P2-04 를 927352a (2026-12-23)로 적었다(이 파일의 P2-04 제목, README, ADR-004, ADR-035, ADR-036, ADR-037, ADR 목록, ARCHITECTURE, BACKLOG, REQUIREMENTS, TEST_PLAN). 공개 저장소의 커밋은 b1cd218(풀 리퀘스트 #1)이다.
- 문서(CI): P2-04 코드의 CI 실행 51282989719 를 적었다(BACKLOG CI-1·P112F-4, TEST_PLAN 「CI」(실행 50494732360 은 「앞선 실행」으로), README, ARCHITECTURE 의 미검증 줄, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md)과 ADR 목록, 아래 P2-04 의 「남은 것」).
- P2-04 의 네 번째 코드 리뷰의 후속: 이 파일의 P2-04 항목에서 D-C4-2 가 Queen 의 정함이라고 적었다(리뷰 B I1). 리뷰 B 의 R1–R3 은 시험을 고쳤다(붙여 쓴 연산자와 접미사의 거부를 고정, `f@lnk(1)` 을 「알려진 잘못된 거부」로, NBSP 를 `\uXXXX` 로). C4A-5(첫 글자 규칙이 서버와 정확히 같지 않은 곳)와 C4A-6(JDK 의 유니코드 판)은 ADR-036 결정 10 에 적었다. 리뷰 B I2(시험 도우미의 정리)는 하지 않았다.
- 문서: ADR-036(결정 1–7·9·10, 새 결정 11·12, 「결과」, 「근거」), ADR-032(새 결정 12), ADR-004, ADR-031, ADR-037, REQUIREMENTS AR-16 의 상태와 새 AR-18, SECURITY(드라이버의 로그 표 포함), DEPLOYMENT(드라이버 로거의 수준), DATABASE_SUPPORT, API_SPECIFICATION, ARCHITECTURE(R13, `SqlInspector` 포트 줄, Phase 2 표), TEST_PLAN, README. 빌드 파일과 Javadoc 에서 P2-05 를 앞일로 적은 주석을 고쳤다.

##### 보안

- SQL Server 의 숨은 둘째 문장(2회차의 코드 리뷰가 찾아 3회차에 닫음, 심각도 high): JSqlParser 는 `DIV`, `XOR`, `LIMIT`, `REGEXP`, `INTERVAL` 같은 낱말을 연산자나 절로 읽지만 T-SQL 에서는 별칭이 될 수 있는 이름이다. 그래서 `SELECT 1 div EXEC('COMMIT; DELETE FROM t')` 를 검사기가 받았다. 뒤의 문장이 실행되면 `EXEC` 의 글이 모든 규칙을 지난다. 아직 릴리스한 버전이 없고 SQL 을 받는 HTTP 엔드포인트도 없다. 고친 규칙은 위 「추가」의 `SqlServerSelectRules` 다.
- 숫자에 붙은 둘째 문장과 `SEL`(3회차의 코드 리뷰가 찾아 4회차에 닫음, 심각도 high 와 medium): SQL Server 는 `SELECT 1.5EDELETE FROM t` 를 숫자 `1.5E` 와 `DELETE FROM t` 로 읽는데 JSqlParser 는 숫자와 별칭 `EDELETE` 로 읽어 검사기가 받았다. `SEL 1` 은 JSqlParser 에게만 SELECT 이고 SQL Server 에게는 이름이 `sel` 인 프로시저의 실행이다.
- SQL Server 의 한 번의 확인(사람의 결정 「임시로 띄워 확인 (권장)」, 2026-12-24): 임시 컨테이너의 SQL Server 2022(16.0.4335.5)에서 위의 우회들이 사실임을 보았다(숨은 DELETE 가 행을 지웠고 프로시저가 실행됐다). 자동으로 만든 글을 서버와 견주어, 고치기 전의 검사기는 `1.5E` 와 `SEL` 의 두 원인에서만 걸렸고 고친 뒤에는 걸린 글이 없었다. 구문만 보는 방법은 받은 글 244,094 개에서 둘째 문장을 찾지 못했다(5 개는 정하지 못함). 실행 계획의 방법은 받은 글 201,847 개 가운데 74,117 개에서만 문장의 수를 보았다: 나머지는 서버가 거부했고, 적어도 86,957 개는 모르는 이름 때문이며, 이름 오류는 둘째 문장을 가릴 수 있다. 방법과 한계는 ADR-036 결정 11 에 있다. 저장소와 CI 에는 되풀이하는 시험이 없고(R11), 조회 경로 자체는 서버로 보지 않았다(P112C-5).
- MariaDB 의 공유 잠금(3회차의 개발이 찾음, D-P205-10): 이름이 `value` 인 표에서 `SELECT a FROM value LOCK IN SHARE MODE` 를 파서가 값의 목록으로 읽어 검사기가 받았다. `mariadb:12.3` 의 읽기 전용 트랜잭션에서 행이 잠기는 것을 한 번 보았다. 지금은 `LOCKING_CLAUSE` 다(단위 시험만).
- 파서가 빠뜨리는 시퀀스 식(2회차의 코드 리뷰가 찾음, D-P205-8): `SELECT f(1).g(NEXT VALUE FOR s) OVER ()` 의 식도 토큰에서 찾아 네 DB 모두 거부한다. 이런 글을 실행하는 서버는 보지 못했다. 빠뜨린 자리의 PostgreSQL 열 표기는 토큰에서 찾지 않고 서버가 구문 오류로 거부하는 것에 기댄다(통합 시험이 고정한다).
- 파서가 빠뜨리는 Oracle 의 괄호 없는 호출(3회차에 문서를 맞추면서 찾음, D-P205-11): 패키지 함수는 괄호 없이 부를 수 있는데 `SELECT f(1).g(dbms_random.value) OVER () FROM dual` 의 호출은 구문 트리에 없어 검사기가 받았다. 지금은 토큰에서 점으로 이은 이름 전체를 보고 거부한다(단위 시험만). Oracle 23ai 도 이 글을 거부하는 것을 나중에 한 번 보았다(ADR-036 결정 11).
- PostgreSQL 의 열 표기(1회차의 코드 리뷰가 찾아 2회차에 닫음, 심각도 high): PostgreSQL 은 인자 하나짜리 함수를 `x.f` 와 `(식).f` 로도 부르는데 검사기는 이것을 열로 보고 받았다. `postgres:16-alpine`(16.16)에서 LOGIN 만 있는 계정이 읽기 전용 트랜잭션에서 이 표기로 글 안의 SQL 을 실행하고(`ts_stat`), rollback 뒤에도 남는 세션 잠금을 잡는 것(`pg_advisory_lock`)을 확인했다. 아직 릴리스한 버전이 없고 SQL 을 받는 HTTP 엔드포인트도 없다. 지금은 JSqlParser 가 점 뒤의 이름을 두는 네 자리(한정한 열, 필드 접근, `:p.f` 의 매개변수 이름, 함수의 속성)를 모두 목록과 맞춘다(Queen 의 정함 D-P205-3).
- 파서가 빠뜨리는 호출(2회차의 개발이 찾음): JSqlParser 5.4 는 `OVER`, `FILTER`, `WITHIN GROUP` 앞의 함수에서 속성과 이름 붙은 인자를 버려, 그 안의 금지된 호출이 구문 트리에 없었다. 이런 호출을 실행하는 서버는 보지 못했다(PostgreSQL, Oracle, MariaDB 는 모두 오류, SQL Server 는 미확인). 파서가 읽은 토큰에서 목록의 이름 바로 뒤에 `(` 가 오면 네 DB 모두 거부한다(D-P205-6).
- C4A-1: ORACLE 과 MSSQL 에서 따옴표 없는 이름의 첫 글자는 유니코드의 어떤 십진 숫자도 아니어야 한다(코드 포인트로 본다). `SELECT <U+0661>DELETE FROM t`(SQL Server)가 ACCEPT 였고 지금은 `LEXICAL_ERROR` 다. 보조 평면의 숫자(U+1D7CF)는 JSqlParser 가 읽지 못해 `PARSE_FAILED` 다.
- 따옴표 모드: P2-04 의 검사기가 받는 SQL 이 `standard_conforming_strings=off` 인 역할의 PostgreSQL 에서 행을 커밋하고, `NO_BACKSLASH_ESCAPES`·`ANSI_QUOTES`·`ORACLE` 모드의 MariaDB 에서 파일을 쓰는 것을 고정을 뺀 대조로 보았다. 고정하면 모두 글로 읽힌다.
- 서버의 관찰(PostgreSQL 16.16, MariaDB 12.3, Oracle 23ai Free 의 시험 이미지): 검사기가 주석이나 문자열로 본 자리에서 서버가 코드를 실행한 줄은 없었다. U+017F 로 쓴 `ſleep(0)` 이 MariaDB 에서 `SLEEP` 을 실행하고 `dbmſ_random` 이 Oracle 에서 돈다는 것을 확인했다. 둘 다 이미 거부한다.
- 남는 위험: 찾지 못한 파서 우회가 있을 수 있다(P205-1. MariaDB 의 `character_set_client` 를 로그인 뒤에 바꾸는 서버도 여기에 적었다, 추론). 사용자 정의 함수와 자율 트랜잭션은 막지 못한다(P112B-4, P112B-6). SQL Server 는 버전 하나에서 한 번 보았을 뿐이고 되풀이하는 시험이 없다(R11). 읽기 전용 계정을 권장한다.

테스트(macOS arm64 로컬, 2026-12-24): `build.sh` exit 0. `test.sh` exit 0: runtime 단위 5401(JUnit 파일 148 개, 건너뜀 0. P2-04 의 4258 + adapter-sql 1081 + application 23 + domain 15 + provider-mariadb 14 + app 8 + adapter-dbprovider 1 + adapter-web 1), vitest 44, cargo test 79(`lib=79`). `integration.sh` exit 0: 통합 248(JUnit 파일 15 개, 실패·오류·건너뜀 0), 483 초(제한 780 초), 원격 방식. `lint.sh` exit 0(spotlessCheck, `docs-check.sh` 포함). 이 태스크의 게이트 실행 수는 Queen 의 품질 게이트가 센다.

- 남은 것: 저장할 때의 검사와 SQL 정의의 저장(P2-06), 값의 바인딩과 드라이버의 `{…}` 이스케이프(P2-07). 받는 SQL 에 `:name` 이 있으면 P2-07 전에는 드라이버나 서버의 오류로 끝난다. BACKLOG P112B-4, P112B-6, P205-1, P205-2. 이 태스크는 57ab428 (2026-12-24)로 커밋되어 공개 저장소에 풀 리퀘스트 #2 로 들어갔다(공개 커밋 c36f50e, 2026-12-24, fast-forward 병합). 그 커밋 표시와 CI 실행은 다음 태스크 P2-06a 가 적었다. 풀 리퀘스트의 CI 실행 51579912581 은 3회차에, 병합 뒤 main 의 실행 51590883734 은 2회차에 세 작업이 모두 성공했다(2026-12-24). 앞 회차들에서는 macOS 작업이 러너를 받지 못했고(작업은 돌지 않았다), Linux 와 Windows 는 두 실행 모두 1회차에 성공했다. 두 실행의 수는 같다(gates: runtime 단위 5401(JUnit 파일 148), vitest 44, cargo test 79, 통합 248(15 파일, local, 291 초와 267 초); macOS vitest 44, cargo test 79; Windows vitest 44, cargo test 41).

#### P2-04 SQL 검사기(JSqlParser 5.4), P2-03 리뷰 후속, P2-03 의 커밋 표시와 CI 실행 — 927352a (2026-12-23)

태스크 T-20261219-225007-6648. Phase 2 의 둘째 범위 태스크다. 사람의 결정 R1·R9·R10(2026-12-19, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-16)에 따라 SQL 원문이 SELECT 한 문장인지 보는 검사기를 더한다([ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md)). 검사기를 조회 경로에 연결하는 것(P2-05)과 저장할 때의 검사(P2-06)는 아직 없다. 먼저 P2-03 코드 리뷰 3회차의 후속 C3-R1·C3-R2·C3-R3·C3-R5 를 고친다(C3-R4 는 P2-07). 새 의존성은 JSqlParser 5.4 하나다(Maven Central 에서 받음, R1 의 승인). 계획 중 사람의 결정 Q1 「P2-05 로 미룸 (권장)」과 Q2 「거부 (권장)」(2026-12-20, AR-17)를 받았다. 첫 코드 리뷰(2026-12-20)가 검사기를 우회하는 입력을 찾았고, 개발 2회차가 사람의 결정 Q3 「렉서로 정규화 (권장)」(2026-12-20, AR-17)에 따라 고쳤다(아래 「보안」). 두 번째 코드 리뷰(2026-12-23)의 지적은 3회차가 고쳤다. 세 번째 코드 리뷰(2026-12-23)도 우회를 찾았고, 사람은 「개발 계속 (권장)」(2026-12-23, AR-17)을 골라 4회차가 고쳤다. 조회 경로(`application.query`, `adapter-dbprovider`, `provider-*` 의 main 코드), 게이트 스크립트, `.github/`, desktop, deploy 는 바꾸지 않았다.

##### 추가

- application 의 새 패키지 `com.queryhub.application.sql`: 포트 `SqlInspector`(`inspect(DatabaseType, String)`, `MAX_SQL_LENGTH` = 100,000), 결과 `SqlInspection`(ACCEPT 와 파라미터 이름, 또는 REJECT 와 이유 하나. SQL 을 담지 않고 `toString` 은 판정과 이유 또는 수만 보인다), 이유 `SqlRejectionReason` 열넷(`EMPTY_SQL`, `SQL_TOO_LONG`, `LEXICAL_ERROR`, `EXECUTABLE_COMMENT`, `MULTIPLE_STATEMENTS`, `POSITIONAL_PARAMETER`, `INVALID_PARAMETER_NAME`, `PARSE_FAILED`, `PARSE_TIMEOUT`, `NOT_SELECT`, `DATA_MODIFYING_CTE`, `SELECT_INTO`, `LOCKING_CLAUSE`, `FORBIDDEN_FUNCTION`).
- 새 Gradle 모듈 `runtime/adapter-sql`(`com.queryhub.adapter.sql`)의 `JSqlParserSqlInspector`: null 은 고정 메시지의 `NullPointerException`, 100,000 자를 넘으면 렉서 전에 `SQL_TOO_LONG`, 렉서의 발견 사항(끝의 `;` 하나도 `MULTIPLE_STATEMENTS`, Q2), 렉서가 만든 파서용 글의 경계 검사(Q3, 아래 「보안」), 그 글을 읽는 JSqlParser 5.4 의 파싱(호출마다 이름이 `qh-sql-inspector-N` 인 데몬 스레드, 제한 시간 5,000 ms, JVM 전체에서 8 개까지), 문장의 구조(허용 목록이 있는 직접 만든 순회. 모르는 노드는 `NOT_SELECT`), DB 별 금지 함수(`ForbiddenFunctions`)의 순서로 본다. 예외는 모두 이유 코드가 되고, SQL 은 예외·로그·`toString` 에 남지 않는다. 실행하는 SQL 은 원문이다. Spring 빈은 아직 없다(P2-05).
- 의존성: `runtime/gradle/libs.versions.toml` 에 `jsqlparser = "5.4"`(`com.github.jsqlparser:jsqlparser`. LGPL-2.1/Apache-2.0 이중 라이선스이고 Apache-2.0 쪽으로 쓴다). `adapter-sql` 은 `implementation`, `app` 은 모듈과 `testImplementation`(ArchUnit 픽스처)이다. `settings.gradle` 은 include 목록에 `'adapter-sql'` 만 더했다.
- ArchUnit R12: `net.sf.jsqlparser..` 는 `com.queryhub.adapter.sql..` 만 쓴다(`ArchitectureRules`, `ArchitectureTest`, 고의 위반 픽스처 둘과 `ArchitectureRulesSelfTest`).
- domain `com.queryhub.domain.sql` 의 파서용 글 `SqlParserView` 와 `NamedParameterSql.parserView()`(Q3): 렉서가 적은 주석·문자열·따옴표 식별자의 구간으로 SQL 파서에게 줄 글을 만든다. 렉서(`SqlLexer`)는 그 구간을 적게 됐고, 읽기와 발견 사항은 그대로다. 경계 검사 `ParserViewGuard` 는 `adapter-sql` 에 있다.
- 렉서의 새 렉서 오류 `AMBIGUOUS_COMMENT_END`(두 번째 코드 리뷰 뒤, Queen 의 정함 D-C3-1): MariaDB·Oracle·SQL Server 의 줄 주석(`--`, MariaDB 의 `#`) 안의 홀로 선 CR, VT, FF, NEL, LS, PS, NUL 마다 하나다(여는 `--`·`#` 바로 뒤의 NUL 도). 서버가 그 글자에서 줄 주석을 끝내는지가 MariaDB(`\n` 과 NUL 에서만 끝낸다) 말고는 확인되지 않았기 때문이다([ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md) 결정 5·6, 아래 「보안」).
- 렉서의 새 렉서 오류 `UNPAIRED_SURROGATE`(C3-R1): 모든 DB 에서 자리와 관계없이 짝이 맞지 않는 UTF-16 서로게이트마다 하나다. 서버는 드라이버가 보낸 UTF-8 바이트를 읽고 Java 는 그런 글자를 `?` 로 바꾸기 때문이다([ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md) 결정 5).
- 시험: `adapter-sql` 의 1145 건(DB 종류별 받는 코퍼스와 거부 코퍼스, DB 종류별 줄 주석의 끝, DB 종류별 이름 토큰의 글자(4회차, 488 건), BACKLOG 의 medium 7 건의 SQL 원문과 구분자 없는 T-SQL batch, 금지 함수의 위치와 철자와 목록 사본과 SQL 글을 실행하는 함수, 중첩 위치와 규칙의 우선순위, 글 필드 목록의 감사, 파서용 글의 경계 검사, 검사기 설정에서 JSqlParser 의 토큰 규칙, 주석·문자열 경계의 성질 시험, 길이·제한 시간·스레드 상한, 로그·예외·`toString` 에 SQL 이 없음), `SqlInspectionTest` 8 건, 렉서의 새 시험 46 건(C3-R1–C3-R3 의 16 건과 줄 주석의 끝 30 건), 파서용 글의 `SqlParserViewTest` 41 건, 차분 시험 2 건, ArchUnit 2 건([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」의 P2-04 주).
- [ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md)(승인됨, 일부 구현): 규칙의 순서, 파서 설정과 제한, 순회, DB 별 금지 함수 목록, 파서용 글(Q3), JSqlParser 5.4 가 읽지 못하는 문법, 알려진 잘못된 거부, 남는 위험. [ADR 목록](docs/ADR/README.md)에 행을 더하고 번호를 남겨 둔다는 문장을 바꿨다.
- [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-17: 사람의 결정 Q1·Q2·Q3(2026-12-20)과 세 번째 코드 리뷰 뒤의 「개발 계속 (권장)」(2026-12-23), 2·3·4회차의 Queen 의 정함.

##### 변경

- 렉서(C3-R2, C3-R3): PostgreSQL 의 E 문자열 규칙 E3 를 좁혔다. `''` 뒤의 역슬래시는 따옴표를 숨길 때(`\'`)만 `AMBIGUOUS_QUOTE` 다(`SELECT E'Don''t\n' AS s` 는 받는다). Oracle·SQL Server·MariaDB 에서 ASCII 밖 글자가 글자·숫자인지는 코드 포인트로 본다(이모지 바로 뒤의 `q'`·`N'` 은 `AMBIGUOUS_QUOTE`, U+20000 같은 보조 평면의 글자는 식별자 글자다).
- `PgJdbcParserDifferentialTest`(C3-R5): UTF-8 바이트 갈래(렉서 오류가 없는 입력은 UTF-8 왕복에서 바뀌지 않고 문장 수가 같다)와 `toJdbc` 갈래(pgjdbc 의 바인딩 수가 `occurrences().size()` 와 같고, 비지 않은 조각 수는 문장 수 이하다), C3-R1 의 재현 입력, 짝 없는 서로게이트 입력 2 만 개를 더했다. 반례는 0 이다.
- Gradle 의존성 검증 파일 `runtime/gradle/verification-metadata.xml`: [ADR-035](docs/ADR/ADR-035-gradle-dependency-verification.md) 결정 3 의 방법으로 빈 Gradle 홈에서 다시 만들었다(파일 589 개, 126,412,264 바이트를 받았고, 받은 곳은 `repo.maven.apache.org` 와 `plugins.gradle.org` 뿐이다). 구성요소 306 → 307, 항목 572 → 574 다. 지운 항목과 바뀐 체크섬은 없고, 더한 것은 `jsqlparser-5.4.jar`(sha256 `6e10f0b0…add7`)와 `jsqlparser-5.4.pom`(`48dbdc8f…d90b`)이다. 두 값은 계획에서 Maven Central 이 낸 `.sha256` 과 대조했다. 두 번째 빈 홈에서 검증을 켠 온라인 빌드도 통과했다.
- 문서: ADR-037(결정 5·6 과 「결과」에 C3-R1–C3-R3, 구현 줄의 수, 세션 모드는 P2-05 로), [ADR-004](docs/ADR/ADR-004-select-only-defense.md)(층 1 의 구현), ADR-035(P2-04 의 재생성), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)(모듈 표의 `adapter-sql`, `SqlInspector` 포트 줄, ArchUnit R12, Phase 2 표), REQUIREMENTS AR-16 의 R1·R9·R10, [docs/BACKLOG.md](docs/BACKLOG.md)(medium 7 건과 R10 의 네 행 P112B-4·P112B-6·P112C-2·P112C-3 에 검사기의 거부를 적었다. 모두 P2-05 까지 열려 있고 열린 항목은 그대로 119 다. 출처 범례에 P2-04 를 더했다), TEST_PLAN(테스트 계층, 「테스트 수」의 P2-04 줄과 주), README(현재 상태, 표, 서드파티 라이선스).
- P2-03 의 커밋 표시: P2-03 을 dd24487 (2026-12-19)로 적었다(이 파일의 P2-03 제목, README 의 현재 상태와 표, ADR 목록, ADR-037, ARCHITECTURE 의 `SqlInspector` 줄과 Phase 2 표, REQUIREMENTS AR-16 의 열여섯 행, BACKLOG 의 출처 범례, TEST_PLAN 「테스트 수」와 Parameter Test 줄). 공개 저장소의 커밋은 9862d74 다.
- 문서(CI): P2-03 코드의 CI 실행을 적었다(BACKLOG CI-1·P112F-4·P112G-2, TEST_PLAN 「CI」(실행 50442509840 은 「앞선 실행」으로), README, ARCHITECTURE 의 미검증 줄, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md)과 ADR 목록, 아래 P2-03 의 「남은 것」).
- 첫 코드 리뷰 B 의 low·info(B-R1–B-R9): 구조 규칙의 우선순위를 enum 의 선언 순서가 아닌 목록 `SelectShapeRules.PRECEDENCE` 로 적었고, 목록 밖의 이유는 `NOT_SELECT` 다(B-R1). `SqlInspectorLimitsTest` 는 파싱 스레드의 이름을 래치로 기다린 뒤 보고(B-R4), 자리가 돌아온 뒤의 ACCEPT 는 기본 제한 시간의 검사기로 본다(B-R5). 로그 시험은 JSqlParser 가 정적 초기화에서 OFF 로 두는 `CCJSqlParserUtil.LOGGER` 도 열고, 로그 줄이 핸들러에 닿는 대조 시험을 더했다(B-R7. 코퍼스의 검사 615 번에서 JSqlParser 의 로그 줄은 0, 3회차의 코퍼스로는 753 번, 4회차의 코퍼스로는 1,629 번에서 0). MariaDB 코퍼스에 `/*!50000 */` → `EXECUTABLE_COMMENT` 를 고정했다(B-R8). 문서의 B-R2·B-R3·B-R6 은 아래 줄에 있고, B-R9(AR-17 의 물음 인용)는 Queen 이 물음의 기록과 대조했다.
- 두 번째 코드 리뷰 B(2026-12-23, 승인)의 low·info: `SqlInspectorLimitsTest` 의 묶인 파싱 스레드는 시작할 때 그 스레드의 훅이 돌 때까지 기다리고 제한 시간을 300 ms 로 두어, 느린 러너에서 스레드가 제한 시간보다 늦게 시작하는 경우를 만나지 않는다(R1, ADR-036 결정 3 에 그 경우를 적었다). 파싱 뒤의 토큰 검사(`ParserViewGuard.tokensMatch`)를 검사기 수준에서 고정하는 시험을 더했다: 파서가 글 끝에 주석 하나를 더 읽게 하면 `LEXICAL_ERROR` 이고, 그 호출을 빼면 이 시험이 실패함을 개발에서 확인했다(R2). 이 파일의 「보안」에서 A-R8 의 글 필드 문장을 SQL Server 항목 밖의 제 항목으로 옮겼다(I3).
- 세 번째 코드 리뷰 B(2026-12-23, 승인)의 low·info: 3회차 시험(`SqlLexerLineCommentEndTest`, `LineCommentEndCorpusTest`)의 문자열에 날것으로 있던 보이지 않는 글자(U+2028, U+2029, U+3000, U+00A0, U+FEFF)를 `\uXXXX` 로 바꿨다(R1. `SqlInspectorBoundaryPropertyTest` 의 기존 NBSP 도). [ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md) 「결과」의 치르는 값에 `AMBIGUOUS_COMMENT_END` 의 거부를 적고 ADR-036 「결과」로 이었다(R2. P2-06 의 저장할 때의 거부에도 걸린다). ADR-036 결정 10 은 MariaDB 에서 서버가 주석의 글로 읽는 글자도 세 DB 를 같은 규칙으로 두려고 거부한다고 적는다(I3).
- 문서(4회차): ADR-036 의 「맥락」, 결정 1·2 의 `LEXICAL_ERROR`, 결정 4 의 로그 시험의 수, 결정 6(PostgreSQL 목록 45 항목과 SQL 글을 실행하는 함수를 찾은 방법), 결정 10(이름 토큰의 글자 D-C4-1·D-C4-2, 세 번째 리뷰 A 의 I1 의 가정 둘, MariaDB 의 문구), 「결과」(성질 시험의 수, 새 잘못된 거부, 이유가 바뀐 것, 남는 위험), 「근거」(사람의 결정 「개발 계속 (권장)」과 Queen 의 정함 D-C4-1·D-C4-2)를 고쳤다. ADR-037 「결과」, REQUIREMENTS AR-17(2026-12-23 의 행과 Queen 의 정함), TEST_PLAN 의 P2-04 줄과 주도 고쳤다.
- 문서(3회차): ADR-036 결정 10 에 DB 마다 줄 주석이 끝나는 규칙과 그것을 서버의 소스로 확인했는지(PostgreSQL `scan.l`, MariaDB `sql_lex.cc`) 아니면 닫힌 쪽의 가정인지(SQL Server, Oracle)를 적었고, 결정 1 의 `LEXICAL_ERROR`, 결정 3, 「결과」(성질 시험의 수, 새 잘못된 거부, 남는 위험), 「근거」(Queen 의 정함 D-C3-1·D-C3-2)를 고쳤다. ADR-037 결정 5·6, REQUIREMENTS AR-17 의 Queen 의 정함, `SqlParserView` 의 Javadoc, TEST_PLAN 의 P2-04 줄과 주도 고쳤다.
- 문서(2회차): ADR-036 을 지금 코드에 맞게 고쳤다(결정 10 의 파서용 글과 경계 검사, 결정 2 의 순서, 결정 3 의 스레드 시작 실패와 최악의 시간 약 10 초(B-R2), 결정 5 의 글 필드와 SQL Server 규칙, 결정 6 의 PostgreSQL 목록 40 항목과 맞추는 법, 「결과」의 잘못된 거부와 받게 된 것. SQL Server 의 잠금 힌트가 늘 `PARSE_FAILED` 라던 문장은 `WITH (…)` 꼴에만 맞았으므로 고쳤다). REQUIREMENTS AR-17 에 Q3 과 Queen 의 정함을, AR-16 R1 의 상태 칸에 파서용 글을 더했다. ADR-004, ADR-037, ADR 목록, ARCHITECTURE, README 의 검사기 설명에 파서용 글을 더했다. TEST_PLAN 의 P2-04 줄과 주, 계층 표의 상태(B-R6). BACKLOG 의 P2-04 주석 앞에 마침표를 넣었고(B-R3), P112C-2 의 구분자 없는 batch 판정에 `NOT_SELECT` 를 더했다. 열린 항목은 그대로 119 다.

##### 보안

- 첫 코드 리뷰(2026-12-20, 보안 리뷰)는 원문을 그대로 JSqlParser 에 주는 처음 계획의 검사기를 우회하는 입력을 찾았다. JSqlParser 의 주석·문자열 경계가 DB 와 달라서(MariaDB·Oracle 이 중첩하지 않는 `/* /* */ … */`, MariaDB 에서 뒤에 공백이 없는 `--`, PostgreSQL 의 `E'\''`, Oracle q-따옴표의 첫 닫는 글자) DB 가 실행하는 `INTO OUTFILE`, `FOR UPDATE`, 함수 호출이 파서에게는 주석이나 문자열 안에 숨었다. PostgreSQL 의 `U&"…"` 이름, SQL Server 의 WITH 없는 잠금 힌트와 `OPTION (TABLE HINT …)`, 별칭으로 읽힌 T-SQL 예약어(`SELECT 1 SHUTDOWN`), 순회가 보지 않는 글 필드(MariaDB `FOR SYSTEM_TIME AS OF sleep(5)`), 목록에 없던 PostgreSQL 함수, 대소문자 바꿈(`ſleep`), 파싱 스레드가 시작하지 못할 때의 자리 누수도 찾았다(A-R1–A-R11). Queen 이 그중 7 건을 재현한 뒤 고치는 방식을 물었고, 사람은 Q3 「렉서로 정규화 (권장)」를 골랐다(AR-17).
- 파서용 글(Q3, [ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 10): JSqlParser 는 원문이 아니라 렉서가 만든 글을 읽는다. DB 의 주석은 공백 하나, DB 의 문자열은 자리표 `'0'`(접두사 낱말 `N`·`X`·`DATE` 등은 코드로 남는다), 안전한 따옴표 식별자는 그대로다. 내용에 따옴표·역슬래시·제어 문자·주석 글자가 든 따옴표 식별자와 PostgreSQL 의 `U&`·`UESCAPE` 는 `LEXICAL_ERROR` 다. 경계 검사 `ParserViewGuard` 는 파싱 전에 코드에 남은 JSqlParser 만의 주석·인용 시작(`--`, `//`, `/*`, 따옴표, `$$`, SQL Server 의 `[`)을, 파싱 뒤에 파서의 토큰이 렉서의 경계와 맞는지를 보고 어긋나면 `LEXICAL_ERROR` 다. 실행하는 SQL 은 원문이고 이유 코드는 열넷 그대로다.
- SQL Server(결정 5): WITH 없는 표 힌트(`FROM t (UPDLOCK)`, `FROM t x (UPDLOCK)`)와 `OPTION (TABLE HINT(…))` 은 `LOCKING_CLAUSE`(A-R6), 따옴표 없는 별칭 자리의 T-SQL 예약어는 `NOT_SELECT` 다(A-R7).
- 글 필드(결정 5, A-R8, 모든 DB): 순회가 들여다보지 않는 노드의 글 필드(예: MariaDB `FOR SYSTEM_TIME AS OF sleep(5)` 의 식) 93 개를 받는 것·괄호가 있으면 거부하는 것·값이 있으면 거부하는 것으로 나눴고, 목록에 없는 글 필드에 값이 있으면 `NOT_SELECT` 다.
- 금지 함수(결정 6): PostgreSQL 목록은 45 항목이다(A-R9 뒤에 더한 여덟, Queen 의 정함인 옛 이름 다섯, 4회차에 더한 SQL 글을 실행하는 함수 다섯). `*` 는 항목의 어디에나 온다. 대소문자는 두 꼴로 본다(A-R10). MariaDB·SQL Server 에서는 이름에 ASCII 밖의 글자가 든 함수 호출을 거부한다(Queen 의 정함. 실제 서버로는 확인하지 않았다).
- 파싱 스레드를 시작하지 못하면 호출이 자리를 돌려준다(A-R11).
- 두 번째 코드 리뷰(2026-12-23, 보안 리뷰 A)는 렉서의 줄 주석 규칙이 MariaDB 와 다른 곳을 찾았다. 렉서는 모든 DB 에서 홀로 선 CR 에서 `--`·`#` 주석을 끝냈지만 MariaDB 는 `\n` 에서만 끝내므로, `SELECT a FROM t WHERE 1 = -- <CR>'<LF>1 FOR UPDATE #'` 에서 렉서가 연 문자열이 자리표가 되어 MariaDB 가 실행하는 `FOR UPDATE` 가 파서에게 숨었다(R-C2-1, high, `#` 꼴도). MariaDB 의 `--` 뒤의 U+2028·U+0085·U+3000 을 렉서는 공백으로 보아 주석을 열었지만 MariaDB 는 빼기 둘로 읽는다(R-C2-2). SQL Server·Oracle 에서 CR 이 줄 주석을 끝내는지는 확인되지 않았다(R-C2-3). 3회차가 Queen 의 정함 D-C3-1·D-C3-2([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-17)로 고쳤다: MariaDB·Oracle·SQL Server 에서 줄 주석 안의 홀로 선 CR, VT, FF, NEL, LS, PS, NUL(MariaDB 는 NUL 에서도 줄 주석을 끝낸다. 같은 날 D-C3-1 에 더했다)은 새 렉서 오류 `AMBIGUOUS_COMMENT_END`(→ `LEXICAL_ERROR`, 이유 코드는 열넷 그대로)이고 CRLF 는 보통의 줄 끝이다. MariaDB 의 `--` 는 뒤가 입력 끝, U+0000–U+0020, U+007F 일 때만 주석이다. PostgreSQL 은 서버(`scan.l`)와 같은 규칙 그대로다([ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 10, [ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md) 결정 5·6). 두 번째 리뷰 A 의 입력과 첫 리뷰 A 의 입력을 고친 검사기로 다시 돌리면, 새 입력에는 ACCEPT 가 없고 첫 리뷰의 입력에서 받는 줄은 리뷰 A 가 맞다고 본 16 줄 그대로다.
- 세 번째 코드 리뷰(2026-12-23, 보안 리뷰 A)는 남은 우회 셋을 찾았다. PostgreSQL 의 `ts_stat`·`ts_rewrite` 는 인자의 SQL 글을 실행하는데 파서용 글은 그 인자를 자리표로 바꾸므로 그 안의 금지 함수가 보이지 않았다(F1, high). JSqlParser 5.4 는 PostgreSQL 이 연산자로 읽는 `#`·`@` 를 이름의 글자로 읽어 `SELECT a#pg_terminate_backend(1)::int FROM t` 를 받았다(F2, high. MariaDB 의 `a@sleep(5)` 도). Oracle·SQL Server 에서는 이름 안의 서식 문자(U+200B 등)를 이름에 넣어 SQL Server 의 `SELECT 1 AS x<U+200B>SHUTDOWN` 과 Oracle 의 `SELECT a FROM t x<U+180E>FOR<U+180E>UPDATE` 를 받았다(F3, medium). 사람은 「개발 계속 (권장)」을 골랐고(AR-17), 4회차가 고쳤다:
  - F1: PostgreSQL 목록에 `ts_stat`, `ts_rewrite` 와 같은 부류의 contrib 함수 `crosstab*`, `connectby`, `xpath_table` 을 더했다(45 항목). 찾은 방법은 실제 서버의 `pg_proc` 가 아니라 오프라인으로 본 PostgreSQL 의 소스(SPI 로 호출자의 글을 실행하는 함수)와 contrib 모듈이다([ADR-036](docs/ADR/ADR-036-sql-inspector-select-only-rules.md) 결정 6).
  - F2·F3(Queen 의 정함 D-C4-1): 파싱 뒤 `ParserViewGuard.unquotedNamesFit` 이, JSqlParser 가 이름으로 읽은 토큰이 그 DB 의 따옴표 없는 이름 글자(POSTGRESQL·MARIADB: ASCII 글자·숫자, `_`, `$`, U+0080 이상. ORACLE: ASCII 글자·숫자, `_`, `$`, `#`, ASCII 밖의 글자·숫자. MSSQL: ORACLE 에 `@`)만 담는지 보고, 아니면 `LEXICAL_ERROR` 다.
  - D-C4-2(Queen 의 정함이고 사람의 결정이 아니다. 같은 규칙의 첫 글자 쪽): 4회차가 SQL Server 의 `SELECT 1DELETE FROM t`, `SELECT 1SHUTDOWN` 이 ACCEPT 임을 찾았다(JSqlParser 는 `1DELETE` 를 이름 하나로, SQL Server 는 `1` 과 `DELETE …` 로 읽는다). 이름 토큰은 POSTGRESQL·ORACLE·MSSQL 에서 ASCII 숫자로, MARIADB 에서 `<숫자들>[eE]<숫자>` 로, MSSQL 에서 `$` 로 시작하면 `LEXICAL_ERROR` 다. 이유 코드는 열넷 그대로다.
  - 새 잘못된 거부(닫힌 쪽): Oracle 의 DB 링크(`t@lnk`, `f@lnk(1)`), PostgreSQL 에서 이름에 붙여 쓴 `#>`·`#>>`·`#-`·`@>`·`@@` 와 띄우지 않은 `@x`(띄어 쓴 `a #> '{x}'`, `a @> b` 는 받는다), SQL Server 의 `$IDENTITY`·`$ROWGUID`·`$action`·`$1`, Oracle 의 `1d`·`1f`·`1n'x'`, ORACLE·MSSQL 이름 안의 결합 문자 등. 목록은 ADR-036 「결과」에 있다.
  - 세 번째 리뷰 A 의 입력을 고친 검사기로 다시 돌리면 F1–F3 의 공격 줄은 모두 거부되고, 첫·두 번째 리뷰의 입력에서 받는 줄은 16 줄 그대로다. 리뷰 A 의 I1(SQL Server 의 블록 주석 안의 `--`, 드라이버의 `{…}` 이스케이프)은 ADR-036 결정 10 에 확인하지 않은 가정으로 적었다.
- 첫 코드 리뷰의 입력을 고친 검사기로 다시 돌리면 DB 가 무언가를 실행하는 줄 가운데 ACCEPT 는 없다. 성질 시험 `SqlInspectorBoundaryPropertyTest`(씨앗 20261220)의 반례는 0 이다(3회차부터: DB 가 실행하는 쪽 4,000 입력, 숨긴 쪽 2,400 입력. 2회차는 2,400 과 1,600. 4회차에 더한 생성기: 이름에 붙여 쓴 금지된 것 1,200 입력, 이름의 글자 1,200 입력(ACCEPT 를 기대 584, 거부를 기대 616)). 새로 생긴 잘못된 거부와 DB 에 맞게 받게 된 것은 ADR-036 「결과」에 있다.

테스트(macOS arm64 로컬, 2026-12-23, 개발 4회차 뒤의 코드): `build.sh` exit 0. `test.sh` exit 0: runtime 단위 4258(JUnit 파일 145 개, 결과 디렉터리 12 개, 건너뜀 0. P2-03 의 3014 + adapter-sql 1145 + domain 87 + application 8 + provider-postgresql 2 + app 2), vitest 44, cargo test 79(`lib=79`). `lint.sh` exit 0(spotlessCheck, `docs-check.sh` 포함). 1회차(runtime 단위 3371)에서 2회차(3637)까지 늘어난 266 은 adapter-sql 226(329 → 555)과 domain 40(507 → 547, `SqlParserViewTest`)이다. 3회차가 더한 109 는 adapter-sql 78(555 → 633: 새 JUnit 파일 `LineCommentEndCorpusTest` 77, `ParserViewGuardTest` 1)과 domain 31(547 → 578: 새 JUnit 파일 `SqlLexerLineCommentEndTest` 30, `SqlParserViewTest` 1)이다. 4회차가 더한 512 는 모두 adapter-sql(633 → 1145)이다: 새 JUnit 파일 `UnquotedNameCorpusTest` 488, `ForbiddenFunctionCorpusTest` 22(94 → 116), `SqlInspectorBoundaryPropertyTest` 2(3 → 5). `integration.sh` 는 개발 1회차에 exit 0 이었다(2026-12-20, 557 초): 통합 233(JUnit 파일 15 개, 실패·오류·건너뜀 0), 방식 줄은 `mode=remote … swept=0` 하나였다. 통합 시험을 바꾸지 않았으므로 P2-03 의 수와 같다. 2·3·4회차 뒤의 통합 실행은 Queen 의 품질 게이트가 돌리고 센다. 빈 Gradle 홈에서 검증을 켠 온라인 `help spotlessCheck compileJava compileTestJava compileIntegrationTestJava` 는 1회차에 exit 0(「Dependency verification failed」 없음)이었고, 2·3·4회차는 의존성을 바꾸지 않았다. 이 태스크의 게이트 실행 수는 Queen 의 품질 게이트가 센다. 실제 DB 시험은 없다(검사기는 DB 에 닿지 않는다).

- 남은 것: 이 태스크는 927352a (2026-12-23)로 커밋되어 공개 저장소에 풀 리퀘스트 #1 로 들어갔다(공개 커밋 b1cd218, 2026-12-23, fast-forward 병합). 그 커밋 표시와 CI 실행은 다음 태스크 P2-05 가 적었다. 병합 뒤 P2-04 코드의 CI 실행 51282989719(2026-12-23, P2-05 에서 적음)은 1회차에 모두 통과(gates: runtime 단위 4258(JUnit 파일 145), vitest 44, cargo test 79, 통합 233(15 파일, local, 274 초); macOS vitest 44, cargo test 79; Windows vitest 44, cargo test 41). 세 작업의 로그에 「Dependency verification failed」 줄은 없었다(BACKLOG P112G-2).

#### P2-03 이름 있는 파라미터 렉서와 JDBC 변환, Phase 2 결정 기록, P2-02 후속 — dd24487 (2026-12-19)

태스크 T-20261219-163724-fa4d. Phase 2 의 첫 범위 태스크다. 사람의 결정 R2·R3(2026-12-19, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-16)에 따라 domain 에 이름 있는 파라미터(`:name`)의 렉서와 JDBC `?` 변환을 더한다([ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md)). SQL 검사기(P2-04), 저장할 때의 거부(P2-06), 값의 검증과 바인딩(P2-07)은 아직 없다. 같은 태스크에서 Phase 2 의 결정 R0–R15 를 적고, P2-02 의 커밋 표시와 CI 실행, P2-02 리뷰의 low 두 건(C2-R1, C2-R2), P2-01 에서 넘어온 문구를 고친다. 새 의존성은 없고 빌드 파일, 다른 모듈의 main 코드, 게이트 스크립트, `.github/`, desktop 은 바꾸지 않았다(다른 모듈에 더한 것은 `runtime/provider-postgresql` 의 시험 파일 하나다).

##### 추가

- `runtime/domain` 의 새 패키지 `com.queryhub.domain.sql`: `NamedParameterSql.parse(DatabaseType, String)` 은 DB 종류(MariaDB, PostgreSQL, Oracle, SQL Server)마다 문자열, 따옴표 식별자, 주석, PostgreSQL 의 달러 따옴표, Oracle 의 q-따옴표 밖에 있는 `:name` 의 위치, 처음 나온 순서의 이름 목록, `IN (:ids)` 의 유일한 항목인지, 발견 사항(종류와 위치만), 문장 구분자 `;` 의 수와 문장 수를 돌려준다. 손으로 쓴 한 번 읽기 렉서(`SqlLexer`)이고 정규식과 재귀가 없으며 중첩 주석의 깊이는 정수로 센다. `::` 는 캐스트·정적 메서드 연산자다. 발견 사항: 위치 `?`(PostgreSQL jsonb 의 `?`, `?|`, `?&` 포함), `:1` 꼴, PostgreSQL 의 `$1`, MariaDB 의 실행 주석 `/*!`·`/*M!`, 잘못된 이름, 닫히지 않은 문자열·식별자·주석·달러 따옴표, 공백 구분자의 q-따옴표. PostgreSQL 에서는 서버의 렉서와 같이 ASCII 밖의 모든 글자를 식별자 글자로 보므로(공백으로도 보지 않는다) 그 바로 뒤의 `$tag$`·`E'` 는 따옴표를 열지 않는다(코드 리뷰가 찾은 문제: `€$a$ ; …` 가 문장 수를 숨겼다). 서버와 pgjdbc 42.7.14 가 따옴표·주석을 다르게 읽을 수 있는 곳(앞 글자나 태그 글자 때문에 한쪽만 여는 `$tag$`, 숫자·`$n`·닫힌 달러 따옴표 바로 뒤의 `$tag$`, 한쪽만 여는 `E'`, `''` 뒤에 역슬래시가 있거나 줄을 넘어 이어지는 E 문자열, `/*/`, JDBC 이스케이프의 `{`)과 Oracle 에서 결합 문자 같은 글자 바로 뒤의 `q'`·`nq'`·`N'` 은 새 렉서 오류 `AMBIGUOUS_QUOTE` 다(코드 리뷰 2회차가 찾은 문제: `SELECT 1 AS x·$a$ -- $a$ ; DROP TABLE t` 를 렉서는 한 문장으로 셌고 pgjdbc 는 두 문장으로 보냈다). 이름 바로 뒤나 `:` 바로 뒤의 `$`, Oracle·SQL Server 의 `#`, SQL Server 의 `@`, 공백이 아닌 ASCII 밖의 글자(결합 문자 포함)는 잘못된 이름이다. `ParameterName(null)` 은 `NullPointerException("value")` 이다.
- `NamedParameterSql.toJdbc(Map<String, Integer>)`: `:name` 을 `?` 로, 컬렉션은 `?, ?, …` 로 바꾼 `JdbcSql` 과 바인딩 순서(`BindSlot`: 이름과 컬렉션 원소 번호)를 돌려준다. 발견 사항이 있거나, 컬렉션 수가 1 미만이거나 `MAX_COLLECTION_SIZE`(1,000)를 넘거나, 바인딩 합계가 `MAX_BINDS_PER_CALL`(2,000)을 넘거나, 컬렉션이 IN 목록의 유일한 항목이 아닌 곳에 나오거나, SQL 에 없는 이름이면 거부한다. 예외 메시지는 고정 문구이고 SQL·이름·값이 없다. `toString` 은 길이·수·위치·종류만 보인다(이름은 `ParameterName` 만 보인다). 상한과 `MAX_NAME_LENGTH`(64)는 P2-07 이 같은 수로 값을 검사하도록 공개 상수다.
- 단위 시험 11 파일 221 건: 공통 규칙을 DB 종류마다 보는 `SqlLexerCommonTest`, DB 별 `SqlLexerMariaDbTest`·`SqlLexerPostgreSqlTest`·`SqlLexerOracleTest`·`SqlLexerSqlServerTest`, `SqlLexerNameRulesTest`, `SqlLexerUnterminatedTest`, `SqlLexerInListTest`, `NamedParameterRewriteTest`(펼침, 순서, 상한의 경계와 거부), 표지 문자열이 어떤 `toString`·예외 메시지에도 없음을 보는 `NamedParameterNoSqlTextTest`, 20만 자 입력(10 초 한도)과 1만 단 중첩 주석의 `SqlLexerRobustnessTest`.
- `runtime/provider-postgresql` 의 차분 시험 `PgJdbcParserDifferentialTest` 3 건: 실제 pgjdbc 의 `Parser.parseJdbcSql` 을 원문과 JDBC 이스케이프 처리(`Parser.replaceProcessing`) 뒤에 돌려, 렉서 오류가 없는 입력에서 드라이버의 비지 않은 조각 수가 렉서의 문장 수 이하이고 드라이버가 바인딩 자리표로 바꾼 `?` 의 수가 위치 `?` 발견 사항의 수 이하인지 본다. 입력은 리뷰와 앞 cycle 의 입력, 보통의 쿼리, 고정 시드로 만든 10 만 개다(2회차의 렉서에서는 반례 98 개를 찾는다). pgjdbc 를 올리면 새 드라이버로 다시 돈다.
- [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-16: Phase 2 결정 R0–R15 의 표. 모두 권장안이고, 사람에게 보인 요약의 다른 선택지를 「고르지 않은 것」으로 적었다. R1 은 P2-04 에서 Maven Central 로부터 JSqlParser 를 내려받고 Gradle 의존성 검증 파일을 다시 만드는 승인을 포함한다.
- [ADR-037](docs/ADR/ADR-037-named-parameters-and-binding.md)(이름 있는 파라미터와 바인딩, 승인됨, 일부 구현): R2·R3 은 사람의 결정이고, 렉서의 세부 규칙은 P2-03 의 구현 세부로 적었다. 기본 따옴표 모드의 가정, PostgreSQL 배열 조각 `a[1:n]`, 공백 구분자의 q-따옴표를 「결과」의 위험으로 적었다. 문장 수를 한 문장 검사에 쓰려면 `EXECUTABLE_COMMENT` 와 렉서 오류도 거부해야 한다는 것(결정 3), PostgreSQL 의 식별자 글자와 접두어 앞 글자의 경계, 서버와 pgjdbc 가 다르게 읽는 곳의 `AMBIGUOUS_QUOTE` 와 그 증거인 차분 시험, Oracle 12c 이상의 `WITH FUNCTION` 때문에 둔 Oracle 접두어 규칙(결정 5)을 적었다. 드라이버와의 일치는 pgjdbc 만 확인했고 MariaDB Connector/J·ojdbc·mssql-jdbc 는 P2-07 의 계획에서 본다는 것을 위험으로 적었다. [ADR 목록](docs/ADR/README.md)에 행을 더했다(ADR-036 은 P2-04 에 남겨 두었다).
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 「Phase 2 태스크」 표(P2-03–P2-11).

##### 변경

- 문서(Phase 2): ARCHITECTURE 의 Phase 2 줄을 진행 중으로 바꾸고 `SqlInspector` 포트 줄에 파라미터 추출이 domain 의 `com.queryhub.domain.sql` 에 있다고 적었다(SELECT 전용 검사는 P2-04). 이 파일의 Phase 2 제목과 머리글, README 의 현재 상태와 표, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 의 「테스트 수」(P2-03 줄과 주)와 「명세 12절 테스트 기준과 Phase」의 Parameter Test 줄.
- P2-02 의 커밋 표시: P2-02 를 1441bba (2026-12-19)로 적었다(이 파일의 P2-02 제목, README 의 현재 상태와 표, REQUIREMENTS AR-15 의 아홉 곳, BACKLOG 의 출처 범례·CI-3·P112G-6, TEST_PLAN 「테스트 수」의 줄과 주). 공개 저장소의 커밋은 7dbc16e 다.
- 문서(CI): P2-02 코드의 CI 실행 50442509840 을 적었다(BACKLOG CI-1·P112F-4·P112G-2·CI-3, TEST_PLAN 「CI」(실행 50413954535 은 「앞선 실행」으로), README, ARCHITECTURE 의 미검증 줄, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md)과 ADR 목록, 아래 P2-02 의 「남은 것」).
- P2-02 리뷰의 C2-R1·C2-R2: [ADR-026](docs/ADR/ADR-026-sqlite-embedded-metadata-store.md)의 ADR-018 문장은 「ADR-018 의 결정은 그대로이고 P1-06 의 주를 달았다(2026-12-19 에 승인됨)」이다(P1-06 이 ADR-018 의 URL 속성과 그 시험을 없애고 주를 달았으므로 「이 ADR 이 바꾸지 않았다」는 맞지 않았다). 아래 P2-02 의 「(제안)」 표시 항목의 인용도 맞췄다. REQUIREMENTS AR-15 의 「Queen 의 정함」은 그 항목과 같은 파일과 꼴(ARCHITECTURE 의 「, 제안)」, TEST_PLAN, ADR-019, ADR-021, ADR-026 의 문장 포함)을 든다.
- P2-01 에서 넘어온 문구: [docs/PHASE1-REPORT.md](docs/PHASE1-REPORT.md) 「다음 단계」 1 은 「사람이 A1 로 커밋·병합·push 를 승인했고」로 적는다(기록에 있는 것은 A1 의 승인이다). [docs/BACKLOG.md](docs/BACKLOG.md) 완료 행 P0B-R4, P0C-C2-4, DOC-1 의 「CI 미검증」 끝에 실행 50442509840 의 작업 로그가 보인 것만 덧붙였다(P0A-N1·P0B-R7 과 같은 꼴): `gates` 의 `docker_preflight` 가 찍은 서버 버전, Windows 의 cargo test 출력에 있는 `#[cfg(windows)]` 시험 `windows_resolve_java_reads_a_mixed_case_path_variable`, `lint.sh` 단계의 `docs-check.sh`. BACKLOG 의 열린 항목은 그대로 119 다. 출처 범례에 P2-03 을 더했다.

테스트(macOS arm64 로컬, 2026-12-19): `runtime/gradlew -p runtime :domain:test --tests 'com.queryhub.domain.sql.*'` exit 0(221 건, 건너뜀 0), `:provider-postgresql:test --tests '…PgJdbcParserDifferentialTest'` exit 0(3 건). `test.sh` exit 0: runtime 단위 3014(JUnit 파일 127 개, 건너뜀 0, ArchUnit 의 `ArchitectureTest` 포함. P2-02 의 2790 + 221 + 3), vitest 44, cargo test exit 0. `lint.sh` exit 0, `docs-check.sh` exit 0. 통합 233 과 cargo test 79 는 통합 시험과 desktop 을 바꾸지 않아 P2-02 의 수를 옮겼다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」의 P2-03 주). 이 태스크의 게이트 실행 수는 Queen 의 품질 게이트가 센다. 실제 DB 시험은 없다(렉서는 DB 에 닿지 않는다).

- 남은 것: 이 태스크는 dd24487 (2026-12-19)로 커밋되어 공개 저장소에 push 됐다(공개 커밋 9862d74). 그 커밋 표시와 CI 실행은 다음 태스크 P2-04 가 적었다. push 뒤 P2-03 코드의 CI 실행 50494732360(2026-12-19 UTC, P2-04 에서 적음)은 1회차에 모두 통과(gates: runtime 단위 3014(JUnit 파일 127), vitest 44, cargo test 79, 통합 233(15 파일, local, 270 초); macOS cargo test 79; Windows cargo test 41, selftest 통과(건너뜀 (i1)·(c-i4))). 세 작업의 로그에 「Dependency verification failed」 줄과 「Text file busy」 줄은 없었고, `gates` 의 Gradle 캐시는 복원됐다(빈 캐시의 길은 보지 못했다, BACKLOG P112G-2). 코드 리뷰 3회차의 C3-R1·C3-R2·C3-R3·C3-R5 는 P2-04 가 고쳤고, C3-R4 는 P2-07 이다.

#### P2-02 Phase 2 전의 사람 결정 기록: ADR 15 건 승인, BACKLOG 의 결정, selftest 의 CI-3 — 1441bba (2026-12-19)

태스크 T-20261219-103758-0165. Phase 1 보고 「다음 단계」 3 이 사람에게 맡긴 것에 대한 사람의 결정(2026-12-19, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-15)을 적는다. Queen 의 물음 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」에 사람이 「네. 시작해주세요」라고 답했다. 그 결정에 따라 보호 파일 `scripts/gate/selftest.sh` 의 남은 네 가지(BACKLOG CI-3)를 고치고, P2-01 의 커밋 표시와 CI 실행을 적는다. 제품 코드와 runtime·desktop 의 시험 코드, 다른 게이트 스크립트, `.github/` 는 바꾸지 않았다.

##### 추가

- [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-15: 사람의 결정 아홉(A-1, A-2, A-3, B-1–B-5, C)의 표. 모두 권장 선택지이고, 사람에게 보인 다른 선택지도 「고르지 않은 것」으로 적었다.
- `scripts/gate/selftest.sh` 시나리오(사람의 동의 B-3 「동의 (권장)」, 이 태스크에서만): (d11-os1)–(d11-os8) 은 d11 의 셸 판정 `d11_uses_shims` 를 uname 값 여덟으로 고정한다(MINGW64·MSYS·UCRT64·CLANG64·CLANGARM64 는 심, Darwin·Linux·CYGWIN 은 링크). (c-w5) `unittests srclib.rs` 와 (c-w6) `unittests src-lib.rs` 는 `--require-lib` 에서 `[LIB_WITHOUT_TESTS]` 로 거부되어야 한다.

##### 변경

- `scripts/gate/selftest.sh`(보호 파일, CI-3 의 네 가지만): (1) 머리의 사용법 주석은 SKIP 의 원인을 예로 들고(root 로 실행하면 i1·c-i4, 깨진 심볼릭 링크를 만들지 못하면 i6), `--no-skip` 의 실패 안내는 원인을 root 로 말하지 않고 위의 SKIP 줄을 가리킨다. (2) `SKIP (i6)` 의 이유는 Git Bash 의 원인을 예로 들고, 실제 까닭은 위에 출력된 `ln` 의 오류이거나 오류 없이 `ln` 이 남긴 일반 파일이라고 말한다. i6 픽스처 주석의 낡은 문장을 지웠다. (3) d11 의 MSYS 감지를 함수 `d11_uses_shims` 로 옮기고 `UCRT64*`·`CLANG*` 를 더했다. 두 갈래의 본문은 바뀌지 않았다. (4) 위의 닮은꼴 시나리오. 기존 시나리오의 출력은 SKIP (i6) 와 `--no-skip` 실패 안내의 글을 빼면 그대로다.
- ADR 15 건(ADR-015, 018, 020, 022, 023, 024, 027, 028, 029, 030, 031, 032, 033, 034, 035): 상태를 「승인됨 (사람의 승인 2026-12-19, 아래 「근거」)」로 바꾸고 「근거」에 물음과 답, 그 ADR 의 권장안을 적었다(A-1, A-2). 승인 전 상태 줄의 괄호는 「근거」로 옮겼고, 제안으로 남아 있다고 적던 문장은 지난 일로 고쳤다. ADR-022 결정 8 에는 P1-09 (caf7a72 (2026-12-07))의 변경(메서드 GET·POST·PUT·DELETE, 요청 헤더 `Authorization`·`Content-Type`, `AdminCorsConfiguration` 의 `ALLOWED_METHODS`·`ALLOWED_HEADERS`)을 적었다. ADR-020·ADR-035 에는 P112G-6 의 받아들임을 적었다. [ADR 목록](docs/ADR/README.md)의 15 행은 「승인됨 (2026-12-19)」이고, 제안 상태인 ADR 은 없다.
- ADR 사이의 어긋남 7 건(A-3): ADR-022 결정 8, ADR-022·ADR-023 의 없어진 Metadata DB 비밀번호(지금 셸이 가리는 값은 관리자 토큰과 마스터 키), ADR-023 의 함께 쓰는 Metadata DB(P1-06 부터 호스트 하나의 파일), ADR-018 의 `allowLocalInfile=false`(지금은 고정 속성, ADR-027 결정 4), ADR-028 의 P108-1 과 P108-8 (1)–(5)(받아들임으로 닫힘), ADR-024 의 접속 대상 묶기(P1-08b (1b04434 (2026-12-06))에서 구현), ADR 목록의 상태 칸.
- 「(제안)」 표시: ADR 링크 옆의 「(제안)」을 「(승인됨)」으로 바꿨다([docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/TEST_PLAN.md](docs/TEST_PLAN.md), [docs/API_SPECIFICATION.md](docs/API_SPECIFICATION.md), [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md), [docs/SECURITY.md](docs/SECURITY.md), ADR-019, ADR-021). 사람의 결정을 덧붙인 「(제안. …)」·「(제안, …)」·「, 제안)」도 「승인됨」으로 바꾸고 덧붙인 글은 그대로 두었다(SECURITY 6 곳, API_SPECIFICATION 1 곳, ARCHITECTURE 2 곳). 표시만 바꿨다. ADR-026 의 「ADR-018 은 제안 그대로다」는 「ADR-018 의 결정은 그대로이고 P1-06 의 주를 달았다(2026-12-19 에 승인됨)」로 고쳤다(P2-02 의 글은 「이 ADR 이 바꾸지 않았다(…)」였고, P2-03 이 리뷰 C2-R1 에 따라 고쳤다).
- [docs/BACKLOG.md](docs/BACKLOG.md): CI-3 은 이 태스크가 고쳐 완료로 옮겼고, P112G-6 은 사람의 결정 B-2 「받아들인다 (권장)」에 따라 받아들임으로 옮겼다(코드와 `ci.yml` 의 변경은 없다). 열린 P108C-3(B-1. 지금 코드는 예외 연쇄를 남기지 않는다는 확인을 더했고, 목표는 Phase 2 (SQL 시험 실행)), P112F-1(B-4), P108A-R2(B-5)에는 결정을 적었다. 열린 항목은 121 에서 119 다. 출처 범례에 P2-02 를 더했다.
- [docs/SECURITY.md](docs/SECURITY.md) 「알려진 빈 곳」: P112G-6 의 목표 칸을 「받아들임」(B-2)으로 바꾸고 「Gradle 의존성 검증」 항목에 그 받아들임을 적었다. P112F-1(B-4)과 P108A-R2(B-5)의 목표 칸에는 열린 채 2026-12-19 의 결정을 적었다. 같은 결정을 앞선 기록의 문장에도 맞췄다(REQUIREMENTS AR-11 의 CI-3, AR-13 의 P108C-3, BACKLOG CI-2 의 P112G-6).
- P2-01 의 커밋 표시: P2-01 을 caf7407 (2026-12-19)로 적었다(이 파일의 P2-01 제목, README 의 현재 상태와 표, REQUIREMENTS AR-14, BACKLOG 의 출처 범례와 P112H-T1, TEST_PLAN 「테스트 수」). 공개 저장소의 커밋은 04b57db 다.
- 문서(CI): P2-01 코드의 CI 실행 50413954535 을 적었다(BACKLOG CI-1·P112F-4·P112G-2, TEST_PLAN 「CI」(실행 50378650705 은 「앞선 실행」으로), README, ARCHITECTURE 의 미검증 줄, ADR-020 과 ADR 목록, 아래 P2-01 의 「남은 것」).
- P2-01 리뷰의 R1·R2: BACKLOG P112H-T1 의 고침 문장이 바꾼 두 확인(c1fc824 의 :1191, :902)을 함께 말하고, `wait_file` 을 이미 쓰던 시험을 `stop_sends_sigterm_and_gives_stopped`(c1fc824 의 :540)로 적는다.
- [docs/PHASE1-REPORT.md](docs/PHASE1-REPORT.md): 보고는 Phase 1 을 닫을 때의 것으로 두고 표시만 더했다(ADR 15 건과 다섯 가지의 결정, 「남은 문제」의 P2-02 뒤 주(열린 항목 119), 「다음 단계」 3 완료).

테스트(macOS arm64 로컬, 2026-12-19, root 가 아닌 사용자): `bash -n scripts/gate/selftest.sh` exit 0. `bash scripts/gate/selftest.sh` 와 `bash scripts/gate/selftest.sh --no-skip` 모두 exit 0 이고 SKIP 줄과 FAIL 줄이 없다((c-w5), (c-w6), (d11), (d11-os1)–(d11-os8) PASS). 대조(작업 트리 밖의 사본): `cargo-test-check.sh` 의 lib 정규식을 `src.?lib\.rs` 로 바꾸면 (c-w3), (c-w5), (c-w6) 이 FAIL 이고 exit 1, `d11_uses_shims` 를 `MINGW*`·`MSYS*` 만으로 되돌리면 (d11-os3)–(d11-os5) 가 FAIL 이고 exit 1 이다. `docs-check.sh` exit 0. runtime·통합·vitest·cargo 의 수는 시험 코드를 바꾸지 않아 P2-01 의 수를 옮겼다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」의 P2-02 주). 이 태스크의 게이트 실행 수는 Queen 의 품질 게이트가 센다. 실제 UCRT64·CLANG 셸에서 d11 이 도는지는 확인하지 않았고, Windows CI 의 selftest 는 push 뒤의 실행이 보인다(windows-2025 러너는 MINGW64 다).

- 남은 것: 이 태스크는 1441bba (2026-12-19)로 커밋되어 공개 저장소에 push 됐다(공개 커밋 7dbc16e). 그 커밋 표시와 CI 실행은 다음 태스크 P2-03 이 적었다. push 뒤 P2-02 코드의 CI 실행 50442509840(2026-12-19 UTC, P2-03 에서 적음)은 1회차에 세 작업이 모두 성공했다: `gates (ubuntu-24.04)` 는 selftest `--no-skip` PASS, build PASS, runtime 단위 2790(JUnit 파일 115 개), vitest 44, cargo test 79(`lib=79`), lint PASS, 통합 233(파일 15 개, 로컬 방식, 265 초)였고, `desktop (macos-15)`(vitest 44, cargo test 79)와 `desktop (windows-2025)`(vitest 44, cargo test 41)도 성공했다. 바뀐 `selftest.sh` 는 Windows 에서 처음 돌아 통과했다: d11 PASS(심의 길로 통과했다는 것은 앞선 기록의 MINGW64 와 (d11-os1) 에서 한 추론이다), (d11-os1)–(d11-os8), (c-w5), (c-w6) PASS, 건너뛴 시나리오는 (i1) 과 (c-i4) 둘이었다(BACKLOG CI-3). `gates` 의 로그에 「Dependency verification failed」 줄과 「Text file busy」 줄은 없었다. 실제 UCRT64·CLANG 셸은 여전히 미검증이다.

#### P2-01 P1-12h 의 후속: 커밋 표시, CI 실행, desktop 감독 시험의 기다림 — caf7407 (2026-12-19)

태스크 T-20261219-073130-52c1. P1-12h 의 커밋 표시(c1fc824 (2026-12-19), 공개 저장소의 e96f53e)와 Phase 1 의 완료, 사람의 결정 E1·A1(2026-12-19, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-14), P1-12h 코드의 CI 실행 50378650705 을 적고, P1-12h 의 품질 게이트에서 한 번 실패한 desktop 감독 시험을 고친다([docs/BACKLOG.md](docs/BACKLOG.md) P112H-T1). 제품 코드, 게이트 스크립트, `.github/`, `Cargo.toml`·`Cargo.lock` 은 바꾸지 않았다.

##### 수정

- desktop 감독 시험(`desktop/src-tauri/src/runtime/tests.rs`, P112H-T1): `java_17_passes_the_version_check_and_spawns_the_runtime` 과 `an_allow_listed_shell_env_spawns_the_runtime_and_the_missing_data_dir_is_created_0700` 은 `running + up` 을 기다린 바로 뒤에 `spawned` 표식을 한 번만 확인했다. readiness 와 health 는 자식과 상관없이 가짜 서버가 답하므로 부하 아래에서는 상태가 표식보다 먼저 보일 수 있다(P1-12h 의 품질 게이트 3회차에서 앞 시험이 한 번 실패했다. 같은 머신에서 다른 시험 묶음이 돌던 중이었다). 이제 다른 시험이 이미 쓰던 제한 있는 기다림(`wait_file`, 10 초)으로 기다린다. 같은 꼴을 찾다 본 시험 (3) `an_exiting_child_gives_failed_exited_with_a_masked_tail_and_no_token_or_key_in_json` 의 기다림은 `admin token=`·`master key=` 로 시작하는 꼬리 줄도 둘씩 기다린다(자식의 출력은 따로 도는 스레드가 읽는다). 뒤의 가림 확인은 바꾸지 않았다. 모듈 설명에 그 규칙을 적었다. 시험 수는 그대로다(79).

##### 변경

- 문서(P1-12h 후속): P1-12h 의 커밋 표시를 c1fc824 (2026-12-19) 로 바꾸고 Phase 1 을 완료로 적었다(이 파일의 Phase 1 제목과 P1-12h 항목, README 의 현재 상태와 표, [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 의 Phase 1 줄과 「Phase 1 태스크」 표, BACKLOG 의 출처 범례·P108-8 (1)–(5)·P112F-3, Phase 1 보고의 요약·근거·태스크 표·테스트 표·「다음 단계」 1–2, REQUIREMENTS AR-8 Q8 과 AR-14, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」). 사람의 결정 E1 「변경 없이 다시 (권장)」과 A1 「받아들이고 커밋·병합·push (권장)」(2026-12-19)을 REQUIREMENTS AR-14 와 Phase 1 보고 「사람의 결정」에 적었다. A1 은 세 부분 충족(SQL Server, 쓰기 거부 d, 로그의 비밀번호 평문 f)인 채로 Phase 1 을 닫는 것의 받아들임이고, AR-3 의 읽기는 그대로 Queen 의 추론이다. 제안 상태의 ADR 15 건은 그대로다(커밋의 승인은 ADR 의 승인이 아니다).
- 문서(CI): P1-12h 코드의 CI 실행 50378650705 을 적었다(BACKLOG CI-1·P112F-4·P112G-2, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, README, ARCHITECTURE 의 미검증 줄, [ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md)과 ADR 목록, Phase 1 보고, 아래 P1-12h 의 「남은 것」). 실행 50290338350 을 마지막 실행이라고 적던 곳(README, ARCHITECTURE, ADR-020, ADR 목록, Phase 1 보고)을 실행의 코드로 적었다.
- BACKLOG: 새 완료 행 P112H-T1(ID 범례에 `P112H-Tn`, 출처 범례에 P2-01). 열린 항목은 늘지 않는다(121). Phase 1 보고 「남은 문제」에 P112H-T1 이 121 개에 들지 않는 까닭(E1)을 적었다. TEST_PLAN 「게이트의 desktop 단계」에 기다림의 규칙을, 「테스트 수」에 P2-01 줄과 주를 더했다.
- P1-12h 리뷰의 info 지적: 첫 `integration.sh` 시도의 예산 거부를 「…가 쥔 한도에 새 2 GiB 를 더하면 공유 메모리 예산(4 GiB)을 넘어」로 고쳤다(C3-I2. BACKLOG P112F-3, Phase 1 보고, TEST_PLAN, 아래 P1-12h 의 테스트 줄). 아래 P1-12h 의 테스트 줄과 TEST_PLAN 의 P1-12h 주가 `integration.sh` 를 두 번 돌렸다고 적는다(C3-I3). 아래 P1-12h 항목의 첫 문장이 Phase 1 을 닫은 것을 사실로 적는다(C3-I4). BACKLOG P112F-3 의 출처에 「P1-12h 리뷰 2회차 C2-R8」을 더했고(C3-I5), P0A-N1 과 P0B-R7 의 완료 행 끝에 그 뒤 CI-1 에서 확인됐다고 덧붙였다(C2-R4).

테스트(desktop 의 `tests.rs` 만 바꿨다. macOS arm64 로컬, 2026-12-19): 작업 트리의 `cargo test --locked` exit 0(「79 passed」), `cargo fmt --check` 와 `cargo clippy --locked --all-targets -- -D warnings` exit 0, `docs-check.sh` exit 0. runtime 단위 2790, 통합 233, vitest 44 는 그 코드를 바꾸지 않아 P1-12h 의 수를 옮겼다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」의 P2-01 주). 이 태스크의 게이트 실행 수는 Queen 의 품질 게이트가 센다. 대조 실행(임시 수정은 되돌렸다): 가짜 java 가 `touch spawned` 전에 1 초 쉬게 하면 c1fc824 의 두 시험은 spawned 확인에서 실패하고 새 시험은 통과했다. stderr 의 `master key=` 줄 하나를 뒤에서 도는 하위 셸이 1 초 늦게 찍게 하면 c1fc824 의 시험 (3) 은 키 줄 수 확인에서 실패하고 새 시험은 통과했다. 녹색 실행은 경쟁이 없어졌다는 증명이 아니다(BACKLOG P112H-T1).

- 남은 것: 이 태스크는 caf7407 (2026-12-19)로 커밋되어 공개 저장소에 push 됐다(공개 커밋 04b57db). 그 커밋 표시와 CI 실행은 다음 태스크 P2-02 가 적었다. push 뒤 P2-01 코드의 CI 실행 50413954535(2026-12-18 UTC, P2-02 에서 적음)은 1회차에 세 작업이 모두 성공했다: `gates (ubuntu-24.04)` 는 build PASS, runtime 단위 2790(JUnit 파일 115 개), vitest 44, cargo test 79(`lib=79`), lint PASS, 통합 233(파일 15 개, 로컬 방식, 239 초)였고, `desktop (macos-15)`(vitest 44, cargo test 79)와 `desktop (windows-2025)`(vitest 44, cargo test 41)도 성공했다. `gates` 의 로그에 「Dependency verification failed」 줄과 「Text file busy」 줄은 없었다. 녹색 실행 하나는 P112H-T1 의 경쟁이 없어졌다는 증명이 아니다.

### Phase 1 (완료, c1fc824)

남은 문제: [docs/BACKLOG.md](docs/BACKLOG.md). Phase 1 보고(통과 기준, 태스크별 커밋과 CI, 테스트 수, 사람의 결정, 미검증 항목): [docs/PHASE1-REPORT.md](docs/PHASE1-REPORT.md). P1-01 과 P1-02 는 Phase 1 의 범위(DB 연결, Provider, 관리자 토큰)가 아니라 P0-D 리뷰와 P1-01 리뷰의 후속이다. P1-03 이 Phase 1 범위의 첫 태스크(관리자 토큰), P1-04 가 둘째(마스터 키와 비밀번호 암호)다. P1-05 는 사용자 요청에 따라 Java 기준선을 17 로 맞춘 태스크다. P1-06 은 사용자 결정에 따라 Metadata 저장소를 내장 SQLite 로 바꾼 태스크다. P1-07 은 업무 DB Provider 의 첫 태스크(MariaDB, PostgreSQL)이고 P1-06 리뷰 후속을 함께 했다. P1-07a 는 Windows CI 의 selftest i6 실패(CI-1)만 고친 작은 태스크다. P1-07b 는 그다음 Windows CI 실패(selftest d11)와 Linux CI 에서 한 번 실패한 desktop 감독 시험을 고친 작은 태스크다. P1-08 은 둘로 나눴다(2026-11-24): P1-08a 는 P1-07 리뷰 후속(R1–R7)이고, 다음은 P1-08b 저장소 V2(`database_connection`, 암호화한 비밀번호), P1-09 관리 API 와 CORS, P1-10 Oracle, P1-11 MSSQL, P1-12 Phase 1 마무리다. P1-07c 는 P1-08a 다음에 Windows CI 의 그다음 실패(`cargo-test-check.sh` 가 Windows 형식 `unittests src\lib.rs` 를 lib 블록으로 보지 못함)를 고치고 P1-08a 리뷰 후속을 문서와 Javadoc 에 반영한 작은 태스크다. P1-08b 는 P1-08 의 B 부분(연결 저장)이다. P1-09 는 관리 API 의 연결 리소스와 CORS 쓰기 메서드다. P1-10 은 Oracle Provider 이고 P1-09 리뷰 2회차의 후속(C2-R1, C2-R2)을 함께 했다. P1-10a 는 P1-10 코드의 CI 실행에서 Oracle 통합 시험이 이미지를 받지 못한 것(CI-1)만 고친 작은 태스크다. P1-11 은 MSSQL(SQL Server) Provider 이고 P1-10·P1-10a 리뷰의 후속을 함께 했다. P1-12(Phase 1 마무리)는 하위 태스크 P1-12a → P1-12b → P1-12c → P1-12e → P1-08c → P1-12g → P1-12h 로 나눴다(사람의 결정 Q8, 2026-12-08). 2026-12-13 에 P1-12e 와 P1-08c 사이에 P1-12f(원격 Docker 데몬)가 들어갔다. P1-12a 는 풀 경화와 P1-11 의 후속이다. P1-12a1 은 P1-12a 코드의 CI 실행 48053561937 1회차에서 Linux 에서만 실패한 desktop 감독 시험을 테스트 코드에서 고친 작은 태스크다(원인 분석에 따른 수정이다. 그 코드의 CI 실행 48150372807 이 ETXTBSY 없는 Linux 의 녹색 실행 한 번이고, 경쟁이 없어졌다는 증명은 아니다). P1-12b 는 MariaDB·PostgreSQL·Oracle 의 내부 읽기 전용 조회 경로다(HTTP 없음, SQL Server 는 P1-12c). P1-12c 는 SQL Server 의 늘 롤백하는 조회 경로(실제 서버로 미검증)와 네 DB 의 연결 시험 쓰기 권한 경고이고 P1-12b 리뷰 3회차의 후속을 함께 했다. P1-12e 는 설정 경화(기동 설정 검사와 desktop 바인딩 가드)이고 P1-12c 리뷰 2회차의 후속을 함께 했다. P1-12e1 은 P1-12e 코드의 CI 실행 48787264910 에서 Windows 의 selftest d11 이 다시 실패한 것을 고친 작은 태스크다(그 코드의 CI 실행 48815485289 에서 Windows 의 d11 은 통과했지만 selftest 가 PASS 뒤 exit 1 로 끝났다). P1-12e2 는 그 실행 뒤 d11 의 진단을 뺀 작은 태스크다(그 코드의 CI 실행 48908786281 에서도 Windows 의 selftest 가 PASS 뒤 exit 1 로 끝났다). P1-12e3 은 그 실행 뒤 selftest 의 EXIT trap 에서 chmod 를 돕는 단계로 바꾼 작은 태스크다(그 코드의 CI 실행 48926434405 는 Windows 까지 세 작업이 모두 성공했다). P1-12f 는 P1-08c 의 질문에서 나온 사람의 결정 K3 「서버 LAN 주소로 열기」(2026-12-13)에 따라 업무 DB 통합 시험을 원격 Docker 데몬에서도 돌게 한 태스크이고, 통합 시험의 기반을 바꾸므로 P1-08c 보다 먼저 한다(Queen 의 정함). P1-08c 는 마스터 키 교체(P104-4)와 `SecretCipher.keyId`(P108-7)이고, 첫 run 에서 P1-12e·P1-12e3·P1-12f 리뷰의 후속을 했다(그 코드의 CI 실행 49076251358 은 세 작업이 모두 성공했다). P1-12g 는 Gradle 의존성 검증(CI-2)이고, 오프라인 생성이 실패한 뒤 사람의 결정 Q1 「빠진 메타데이터만 받기 (권장)」(2026-12-13)으로 이 머신의 캐시에서 만든 파일이 모자라(테스터 1회차) 사람의 결정 Q3 「빈 홈에서 다시 생성 (권장)」(2026-12-18)에 따라 빈 Gradle 홈에서 다시 만들었다. P1-08c 의 문서 후속을 함께 했다(그 코드의 CI 실행 50290338350 은 세 작업이 모두 성공했다). P1-12h 는 Phase 1 보고와 마무리이고 마지막 하위 태스크다. 사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」(2026-12-19)에 따라 커밋되어(c1fc824) Phase 1 이 끝났다(그 코드의 CI 실행 50378650705 은 1회차의 `gates` 가 Checkout 에서 러너의 네트워크로 실패했고, 그 작업만 다시 돌린 2회차에 성공했다). 릴리스는 Phase 8 로 미뤘다(2026-11-23).

#### P1-12h Phase 1 보고와 마무리 — c1fc824 (2026-12-19)

태스크 T-20261218-211004-8ecb 는 P1-12 의 마지막 하위 태스크이고, 이 커밋(c1fc824)으로 Phase 1 을 닫았다: 사람이 커밋 때 SQL Server, 쓰기 거부(d), 로그의 비밀번호 평문(f)이 부분 충족인 채로 닫는 것을 받아들였다(사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」, 2026-12-19, P2-01 에서 적음). 코드와 시험은 바꾸지 않았다. 바뀐 것은 문서와, 사람의 결정 Q3a 에 따른 `.github/workflows/ci.yml`·`desktop/src-tauri/Cargo.toml` 의 주석 줄이다. 이 태스크의 Planner 질문에 사람이 답한 결정(2026-12-18, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-14): Q1 「받아들이고 기록 (권장)」, Q2 「조건만 남김 (권장)」, Q3 「이름만 빼고 고침 (권장)」, Q3a 「5곳 모두 (권장)」. 품질 게이트 3회차가 실패한 뒤의 결정(2026-12-19, AR-14): E1 「변경 없이 다시 (권장)」(게이트에서 한 번 실패한 desktop 시험의 경쟁은 이 태스크에서 고치지 않는다). 게이트 스크립트, Gradle 파일, `Cargo.lock` 은 바꾸지 않았다.

##### 추가

- [docs/PHASE1-REPORT.md](docs/PHASE1-REPORT.md): Phase 1 보고. 요약, 통과 기준과 근거(SQL Server, 쓰기 거부, 로그의 비밀번호 평문은 부분 충족), 28 태스크의 커밋·공개 커밋·날짜·그 코드의 CI 실행, 테스트 수의 변화, 사람의 결정(AR-2–AR-14, 제안 상태 ADR 15 건, 사람이 고를 것 다섯), 남은 문제(열린 BACKLOG 121 개의 목표별 묶음), 미검증, 다음 단계.
- 문서: REQUIREMENTS AR-14(사람이 고른 글자 그대로와 보인 선택지), ARCHITECTURE 「Phase 1 태스크」 표.

##### 변경

- BACKLOG 정리(Q1): P108-8 (1)–(5) 를 완료 표에 「받아들임」으로 옮겼다(코드 변경 없음). 열린 P108-8 에는 (6) 만 남는다(Phase 6 연결 화면). P108-6 에 sqlite-jdbc 를 올릴 때 다시 본다고 적었다. REQUIREMENTS AR-8 Q8 의 상태도 고쳤다.
- BACKLOG 정리(Q2): P0A-N2, P0A-N3, P0A-N4 의 목표에서 「Phase 1」을 지우고 조건만 남겼다. P110-6 은 그 조건이 지났다고 적고 목표를 「정하지 않음」으로 두었다. 열린 항목의 목표에 「Phase 1」과 「P1-12h 에서 정한다」가 남지 않는다. 출처 범례에 P1-12g 의 커밋과 P1-12h 의 팩토리 태스크를 더했다.
- 이름 빼기(Q3, Q3a): `Cargo.lock` 을 복사해 온 다른 프로젝트의 이름을 다섯 곳(README 의 저장소 구조, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「게이트의 desktop 단계」, `ci.yml` 의 주석 두 줄, `Cargo.toml` 의 주석 한 줄)에서 빼고 「검증된 다른 Tauri 프로젝트」로 고쳤다. `ci.yml` 과 `Cargo.toml` 은 `#` 주석 줄만 바뀌었다(`workflow-check.sh` 통과). 이미 공개한 이력은 다시 쓰지 않았다.
- Phase 1 의 상태: 이 파일의 Phase 1 제목과 보고 링크, README 의 현재 상태(제목, P1-12h 줄, 진행 중 줄 빼기, 문서 표, 저장소 구조의 `adapter-crypto`·`provider-oracle`·`provider-mssql`, Docker 준비물과 `integration.sh` 의 설명), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)(Phase 1 줄의 상태와 보고 링크, 긴 태스크 목록을 「Phase 1 태스크」 표로, 업무 DB 의 「계획 Phase 1」, Windows CI 의 「지금은 실패한다」, Phase 보고 줄), [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」의 P1-12h 줄.
- 문서(P1-12g 후속): P1-12g 의 커밋 표시 20 곳(12 파일)을 e2a4c3f (2026-12-18) 로 바꿨다(괄호 안 표준 꼴, CHANGELOG 제목, README 표, BACKLOG 완료 표, TEST_PLAN 「테스트 수」의 표). P1-12g 코드의 CI 실행 50290338350 을 적었다(BACKLOG CI-1·CI-2·P112F-4, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, README 표, 아래 P1-12g 의 「남은 것」). P112G-2 는 열어 두고 목표를 빈 Gradle 캐시로 도는 첫 CI 실행으로 좁혔다: 이 실행은 캐시를 정확한 키로 복원했다.

##### 수정

- P1-12g 리뷰 후속 L1: TEST_PLAN 「CI」의 캐시 항목이 「Gradle 의존성 검증」을 「아래」라고 했다. 그 절은 위에 있다.
- P1-12g 리뷰 후속 I1: ADR-035 와 TEST_PLAN 「Gradle 의존성 검증」에서 `-g` 가 가리는 것에 `~/.gradle/init.gradle` 과 `~/.gradle/init.d` 의 초기화 스크립트(예: 저장소를 미러로 바꾸는 설정)를 더했다.
- P1-12g 리뷰 후속 I3: BACKLOG CI-3 의 코드 스팬 안 파이프를 역슬래시로 막아 그 줄이 여섯 칸으로 그려진다. 이 파일의 같은 글은 표가 아니라 그대로 두었다.
- P1-12h 리뷰 1회차 후속(R1–R9, 문서만): README 의 CI 이력(Linux `gates` 는 P1-10 코드에서 실패, Windows 는 P1-12e–P1-12e2 코드에서 다시 실패한 뒤 P1-12e3 코드부터 통과)과 ARCHITECTURE 의 Windows CI 줄을 바로잡았다(R1, R2). ADR-035 와 ADR 목록의 「CI 는 아직 돌지 않았다」를 실행 50290338350 의 결과(정확한 키로 복원한 캐시, 「Dependency verification failed」 없음)로 바꾸고 P112G-2 를 빈 Gradle 캐시로 도는 첫 CI 실행으로 맞췄다(R3). ADR-020, ADR-026, ADR 목록의 「Windows 작업은 실패한다」를 지금 상태로 바꿨다(R4. PHASE0-REPORT 의 날짜 붙은 주는 그대로). SECURITY 「알려진 빈 곳」의 P0A-N4 목표를 BACKLOG 처럼 조건으로 바꿨다(R5, AR-14 Q2). Phase 1 보고: SQL Server 기준을 닫는 AR-3 의 읽기는 Queen 의 정함(추론)이라고 적고, 쓰기 거부(d)의 근거(AR-9 B6, AR-8 Q1, ADR-004, 같은 꼴의 B5·C2)를 더했으며, 「다음 단계」 1 에 커밋이 세 부분 충족(SQL Server, 쓰기 거부(d), 로그의 비밀번호 평문(f). f 는 리뷰 2회차 C2-R1 에서 더했다)을 받아들이는 사람의 결정이라고 적었다(R6). 「미검증」이 고른 목록이라고 밝히고 P107-7, P107-9, pgjdbc 의 `sslcert`·`sslkey`, P112F-3, P112F-4, P1-12a1 의 ETXTBSY 수정을 더했다(R7). 테스트 수의 출처에 옮긴 줄(P1-12e1, P1-12e2, P1-12e3, P1-12g)과 P1-12g 줄이 CI 50290338350 의 수와 같다는 것을 적었다(R8). ARCHITECTURE 그림의 「Provider 는 Phase 1」을 「Phase 1 에서 구현(P1-07·P1-10·P1-11)」로 고쳤다(R9).
- P1-12h 리뷰 2회차 후속(C2-R1–C2-R3, C2-R6, C2-R8, 문서만): 커밋이 받아들이는 부분 충족에 로그의 비밀번호 평문(f, P109-1)을 더했다. 고친 곳은 Phase 1 보고의 요약과 「다음 단계」 1, README 의 현재 상태, ARCHITECTURE 의 Phase 1 줄, 이 파일의 보고 줄과 리뷰 1회차 후속 줄이다. 보고 표의 f 상태(부분 충족)는 그대로다. 보고 「통과 기준과 근거」에 f 의 근거를 적었다: BACKLOG 의 남는 위험과 운영 안내, 제안 상태의 ADR-029, 그리고 P109-1 을 받아들이는 사람의 결정이 없다는 것(C2-R1). d 의 근거에서 남는 위험을 적는 결정(AR-9 B6·B5, AR-10 C2), 범위의 결정(AR-8 Q1), Phase 2 의 방어 계획(ADR-004)을 나눴다(C2-R2). REQUIREMENTS AR-14 「Queen 의 정함」에 AR-3 의 읽기는 추론이고, 부분 충족 기준(SQL Server, d, f)을 받아들일지는 커밋 때 사람이 정한다고 적었다(C2-R3). ADR-020 의 2026-12-13 주에 실행 50290338350 은 복원한 캐시로 통과했고 빈 캐시 실행은 아직 없다고 덧붙였다(C2-R6). BACKLOG P112F-3 에 P1-12h 의 첫 `integration.sh` 시도의 예산 거부를 적었다(C2-R8).

- 남은 것: 사람의 결정 A1 「받아들이고 커밋·병합·push (권장)」(2026-12-19)에 따라 이 태스크가 커밋·병합·push 되어(c1fc824, 공개 저장소의 e96f53e) Phase 1 이 끝났다. 그 커밋 표시와 CI 실행은 다음 태스크 P2-01 이 적었다. push 뒤 P1-12h 코드의 CI 실행 50378650705(2026-12-18 UTC, P2-01 에서 적음): 1회차의 `gates (ubuntu-24.04)` 는 Checkout 단계에서 「Failed to connect to github.com port 443」으로 실패했다(러너의 네트워크. 빌드와 시험은 돌지 않았고 코드 문제가 아니다). `desktop (macos-15)`(vitest 44, cargo test 79)와 `desktop (windows-2025)`(vitest 44, cargo test 41)는 1회차에 성공했다. 실패한 작업만 다시 돌린 2회차에 `gates` 가 성공했다: build PASS, runtime 단위 2790(JUnit 파일 115 개), vitest 44, cargo test 79, lint PASS, 통합 233(파일 15 개, 로컬 방식) 288 초. Gradle 캐시는 복원됐으므로 빈 Gradle 캐시로 도는 CI 실행은 아직 없다(P112G-2). 열린 BACKLOG 121 개와 미검증 항목은 [docs/PHASE1-REPORT.md](docs/PHASE1-REPORT.md) 「남은 문제」·「미검증」에 있다. 이 태스크의 품질 게이트 3회차에서 한 번 실패한 desktop 감독 시험은 사람의 결정 E1 「변경 없이 다시 (권장)」(2026-12-19)에 따라 여기서 고치지 않았고 P2-01 이 고쳤다(BACKLOG P112H-T1).

테스트(코드와 시험은 바꾸지 않았다. macOS arm64 로컬의 개발 단계에서 네 게이트를 돌렸다(`integration.sh` 는 두 번)): `build.sh` exit 0. `test.sh` exit 0: selftest PASS, runtime 단위 2790(JUnit 파일 115 개, 건너뜀 0·실패 0), vitest 44, cargo test 79(cargo-test-check `lib=79` OK). `integration.sh` exit 0: 통합 233(JUnit 파일 15 개, 건너뜀 0·실패 0), 원격 Docker 데몬, 493 초. 첫 `integration.sh` 시도는 다른 작업의 샌드박스 컨테이너가 쥔 한도에 새 2 GiB 를 더하면 공유 메모리 예산(4 GiB)을 넘어 MariaDB·PostgreSQL·Oracle 컨테이너가 거부됐다(139 건 실행, 3 건 실패. 환경의 일이고 결함이 아니다, [docs/BACKLOG.md](docs/BACKLOG.md) P112F-3). 예산이 빈 뒤 한 번 더 돌린 실행의 수다. `lint.sh` exit 0(docs-check: OK, workflow-check 통과). 수는 P1-12g 와 같다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」).

#### P1-12g Gradle 의존성 검증과 P1-08c 의 기록 — e2a4c3f (2026-12-18)

태스크 T-20261213-153929-2adf. P1-12 의 하위 태스크이고 BACKLOG CI-2(P0-D 리뷰 1회차 R7, Gradle 의존성 검증이 없다)를 닫는다. 사람의 결정 AR-8 Q4 「넣음, 오프라인 생성 (권장)」(2026-12-08)의 오프라인 생성은 이 머신의 캐시에 원래 메타데이터 파일이 없어 실패했고(Planner 의 시험), Q4 의 멈춤 규칙대로 Queen 이 다시 물었다. 사람의 결정(2026-12-13, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-13): Q1 「빠진 메타데이터만 받기 (권장)」, Q2 「주석만 고침 (권장)」. Q1 로 이 머신의 캐시에서 만든 파일(개발 run A)은 테스터 1회차(2026-12-18)에서 모자랐다: Gradle 의 캐시 정리 뒤 다시 받은 `junit-bom-5.14.3.module` 과 `guava-parent-32.1.3-jre.pom` 의 항목이 없어 온라인 빌드가 「Dependency verification failed」로 실패했다. 반쯤 채워진 캐시로 만들면 빈 캐시가 읽는 파일이 기록되지 않는다. 사람의 결정 Q3 「빈 홈에서 다시 생성 (권장)」(2026-12-18, AR-13)이 Q1 의 생성 방법을 대체했고, 개발 2회차가 파일을 빈 Gradle 홈에서 다시 만들었다. P1-08c 의 문서 후속(커밋 표시, CI 실행, 리뷰 2회차의 글, 테스터가 한 번 본 Oracle 제한 시간의 분류)도 함께 했다. 게이트 스크립트, 빌드 스크립트, `libs.versions.toml`, `gradle.properties`, CI 의 단계와 캐시 설정은 바꾸지 않았다.

##### 추가

- `runtime/gradle/verification-metadata.xml`(Gradle 의존성 검증, [ADR-035](docs/ADR/ADR-035-gradle-dependency-verification.md)): 빈 Gradle 홈에서 `--write-verification-metadata sha256 help spotlessCheck` 로 Gradle 이 쓴 그대로다(작업 트리 루트에서 설치된 Gradle 9.7.1 을 `-p runtime -g <빈 홈> --no-daemon --console=plain` 로 돌렸다. 명령과 까닭은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「Gradle 의존성 검증」). `verify-metadata` 켬, `verify-signatures` 끔, sha256 만이고 구성요소 306 개, 항목 572 개(jar 174, POM 291, `.module` 107)다. 플러그인 마커와 클래스패스(Spring Boot 4.1.2, dependency-management 1.1.7, Spotless 8.11.0), root 와 하위 프로젝트 11 개의 해석 가능한 구성, Spotless 가 태스크를 돌 때 해석하는 google-java-format 1.28.0 이 든다. 엄격 모드(Gradle 의 기본값)라 체크섬이 다르거나 기록에 없는 파일을 해석하면 빌드가 「Dependency verification failed」로 실패한다. 관대 모드와 `off` 는 저장소에 두지 않았다. 생성(Q3, 2026-12-18)은 `--offline` 없이 한 번이었고(exit 0), 받은 것은 파일 587 개(jar 174, POM 306, `.module` 107), 124,366,281 바이트다. 받은 곳은 `repo.maven.apache.org`(Maven Central)과 `plugins.gradle.org`(Gradle Plugin Portal) 둘뿐이다(그 홈의 캐시가 적은 URL). 배포판은 받지 않았다. 항목 572 개는 모두 받은 파일의 sha256 과 같다. run A 의 파일(Q1)보다 `junit-bom-5.14.3.module` 과 `guava-parent-32.1.3-jre.pom` 이 더 있고, 같은 항목 570 개의 체크섬은 모두 같다.
- 문서: 새 [ADR-035](docs/ADR/ADR-035-gradle-dependency-verification.md)(제안)과 ADR 목록의 줄, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「Gradle 의존성 검증」(유지 규칙과 생성 명령, 캐시에 파일이 없을 때, 실패와 보고서를 읽는 법), 새 BACKLOG P112G-1–P112G-6 과 P108C-3, REQUIREMENTS AR-13.

##### 변경

- `.github/workflows/ci.yml` 의 머리 주석(Q2): 「복원한 캐시는 검증하지 않는다(Gradle 의존성 검증이 없다, BACKLOG CI-2)」를 P1-12g 부터의 검증과 그 대상이 아닌 것(Gradle 이 만든 데이터, wrapper 배포판)으로 바꿨다. 주석 줄만이고 단계와 캐시 설정은 그대로다(`workflow-check.sh` 통과).
- 문서(CI-2): ADR-020(결정의 캐시 항목, 남은 문제, 2026-12-13 주), SECURITY(「CI 워크플로」, 알려진 빈 곳), BACKLOG(CI-2 를 완료로, ID 와 출처), REQUIREMENTS(AR-3 의 「Phase 1 마무리로 미룸」과 AR-8 Q4 의 상태), TEST_PLAN 「CI」의 캐시 항목, ARCHITECTURE(Phase 표), ADR-027 의 남은 문제와 DATABASE_SUPPORT 의 CI-2 언급, README(상태 표), 이 항목.
- 문서(P1-08c 후속): P1-08c 의 커밋 표시를 e8d358a (2026-12-13) 로 바꿨다(괄호 안 표준 꼴 41 곳(11 파일), CHANGELOG 제목, README 표, TEST_PLAN 「테스트 수」의 표). P1-08c 코드의 CI 실행 49076251358 을 적었다(BACKLOG CI-1, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, README 표, 아래 P1-08c 의 「남은 것」). P1-08c 테스터 2회차의 원격 통합 실행에서 한 번 Oracle 조회의 제한 시간이 `QUERY_FAILED`(`sqlState=99999`, `vendorCode=22303`)로 분류된 것을 BACKLOG P108C-3(info)으로 적었다. 원인은 확인하지 않았고 사람이 세 길 가운데 고른다.

##### 수정

- P1-08c 리뷰 2회차의 글(C2-R1–C2-R3): DEPLOYMENT 「키 교체」에서 규칙 위반 행을 고치는 길은 ADR-028 결정 4·7 이다(전에는 결정 7 만, C2-R1). `ConnectionCatalog.reencryptStoredPasswords` 의 Javadoc 과 REQUIREMENTS AR-12 의 (4): 행 하나의 `STORE_FAILED` 는 「보통」 기다림 없이 끝난다(리뷰가 든 까닭: 풀 시간 초과도 `STORE_FAILED` 이고 그것은 기다린다, C2-R2. Javadoc 줄만이고 코드는 그대로다). ADR-024 결정 8 의 5 단계: 「…를 하지 못했다」 WARN 이 STORE_BUSY·STORE_FAILED 로 끝나면 아무 행도 다시 암호화하지 않았고, 그 밖의 종류(예외 클래스 이름)면 이미 옮긴 행이 있을 수 있다(C2-R3).

##### 보안

- CI 의 `gates` 작업과 로컬 게이트는 Gradle 이 해석하는 jar·POM·`.module` 을, 복원한 Gradle 캐시 안의 것이든 새로 받은 것이든 기록과 대조하고, 다르거나 기록에 없으면 실패한다(실패 닫힘). 복원한 캐시 안의 jar·POM·`.module` 이 기록과 다르면 조용히 통과하지 않는다. 전에는 복원한 캐시를 그대로 믿었다(CI-2). 오염되었거나 기록과 다른 Actions 캐시는 사람이 지우고 다시 돌린다. `cache: gradle` 이 함께 복원하는 Gradle 이 만든 캐시 데이터(transforms(계측한 플러그인 jar 포함), 컴파일된 빌드 스크립트, 파싱해 둔 메타데이터)는 검증하지 않고 여전히 믿는다(P112G-6).
- 체크섬은 처음 쓸 때 믿기다: 모두 2026-12-18 에 빈 Gradle 홈으로 받은 파일에서 왔고, 공개 저장소가 낸 체크섬과 대조하지 않았다(P112G-1). 이 머신의 캐시로 만든 run A 의 파일과 같은 항목의 체크섬은 모두 같았다(때가 다른 두 다운로드). 서명은 보지 않는다. 개발자 자신의 셸의 관대 모드는 막지 못한다(P112G-5).

- 남은 것: BACKLOG P112G-1–P112G-6. Gradle 의 캐시 정리가 파일을 지우면 개발자 머신의 오프라인 빌드가 실패할 수 있다(온라인 실행은 다시 받아 검증한다, P112G-3). push 뒤의 첫 CI 실행이 이 파일로 도는 첫 CI 실행이다. 생성 명령이 해석하지 않은 것을 CI 가 해석하면 처음 그것을 해석하는 게이트의 Gradle 단계가 실패한다(P112G-2). 복원한 캐시 안의 Gradle 이 만든 데이터는 검증하지 않는다(P112G-6). push 뒤 P1-12g 코드(공개 저장소의 8dea39e)의 CI 실행 50290338350(2026-12-18 UTC)은 세 작업이 모두 성공했다(P1-12h 에서 적음): `gates (ubuntu-24.04)`(test: runtime 단위의 junit-check 합계 tests=2790(JUnit 파일 115 개), vitest 44, cargo test 79. integration GATE PASS: 233 건(파일 15 개), 251 초, 방식 줄 `[it-docker] mode=local`), `desktop (macos-15)`, `desktop (windows-2025)`(cargo test 41). 로그에 「Dependency verification failed」 줄은 없었다. Gradle 캐시는 정확한 키로 복원됐으므로 빈 캐시의 길은 이 실행으로 보지 못했다(P112G-2, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1).

테스트(코드와 시험은 바꾸지 않았다. `ConnectionCatalog.java` 는 Javadoc 한 줄. 모두 macOS arm64 로컬에서 지금 파일로, 검증을 켠 채 돌렸다): 개발 2회차(2026-12-18): 빈 Gradle 홈의 생성 exit 0(받은 파일 587 개, 124,366,281 바이트, Maven Central 과 Gradle Plugin Portal 에서만). 그 홈의 오프라인 `help spotlessCheck compileJava compileTestJava compileIntegrationTestJava` exit 0(새로 받은 파일 0 개). 다시 받기 확인: 그 홈의 캐시에서 junit-bom 5.14.3 과 guava-parent 32.1.3-jre 의 디렉터리를 지우고 온라인 `help spotlessCheck` 를 돌리자 exit 0, 검증 실패 0 이었다. junit-bom 5.14.3 의 `.pom` 과 `.module` 은 다시 받아 검증했고, guava-parent 는 다시 요청하지 않았다. 대조 실험(버리는 사본, ojdbc17 jar 의 sha256 끝 한 글자를 바꿈): 오프라인 `compileJava` 는 exit 1(「Dependency verification failed for configuration ':provider-oracle:compileClasspath'」, `ojdbc17-23.26.3.0.0.jar`). `docs-check.sh` 와 `workflow-check.sh` 가 통과했다. 테스터 2회차: `build.sh`, `test.sh`(runtime 단위 2790, JUnit 파일 115 개, vitest 44, cargo test 79), `lint.sh`, `integration.sh`(통합 233, JUnit 파일 15 개, 원격 Docker 데몬, 442 초)가 모두 exit 0 이었고, 작업 트리의 오프라인 `help spotlessCheck` 도 exit 0 이었다. 테스터 자신의 대조 실험에서도 오프라인 `compileJava` 는 같은 오류로 exit 1 이었다. run A 의 파일(Q3 이 대체했다)로 돈 실행은 기록일 뿐이다(테스터 1회차가 그 파일에서 junit-bom 5.14.3 의 `.module` 과 guava-parent 32.1.3-jre 의 POM 이 빠진 것을 찾았다).

#### P1-08c 마스터 키 교체 — e8d358a (2026-12-13)

태스크 T-20261212-171619-e389. P1-12 의 하위 태스크이고, 사람의 결정 AR-8 Q5 「별도 태스크 P1-08c (권장)」(2026-12-08)이 남긴 server 의 마스터 키 교체(BACKLOG P104-4)와 포트의 `SecretCipher.keyId`(P108-7)를 했다. 이 태스크의 Planner 질문에 사람이 답한 결정(2026-12-13, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-12): K1 「기동 때 자동 (권장)」(이전 키가 있으면 기동 때 다시 암호화, 관리 엔드포인트 없음), K2 「주석만 고치도록 동의 (권장)」(보호 파일 `selftest.sh` 의 주석 두 곳, 아래 「수정」), K3 「서버 LAN 주소로 열기」(권장안이 아니었다. Queen 이 형제 태스크 P1-12f 로 떼어 먼저 했다, 위), K4 「기동은 막지 않음 (권장)」. Queen 의 정함: P1-12f 를 먼저 커밋하고 이 태스크의 작업 트리를 그 뒤의 main 에서 만들었다. 앞 태스크의 리뷰 후속(P1-12e 리뷰 A2-R1–A2-R3·B2-R1–B2-R5, P1-12e3 연쇄의 CH-1–CH-6, P1-12f 리뷰 C3-R1–C3-R4)도 함께 했다. 개발은 run A(후속), run B(`keyId` 와 이전 키 입력), run C(재암호화와 기동 때의 실행), run D(문서)로 나눴고, 리뷰 1회차(둘 다 승인) 뒤의 개발 2회차가 그 후속(A-R1–A-R4, B-R1, B-R2)을 했다. 결정은 [ADR-023](docs/ADR/ADR-023-master-key-delivery.md) 결정 2, [ADR-024](docs/ADR/ADR-024-secret-cipher-format-and-rotation.md) 결정 1·7–9, [ADR-028](docs/ADR/ADR-028-connection-storage.md) 결정 9 에 있다(새 ADR 은 없다). `desktop/` 은 바꾸지 않았다.

##### 추가

- 복호화 전용 이전 마스터 키(server): `QUERYHUB_MASTER_KEY_PREVIOUS`(`queryhub.master-key-previous`) 또는 `QUERYHUB_MASTER_KEY_PREVIOUS_FILE`(`queryhub.master-key-previous-file`) 중 없거나 하나(`MasterKeySource.loadPrevious`). 현재 키와 같은 출처(`ProcessVisibleSources`)·파일·형식·약한 키·관리자 토큰 규칙을 같은 코드로 거치고(현재 키의 메시지 글은 그대로다), 현재 키와 같은 키(같은 kid, 대소문자 무관)도 거부한다. 거부는 포트를 열기 전이고 메시지는 변수와 속성 이름만 말한다. 느슨한 바인딩에서 `QUERYHUB_MASTER_KEY` 와 `QUERYHUB_MASTER_KEY_PREVIOUS` 는 섞이지 않는다(시험으로 고정). 새 `MasterKeyRing` 빈(`@Lazy(false)`)이 현재 키와 이전 키 0 또는 1 개로 `AesGcmSecretCipher` 하나를 만들고 kid 와 이전 키가 있는지만 알린다. 기동 로그의 INFO 한 줄은 「마스터 키를 읽었다 (키 ID <현재>, 복호화 전용 이전 키 ID <이전>).」다(이전 키가 없으면 전과 같다). 이전 키로 암호화한 비밀번호는 이제 `PASSWORD_KEY_UNKNOWN` 이 아니다. 세 번째 kid 는 그대로 `PASSWORD_KEY_UNKNOWN`(409)이다.
- 저장된 접속 비밀번호의 재암호화(P104-4 의 나머지): `ConnectionCatalog.reencryptStoredPasswords()` 가 현재 키가 아닌 행만 다시 검사하고, 저장소 트랜잭션 밖에서 그 행 자신의 문맥으로 복호화해 현재 키로 암호화한 다음, 새 저장소 포트 메서드 `ConnectionRepository.replaceEncryptedPassword` 로 바꾼다. 이것은 짧은 `BEGIN IMMEDIATE` 트랜잭션 하나(지키는 트랜잭션 관리자, P108-6)의 UPDATE 문 하나이고 `row_version` 과 저장 값이 읽은 그대로일 때만 바꾼다(`row_version + 1`, `updated_at`·다른 열·옵션은 그대로). 결과는 수만 담는다(`ReencryptionResult`: 전체, 현재 키, 다시 암호화, 모르는 키, 손상, 규칙 위반, 동시 변경으로 건너뜀, 저장소 실패). 그대로 둔 행은 바이트 그대로이고, 행마다의 저장소 실패는 세고 다음 행으로 간다. 다만 쓰기가 처음 `STORE_BUSY` 로 끝나면(다른 프로세스가 저장소의 쓰기 잠금을 쥐었다) 그 뒤로는 쓰지 않고, 옮길 수 있었던 나머지 행을 저장소 실패로 센다(행마다 busy_timeout 을 기다려 포트가 늦게 열리지 않게, 리뷰 A-R1). 그 행은 다음 기동에서 다시 한다. 행마다 커밋하므로 멈춘 실행 뒤에도 모든 행이 옛 키나 현재 키이고, 두 번째 실행은 0 행이다.
- 기동 때의 실행(K1, K4): 이전 키가 있으면 `StoredPasswordKeyReport`(`@Lazy(false)` SmartInitializingSingleton 하나, 이름은 그대로)가 포트를 열기 전에 다시 암호화하고 그다음 키 보고를 한다. 관리 엔드포인트는 없다. 줄은 하나이고 수와 현재·이전 kid 만 있다: 「저장된 접속 비밀번호 재암호화 (현재 키 ID …, 이전 키 ID …): 전체 N, 대상 N, 다시 암호화 N, 모르는 키 N, 손상 N, 규칙 위반 N, 동시 변경으로 건너뜀 N, 저장소 실패 N」. 현재 키로 옮기지 못한 행이 없으면 INFO(이전 키 설정을 지워도 된다), 있으면 WARN(그 비밀번호를 다시 입력하라)이다. 이전 키와 맞는 행이 없어도 INFO 이고, 어느 경우에도 기동은 멈추지 않는다.

##### 변경

- `SecretCipher` 포트에 `keyId(String stored)`(P108-7): 올바른 형식의 값의 kid 를 복호화 없이 돌려주고 `needsReencryption` 과 같은 입력에서 `MALFORMED`·`UNSUPPORTED_VERSION` 을 던진다(`needsReencryption` 이 그것을 부른다). `ConnectionCatalog.keyReport` 가 그것을 쓰고, application 의 `keyIdOf`, `KEY_ID`, `UNKNOWN_KEY_ID` 는 없앴다. 두 시험 가짜(`RecordingSecretCipher`, `ConnectionAdminControllerTest` 의 암호기)도 구현한다.
- 키 보고의 WARN 안내 글: 「 - 키 목록에 없는 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다」 뒤에 괄호 안의 안내가 붙는다(전에는 「 - 다른 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다」. 수와 모양은 그대로). 이전 키가 없는 기동은 「 (이전 키의 행은 이전 키를 설정하고 다시 시작하면 현재 키로 옮겨진다)」, 이전 키가 있는 기동은 재암호화가 이미 돌았으므로 「 (이전 키를 둔 이번 기동은 재암호화를 이미 시도했다. 이전 키의 행이 남은 까닭은 바로 앞 재암호화 줄의 수를 본다)」다(리뷰 A-R2).
- 다시 암호화한 행은 `row_version` 이 하나 오른다: 그 전에 읽은 버전으로 보낸 수정은 한 번 `VERSION_CONFLICT` 다(KEEP 의 수정이 옛 kid 의 값을 되돌려 쓰지 못한다).
- 문서(run D): ADR-023 결정 2 의 「이전 키」, ADR-024 결정 1·7–9(구현됨)와 대안, ADR-028 결정 5·9 와 대안·결과(옛 WARN 글을 고쳤다), DEPLOYMENT 「server 의 키」의 이전 키와 새 「키 교체」 절차(옛 WARN 글을 고쳤다), SECURITY 「마스터 키」와 알려진 빈 곳, BACKLOG(P104-4·P108-7 완료, P104-5, 새 P108C-1·P108C-2, CI-1·P112F-4 에 CI 실행 49053275598), REQUIREMENTS(새 AR-12, AR-4 Q2·AR-8 Q5 의 상태), TEST_PLAN(「CI」, 「테스트 수」), README(상태 표), ARCHITECTURE(Phase 표).
- 문서(개발 2회차, 리뷰 1회차 후속): ADR-024 결정 8 의 5 단계(「…를 하지 못했다」 WARN 은 아무 행도 다시 암호화하지 않았다는 뜻, B-R2), ADR-028 결정 9(첫 BUSY 뒤 쓰기 멈춤과 키 보고의 두 안내, A-R1·A-R2), DEPLOYMENT 「키 교체」(쓰기 잠금이 있을 때, 키 보고의 안내, 규칙 위반 행은 새 비밀번호와 함께 수정, 빈 `QUERYHUB_MASTER_KEY_PREVIOUS=` 도 설정한 것으로 보고 기동 거부, A-R1–A-R4), 테스터가 잰 통합 233 과 첫 시도의 예산 거부(TEST_PLAN 「원격 Docker 데몬」·「테스트 수」, BACKLOG P112F-3, 아래 「남은 것」, B-R1).

##### 수정

- Metadata 풀 검사(P1-12e 리뷰 A2-R2, P1-12e 전부터 있던 빈 곳): `--spring.datasource.connection-fetch=lazy` 면 Boot 가 `dataSource` 빈을 LazyConnectionDataSourceProxy 로 감싸고, 그 뒤에 도는 `MetadataPoolCheck` 는 감싼 것을 받는다. 그때 데이터 소스 속성의 거부(`rejectManagedDataSourceProperties`)는 건너뛰었고 풀 연결 검사(`verifyPoolConnections`)는 최대 풀 크기 대신 연결 하나만 보았다(실행 JAR 에서 `journal_mode=OFF` 를 연결 하나의 PRAGMA 검사만 잡았다). 이제 두 검사는 JDBC 의 `isWrapperFor`/`unwrap` 으로 Hikari 풀을 벗겨서 본다(`MetadataDatabaseStartupCheck.hikariPool`). 검사의 원래 뜻을 지키는 것이고 새 거부가 아니다.
- 통합 시험 도우미(P1-12f 리뷰 C3-R2–C3-R4): 청소의 `[it-docker] sweep-skip` 줄은 목록의 첫 이름 대신 청소가 본 이름(`/sbx-queryhub-it-` 로 시작하는 이름, 없으면 짧은 Id)을 찍는다(첫 이름은 다른 컨테이너의 옛 링크 별명일 수 있다). 늘 0 으로만 부르던 `removeAttempts(int keepLast)` 의 매개변수를 뺐다. `Daemon.prepare()` 의 Javadoc 이 준비 실패의 기억(`prepareFailure`)을 말한다.
- 보호 파일 `scripts/gate/selftest.sh` 의 주석 두 곳(사람의 결정 K2 「주석만 고치도록 동의 (권장)」, 2026-12-13, 이 태스크의 주석 줄만): EXIT trap 위의 주석은 실행마다의 사실(실행 번호, 이미지, Git 판)을 빼고 까닭만 남겼다(chmod 는 chmod 000 픽스처를 지우도록 돕는 best effort 이고 rm 은 엄격하다. Windows CI 에서 chmod -R 의 실패와 rm -rf 의 성공을 확인했다). d11 블록의 주석에서 실행 48908786281 이 반박한 P1-12e2 의 추론(진단 디렉터리 때문에 trap 이 실패했다)을 뺐다(BACKLOG CI-3 의 (5)). 코드 줄은 바꾸지 않았고, selftest 의 출력은 인자 없이와 `--no-skip` 모두 10144eb 와 바이트까지 같다(283 시나리오).
- 문서: ADR-034 결정 6(환경변수와 서블릿 컨텍스트 매개변수의 키는 Boot 가 정규화한 이름으로 나온다, A2-R3)과 결정 12(감싼 풀, A2-R2), 「세」 거부 시험(ADR-034 결정 1, `BootJarIntegrationTest` 의 Javadoc, B2-R3), TEST_PLAN 의 P1-12e 「2회차 +14」 풀이(B2-R1), 아래 P1-12e 항목의 실행 JAR 시험(B2-R2), DEPLOYMENT 의 기동 거부 목록(B2-R4), P1-12e3 의 커밋 표시를 0210516 (2026-12-12) 로(CH-1), CI 실행 48926434405(CH-2: BACKLOG CI-1·PLAT-1, TEST_PLAN 「CI」, README 표, 아래 P1-12e3 의 「남은 것」), PLAT-1 의 미검증 픽스처(CH-5), REQUIREMENTS AR-11 의 P1-12e3 동의 문장과 K2(CH-6), ADR-027 결정 13 의 이미지 아키텍처(C3-R1), P1-12f 의 커밋 표시를 10144eb (2026-12-13) 로, TEST_PLAN 「원격 Docker 데몬」의 P1-12f 테스터 3회차.

##### 보안

- 이전 키는 현재 키와 같은 거부 규칙을 거치고, 거부 메시지, 로그, 응답, actuator, `toString` 에 나오지 않는다(`MasterKeyLeakTest` 는 DEBUG 로그에서도 본다). 재암호화와 키 보고의 줄에는 수와 kid 만 있고 연결 id, 저장 값(`qh1.…`), 키 값이 없다.
- 교체 동안 이전 키도 런타임 프로세스에 있다: 환경변수로 주면 같은 사용자의 프로세스와 root 가 프로세스 환경에서 읽을 수 있고, 힙 덤프에도 있다(BACKLOG P108C-1). 교체가 끝나면 지운다([docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) 「키 교체」).
- 행마다의 비교 후 바꾸기라 재암호화가 멈춰도 반쯤 쓴 행은 없고, 암호는 저장소 트랜잭션 밖에서 돈다([ADR-028](docs/ADR/ADR-028-connection-storage.md) 결정 5).

- 남은 것: BACKLOG P108C-1(교체 동안의 이전 키), P108C-2(이전 키로도 풀지 못한 행은 다시 입력해야 하고, 줄에 연결 id 가 없어 연결마다 시험해 찾는다), P104-5(desktop 에는 이전 키를 주는 길이 없다). 통합 233 은 테스터 1회차의 원격 게이트 실행(505 초)에서 센 값이다. 그 첫 시도는 다른 작업의 샌드박스 컨테이너가 공유 메모리 예산을 채워 거부됐다(환경의 일이고 결함이 아니다. 예산 거부 경로의 첫 실제 데몬 증거, BACKLOG P112F-3). 이 태스크는 Windows 에서 돌지 않았다(PLAT-1). P1-12f 코드의 CI 실행 49053275598 은 아래 P1-12f 의 「남은 것」에 적었다. push 뒤 P1-08c 코드(공개 저장소의 3e33207)의 CI 실행 49076251358(2026-12-13 UTC)은 세 작업이 모두 성공했다(P1-12g 에서 적음): `gates (ubuntu-24.04)`(build GATE PASS, test: runtime 단위의 junit-check 합계 tests=2790(JUnit 파일 115 개)·failures=0, vitest 44, cargo test 79, integration GATE PASS: 233 건(파일 15 개), skipped=0, 266 초), `desktop (macos-15)`, `desktop (windows-2025)`(selftest PASS 와 실행 48926434405 와 같은 chmod 경고 줄). 통합의 방식 줄은 `[it-docker] mode=local bind=127.0.0.1 ports=docker-random swept=0 (dockerHostIpAddress=localhost)` 였고 「Text file busy」, `sweep-skip`, `cleanup-skip` 줄은 없었다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1).

테스트(단위는 개발 run A–C 와 개발 2회차, macOS arm64 로컬, `--offline`. 통합은 테스터 1회차의 원격 게이트 실행): runtime 단위 2790(JUnit 파일 115 개) = P1-12f 의 2718 + run A 4 + run B 41 + run C 24 + 개발 2회차 3, 모두 통과, 건너뜀 0(개발 2회차가 단위 모듈 열하나를 `--rerun` 으로 한 번에 돌려 센 값이다. 개발 1회차의 2787 은 테스터 1회차의 `test.sh` 도 같은 수로 셌다, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」). run A: `MetadataPoolConnectionCheckTest` +2(감싼 풀의 거부와 풀 크기 2, Hikari 풀이 아닌 DataSource 의 대조), `MetadataStartupFailureTest` +2(`connection-fetch=lazy` 의 이름 거부, 감싼 풀의 「풀 연결 1/4」와 「풀 연결 4 개」). 있던 시험의 단언: `MetadataFlywayConnectionTest` 의 키 없는 대조가 ADR-012 의 고정 빈(`metadataFlywayConnectionDetails` 하나, `MetadataFlywayConnectionDetails`)을 확인하고(A2-R1), `tables(queryhub.db)` 의 doesNotContain 앞에서 `Files.isRegularFile` 을 확인한다(B2-R5, 세 곳). run B: `MasterKeySourceTest` +27(이전 키의 출처, 느슨한 바인딩에서 두 키가 섞이지 않음, 거부 규칙, 모든 거부 메시지에 키 값과 경로가 없음), `MasterKeyStartupTest` +6(틀린 이전 키는 포트 전에 기동 거부, 맞으면 두 kid 의 INFO 줄과 이전 키 값의 복호화, 두 프로파일), `MasterKeyLeakTest` +2, `AesGcmSecretCipherTest` +4(`keyId`, 복호화 전용 이전 키, 세 번째 kid 의 `UNKNOWN_KEY`), `ConnectionCatalogTest` +2. run C: `ConnectionCatalogTest` +5(행 자신의 문맥, 현재 키만 아는 암호기로 열림, 그대로 두는 행 일곱 가지와 정확한 수, 행마다의 BUSY·FAILED, 읽기와 쓰기 사이의 관리자 수정(KEEP 포함), 먼저 커밋한 재암호화 뒤의 `VERSION_CONFLICT`, k 행 뒤에 멈춘 실행과 다시 실행·두 번째 실행 0 행), `SqliteConnectionRepositoryTest` +4 와 `SqliteTransactionBoundaryTest` +1(실제 SQLite: 비밀번호 열과 버전만 바뀜, 트랜잭션 하나, 버전·값·ID 가 다르면 쓰지 않음, 시험 트리거의 강제 실패는 아무것도 남기지 않음, BUSY), `StoredPasswordKeyReportTest` +12(줄의 수준과 글, 수와 kid 만, 실패해도 기동 계속, 이전 키가 없으면 줄 없음), 새 `StoredPasswordReencryptionStartupTest` 2(앱: 포트를 연 순간에 이미 현재 키, 줄 순서, 두 번째 기동은 쓰지 않음, 실제 SQLITE_BUSY·손상·세 번째 키 행의 WARN 과 기동 성공, 세 번째 키는 `PASSWORD_KEY_UNKNOWN`, 재암호화 경로 없음). 개발 2회차(리뷰 1회차 후속): `ConnectionCatalogTest` +2(첫 BUSY 뒤에는 쓰기 시도가 한 번뿐이고 옮길 수 있던 나머지는 저장소 실패, 현재 키와 모르는 키의 행은 그대로 세고 다음 실행이 남은 행을 옮김. FAILED 뒤에는 계속하고 그 뒤의 BUSY 에서 멈춤), `StoredPasswordKeyReportTest` +1(이전 키가 있을 때의 키 보고 안내, 다시 암호화가 행을 남겼을 때와 하지 못했을 때). 있던 시험의 단언: `perRowStoreFailedIsCountedAndTheRunContinues`(전의 이름 `perRowStoreFailuresAreCountedAndTheRunContinues`, 이제 FAILED 둘로 계속 가는 것을 본다), 이전 키가 없을 때의 키 보고 안내 전문, `StoredPasswordReencryptionStartupTest` 의 실제 SQLITE_BUSY 시험(쓰기 한 번, 옮길 수 있던 행도 바이트 그대로, 키 보고의 안내, 쓰기 잠금이 풀린 다음 기동이 남은 두 행을 옮김). 통합 233(테스터 1회차의 원격 게이트 실행, 505 초. 첫 시도는 공유 메모리 예산이 거부했다, 위 「남은 것」) = P1-12f 의 230 + run A 1(Docker 없는 `SandboxContainersTest` 16, `theSweepSkipLineNamesTheSandboxNameNotALegacyLinkAlias`) + run C 2(Docker 없는 새 `MasterKeyRotationIntegrationTest`: 실행 JAR 을 P 로 띄워 만든 행이 N·P 로 다시 띄운 뒤 N 의 kid 이고 버전 + 1, `updated_at` 그대로, 수 줄이 포트 전에 있다. 이전 키를 명령행 속성으로 주면 포트를 열기 전에 0 이 아닌 코드로 끝나고 키가 출력에 없다). 대조 실행: run A 는 감싼 풀 벗기기를 잠시 끄면 새 A2-R2 시험 셋만, run B 는 현재 키와 같은 이전 키의 거부와 두 kid 의 INFO 줄을 잠시 끄면 기대한 시험 여섯만, run C 는 기동 때의 호출, SQL 의 버전 조건, 행의 문맥을 잠시 망가뜨리면 앱 2·저장소 2·카탈로그 5 만 실패했다(파일은 되돌렸다). `selftest.sh` 는 283 시나리오이고 출력이 10144eb 와 바이트까지 같다(K2). vitest 44 와 cargo test 79 는 `desktop/` 이 그대로라 P1-12f 와 같다. `docs-check.sh`, spotless 는 통과했다.

#### P1-12f 원격 Docker 데몬의 통합 시험과 샌드박스 규칙 — 10144eb (2026-12-13)

태스크 T-20261213-074506-20e2. P1-08c(T-20261212-171619-e389)의 계획이 남긴 질문에 사람이 답한 결정 K3(2026-12-13) 「서버 LAN 주소로 열기」에 따라 업무 DB 통합 시험(MariaDB·PostgreSQL·Oracle 의 Testcontainers 클래스)이 다른 작업과 함께 쓰는 원격 Docker 데몬에서도 돌게 했다. 이 결정은 권장안이 아니었다: 권장안은 127.0.0.1 을 지키는 SSH 터널이었고, 컨테이너 시험을 CI 에서만 돌리는 선택지도 고르지 않았다. 원격 데몬에서는 P1-07 AC19 와 BACKLOG P0B-R6 의 기준(컨테이너 포트는 127.0.0.1 에만)이 바뀐다. Queen 은 이 일을 P1-08c 의 형제 태스크로 떼어 P1-08c 보다 먼저 한다. 구현의 일부는 Queen 이 정했다(A1, A2, 시간 제한, MariaDB 기동 시도 1 번, 청소의 15 분). 게이트 스크립트(`scripts/gate/*`)와 `ImagePolicies`·`ImagePoliciesTest` 는 바꾸지 않았다.

##### 추가

- 통합 시험 도우미 `it/support/DockerSandbox`(Docker 에 묻지 않는 판단): 방식 판단, 18000-18999 의 포트 고르기, 이름과 라벨, 바인딩 충돌 분류와 재시도, 메모리 예산 규칙, 청소 판단, 방식 줄. `it/dbprovider/SandboxContainers`(Testcontainers 의 docker 클라이언트에 잇는 쪽): JVM 마다 한 번 방식을 정하고 청소하고 방식 줄을 찍는다. 컨테이너를 만들 때마다 예산을 기다리고 이름, 합친 라벨, 한도, 방식에 따른 포트 바인딩을 둔다. 컨테이너에 접속하는 주소 `connectHost()` 와, 세 컨테이너 클래스의 `doStart()` 를 감싸는 바인딩 충돌 재시도도 이 클래스다.
- 시험: 통합 +71(Docker 없는 `DockerSandboxTest` 56, `SandboxContainersTest` 15. 개발 1회차에는 54 와 7, 2회차에는 56 과 12. 아래).

##### 변경

- 통합 시험의 방식: Testcontainers 의 호스트 주소 `DockerClientFactory.dockerHostIpAddress()`(`TESTCONTAINERS_HOST_OVERRIDE`, 없으면 `docker.host`/`DOCKER_HOST` 의 `tcp://<주소>`)가 사설 IPv4 리터럴이면 원격 방식이다. DB 포트 하나를 그 주소의 18000-18999 무작위 포트(데몬에서 이미 열린 포트는 빼고)에 열고 시험이 그리로 접속한다. 그 밖의 값은 로컬 방식이고 지금처럼 127.0.0.1 의 Docker 가 고른 포트다. DNS 없이 정한다. 원격 데몬에서 돌리려면 `~/.testcontainers.properties` 의 `docker.host=<원격 Docker 데몬의 주소>` 를 두고(`tcp://<사설 IPv4 리터럴>` 이 아니면, 예를 들어 호스트 이름이나 전달된 소켓이면 게이트를 띄우는 셸에 `TESTCONTAINERS_HOST_OVERRIDE=<서버 LAN 주소>` 도 둔다) 이미지를 서버에 미리 둔다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「integration.sh」의 「원격 Docker 데몬」).
- 두 방식 모두(Queen 의 결정 A1): 이름 `sbx-queryhub-it-<mariadb|postgresql|oracle>-<16진 8 자>`, 라벨 `sandbox=claude`·`queryhub.it=true`·`queryhub.it.owner=<클라이언트 호스트 이름>:<pid>:<시작 시각>`(Testcontainers 의 라벨과 합친다), 메모리 2 GiB·CPU 2 개, 메모리 예산(실행 중인 `sandbox=claude` 컨테이너의 한도 합에 새 2 GiB 를 더해 4 GiB 이하. 한도 없는 컨테이너는 2 GiB 로 센다, A2. 3 분 기다린 뒤 실패. 검사한 뒤에 만들므로 두 JVM 이 같은 순간에 검사하면 잠시 넘을 수 있다), 시작 청소(서버에서 두 라벨과 이름으로 거르고, 이 프로젝트의 라벨과 이름 앞부분이 맞고, 만든 JVM 이 이 호스트 이름에서 끝났고 15 분이 지났거나, 만든 JVM 을 알 수 없거나 다른 호스트의 것이면 60 분이 지난 컨테이너만 지운다. 나이는 데몬의 시각으로 잰다), 바인딩 충돌만 새 포트와 새 이름으로 모두 3 번까지(실패한 시도의 컨테이너는 owner 라벨이 이 JVM 일 때만 이름으로 지운다). Testcontainers 자신의 기동 시도는 세 DB 모두 1 번이다(Queen 의 결정: `MariaDBContainer` 는 `configure()` 에서 3 번으로 덮어쓰므로 그 뒤에 1 로 되돌린다). CI 의 컨테이너에도 이름, 라벨, 2 GiB 한도가 새로 걸린다(받아들였다).
- 세션 검사의 이름과 뜻: `containerPortsArePublishedOnLoopbackOnly` → `containerPortsArePublishedOnTheBindAddressOnly`, `everyContainerOfTheSessionPublishesOnLoopbackOnlyAndRyukIsOff` → `everyContainerOfTheSessionIsASandboxOnTheBindAddressAndRyukIsOff`. 묶는 주소(로컬 127.0.0.1, 원격 LAN 주소)만 쓰는지, 원격의 포트 범위, 이름, 라벨, 한도, Ryuk 없음을 본다. `LoopbackPorts` 에는 로컬 소켓용 상수 `LOOPBACK` 만 남았다. 컨테이너에 접속하는 곳(관리자 JDBC URL, pgjdbc 함정 서비스 파일, Oracle `QH_TRAP_ALIAS`)은 `connectHost()` 를 쓴다.
- `runtime/app/build.gradle`: `integrationTest` 의 `onOutput` 이 `[it-docker] ` 로 시작하는 줄만 게이트 출력으로 넘긴다. 방식 줄 말고는, 청소에서 한 컨테이너를 지우지 못했을 때의 `[it-docker] sweep-skip <이름>: <상태>` 와 성공한 기동 뒤 앞선 시도를 지우지 못했을 때의 `[it-docker] cleanup-skip <이름>: <상태>` 뿐이다(둘 다 실패로 두지 않는다, 리뷰 A2-R1/A2-R3). 방식 줄의 예: `[it-docker] mode=remote bind=<서버 LAN 주소> ports=18000-18999 swept=0 (dockerHostIpAddress=<서버 LAN 주소>)`, 로컬은 `[it-docker] mode=local bind=127.0.0.1 ports=docker-random swept=<n> (…)`. Ryuk 주석을 고쳤고 `TESTCONTAINERS_RYUK_DISABLED=true` 는 그대로다.
- 시간 제한(Queen 의 결정, 2026-12-13): Oracle 컨테이너의 `withStartupTimeout` 5 분 → 8 분, `integrationTest` 태스크의 `timeout` 10 분 → 13 분(780 초, 팩토리 게이트의 명령마다 900 초 안). 원격 데몬에서 Oracle 기동이 3 분 48 초, 태스크가 465 초 걸렸기 때문이다. 메모리·CPU 한도(사용자의 샌드박스 규칙)는 바꾸지 않았다. 시험 시간 조정이고 보안이나 설계 방향의 변경이 아니다.
- 문서: TEST_PLAN(업무 DB 통합 줄, 「integration.sh」의 「원격 Docker 데몬」(새), 세션 검사, 강제로 죽은 실행의 정리, 태스크 제한, 「테스트 수」), BACKLOG(P0B-R6 의 K3 메모, P107-11, P108A-R4 의 새 이름, P112F-1–P112F-7 새), SECURITY(「시험 컨테이너」, 알려진 빈 곳), DEPLOYMENT(Docker), ADR-027(결정 13 의 메모, 결과), DATABASE_SUPPORT(시험 환경), README(상태 표), 이 항목.

##### 보안

- 사람의 결정 K3 로 원격 데몬에서는 버리는 비밀번호의 시험 DB 가 `<서버 LAN 주소>:18000-18999` 에 열린다: 시험이 도는 동안 같은 LAN 의 누구나, 그리고 공용 Docker 호스트에 접근할 수 있는 누구나 시험 DB 에 닿을 수 있다(BACKLOG P112F-1). 줄이는 것: LAN 주소에만 연다(0.0.0.0, `::` 아님), 무작위 포트, 실행마다 새 비밀번호, 클래스가 끝나면 지움, 시작 청소. owner 라벨은 클라이언트의 호스트 이름과 pid 를 서버의 컨테이너에 남긴다(비밀은 아니다). 방식 줄에 비밀 값은 없다.
- 로컬 방식(CI 포함)의 바인딩은 그대로 127.0.0.1 이다. `docker.host` 가 호스트 이름이나 unix 소켓, 전달된 소켓인 원격 데몬을 `TESTCONTAINERS_HOST_OVERRIDE` 없이 쓰면 로컬 방식으로 떨어져 서버의 127.0.0.1 에 묶이므로 시험이 닿지 못하고 실패한다(실패 닫힘. 라벨과 한도는 그대로 걸린다). `tcp://<사설 IPv4 리터럴>` 이면 그것만으로 원격 방식이다.

- 남은 것: BACKLOG P112F-1–P112F-7. 원격 데몬에서 청소의 실제 삭제, 예산 기다림, 바인딩 충돌 재시도는 일어나지 않았다(P112F-3). 로컬 방식은 push 뒤 P1-12f 코드(공개 저장소의 09c9eaa)의 CI 실행 49053275598(2026-12-13 UTC, 1회차)에서 처음 실제로 돌았다(P1-08c (e8d358a (2026-12-13))에서 적음, P112F-4): 세 작업이 모두 성공했고, `gates (ubuntu-24.04)`(build, test: runtime 단위 2718(JUnit 파일 114 개)·vitest 44·cargo test 79, lint, integration 230 건(파일 14 개) 227 초)의 방식 줄은 `[it-docker] mode=local bind=127.0.0.1 ports=docker-random swept=0 (dockerHostIpAddress=localhost)` 였으며 `sweep-skip`·`cleanup-skip` 줄은 없었다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1). 늘린 시간 제한으로는 테스터 1회차가 처음 돌았다(P112F-5). 다음 하위 태스크는 P1-08c 다.

테스트(개발 1회차, macOS arm64 클라이언트와 원격 데몬, `env -u CI -u GITHUB_ACTIONS bash scripts/gate/integration.sh`, 위 시간 조정 전): `GATE PASS: integration (gradle exit=0, junit-check exit=0, 478s)`, 통합 220(P1-12e3 의 159 에서 +61: `DockerSandboxTest` 54, `SandboxContainersTest` 7), JUnit 파일 14 개(+2), 모두 실패 0·오류 0·건너뜀 0. 방식 줄은 하나(`mode=remote … swept=0`)였다. 컨테이너 기동은 MariaDB 34.4 초, Oracle 3 분 48 초, PostgreSQL 5.2 초, 클래스 시간은 MariaDB 61.7 초, Oracle 317.3 초, PostgreSQL 34.7 초(겹치지 않음)였고, 실행 뒤 남은 샌드박스 컨테이너는 없었다. runtime 단위 2718 은 P1-12e3 과 같다(`src/main`·`src/test` 변경 없음, 개발 1회차의 `:app:test` 736). 테스터 1회차(2026-12-13, 늘린 제한 8 분/13 분): `integration.sh` exit 0, 게이트 467 초, Gradle 단계 454 초, 통합 220, 클래스 시간 MariaDB 59.1 초, Oracle 312.2 초, PostgreSQL 33.6 초(겹치지 않음). 같은 테스터의 `test.sh` 는 runtime 단위 2718(JUnit 파일 114 개), vitest 44, cargo test 79 였다. 테스터 2회차(개발 2회차의 코드): `integration.sh` exit 0, 게이트 475 초, Gradle 단계 7 분 42 초, 통합 227(159 + `DockerSandboxTest` 56 + `SandboxContainersTest` 12, JUnit 파일 14 개), 클래스 시간 MariaDB 60.4 초, Oracle 317.7 초, PostgreSQL 34.1 초(겹치지 않음), 방식 줄 `mode=remote … swept=0` 하나, 재시도 줄 없음. 같은 테스터의 `test.sh` 는 runtime 단위 2718(JUnit 파일 114 개), vitest 44, cargo test 79 였다. 개발 3회차(리뷰 2회차 후속)는 `SandboxContainersTest` 를 15 건으로 늘려 통합이 230 이 된다(Docker 없는 대상 실행에서 센 값). 팩토리의 품질 게이트가 원격 게이트 실행을 마지막 코드로 다시 한다. 서버의 이미지와 그 Id 는 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「integration.sh」에 있다.

#### P1-12e3 Windows CI 의 selftest EXIT trap 정리 단계 보강과 P1-12e2 의 기록 — 0210516 (2026-12-12)

태스크 T-20261212-101444-2ecc. P1-12e2 코드의 CI 실행 48908786281 에서 Windows 의 selftest 가 d11 진단 없이도 PASS 를 찍은 뒤 exit 1 로 끝난 뒤의 사람의 결정(2026-12-12) 「P1-12e3: 정리 단계 보강 (권장)」([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-11)에 따라 보호 파일 `scripts/gate/selftest.sh` 의 EXIT trap 줄만 고쳤다. 사람은 이 태스크에서만, EXIT trap 줄과 그 바로 위의 주석에만 보호 파일을 바꾸는 데 동의했다. d11 블록(함수 심과 그 주석), 다른 시나리오, 다른 게이트 스크립트, `.github/`, `desktop/`, `runtime/`, 빌드 파일, `.gitignore` 는 바꾸지 않았다.

##### 변경

- `selftest.sh` 의 EXIT trap: `chmod -R u+rwX "$WORK" 2>/dev/null; rm -rf "$WORK"` 를 `chmod -R u+rwX "$WORK" || echo "…" >&2; rm -rf "$WORK"` 로 바꿨다. chmod 는 먼저 돌고, 실패하면 자기 오류(이제 버리지 않는다)와 경고 한 줄 「selftest: 경고: 정리 전 권한 되돌리기(chmod -R u+rwX)가 실패했다. 정리(rm -rf)는 계속한다」을 표준 오류에 남기며 trap 은 멈추지 않는다. `rm -rf` 는 늘 돌고, 실패하면 `set -e` 때문에 selftest 는 그대로 0 이 아닌 값으로 끝난다. trap 은 실패한 selftest 를 통과로 바꾸지 않고, 경고 줄은 환경 값을 찍지 않는다. 그 위의 주석은 chmod 가 권한 000 픽스처를 지울 수 있게 돕기만 한다는 것, 실행 48908786281 의 Windows(이미지 windows-2025-vs2026 20261207.335.1, Git 2.56.1.windows.2)에서 trap 이 PASS 뒤에 실패한 것, 후보(i6 의 네이티브 깨진 심볼릭 링크, 권한 000 픽스처, `adr-link`)를 적고, 원인은 확인하지 않은 추론이며 다음 CI 의 경고 줄이 보여 준다고 밝힌다.
- 문서(P1-12e2 후속): P1-12e2 의 커밋 표시 9 곳(5 파일: CHANGELOG 제목, README 표, BACKLOG PLAT-1·CI-1, REQUIREMENTS AR-11, TEST_PLAN 「CI」·「테스트 수」의 표와 메모 둘)을 86d33d4 (2026-12-12) 로 바꿨다. P1-12e2 코드의 CI 실행 48908786281 을 적었다(아래 P1-12e2 의 「남은 것」, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1·PLAT-1). REQUIREMENTS AR-11 에 이 결정, README 표와 TEST_PLAN 「테스트 수」에 P1-12e3 줄.

- 남은 것: push 뒤 P1-12e3 코드(공개 저장소의 4394667)의 CI 실행 48926434405(2026-12-12 UTC, 1회차)는 세 작업이 모두 성공했다: `gates (ubuntu-24.04)`(build, test: runtime 단위 2718(JUnit 파일 114 개)·vitest 44·cargo test 79, lint, integration 159 건(파일 12 개) 246 초), `desktop (macos-15)`, `desktop (windows-2025)`. Windows 의 selftest 는 PASS 뒤에 chmod 의 경고 줄을 찍고 exit 0 으로 끝났다(「junit-check self-test: exit 0 (56s)」). EXIT trap 의 `chmod -R` 은 그 러너에서 실패하고 `rm -rf` 는 성공한다. chmod 가 자기 오류 글을 찍지 않아 어느 파일에서 실패하는지는 미검증이다(CI-1, PLAT-1). `rm -rf` 도 같은 파일을 지우지 못하면 Windows 는 여전히 실패하지만, 그때는 `rm:` 줄이 까닭을 보여 준다. `selftest.sh` 의 d11 주석에 남은 P1-12e2 의 추론(진단 디렉터리 때문에 trap 이 실패했다)은 실행 48908786281 로 원인에서 빠졌지만 이 태스크의 동의 밖이라 고치지 않았다(P1-08c 가 사람의 결정 K2 로 고쳤다). 보호 파일의 다른 남은 글은 CI-3 그대로다.

테스트(macOS arm64 로컬): `selftest.sh` 는 인자 없이와 `--no-skip` 모두 283 시나리오(`PASS (` 263 줄과 `PASS cargo (` 20 줄), SKIP 0 으로 exit 0 이었고, 표준 출력과 표준 오류를 함께 받은 출력이 86d33d4 와 바이트까지 같다(성공한 chmod 는 아무것도 찍지 않는다). 임시 사본(86d33d4 에 이 `selftest.sh` 를 얹었다)에서 PATH 앞에 둔 가짜 도구로 돌렸다. (a) `chmod -R` 만 오류를 찍고 exit 1 하는 가짜 chmod: selftest 는 PASS 줄 뒤에 그 오류와 경고 줄을 찍고 exit 0 으로 끝났고(인자 없이와 `--no-skip` 모두, 그 앞의 출력은 86d33d4 와 같다), 넘긴 TMPDIR 에 `queryhub-junit-selftest.*` 가 남지 않았다(권한 000 파일도 `rm -rf` 가 지웠다). (b) 그 작업 디렉터리의 `rm -rf` 만 실패하는 가짜 rm: selftest 는 PASS 줄 뒤에 exit 1 로 끝났다(가짜 chmod 와 함께여도 exit 1). (c) 시나리오 하나(w200)의 기대를 일부러 틀리게 한 사본: selftest 는 `selftest: FAIL (1 개 시나리오가 기대와 다르다)` 로 exit 1 이었다(가짜 chmod 와 함께여도 exit 1). 대조로 86d33d4 의 trap 은 같은 가짜 chmod 에서 PASS 줄 뒤에 `rm:` 줄 없이 exit 1 로 끝나고 작업 디렉터리를 남겼다(실행 48908786281 의 Windows 와 같은 모양). runtime·vitest·cargo test 코드는 바꾸지 않았다(수는 P1-12e2 와 같다. 게이트 실행의 수는 Queen 의 게이트가 센다).

#### P1-12e2 Windows CI 의 selftest d11 진단 빼기와 P1-12e1 의 기록 — 86d33d4 (2026-12-12)

태스크 T-20261212-063136-a7a1. P1-12e1 코드의 CI 실행 48815485289 에서 Windows 의 d11 은 함수 심으로 통과했지만 selftest 가 PASS 를 찍은 뒤 exit 1 로 끝난 뒤의 사람의 결정(2026-12-12) 「P1-12e2: 진단 빼기 (권장)」([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-11)에 따라 보호 파일 `scripts/gate/selftest.sh` 에서 d11 의 진단만 뺐다. 사람은 이 태스크에서만, d11 의 진단 부분(진단 함수 `d11_diag`, MSYS 분기의 그 호출 `d11_diag || true`, 그것을 설명하는 주석, 그리고 같은 블록의 d11 주석 갱신)에만 보호 파일을 바꾸는 데 동의했다. 함수 심, `D11_MISSING`, `docs_without_sha`, macOS·Linux 분기, EXIT trap, 다른 시나리오는 7ba3e45 와 같다. 다른 게이트 스크립트, `.github/`, `desktop/`, `runtime/`, 빌드 파일, `.gitignore` 는 바꾸지 않았다.

##### 삭제

- `selftest.sh` 의 d11 진단(Git Bash 에서만 돌던 `INFO (d11-diag)` 줄): 함수 `d11_diag`, 그 호출, 그 주석. 진단은 CI 실행 48815485289 의 Windows 에서 한 번 돌아 목적을 다했다(아래 「변경」). 같은 실행에서 selftest 가 PASS 뒤 exit 1 로 끝난 원인은 진단이 `$WORK` 아래에 만든 디렉터리 때문에 EXIT trap 이 실패한 것으로 추론한다(Queen 의 추론, 확인하지 않았다, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」).

##### 변경

- `selftest.sh` 의 d11 주석: 진단이 본 것(복사한 dirname 은 PATH 가 그 디렉터리뿐일 때 exit 127 이고 표준 출력과 표준 오류가 비었다. ldd 와 cygcheck 는 찾지 못한 DLL 을 보고하지 않았다)과 진단을 뺀 까닭(추론)을 적고, 실행 기록은 TEST_PLAN 「CI」를 가리킨다. 함수 심의 설명과 P1-07b·P1-12e1 의 역사는 그대로 두었고, 「Windows 동작은 미검증」은 실행 48815485289 의 Windows 에서 d11 이 심으로 통과했다로 바꿨다.
- 문서(P1-12e1 후속): P1-12e1 의 커밋 표시 11 곳(7 파일: 괄호 안 표준 꼴 8 곳과 다른 꼴 셋, CHANGELOG 제목·README 표·TEST_PLAN 표)을 7ba3e45 (2026-12-12) 로 바꿨다. P1-12e1 코드의 CI 실행 48815485289 를 적었다(위 P1-12e1 의 「남은 것」, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1·PLAT-1). 함수 심의 Windows 동작이 미검증이라던 글은 실행 48815485289 에서 d11 이 통과했다로 바꿨다(README, REQUIREMENTS AR-11, TEST_PLAN, BACKLOG, 이 파일의 P1-12e1 항목). REQUIREMENTS AR-11 에 이 결정, README 표와 TEST_PLAN 「테스트 수」에 P1-12e2 줄.

- 남은 것: push 뒤 P1-12e2 코드(공개 저장소의 b19d71b)의 CI 실행 48908786281(2026-12-12 UTC, 1회차)의 결론은 실패다: `gates (ubuntu-24.04)`(build, test: runtime 단위 2718(JUnit 파일 114 개)·vitest 44·cargo test 79, lint, integration 159 건(파일 12 개) 243 초)와 `desktop (macos-15)` 는 성공했다. `desktop (windows-2025)` 에서 d11 은 다시 함수 심으로 통과했고(`d11_diag` 는 빠져서 돌지 않았다), selftest 가 「selftest: PASS (... 건너뛴 시나리오 2 개)」를 찍은 뒤 exit 1 로 끝나(「junit-check self-test: exit 1 (70s)」, `rm:` 줄 없음) `test.sh --desktop-only` 가 실패했다. 진단이 없는데 같은 실패가 났으므로 `d11_diag` 는 원인에서 빠진다(위 「삭제」의 추론은 맞지 않았다). 원인은 여전히 Queen 의 추론이고 확인하지 않았다: 스크립트는 그 PASS 줄 바로 뒤에서 `exit 0` 을 부르므로(건너뛴 시나리오가 있는 갈래) exit 1 은 `set -e` 아래의 EXIT trap `chmod -R u+rwX "$WORK" 2>/dev/null; rm -rf "$WORK"` 에서만 올 수 있고, `rm:` 줄이 없으므로 실패한 명령은 chmod 일 가능성이 크다. P1-12e2 리뷰 R1 이 든 다른 설명(새 러너 이미지나 Git 2.56.1.windows.2 가 전부터 있던 픽스처에 다르게 동작한다)과 맞는다. 후보는 모두 추론이고 확인하지 않았다: i6 의 네이티브 깨진 심볼릭 링크(`MSYS=winsymlinks:native`), 권한 000 픽스처(i1, cargo 의 `unreadable.txt`), `adr-link` ([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1). 위 P1-12e3 이 EXIT trap 을 고친다. 복사한 도구가 왜 시작하지 못하는지는 여전히 모른다(d11 은 이제 도구를 복사하지 않는다). 보호 파일의 다른 남은 글은 CI-3 그대로다.

테스트(macOS arm64 로컬): `selftest.sh` 는 인자 없이와 `--no-skip` 모두 283 시나리오(`PASS (` 263 줄과 `PASS cargo (` 20 줄), SKIP 0 으로 통과했고 출력이 7ba3e45 와 바이트까지 같다. `uname` 이 `MINGW64_NT-10.0` 을 찍게 한 임시 사본(7ba3e45 에 이 `selftest.sh` 를 얹었다)에서는 `NO_SHA_BIN` 이 비어 있고 심 여덟 개로 d11 이 통과했으며, `INFO` 줄이 없고 출력이 7ba3e45 의 macOS 출력과 바이트까지 같았다(283 시나리오, 인자 없이와 `--no-skip` 모두 exit 0). 실행 중에 있던 작업 디렉터리 `queryhub-junit-selftest.*` 는 selftest 가 끝난 뒤 넘긴 TMPDIR 에 남지 않았다(EXIT trap 이 성공했다). 같은 사본에서 심을 비우면 d11 이 `dirname: command not found` 로 실패했다(대조, exit 1). runtime·vitest·cargo test 코드는 바꾸지 않았다(수는 P1-12e1 과 같다. 게이트 실행의 수는 Queen 의 게이트가 센다).

#### P1-12e1 Windows CI 의 selftest d11 (러너 이미지 갱신 뒤)와 P1-12e 의 기록 — 7ba3e45 (2026-12-12)

태스크 T-20261211-221806-938a. P1-12e 코드의 CI 실행 48787264910 에서 Windows 작업이 selftest d11 에서 실패한 뒤의 사람의 결정(2026-12-11) 「작은 태스크 P1-12e1 (권장)」([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-11)에 따라 보호 파일 `scripts/gate/selftest.sh` 의 d11 픽스처만 고쳤다. 사람은 이 태스크에서만, d11 픽스처(`NO_SHA_BIN` 준비, MSYS 분기, `docs_without_sha`, 진단 함수 `d11_diag`, 그리고 그 주석)에만 보호 파일을 바꾸는 데 동의했다(진단 함수를 이 범위에 넣는 것은 리뷰 1회차 뒤 Queen 의 정함). 다른 게이트 스크립트(`docs-check.sh`, `lib.sh`, `junit-check.sh`, `cargo-test-check.sh`, `workflow-check.sh`, 게이트 입구 스크립트), `.github/`, `desktop/`, `runtime/` 은 바꾸지 않았다.

##### 수정

- `selftest.sh` 의 d11 픽스처: Git Bash(`uname -s` 가 `MINGW*` 나 `MSYS*`)에서만 도구를 `NO_SHA_BIN` 에 복사하지 않는다(P1-07b 의 `msys-*.dll` 복사도 없앴다). d11 의 docs-check 를 하위 셸에서 실행하고, 그 하위 셸에서만 docs-check 가 쓰는 도구 여덟 개(dirname awk grep cut wc tr find sort) 이름의 bash 함수(심)를 정의해 `export -f` 로 자식 bash 에 넘긴다. 각 심은 픽스처를 만들 때 찾은 진짜 도구를 절대 경로로 부르므로 도구는 자기 디렉터리에서 DLL 을 찾는다. `command -v` 의 결과가 `/` 로 시작하지 않으면(찾지 못했거나 같은 이름의 함수·내장 명령) 심을 만들지 않고, d11 은 docs-check 를 돌리지 않고 `d11 fixture: <도구> 를 찾지 못했다 (command -v)` 를 찍고 FAIL 로 센다(리뷰 1회차 R4). PATH 는 빈 `NO_SHA_BIN` 이므로 `sha256sum` 과 `shasum` 은 여전히 없고, d11 의 기대(`[NO_SHA256_TOOL]`)와 `expect_run` 줄은 그대로다. `docs-check.sh` 와 `lib.sh` 가 이 도구들을 직접만 부르는 것(xargs, `find -exec`, awk 의 `system()`, env 가 없다)을 먼저 확인했다. export 한 함수는 bash 만 보기 때문이다. macOS·Linux 의 픽스처(도구 심볼릭 링크)는 4904c35 와 같다.
- 진단(Git Bash 에서만): d11 앞에 `INFO (d11-diag)` 줄을 출력한다. P1-07b 의 방식으로 dirname 과 그 디렉터리의 `msys-*.dll` 을 새 디렉터리에 복사하고 PATH 를 그 디렉터리로만 두고 실행해 종료 코드, 표준 출력, 표준 오류의 첫 줄을 적고, `ldd` 나 `cygcheck` 가 있으면 그것이 찾지 못했다고 보고한 DLL 이름을 적는다. 이 줄은 PASS, FAIL, SKIP 에 들지 않고 종료 코드를 바꾸지 않는다(하위 셸, `set +eu`, `|| true`, 실행마다 lib.sh 의 `run_with_timeout` 30 초. 출력은 `$()` 가 아니라 진단 디렉터리의 파일로 받으므로 끊은 도구의 손자 프로세스가 기다리게 하지 않는다, 리뷰 1회차 R3. 예외: 그 손자가 끝까지 남아 EXIT trap 의 `rm -rf` 가 실패하면 PASS 뒤 exit 1 이다. 실패 닫힘이고 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」의 P1-12e1 에 적었다). 환경 변수 값은 출력하지 않고 작업 디렉터리 경로는 `$WORK` 로 바꿔 쓴다. 다음 Windows CI 실행에서 옛 방식이 왜 깨졌는지 보려는 것이다.
- 원인(확인하지 않은 추론): 직전 녹색 Windows 작업(실행 48742701194, P1-12c)과 실행 48787264910 사이에 러너 이미지 windows-2025-vs2026 이 20261129.326.1 에서 20261207.335.1 로, Git 이 2.56.1.windows.1 에서 2.56.1.windows.2 로 바뀌었고, P1-12e 는 `scripts/`, `.github/`, `desktop/` 을 바꾸지 않았다(78eb16b..4904c35). 새 Git for Windows 에서 복사한 도구가 `msys-*.dll` 말고 다른 파일도 필요하다고 추정한다.

##### 변경

- 문서(P1-12e 후속): P1-12e 의 커밋 표시 25 곳(10 파일: 괄호 안 표준 꼴 22 곳과 다른 꼴 셋, CHANGELOG 제목·README 표·TEST_PLAN 표)을 4904c35 (2026-12-11) 로 바꿨다. P1-12e 코드의 CI 실행 48787264910 을 적었다(위 P1-12e 의 「남은 것」, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1·PLAT-1). REQUIREMENTS AR-11 에 이 결정, README 표와 TEST_PLAN 「테스트 수」에 P1-12e1 줄.

- 남은 것: 보호 파일의 다른 남은 글은 CI-3 그대로다. push 뒤 P1-12e1 코드(공개 저장소의 d8666db)의 CI 실행 48815485289(2026-12-11 UTC, 1회차)의 결론은 실패다: `gates (ubuntu-24.04)`(build, test: runtime 단위 2718(JUnit 파일 114 개)·vitest 44·cargo test 79, lint, integration 159 건(파일 12 개) 215 초)는 성공했다. `desktop (windows-2025)` 에서 d11 은 함수 심으로 통과했지만(함수 심이 러너에서 통한다), selftest 가 「selftest: PASS (... 건너뛴 시나리오 2 개)」를 찍은 뒤 exit 1 로 끝나(`rm:` 줄 없음) `test.sh --desktop-only` 가 실패했다. 원인은 Queen 의 추론이고 확인하지 않았다: `set -e` 아래의 EXIT trap 에서 `chmod -R` 가 진단 디렉터리 때문에 실패했다(리뷰 메모 C3-R1). `INFO (d11-diag)` 줄: 복사한 dirname 은 exit 127 이고 표준 출력과 표준 오류가 비었으며, ldd 와 cygcheck 는 exit 0 이고 찾지 못한 DLL 을 보고하지 않았다(정확한 원인은 여전히 모른다). `desktop (macos-15)` 는 1회차에 러너 수용량 때문에 단계를 하나도 돌리지 못하고 취소됐고, 2회차(macOS 작업만, 같은 커밋)에서 성공했다. 실행 전체의 결론은 Windows 작업 때문에 실패 그대로다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1). 위 P1-12e2 가 진단을 뺀다.

테스트(macOS arm64 로컬): `selftest.sh` 는 인자 없이와 `--no-skip` 모두 283 시나리오(`PASS (` 263 줄과 `PASS cargo (` 20 줄), SKIP 0 으로 통과했고 출력이 4904c35 와 같다(`INFO (d11-diag)` 줄은 macOS 에서 나오지 않는다). `uname` 이 `MINGW64_NT-10.0` 을 찍게 한 임시 사본에서는 `NO_SHA_BIN` 이 비어 있고 d11 이 함수 심으로 통과했으며 `INFO (d11-diag)` 줄 셋이 나왔고, 나머지 출력은 4904c35 와 같았다(283 시나리오). d11 뒤의 selftest 셸에는 심 함수가 남지 않았다(`type -t` 는 모두 `file`). 같은 사본에서 심을 비우면 d11 이 `dirname: command not found` 로 실패했다(대조). 개발 2회차: 같은 사본에서 `cut` 이라는 함수를 미리 정의하면(`command -v` 가 이름만 낸다) d11 이 `d11 fixture: cut 를 찾지 못했다 (command -v)` 로 FAIL 했고, `sleep 40` 손자 프로세스를 띄우는 가짜 `cygcheck` 에서도 진단은 33 초 만에 끝났다(그때 손자는 살아 있었다, exit 124). 두 회차 모두 macOS 출력은 4904c35 와 바이트까지 같다. runtime·vitest·cargo test 코드는 바꾸지 않았다(수는 P1-12e 와 같다. 게이트 실행의 수는 Queen 의 게이트가 센다).

#### P1-12e 설정 경화: 기동 설정 검사와 desktop 바인딩 가드 — 4904c35 (2026-12-11)

태스크 T-20261211-171232-8d06. P1-12 의 넷째 하위 태스크다. 사람의 결정 AR-8 Q8 「권장안대로 (권장)」(2026-12-08)이 남긴 P0B-H1·R14·R15·P103-1 을 이 태스크의 사람의 결정(2026-12-11, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-11) E1 「운영 설정에서 오면 거부 (권장)」, E2 「출처와 상관없이 기동 거부 (권장)」, E3 「허용 목록 (권장)」, E4 「데스크톱만 (권장)」에 따라 구현했다. 구현 방법의 일부는 Queen 이 정했다(밑줄로 대시를 쓴 Hikari 환경변수의 거부, 셀 수 없는 소스의 한계, 실행 JAR 의 spring.factories 위치, desktop 과 server 를 함께 켠 조합, 커넥터의 리플렉션, 바인딩 주소 메시지의 값, 리뷰 1회차 뒤의 서블릿 컨텍스트 매개변수와 풀을 쓰기 전의 다시 보기, 위협 모델). 결정은 [ADR-034](docs/ADR/ADR-034-startup-configuration-guard.md)(제안, 새)이다. P1-12c 리뷰 2회차의 후속(팩토리 보고서 `runtime/reports/T-20261209-130945-1253/FOLLOWUPS-P1-12c.md`, 저장소 밖)도 함께 했다.

##### 추가

- 기동 설정 검사 `StartupConfigurationGuard`(새 패키지 `com.queryhub.app.config.guard`): `META-INF/spring.factories`(새 파일)에 등록한 EnvironmentPostProcessor 라서 `spring.autoconfigure.exclude` 로 뺄 수 없다. 순서는 `Ordered.LOWEST_PRECEDENCE`(설정 파일, 프로파일 파일, `spring.config.import`, `SPRING_APPLICATION_JSON` 뒤)이고 컨텍스트를 만들기 전에 돈다. 규칙: `AutoConfigurationExcludeRule`(운영 소스의 비어 있지 않은 제외, BACKLOG P0B-R14 완료), `IgnoredConnectionKeyRule`(여섯 접속 설정, P0B-R15 완료), `HikariPoolKeyRule`(허용 목록, P0B-H1 완료), `DesktopBindAddressRule`(desktop 의 루프백 `server.address`, P103-1 완료). 소스마다 Boot 의 `ConfigurationPropertySource` 로 감싸 본다(`GuardedSource`).
- desktop 의 두 번째 방어선 `TomcatBindAddressGuard`(가장 낮은 phase 의 SmartLifecycle, 포트를 열기 전에 모든 Tomcat 커넥터의 주소를 확인)와 그것을 등록하는 컴포넌트 스캔 설정 `BindAddressGuardConfiguration`.
- 리뷰 1회차 뒤(2회차, A-R1): 기동 설정 검사는 소스마다 `server.servlet.context-parameters` 를 Boot 의 바인더로 묶어 그 키(서블릿 컨텍스트 매개변수의 이름)에도 세 규칙을 적용한다(`GuardedSource.contextParameters()`). `MetadataPoolCheck` 는 풀을 쓰기 전에 새 public `StartupConfigurationGuard.checkPoolSettings` 로 지금의 환경에 R15·H1 을 다시 적용한다(머리 문장 `POOL_HEADER`). 그 밖의 2회차: `RuntimeModeResolver.profilesInEffect`(실행 모드 판단과 desktop 판단이 같이 쓴다, A-R5), 커넥터 읽기의 패키지 전용 이음새 `TomcatBindAddressGuard.DetachedConnectorReader`(B-R3), null 커넥터는 검사를 말하는 메시지로 거부(A-R6).
- 시험: 단위 +151, 통합 +4(아래).

##### 변경

- 기동: 전에는 무시되거나 나중에 잡히던 설정이 이제 저장소, 잠금, 풀, 포트보다 먼저 기동을 멈춘다(종료 코드 1, 메시지는 설정 이름과 출처, 값 없음, 표준 출력): 운영 소스의 `spring.autoconfigure.exclude`, 어느 출처의 `spring.datasource.url`·`username`·`password`·`spring.flyway.url`·`user`·`password`, 허용 목록 밖의 `spring.datasource.hikari.*`(대시 자리에 밑줄을 쓴 환경변수 포함), desktop 의 루프백이 아닌·없는·빈 `server.address`.
- 시험 고침: `MetadataStartupFailureTest` 의 `connection-init-sql`·`hikari.jdbc-url` 시험과 `MetadataStartupIntegrationTest` 의 Flyway 시험은 이제 이름으로 거부함을 확인한다. 풀 연결의 PRAGMA 확인은 새 `MetadataPoolConnectionCheckTest.poolConnectionsWhosePragmasWereWeakenedAreRefused` 와 2회차의 실제 기동 시험 `MetadataStartupFailureTest.aPoolWeakenedOutsideTheSettingsIsRefusedOnItsConnectionsBeforeFlyway`(A-R2)가 덮는다. `WithoutMetadataDatabase` 는 Javadoc 만 바꿨다(코드만 만들 수 있는 소스라서 그대로 동작한다). 2회차의 `MetadataFlywayConnectionTest` 는 뜻이 바뀌었다: 풀을 쓰기 전의 다시 보기는 `ApplicationContextRunner` 에서도 돌므로 자동 구성 전체에서는 다섯 소스의 Flyway 키를 그 다시 보기가 거부함을 확인하고, ADR-012 의 고정은 접속 정보 빈 둘만 둔 컨텍스트에서 같은 키로 따로 확인한다(키 없는 대조 하나를 더했다).
- P1-12c 리뷰 2회차의 후속(코드): C2A-R1 `JdbcQueryExecutorTest` 에 성공 길의 닫기 `AssertionError` 를 같은 객체로 다시 던지는 시험, C2A-R2 `JdbcDatabaseProviderTest` 의 확인 실패 10 사례가 DEBUG 줄의 까닭(`nullValue` 포함)과 WARN 이 없음을 확인, C2A-R5 `DatabaseProviderContainerTest.QueryRuntime(Path)` 는 `this(...)` 하나로 위임, C2A-R4 `OracleJdbcProvider.WRITE_PRIVILEGE_QUERY` 의 Javadoc 한 문장(두 번 세기, `role_sys_privs` 의 깊이). 운영 코드는 바꾸지 않았다(Javadoc 말고).
- 문서(P1-12c 후속): P1-12c 의 커밋 표시 69 곳(15 파일: 괄호 안 표준 꼴 66 곳과 다른 꼴 셋. README 의 띄어쓰기 없는 꼴은 표준 꼴로 맞췄다)을 78eb16b (2026-12-11) 로 바꿨다. P1-12c 코드의 CI 실행 48742701194 를 적었다(위 P1-12c 의 「남은 것」, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1). C2B-R1: API_SPECIFICATION 의 `WRITE_PRIVILEGE` 뜻에 서버 프로그램·서버 파일의 권한(Queen 의 정함). C2B-R2: ADR-033 과 DATABASE_SUPPORT 의 「한 호출의 SET ROLE …; COPY …」는 P112B-11 에 기댄 추론으로 표시. C2A-R3: `lo_export`·adminpack `pg_file_write` 는 세지 않는 길(DATABASE_SUPPORT). C2B-R3: ADR-033 결정 7 의 다섯 까닭. C2B-R4: REQUIREMENTS AR-8 Q6·AR-10 C1 의 문서 열에 P112C-11, P112C-12.
- 문서(P1-12e): ADR-034(새), ADR/README, ADR-012(주와 결과), ADR-021(결과), ADR-026, SECURITY(「기동 설정 검사」 새, 명세 대응 글, 저장소 파일, 알려진 빈 곳), BACKLOG(P0B-H1·R14·R15·P103-1 완료, P112E-1–P112E-4 새, P0A-N4 그대로), REQUIREMENTS(AR-11 새, AR-8 Q8 의 상태), ARCHITECTURE, DATABASE_SUPPORT, DEPLOYMENT, TEST_PLAN, README, `application-server.yml` 의 주석. 2회차 문서: ADR-034(결정 5 의 고침, 결정 11–14: 서블릿 컨텍스트 매개변수, 풀을 쓰기 전의 다시 보기, 늦게 들어오는 속성 소스, 위협 모델, 리뷰 이력), SECURITY(「기동 설정 검사」, 통제 표, 알려진 빈 곳), ADR-012·ADR/README(세 번째 방어선), BACKLOG(P112E-5 새, P112E-2, 완료 행), REQUIREMENTS(AR-11 의 리뷰 뒤 Queen 의 정함, AR-8–AR-11 의 「질문의 요약과 답」, B-R4), ARCHITECTURE(Phase 1 줄의 「P1-12e (4904c35 (2026-12-11))」, B-R1), TEST_PLAN, 이 항목(B-R5).

##### 보안

- 막은 길: 운영 설정으로 Metadata 저장소 검사·잠금·Flyway 고정을 빼는 것(P0B-R14), 조용히 무시되던 접속 설정(P0B-R15), 효과를 정하지 않았거나 두 번째 방어선만 잡던 Hikari 키(P0B-H1), desktop 의 넓은 바인딩(P103-1). 2회차부터 `server.servlet.context-parameters.<키>` 로 넘긴 같은 키도 저장소를 열기 전에 거부하고, 풀을 쓰기 전에 지금의 환경을 다시 본다(리뷰 1회차 A-R1). 실행 JAR 시험: 제외, desktop 의 192.0.2.1, 서블릿 컨텍스트 매개변수의 Hikari 키는 exit 1 이고 데이터 디렉터리가 생기지 않으며 Tomcat 줄이 없다(셋 모두 `queryhub.db`·`queryhub.lock` 도 확인한다).
- 남는 위험(BACKLOG): 기동 설정 검사가 보지 않는 풀 설정(`spring.datasource.type`·`jndi-name`·`driver-class-name`, 다른 풀 접두사, 영향 미검증, P112E-1), 셀 수 없는 소스의 모르는 Hikari 키(P112E-2), 커넥터를 읽는 리플렉션은 Boot 를 올리면 실패 닫힘으로 모든 desktop 기동을 멈출 수 있다(P112E-3), server 프로파일은 Phase 4 까지 모든 인터페이스(P112E-4, E4), 거부하지 않는 `spring.main.sources`·`spring.main.allow-bean-definition-overriding`(P112E-5, 나중의 사람의 결정 후보). 빈 `server.address` 는 바인더로만 관찰했고 실행 JAR 로 돌리지 않았다. 옛 환경변수 꼴 `SERVER_SERVLET_CONTEXT_PARAMETERS_…` 는 시험하지 않았다.
- 위협 모델(리뷰 1회차 A-R4, Queen 의 정함): 이 검사는 잘못된 설정을 막는다. 악의적인 운영자는 막지 않는다: QueryHub 의 명령행을 정할 수 있는 사람은 JVM 옵션, 자바 에이전트, 실행 JAR 도 바꿀 수 있다.
- 리뷰 이력: 1회차에 리뷰어 A 는 REQUEST_CHANGES(보안 FAIL), 리뷰어 B 는 APPROVE 였다. medium 하나(A-R1: `server.servlet.context-parameters.*` 로 넘긴 Hikari 키가 검사를 지나 풀에 닿는다, 실행 JAR 로 재현), low 다섯, info 일곱. Queen 은 E3 의 「어느 소스에서든 거부」를 어긴 것이라 개발로 되돌렸다. 2회차는 A-R1 과 A-R2–A-R6, B-R1–B-R5 를 고쳤다. A-R7·B-R6(풀리지 않는 이름의 DNS 조회 시험)은 Queen 의 정함으로 그대로 두었다.

- 남은 것: P112E-1–P112E-5, P0A-N4(키 파일을 더하지 않아 그대로 열려 있다), 다음 하위 태스크 P1-08c → P1-12g → P1-12h. push 뒤 P1-12e 코드(공개 저장소의 cd39286)의 CI 실행 48787264910(2026-12-11 UTC, 1회차)의 결론은 실패다: `gates (ubuntu-24.04)`(build, test: runtime 단위 2718(JUnit 파일 114 개)·vitest 44·cargo test 79 통과·skipped 0·failures 0, lint, integration 159 건(파일 12 개) 218 초)와 `desktop (macos-15)` 는 성공했고, `desktop (windows-2025)` 는 `test.sh --desktop-only` 의 selftest d11 에서 실패했다(`docs-check.sh: line 22: /lib.sh: No such file or directory`, P1-07a 코드의 실행 45262721122 와 같은 증상). 로그에 「Text file busy」 줄이 없다. Windows 의 원인은 확인하지 않은 추론이다(러너 이미지와 Git for Windows 가 바뀌었다, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1). 위 P1-12e1 이 고친다.

테스트(macOS arm64 로컬, 개발 2회차 run 1 의 단위 실행(열한 모듈 강제 재실행)과 전체 통합 실행, `--offline`, 통합은 `env -u CI -u GITHUB_ACTIONS`): runtime 단위 2718(P1-12c 의 2567 에서 +151: app +150(`StartupConfigurationGuardTest` 110, `StartupConfigurationGuardRegistrationTest` 5, `TomcatBindAddressGuardTest` 23, `RuntimeModeResolverTest` 10 → 11, `MetadataFlywayConnectionTest` 6 → 12, `MetadataPoolConnectionCheckTest` 3 → 5, `MetadataStartupFailureTest` 21 → 24), adapter-dbprovider +1. 나머지 모듈은 그대로), JUnit 파일 114 개(+3), 통합 159(155 에서 +4: `BootJarIntegrationTest` 8 → 12). 1회차(개발 run B)는 단위 2681·통합 158 이었다. vitest 44 와 cargo test 79 는 desktop 을 바꾸지 않아 개발 실행에서 돌리지 않았고 앞 태스크의 수를 옮긴다(게이트가 센다). 모두 실패 0·오류 0·건너뜀 0 이고 Gradle 캐시의 파일 수(1회차 546, 2회차 540)와 로컬 이미지 세 개의 ID 는 각 실행 앞뒤로 같았다(받지 않았다). 게이트 실행의 수는 Queen 의 게이트가 센다. 클래스별 수는 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」에 있다.

#### P1-12c SQL Server 의 늘 롤백하는 조회와 연결 시험의 쓰기 권한 경고 — 78eb16b (2026-12-11)

태스크 T-20261209-130945-1253. P1-12 의 셋째 하위 태스크다. 사람의 결정 AR-8 Q2 「늘 롤백하는 트랜잭션 (권장)」, Q6 「경고만 (권장)」(2026-12-08)과 이 태스크의 사람의 결정(2026-12-09, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-10) C1 「데이터·스키마 변경 (권장)」, C2 「기록 + NOCOUNT 되돌리기 (권장)」에 따랐다. 구현 방법의 일부는 Queen 이 정했다(음수는 「알 수 없음」, 확인 중의 `Error`·인터럽트도 성공 그대로, 대체의 걸린 시간은 전체, 도메인 경고의 엄격함). 리뷰 1회차 뒤 Queen 이 C1 의 범위를 서버 프로그램·서버 파일의 권한까지로 읽었다(「Queen 의 정함」, 사람의 결정이 아니다, AR-10). 결정은 [ADR-032](docs/ADR/ADR-032-read-only-query-path.md) 결정 8, 11(고침)과 [ADR-033](docs/ADR/ADR-033-connection-test-write-privilege-warning.md)(제안, 새)이다. SQL Server 쪽은 실제 서버가 없어 단위 시험과 javap 만이고 **미검증**이다(사람의 결정 AR-3 「Oracle만, MSSQL은 테스트 생략」).

##### 추가

- SQL Server 의 조회 경로(AR-8 Q2, BACKLOG P111-2 완료): 새 `ReadOnlyMode.ROLLBACK_ONLY_TRANSACTION`(autoCommit 끔, 처음과 끝의 rollback, `SET TRANSACTION READ ONLY` 없음, commit 없음). `SqlServerJdbcProvider` 는 `readOnlyMode()` 가 이 값, `moreResultsCheck()` 가 `AFTER_ROWS`(mssql-jdbc 13.4.0 의 `getMoreResults(KEEP_CURRENT_RESULT)` 는 언제나 던진다, javap), `sessionResetStatements()` 가 `[SET NOCOUNT OFF]`(C2) 이다. 형식 표: datetime·smalldatetime → TIMESTAMP, datetimeoffset → TIMESTAMP_TZ, money·smallmoney → DECIMAL, uniqueidentifier → TEXT, sql_variant·geometry·geography·json·vector → 자리 표시(형식 코드가 먼저, 소문자 형식 이름이 대신, 코드는 `microsoft.sql.Types` 와 반사 시험). `RunReadOnlyQueryUseCase.QUERYABLE_TYPES` 에 SQL Server 가 있어 복호화 전의 거부가 없어졌다.
- 연결 시험의 쓰기 권한 경고(AR-8 Q6, C1, BACKLOG P107-4 완료): 도메인 `ConnectionTestWarning`(`WRITE_PRIVILEGE`, `PRIVILEGE_CHECK_FAILED`, 고정 메시지)과 `ConnectionTestResult` 의 경고 목록(기존 팩터리와 생성자는 그대로, 빈 목록). SPI 의 `JdbcProviderSpi.writePrivilegeQuery()`(기본 구현 없음)와 네 Provider 의 고정 쿼리(MariaDB `information_schema` 의 권한 표와 GRANTEE 거르기, PostgreSQL `pg_roles`·`has_*_privilege`, Oracle `session_privs`·`user_tab_privs`·`role_tab_privs`·가진 표, SQL Server `IS_SRVROLEMEMBER`·`IS_ROLEMEMBER`·`fn_my_permissions`·`HAS_PERMS_BY_NAME`). `JdbcDatabaseProvider` 가 검증 쿼리와 메타데이터 뒤 같은 연결에서 확인한다(`setQueryTimeout`, `setMaxRows(1)`). 시험은 성공 그대로이고, 기한이 확인 중에 지나도 TIMEOUT 이 아니라 SUCCESS + `PRIVILEGE_CHECK_FAILED` 다.
- 경고가 세는 서버 프로그램·서버 파일의 권한(2회차, 리뷰 1회차 A-R1, Queen 의 C1 범위): PostgreSQL 의 `pg_has_role(current_user, 'pg_execute_server_program'|'pg_write_server_files', 'MEMBER')`(USAGE 는 INHERIT FALSE 구성원의 `SET ROLE` 을 놓친다), MariaDB 의 `FILE`. `pg_read_server_files` 는 세지 않는다. 켜지지 않은 역할: MariaDB 는 `APPLICABLE_ROLES` 로 받았지만 기본이 아닌 역할도 -1(`PRIVILEGE_CHECK_FAILED`, B-R1), Oracle 은 `role_sys_privs` 로 켜지지 않은 역할과 한 단계 역할 안의 시스템 권한도 센다(A-R2).
- 시험: 단위 +80, 통합 +15(아래).

##### 변경

- API: 연결 시험 응답 `data` 에 아홉째 키 `warnings`(늘 있는 배열, 항목은 `{code, message}`, 실패와 경고 없음은 `[]`)가 생겼다. 앞의 여덟 키는 그대로다([docs/API_SPECIFICATION.md](docs/API_SPECIFICATION.md)).
- 분류: `QueryFailureClassifier` 가 SQLState `HY008`(mssql-jdbc 의 조회 제한 시간, `STATEMENT_CANCELED`)을 TIMEOUT 으로 본다(모든 DB 공통, 08 의 연결 규칙이 먼저).
- 로그: 연결 시험의 INFO 줄에 경고 코드(`warnings=[…]`)가 붙는다. 확인 실패는 DEBUG 한 줄(DB 종류, 까닭, 안전한 SQLState, 벤더 코드, 예외 클래스)이다.
- 수 읽기(2회차, A-R3·B-R2): 확인의 수를 원시 `getObject(1)` 가 아니라 `getBigDecimal(1)` 로 읽고 `signum()` 으로 판정한다. 드라이버가 바꾸는 숫자 글도 센다. null 은 까닭 `nullValue`, 드라이버가 바꾸지 못하는 값(숫자가 아닌 글, NaN)은 `exception` 이고 `notANumber` 는 없어졌다. SECURITY 의 P112A-7(원시 `getObject` 를 부르는 운영 코드 없음)이 그대로 맞다.
- 실패 길의 정리(2회차, A-R4): `JdbcQueryExecutor` 의 실패 길에서 `evict()`·`close()` 가 던진 `Throwable` 은 버린다. 먼저 난 실패와 실패의 INFO 줄이 늘 남는다.
- P1-12b 리뷰 3회차의 후속(Queen 의 결정, 팩토리 보고서 `runtime/reports/T-20261209-051001-b4c8/FOLLOWUPS-P1-12b.md`, 저장소 밖): C3A-R1 `JdbcQueryExecutor` 는 실행 틀이 시작된 뒤의 모든 `Throwable`(소비자가 몰래 던진 검사 예외 포함)을 잡아 rollback 다음 내보내기 뒤 같은 객체를 다시 던지고, 실패 길의 rollback 이 `Error` 를 던져도 내보내기는 `finally` 에서 한다. C3A-R2 `ConnectionCatalog.closePoolAt` 의 WARN 글은 이제 중립이다(id, 버전, 예외 클래스만. 「지워지거나 꺼진」은 없어졌다. 버전 변경의 다시 열기에서도 쓴다). C3A-R3 은 BACKLOG P112B-16 에 기록했다(리스에 버전을 묶지는 않았다).
- 시험의 안정성(run B2): 풀 시험(`JdbcQueryExecutorPoolTest`, `PooledConnectionSanitizingTest`, `PoolNetworkTimeoutTest`, 같은 꼴의 `JdbcQueryExecutorTest`)이 기록 목록의 스냅숏을 읽는다. Hikari 의 스레드가 덧붙이는 목록에 `subList` 를 불러 `ConcurrentModificationException` 이 한 번 났다. 단언은 그대로다.
- 문서(P1-12b 후속): P1-12b 의 커밋 표시 66 줄(14 파일, 72 곳)을 48fd558 (2026-12-09) 로 바꿨다. P1-12b 코드의 CI 실행 48223312919 를 적었다(위 P1-12b 의 「남은 것」, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, BACKLOG CI-1). C3B-R1: ARCHITECTURE 의 `ConnectionPools` 줄이 버전 변경의 `closeIfVersion` 을 말하고 ADR-032 결정 1 을 잇는다. C3B-R2: ADR-032 결정 3 의 제목에 「3회차의 실패 규칙은 Queen 의 정함 C2-R1」.
- 문서(P1-12c 2회차): ADR-033(C1 의 범위, 쿼리, `getBigDecimal`, 관찰한 수), DATABASE_SUPPORT(서버 역할의 MEMBER·USAGE·SET 관찰, APPLICABLE_ROLES, `role_sys_privs`, 「서버 프로그램과 서버 파일」), BACKLOG(P112C-11, P112C-12 새, P112C-6·7·8·9), SECURITY(P112A-7 의 글, 알려진 빈 곳, 경고 절), REQUIREMENTS(AR-10 의 Queen 의 C1 범위와 리뷰 이력), ADR-032(결정 2, 결과), TEST_PLAN, README.
- 문서(P1-12c): ADR-032(결정 2·3·8, 새 결정 11, 대안, 결과의 P112C-1–P112C-5), ADR-033(새), ADR/README, ADR-004(구현 줄), ADR-031(결정 6, 결과), API_SPECIFICATION(`warnings`), DATABASE_SUPPORT(SQL Server 의 조회 틀과 형식 표, 「연결 시험의 쓰기 권한 경고」 새, 비교 표의 상태, 시험한 이미지의 시험 수), SECURITY(명세 9절 1·2·4 행, 「SQL Server 연결」, 「연결 시험의 쓰기 권한 경고」 새, 알려진 빈 곳), BACKLOG(P111-2·P107-4 완료, P112C-1–P112C-10 새, P112B-16), REQUIREMENTS(AR-8 Q2·Q6 의 상태, AR-10 새), ARCHITECTURE, TEST_PLAN, README.

##### 보안

- SQL Server 의 서버는 쓰기를 거부하지 않는다: 쓰기 문장은 트랜잭션 안에서 실행되고 마지막 rollback 이 되돌린다. 남는 위험(BACKLOG): 호출 안의 COMMIT·`SET IMPLICIT_TRANSACTIONS OFF` 뒤의 쓰기(P112C-1, medium), 행 뒤 확인이 보지 못하는 SET·USE·COMMIT·같은 호출 안의 NOCOUNT ON·RPC 안의 INSERT 수(P112C-2), 성공한 호출의 세션 변경(P112C-3), 트랜잭션 밖의 부수 효과(`xp_cmdshell`, 연결된 서버, IDENTITY 증가, 시퀀스, P112C-4), 실제 서버 없음(P112C-5).
- javap 발견(ADR-032 결정 11): `setMaxRows` 는 `SET ROWCOUNT` 를 보내는 세션 상태라 조회마다 다시 맞추고(왕복 최대 둘), Hikari 7.0.2 의 닫기는 rollback 뒤에만 autoCommit 을 되돌리므로 성공 길의 닫기가 커밋할 것이 없다.
- 쓰기 권한 경고는 권고일 뿐이다. 권한 이름은 서버 밖으로 나가지 않는다(응답과 로그에는 코드와 고정 메시지만). 보지 못하는 권한이 있다: MariaDB 의 역할로만 받은 권한(`PRIVILEGE_CHECK_FAILED`)과 PUBLIC(P112C-6), PostgreSQL 14 이하의 모든 계정 경고(P112C-7), NOINHERIT·기본 권한(P112C-8), Oracle 의 PUBLIC·스키마 권한·표가 아닌 객체(P112C-9), SQL Server 미검증(P112C-10).
- 조회 경로의 서버 프로그램·서버 파일(2회차의 통합 시험이 고정한다, 컨테이너 안의 /tmp 만): PostgreSQL 의 `COPY … TO PROGRAM`·`COPY … TO '<file>'`(두 서버 역할의 구성원, P112C-11)과 MariaDB 의 `SELECT … INTO OUTFILE`(`FILE`, 이미지의 `secure_file_priv` 는 NULL, P112C-12)은 읽기 전용 트랜잭션 안에서 돌고 프로그램 실행·파일 쓰기 뒤 `NOT_A_QUERY` null/0 이다(medium). 방어는 읽기 전용 계정, 2회차부터 그런 계정을 알리는 경고, Phase 2 의 SQL 검사기다.
- 리뷰 이력: 1회차에서 두 리뷰어가 모두 APPROVE(보안 PASS, 아키텍처 PASS, critical·high 없음)했지만 medium 하나(A-R1: 서버 프로그램·서버 파일을 쓸 수 있는 계정에 경고가 없다)를 냈고, Queen 은 경고의 목적에 닿는 빈틈이라 개발로 되돌렸다. 2회차는 A-R1 과 low 넷(A-R2, A-R3·B-R2, A-R4, B-R1)을 고쳤다. B-R3(info, AC4 의 글자 그대로의 grep 은 P1-12b 의 해시와 P1-12c 표시가 한 줄에 있어 비지 않는다)은 고칠 것이 없다.

- 남은 것: P112C-1–P112C-12, P112B-1–P112B-17, 다음 하위 태스크 P1-12e → P1-08c → P1-12g → P1-12h. push 뒤 P1-12c 코드(공개 저장소의 2f5c0c9)의 CI 실행 48742701194(2026-12-11 UTC)는 1회차에 세 작업이 모두 성공했다: `gates (ubuntu-24.04)`(build, test: runtime 단위 2567(JUnit 파일 111 개)·vitest 44·cargo test 79 통과·skipped 0·failures 0, lint, integration 155 건(파일 12 개) 213 초), `desktop (windows-2025)`, `desktop (macos-15)`. 로그에 「Text file busy」 줄이 없다(P1-12a1 수정 뒤 Linux 의 세 번째 녹색 실행. 증명은 아니다, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」).

테스트(macOS arm64 로컬, 개발 2회차 run 1 의 단위 실행과 전체 통합 실행, `--offline`, 통합은 `env -u CI -u GITHUB_ACTIONS`): runtime 단위 2567(P1-12b 의 2487 에서 +80: domain +4, application +2, adapter-dbprovider +37, provider-mariadb +1, provider-postgresql +2, provider-oracle +2, provider-mssql +29, adapter-web +3, app 그대로. adapter-crypto 90 과 adapter-metadata 216 은 그대로), 통합 155(140 에서 +15: MariaDB 28 → 34, PostgreSQL 26 → 31, Oracle 28 → 32), vitest 44, cargo test 79. 1회차는 단위 2563·통합 149 였다. 모두 실패 0·건너뜀 0 이고 Gradle 캐시의 파일 수(546)와 로컬 이미지 세 개의 ID 는 실행 앞뒤로 같았다(받지 않았다). 게이트 실행의 수는 Queen 의 게이트가 센다. 클래스별 수는 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」, 관찰 값은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「연결 시험의 쓰기 권한 경고」에 있다.

#### P1-12b 내부 읽기 전용 조회 경로 — 48fd558 (2026-12-09)

태스크 T-20261209-051001-b4c8. P1-12 의 둘째 하위 태스크다. 사람의 결정 AR-8 Q1 「내부 전용 (권장)」, Q7 「30초·상한 300초 (권장)」, AR-6 Q3 「P1-12의 조회에서 트랜잭션으로 (권장)」과 이 태스크의 사람의 결정(2026-12-09, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-9) B1 「자리표시, LOB은 읽음 (권장)」, B2 「1천/10만 행, 넘으면 잘림 (권장)」, B3 「조회당 INFO 한 줄 (권장)」, B4 「둘 다 적용 (권장)」, B5 「사후 감지+기록 (권장)」, B6 「남은 위험으로 기록 (권장)」에 따랐다. 구현 방법의 일부는 Queen 이 정했다(「Queen 의 정함」으로 표시: MariaDB 의 행 뒤 확인, 실패하면 언제나 내보내기 C2-R1, 버전 변경의 다시 열기 C2-R3, MariaDB 45xxx 분류의 기록). 결정은 [ADR-032](docs/ADR/ADR-032-read-only-query-path.md)(제안, 새)이다. HTTP 엔드포인트는 없다: 코드와 시험만 조회 경로를 부른다(Phase 1 에는 SQL 파서가 없다). SQL Server 는 늘 롤백하는 트랜잭션(AR-8 Q2)이 들어오는 P1-12c 까지 복호화 전에 거부한다.

##### 추가

- 도메인 `com.queryhub.domain.query`: `ReadOnlyQuery`(제한 시간 기본 30 초·1–300 초·초 단위 올림, 최대 행 수 기본 1,000·1–100,000, fetchSize 기본 500·1–5,000, 범위 밖은 고정 메시지로 거부, `toString` 에 SQL 이 없다), `ColumnInfo`, `ValueKind`, 봉인된 `QueryValue`(Null, Bool, Integer, Decimal, Double, Text·Binary(칸 한도 1,048,576 자·바이트에서 자르고 잘림 표시), Date, Time, TimeTz, Timestamp, TimestampTz, Unsupported), `QueryResultSummary`(행 수, 잘림, 걸린 시간), `QueryFailureKind`(TIMEOUT, READ_ONLY_VIOLATION, NOT_A_QUERY, MULTIPLE_STATEMENTS, QUERY_FAILED, CONNECTION_FAILED, CONNECTION_DISABLED, UNSUPPORTED_DATABASE_TYPE, 고정 한국어 메시지), `QueryFailedException`(분류, SQLState, 벤더 코드만, 원인 없음).
- application `com.queryhub.application.query`: 출력 포트 `QueryExecutor` 와 `RowConsumer`(열 목록 한 번, 그다음 행마다 한 번, `STOP` 으로 멈춤. 행을 List 로 모으지 않는다, ADR-005), 유스케이스 `RunReadOnlyQueryUseCase`(조회할 수 있는 종류는 MariaDB·PostgreSQL·Oracle). `ConnectionCatalog.openPoolForQuery` 가 복호화의 세 번째 자리다: 행을 다시 검사하고, 꺼진 연결(`CONNECTION_DISABLED`)과 SQL Server(`UNSUPPORTED_DATABASE_TYPE`)를 복호화 전에 거부한 뒤 복호화해 `ConnectionPools.ensureOpen`(행 버전이 같으면 열린 풀을 쓰고 다르면 다시 연다, 풀의 잠금 안)을 부르고 비밀번호를 모든 길에서 지운다. 그다음 행을 다시 읽어, 그사이 지워졌거나 꺼졌으면 새 포트 메서드 `ConnectionPools.closeIfVersion` 으로 처음 읽은 버전의 풀만 닫고 NOT_FOUND·CONNECTION_DISABLED 로 거부한다(리뷰 1회차 B-R2). 버전만 바뀌었으면 옛 버전의 풀을 닫고 다시 읽은 행으로 한 번 다시 열며 또 바뀌면 STORE_BUSY 다(Queen 의 정함, 리뷰 2회차 C2-R3, 아래 「보안」).
- adapter-dbprovider: `JdbcQueryExecutor`(실행 틀, 아래 「보안」), `JdbcValueReader`(형식 있는 getter 와 JDK 형식의 `getObject(i, Class)` 만, CLOB·BLOB 은 길이를 정한 `getSubString`·`getBytes` 와 `free`, 바꾸지 않는 형식의 열은 값을 읽지 않는 자리 표시), `QueryFailureClassifier`(정리된 분류, SQLState, 벤더 코드만), `ReadOnlyMode`, SPI 의 `readOnlyMode()`(기본 구현 없음)와 기본 구현이 있는 `sessionResetStatements()`·`queryTimeoutVendorCodes()`·`readOnlyViolationVendorCodes()`·`valueKind(…)`·`moreResultsCheck()`(enum `MoreResultsCheck`, 기본 `BEFORE_ROWS`), `HikariConnectionPools.ensureOpen`·`closeIfVersion`·`lease`. 2회차에 더한 PostgreSQL 만의 내보내기 훅은 3회차에 지웠다(실행기의 모든 DB 규칙이 대신한다).
- Provider: MariaDB(1969, BIGINT UNSIGNED → DECIMAL, 공간 형식은 자리 표시, 세션 되돌리기 문장 `SET SESSION TRANSACTION READ ONLY`, 여러 결과의 확인은 행 뒤 `AFTER_ROWS`, 고정 속성 `allowMultiQueries=false` 와 같은 이름의 선택지 거부), PostgreSQL(uuid·json·jsonb·interval·inet·cidr → TEXT, timetz, timestamptz, bool), Oracle(1013, 1456, DATE → TIMESTAMP, 시간대 있는 TIMESTAMP 두 가지, INTERVAL·ROWID → TEXT, BINARY_FLOAT·BINARY_DOUBLE, BFILE·JSON·VECTOR·OPAQUE 는 자리 표시), SQL Server 는 `NOT_AVAILABLE`.
- 앱의 빈: `JdbcQueryExecutor` 는 `DatabaseProviderConfiguration`, `RunReadOnlyQueryUseCase` 는 카탈로그가 있는 `ConnectionCatalogConfiguration`(Metadata 저장소가 없으면 빠진다).
- 시험: 단위 +121(아래), 통합 +38: 공통 클래스에 상속하는 아홉 시험(형식 변환, 쓰기 거부, 연결 상태, 제한 시간, 최대 행 수, CREATE TABLE, 비밀 값, NOT_A_QUERY 뒤의 새 물리 연결, 한 호출의 여러 문장)과 DB 별 시험: MariaDB 다섯(서버가 오류 없이 자른 결과, 겹친 `SET STATEMENT`, 세션 되돌리기 없이도 조회마다의 읽기 전용 트랜잭션의 거부, CALL, 3회차의 세션 변수 다음 SIGNAL), PostgreSQL 넷(여러 문장의 세션 변경, numeric NaN·±Infinity, 실패한 꼬리, 3회차의 문장 뒤 주석), Oracle 둘(PL/SQL 잠의 결과, 2회차에 `aPlsqlSleepOutcomeUnderTheQueryTimeoutIsObserved` 로 이름을 바꿨다. 3회차의 ALTER SESSION 다음 RAISE). 모두 실제 `RunReadOnlyQueryUseCase`(임시 SQLite 저장소, 실제 AES-GCM 암호기, 실제 Provider 와 풀)를 거친다.

##### 변경

- 로그 수준(사람의 결정 B3, BACKLOG P112A-3): 실패한 조회마다 실행기가 INFO 한 줄(DB 종류, 분류, SQLState, 벤더 코드, 걸린 시간)을 남긴다. 풀 연결의 Statement 계열, ResultSet, 메타데이터, LOB 의 호출 실패 줄은 WARN 에서 DEBUG 로 내렸다(`DriverConnectDataSource.PER_CALL_DEBUG_OWNERS`). Connection 과 풀의 실패는 WARN 그대로다. SQL, 값, 드라이버 메시지는 어떤 수준에도 없다.
- `QueryTimeouts` 의 기본 30 초와 상한 300 초는 `ReadOnlyQuery` 의 상수를 읽는다(한 곳). Provider 와 `SanitizingJdbcProxy` 의 Javadoc 이 관찰한 드라이버 사실과 P112A-7 의 처리를 말한다.
- 문서(P1-12a1 후속): P1-12a1 의 커밋 표시 셋(이 파일의 P1-12a1 제목, TEST_PLAN 의 표 줄과 메모)을 b1e3abe (2026-12-09) 로 바꿨다. P1-12a1 코드(공개 저장소의 7292c07)의 CI 실행 48150372807(2026-12-08 UTC)을 적었다: 1회차(2026-12-08T20:08:58Z)에서 `gates (ubuntu-24.04)` 는 성공했다(build, test: runtime 단위 2366·vitest 44·cargo test 79 통과·skipped 0·failures 0, lint, integration 102 건 186 초. 로그에 「Text file busy」·ETXTBSY 줄이 없다). `desktop (windows-2025)` 는 성공했고, `desktop (macos-15)` 는 단계를 하나도 돌리지 못하고 취소됐다(「The job was not acquired by Runner of type hosted even after multiple attempts」, macOS arm64 러너의 수용량 문제이고 코드 문제가 아니다). 실패한 작업만 같은 커밋으로 다시 돌린 2회차에서 macOS 작업이 성공했고 실행 전체의 결론은 성공이다. 기록은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1, 아래 P1-12a1 항목에 있다.
- 통합 시험 도우미 `SecretCapture` 는 잡은 Logback 사건을 appender 의 잠금 아래에서 복사한다(adapter-dbprovider 의 `LogCapture` 와 같다). 2회차 run 1b 의 첫 전체 통합 실행에서 PostgreSQL 의 새 내보내기 뒤 Hikari 의 닫기 스레드가 목록을 읽는 중에 로그를 남겨 `ConcurrentModificationException` 이 한 번 났다(제품이 아닌 시험 도우미의 경쟁, 단언은 바꾸지 않았다). 고친 뒤 PostgreSQL 클래스와 전체 실행이 각각 한 번 더 통과했다.
- 문서(P1-12b): ADR-032(새), ADR/README, ADR-004(구현 줄: 결정 2 가 세 DB 에 구현됨, 결정 1 의 파서는 Phase 2, 한 호출이 쓰기를 커밋하는 길), ADR-005(구현 줄, 결과), ADR-027(구현 줄, 결정 8·9, 결과), ADR-030(구현 줄, 결정 6, 결과), DATABASE_SUPPORT(「조회 경로와 형식 변환」 새: DB 마다 관찰한 형식 표, 실패 코드, CREATE TABLE, 연결 내보내기. 읽기 전용과 상태 줄, 시험한 이미지의 시험 수), SECURITY(명세 9절 1·2·11·13 행, 「읽기 전용 조회 경로」 새, 알려진 빈 곳), BACKLOG(P110-1·P112A-3·P112A-7·P112A-8 완료, P112B-1–P112B-17 새, CI-1), TEST_PLAN, REQUIREMENTS(AR-9 새: B1–B6 과 Queen 의 정함, AR-8 Q1·Q7 과 AR-6 Q3 의 상태), ARCHITECTURE(포트 표, Phase 1 줄과 메모), README. 2회차에 쓰기 거부의 주장을 코드와 관찰에 맞게 고쳤다(리뷰 1회차 A-R1·B-R1: 「쓰기는 세 DB 모두 거부」는 단일 문장에만 맞다). 3회차에 모든 DB 의 내보내기 규칙, 버전 변경의 다시 열기, P112B-1 의 심각도 medium(B2-R3), AR-9 의 실패한 꼬리 예(B2-R1), Queen 의 정함 표시(B2-R4), ADR-027 의 SPI 목록(B2-R5), CALL 의 버리는 읽기(C2-R5), 새 관찰과 P112B-17 을 적었다.
- 리뷰 이력: 1회차에서 두 리뷰어가 모두 APPROVE(보안 PASS, 아키텍처 PASS, critical·high 없음)했지만 medium 셋을 냈다: 한 호출의 여러 문장이 쓰기를 커밋하고 성공으로 보인다(A-R1, pgjdbc), Oracle PL/SQL 안의 COMMIT 과 문서의 쓰기 거부 주장(B-R1), MariaDB 의 겹친 `SET STATEMENT`(A-R2, 시험 전). Queen 은 이 셋과 지운 연결의 풀(B-R2, 리뷰어 A 는 medium)을 이유로 개발로 되돌렸고, 사람이 B5 「사후 감지+기록 (권장)」을, 2회차 run 1 이 A-R2 를 확인한 뒤 B6 「남은 위험으로 기록 (권장)」을 골랐다. 2회차는 B5(MULTIPLE_STATEMENTS), B-R2(`closeIfVersion`), B-R3·B-R4(시험), A-R3(PostgreSQL NaN 의 고정), 문서를 고쳤다. B-R5 는 바꾸지 않았다. 2회차 리뷰에서도 두 리뷰어가 모두 APPROVE(보안 PASS, 아키텍처 PASS, critical·high 없음)했지만 medium 하나를 냈다: PostgreSQL 만 `execute()` 실패 뒤에 내보내서 Oracle·MariaDB 에서는 실패 전의 세션 변경이 풀 연결에 남는다(C2-R1). low 로는 지우기·끄기 경쟁 시험의 순서(C2-R2), 버전 변경을 보지 않는 다시 읽기(C2-R3), PostgreSQL 의 문장 뒤 주석(C2-R4), 문서 다섯(B2-R1–B2-R5), info 로 CALL 의 버리는 읽기(C2-R5)가 있었다. Queen 은 C2-R1 과 문서의 틀린 주장을 이유로 마지막 자동 재시도로 되돌렸고, C2-R1(실패하면 언제나 내보내기)과 C2-R3(한 번 다시 열기, 또 바뀌면 STORE_BUSY)을 정했다(사람의 결정이 아니다). 3회차는 이 둘, C2-R2·C2-R4 의 시험, 문서를 고쳤다.

##### 보안

- 조회마다 읽기 전용 트랜잭션([ADR-004](docs/ADR/ADR-004-select-only-defense.md) 결정 2, BACKLOG P110-1): 빌림 → `setAutoCommit(false)` → `rollback()` → Provider 의 세션 되돌리기 문장(MariaDB `SET SESSION TRANSACTION READ ONLY`, B4) → `SET TRANSACTION READ ONLY` → `prepareStatement(sql, TYPE_FORWARD_ONLY, CONCUR_READ_ONLY)` → `setQueryTimeout` → `setMaxRows(maxRows + 1)` → `setFetchSize` → `execute()` → `getResultSet()` → 여러 결과의 확인(PostgreSQL·Oracle 은 행 전, MariaDB 는 행 뒤). 결과 집합이 없으면 NOT_A_QUERY. 어느 끝에서도 `rollback()` 다음 `close()` 또는 내보내기이고 `commit()` 은 부르지 않는다. 실제 서버에서 단일 INSERT·UPDATE·DELETE 문장은 MariaDB 25006/1792, PostgreSQL 25006/0, Oracle(MERGE 포함) 72000/1456 의 `READ_ONLY_VIOLATION` 이고 관리자의 행은 그대로였다.
- NOT_A_QUERY 의 연결은 풀에서 내보낸다(B4): `SET SESSION`, `USE`, `ALTER SESSION` 같은 세션 변경이 다음 조회로 넘어가지 않는다(세 DB 의 통합 시험: 다음 조회는 새 물리 연결이고 변경이 보이지 않는다). B4 전의 run B 에서는 MariaDB 의 조회 경로 `SET SESSION TRANSACTION READ WRITE` 가 풀 연결에 남아 다음 조회의 CREATE TABLE 이 커밋됐다. 이제는 그 뒤에도, 날것의 읽기·쓰기 세션 뒤에도 25006/1792 로 거부된다.
- 한 호출의 여러 결과(사람의 결정 B5 「사후 감지+기록 (권장)」, 2회차): 실행 뒤 둘째 결과(결과 집합이나 갱신 수)가 있으면 rollback, 연결 내보내기, 고정 메시지의 `MULTIPLE_STATEMENTS` 이고 요약을 돌려주지 않는다. 실행 전의 SQL 검사는 없다(Phase 2 의 SQL 검사기). PostgreSQL·Oracle 은 열이나 행이 가기 전에 확인한다. MariaDB 는 ADR-005 의 스트리밍을 지키려고 행 뒤에 확인하고(Connector/J 의 행 전 확인은 첫 결과 전체를 버퍼에 올린다) `allowMultiQueries=false` 를 고정한다: 여러 문장은 드라이버가 42000/1064 로 거부하고, 결과 집합을 돌려주는 CALL 은 행을 준 뒤 `MULTIPLE_STATEMENTS` 로 실패하고 내보낸다(Queen 의 정함). PostgreSQL 의 문장 뒤 주석(`SELECT 1; -- note`)도 `MULTIPLE_STATEMENTS` 로 실패한다(닫힌 쪽, 3회차의 통합 시험).
- 실패하면 언제나 내보낸다(Queen 의 정함, 리뷰 2회차 C2-R1, 3회차. 사람의 결정 B5 의 목표를 구현한다): 모든 DB 에서 성공한 조회(소비자의 멈춤과 잘림 포함)만 연결을 풀에 돌려주고, 빌린 연결에서 실행 틀이 시작된 뒤의 실패는 모두 rollback 다음 내보내기다(세션 되돌리기, `execute()`, NOT_A_QUERY, MULTIPLE_STATEMENTS, 여러 결과 확인, 값 읽기, 기한의 TIMEOUT, 소비자 예외, 마지막 rollback). 빌리기 실패는 아무것도 내보내지 않는다. 2회차의 PostgreSQL 만의 `execute()` 실패 뒤 내보내기(Provider 훅)를 대신하고 훅은 지웠다. 통합 시험: Oracle 의 `EXECUTE IMMEDIATE 'ALTER SESSION SET CURRENT_SCHEMA=SYSTEM'` 다음 `RAISE_APPLICATION_ERROR` 는 `QUERY_FAILED` 72000/20001 이고 다음 조회는 새 세션(AUDSID 30115 → 30116)에 QH_READER 다(날것 대조는 SYSTEM). MariaDB 의 `SET SESSION div_precision_increment = 9` 다음 `SIGNAL SQLSTATE '45000'` 하는 CALL 은 `CONNECTION_FAILED` 45000/1644 이고 다음 조회는 새 연결(91 → 92)에 4 다(날것 대조는 9). PostgreSQL 의 실패한 꼬리 시험은 그대로 통과한다. 값: 실패한 조회마다(모든 DB) 새 물리 연결.
- 한 호출이 쓰기를 커밋하는 길(통합 시험이 고정한다, 남는 위험): PostgreSQL 의 `SELECT 1; COMMIT; BEGIN READ WRITE; INSERT …; COMMIT` 은 `MULTIPLE_STATEMENTS`·내보냄이지만 행이 커밋됐다. Oracle 의 `BEGIN COMMIT; INSERT …; COMMIT; END;` 는 `NOT_A_QUERY`·내보냄이지만 커밋됐다. Oracle 의 DDL 은 암묵 커밋이다. MariaDB 의 `SET STATEMENT transaction_read_only=0 FOR CREATE TABLE …` 는 `NOT_A_QUERY` 이지만 표가 생긴다(사람의 결정 B6 「남은 위험으로 기록 (권장)」. 같은 꼴의 INSERT 는 마지막 rollback 이 지운다). 방어는 읽기 전용 계정 권장과 Phase 2 의 SQL 검사기다.
- 지운·끈 연결의 풀(리뷰 1회차 B-R2, 2회차): 조회가 행을 읽은 뒤 관리자가 연결을 지우거나 끄면 그 조회가 풀을 비밀번호 사본과 함께 다시 열어 `closeAll` 까지 남았다. 이제 카탈로그가 `ensureOpen` 뒤 행을 다시 읽고 처음 읽은 버전의 풀만 닫는다(`closeIfVersion`). 관리 쪽은 「쓰기 커밋 → `close(id)`」, 조회 쪽은 「`ensureOpen` → 다시 읽기」라서 빈틈이 없다. 3회차(Queen 의 정함, 리뷰 2회차 C2-R3): 다시 읽은 행의 버전이 다르면 옛 버전의 풀을 닫고 다시 읽은 행으로 한 번 다시 열며(다시 복호화, 비밀번호 사본은 모든 길에서 지운다), 또 바뀌면 STORE_BUSY 로 거부한다. 그래서 Provider 틀과 풀의 설정이 같은 버전이다. 옛 행과 새 행을 읽은 조회가 겹치는 경쟁은 남는다(P112B-16).
- 값은 형식 있는 getter 와 JDK 형식으로만 읽어 드라이버 객체(예: `oracle.sql.BFILE`)가 정리 감싸개 밖으로 나가지 않는다(BACKLOG P112A-7). 제한 시간은 정리된 분류, SQLState(57014, 70100), 벤더 코드(Oracle 1013)로 가른다(P112A-8).
- 통합 시험: 비밀번호와 드라이버 메시지의 표지 글이 TRACE 로그(`com.queryhub`, `com.zaxxer.hikari`), 결과, `QueryFailedException` 사슬, SQLite 저장소 파일에 없다(성공, 실패, 제한 시간).
- 남는 위험(BACKLOG P112B-1–P112B-17, [ADR-032](docs/ADR/ADR-032-read-only-query-path.md) 「결과」): 한 호출이 쓰기를 커밋하는 길(Oracle 의 DDL P112B-1, Oracle PL/SQL 안의 COMMIT P112B-10, PostgreSQL 의 여러 문장 P112B-11, MariaDB 의 겹친 `SET STATEMENT` 의 DDL P112B-12), Oracle `DBMS_SESSION.SLEEP` 은 조회 제한 시간으로 끊기지 않았다(잠을 다 잔 뒤 NOT_A_QUERY), MariaDB 가 오류 없이 자른 결과는 잘림으로 표시되지 않는다, 결과 집합 하나를 돌려주며 세션을 바꾸는 호출이 성공하면 연결이 풀로 돌아간다, 내보내지 못하면 보통처럼 닫는다, 트랜잭션 밖의 부수 효과, 드라이버 안에서 멈춘 fetch 는 330 초 읽기 제한만 끊는다, 시간대, `getString`·`getBytes` 는 값 전체를 읽은 뒤 자른다, PostgreSQL 의 numeric NaN·±Infinity 는 조회 전체를 22003 으로 실패시킨다(P112B-13), MariaDB 의 CALL 은 행을 준 뒤 실패하고 잘림 뒤의 버리는 읽기는 `max_statement_time` 과 소켓의 읽기 제한만 묶는다(P112B-14), 실패한 조회마다 새 연결(모든 DB, P112B-15), 옛 행과 새 행을 읽은 조회가 겹치는 풀 경쟁(P112B-16), MariaDB 는 사용자 SQLState 45xxx 를 `CONNECTION_FAILED` 로 알린다(P112B-17, 닫힌 쪽).

- 남은 것: SQL Server 의 늘 롤백하는 트랜잭션과 네 DB 의 쓰기 권한 경고(P1-12c 에서 구현), P112B-1–P112B-17, 다음 하위 태스크 P1-12c → P1-12e → P1-08c → P1-12g → P1-12h. push 뒤 P1-12b 코드(공개 저장소의 39409ef)의 CI 실행 48223312919(2026-12-09 UTC)는 1회차에 세 작업이 모두 성공했다: `gates (ubuntu-24.04)`(build, test: runtime 단위 2487(JUnit 파일 111 개)·vitest 44·cargo test 79 통과·skipped 0·failures 0, lint, integration 140 건(파일 12 개) 213 초), `desktop (windows-2025)`, `desktop (macos-15)`. 로그에 「Text file busy」 줄이 없다(P1-12a1 수정 뒤 Linux 의 두 번째 녹색 실행. 증명은 아니다, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」).

테스트(macOS arm64 로컬, 개발 3회차 run 1, `--offline`, 통합은 `env -u CI -u GITHUB_ACTIONS`): runtime 단위 2487(P1-12a 의 2366 에서 +121: domain +29, application +23, adapter-dbprovider +63, app +1, provider-mariadb +2, provider-postgresql·provider-oracle·provider-mssql 각 +1. adapter-crypto 90 과 adapter-metadata 216 은 그대로. domain 은 입력이 바뀌지 않아 UP-TO-DATE 였고 266 은 마지막 녹색 실행의 결과다), 통합 140(102 에서 +38: MariaDB 14 → 28, PostgreSQL 13 → 26, Oracle 17 → 28), vitest 44, cargo test 79. 1회차(run B2)는 단위 2461·통합 128, 2회차(run 1b)는 단위 2479·통합 137 이었다. 모두 실패 0·건너뜀 0 이고 Gradle 캐시의 파일 수(546)와 로컬 이미지 세 개의 ID 는 실행 앞뒤로 같았다(받지 않았다). 게이트 실행의 수는 Queen 의 게이트가 센다. 클래스별 수는 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」, 관찰 값은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「조회 경로와 형식 변환」에 있다.

#### P1-12a1 desktop 감독 시험의 ETXTBSY 경쟁과 P1-12a 후속 — b1e3abe (2026-12-09)

태스크 T-20261208-224737-d4af. P1-12a(c1d7884 (2026-12-08), 공개 저장소의 6475bcd) 코드의 CI 실행 48053561937 1회차에서 desktop 감독 시험 하나가 실패했다(아래). 같은 커밋의 2회차는 성공했다. 테스트 코드와 문서만 바꿨다: desktop 의 시험 밖 Rust, `Cargo.toml`, `Cargo.lock`, 게이트 스크립트, CI 워크플로, runtime 은 그대로다.

##### 수정

- desktop 감독 시험(`desktop/src-tauri/src/runtime/tests.rs`): 실행할 스크립트(가짜 java)는 새 도우미 `write_executable` 로만 쓴다. 도우미는 짧게 사는 자식 프로세스(`/bin/sh -c 'cat > "$1"'`, 경로는 셸 문자열에 넣지 않고 위치 인자로 넘긴다)가 파일을 만들게 하고, 그 자식이 성공으로 끝나기를 기다린 뒤 경로로 0755 를 준다(`fs::set_permissions` 는 파일을 열지 않는다). 그래서 테스트 프로세스는 실행할 파일의 쓰기 기술자를 한 번도 갖지 않는다. `Sandbox::fake_java_at`, `Sandbox::fake_java_with_slow_version`, `the_java_version_preflight_gets_neither_the_token_nor_the_data_dir` 의 스크립트가 이 도우미를 거친다. 원인으로 본 것: Rust 는 파일을 `O_CLOEXEC` 로 열지만, `fs::write` 가 스크립트를 연 사이에 다른 테스트 스레드가 자식을 fork 하면 그 자식은 exec 할 때까지 쓰기 기술자의 사본을 갖는다. 그 사이에 감독이 스크립트를 실행하면 Linux 는 `ETXTBSY` 로 실패한다. 실행 48053561937 의 `gates (ubuntu-24.04)` 1회차에서 `a_wildcard_listener_gives_port_in_use_without_spawning` 이 `PortInUse` 대신 `JavaNotFound`(「Java 버전을 확인하지 못했다 (…/bin/java): 실행하지 못했다: Text file busy (os error 26)」)를 받았다. desktop 의 Rust 코드(`desktop/src-tauri`)는 P1-07b(019a9b8) 뒤로 바뀌지 않았고 P1-12a 도 건드리지 않았다. 시험 이름, 단언, 시험 수(macOS 79)는 그대로다. `launch.rs` 의 `java.exe`(`#[cfg(windows)]`, 경로 찾기만 보고 실행하지 않는다)와 데이터 파일(JAR, 키 파일, `exit-now`)은 실행하지 않으므로 그대로 쓴다.

##### 변경

- 문서(P1-12a 후속): P1-12a 의 커밋 표시 38 개(12 파일 36 줄)를 c1d7884 (2026-12-08) 로 바꿨다. P1-12a 코드(공개 저장소의 6475bcd)의 CI 실행 48053561937(2026-12-08 UTC): 1회차는 `gates (ubuntu-24.04)` 가 위 cargo test 한 건에서만 실패해 `lint.sh` 와 `integration.sh` 를 건너뛰었고, `desktop (macos-15)` 와 `desktop (windows-2025)` 는 성공했다(Windows 의 cargo test 41). 실패한 작업만 같은 커밋으로 다시 돌린 2회차는 모두 성공했다: runtime 단위 2366, 통합 102(230 초), vitest 44, cargo test 79, lint, 깨끗한 작업 트리 확인. 기록은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1 에 있다. README 의 상태에 P1-12a 의 커밋을 적었다.

- 남은 것: 이 머신(macOS arm64)에서는 경쟁이 나타나지 않아 고친 것을 Linux 에서 보이지 못했다. push 뒤 P1-12a1 코드(공개 저장소의 7292c07)의 CI 실행 48150372807(2026-12-08 UTC)에서 `gates (ubuntu-24.04)` 의 1회차가 성공했다(cargo test 79 건 통과, 로그에 ETXTBSY 없음. macOS 작업은 1회차에 러너가 배정되지 않아 취소되고 2회차에 성공, 실행 전체의 결론은 성공, 위 P1-12b). ETXTBSY 없는 Linux 의 녹색 실행 한 번이고, 경쟁이 없어졌다는 증명은 아니다(CI-1).

테스트(macOS arm64 로컬): `cargo test --locked --offline` 은 79 건 통과(lib 79), `cargo test --locked --offline --lib` 를 연달아 20 번 돌려 20 번 모두 79 건 통과(실패 0), `cargo fmt --check` 와 `cargo clippy --locked --all-targets -- -D warnings` 통과. runtime 과 vitest 의 코드는 P1-12a 와 같다. 게이트의 수는 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」의 P1-12a1 줄에 있다.

#### P1-12a 풀 경화와 P1-11 후속 — c1d7884 (2026-12-08)

태스크 T-20261208-162612-c633. P1-12(Phase 1 마무리)의 첫 하위 태스크다. P1-12 의 사람의 결정(2026-12-08)은 여덟 가지 모두 권장 선택지다([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-8): Q7 「30초·상한 300초 (권장)」, Q3 「trust < disable로 변경 (권장)」, Q2 「늘 롤백하는 트랜잭션 (권장)」, Q1 「내부 전용 (권장)」, Q4 「넣음, 오프라인 생성 (권장)」, Q5 「별도 태스크 P1-08c (권장)」, Q6 「경고만 (권장)」, Q8 「권장안대로 (권장)」. P1-12a 는 Q7 과 Q3 을 적용했고, 나머지는 BACKLOG 의 목표로 적었다. Q7 의 방식은 개발 중 run B 의 관찰 뒤 Queen 이 고쳤다(값은 그대로). 업무 조회는 아직 실행하지 않는다: SELECT, JDBC 타입 변환, 조회 제한 시간, Oracle 의 쓰기 거부는 P1-12b 다.

##### 추가

- `QueryTimeouts`(adapter-dbprovider, Q7): 기본 조회 제한 30 초, 상한 300 초, 풀 연결의 읽기 제한 330 초 = 상한 + 30 초. 조회의 `Statement.setQueryTimeout` 은 P1-12b 가 건다.
- `SanitizingJdbcProxy` 와 `DriverCallFailedException`(BACKLOG P107-R3): 풀 연결과 그것이 돌려준 java.sql 객체(16 개 인터페이스)를 하나의 `java.lang.reflect.Proxy` 처리기로 감싸, 모든 메서드의 드라이버 예외를 고정 메시지·원인 없음·분류·SQLState·벤더 코드(다음 예외 사슬의 같은 사본 최대 10 개)의 예외로 바꾼다. 로그는 부른 메서드, 분류, SQLState, 벤더 코드, 예외 클래스 이름의 WARN 한 줄이다. `unwrap`·`isWrapperFor` 는 감싸개의 인터페이스만 내준다(닫힌 쪽으로). 연결 시험의 연결은 감싸지 않는다([docs/ADR/ADR-027-database-provider.md](docs/ADR/ADR-027-database-provider.md) 결정 9).
- 시험: `QueryTimeoutsTest`, `PoolNetworkTimeoutTest`, `PooledConnectionSanitizingTest`(실제 Hikari 풀, TRACE 로그), `SanitizingJdbcProxyTest`(리플렉션), `ProviderShapeTest`, 네 Provider 의 풀 로그인 시험, 통합 `PoolLoginSilentServerIntegrationTest`(Docker 없음, 네 드라이버)와 `aPoolConnectionCompletesAServerSleepLongerThanTheConnectTimeout`(MariaDB·PostgreSQL·Oracle), `ConnectionAdminApiTest.anMssqlDisableToTrustNeedsThePasswordAndTrustToDisableReencrypts`.

##### 변경

- 풀 연결의 읽기 제한(Q7, BACKLOG P107-5): 풀 연결도 연결 시험과 같은 고정 속성(읽기 제한 = connectTimeout)으로 로그인하고, `Driver.connect` 바로 뒤에 풀용 `DriverConnectDataSource` 가 `setNetworkTimeout(실행기, 330000)` 을 부른다. 실행기는 공유 데몬 스레드 하나다(ojdbc17 은 null 을 거부한다). 호출이 실패하면 연결을 닫고 정리된 예외를 던진다. javap 로 네 드라이버(Connector/J 3.5.11, pgjdbc 42.7.14, ojdbc17 23.26.3.0.0, mssql-jdbc 13.4.0.jre11) 모두 이 호출이 로그인 뒤의 `Socket.setSoTimeout` 을 바꾸는 것을 확인했다. run A 의 풀 전용 고정 속성(읽기 제한 330 초)은 로그인까지 묶어(응답 없는 서버에서 Oracle 의 연결 추가 스레드와 소켓, pgjdbc 의 로그인 스레드가 closeAll 뒤에도 남았다, run B) 지웠다. 연결 시험의 경로는 그대로다([docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「풀 연결의 읽기 제한」).
- Provider 모양 검사(BACKLOG P108A-R6): `JdbcDatabaseProvider` 와 `HikariConnectionPools` 의 생성자가 `ConnectionProperties.checkProvider` 를 부른다. 잘못 만든 Provider 는 DB 종류만 말하는 `IllegalStateException` 으로 앱 기동을 멈춘다.
- SQL Server TLS 순서(Q3, BACKLOG P111-1): `SqlServerJdbcProvider.TLS_MODE_ORDER` 가 trust < disable < verify-full < strict 다(기본 verify-full 그대로). 새 비밀번호 없는 disable → trust 는 400 `PASSWORD_REQUIRED` 이고 trust → disable 은 다시 암호화한다. 저장된 연결은 그대로다. `PasswordRebindPolicyTest`, `ConnectionCatalogConfigurationTest`, `SqlServerJdbcProviderTest` 의 순서와 행을 바꿨다.
- P1-11 후속(동작 변화 없음): RC3 `SqlServerWireTest.packetDumps` 의 Javadoc(검사는 TDS 패킷 단위이고 두 패킷에 걸친 비밀은 잇지 않는다), RC4 주석 두 곳의 줄 잇기(`ConnectionAdminApiTest`, `ArchitectureRules`).
- 문서(P1-11 후속): P1-11 의 커밋 표시 46 개(14 파일)를 720bb64 (2026-12-08) 로 바꿨다. RB2(BACKLOG P107-3 완료 행의 커밋과 날짜), RC2(TEST_PLAN 과 이 파일의 P1-11 항목: `selftest.sh` 283 = `PASS (` 263 + `PASS cargo (` 20), CI 실행 47959311733 의 기록(TEST_PLAN 「CI」, BACKLOG CI-1, 아래 P1-11 항목, ADR-031, ADR/README, DATABASE_SUPPORT), README 의 상태(P1-07a–P1-11 완료, P1-12 진행 중)와 문서 표의 업무 DB·드라이버 라이선스 줄.
- 문서(P1-12a): REQUIREMENTS(AR-8 새, AR-7 (b)·AR-6 Q3·AR-4 Q2·AR-3 의 상태), ADR-027(구현 줄, 결정 3·5·9, 결과, 근거), ADR-031(상태, 결정 2·3·6, 남는 위험, 근거), ADR-030(읽기 제한, P1-12b), ADR-028(P108-8 과 키 교체의 목표), ADR/README, API_SPECIFICATION(SQL Server `sslMode` 의 순서와 새 비밀번호 없는 PUT), SECURITY(업무 DB 연결, Oracle·SQL Server 의 쓰기, TLS 순서, 알려진 빈 곳의 목표), DATABASE_SUPPORT(「풀 연결의 읽기 제한」 새, SQL Server 의 TLS 순서, 쓰기 거부의 목표), ARCHITECTURE(Phase 1 줄의 분할, 통과 기준 메모), BACKLOG(P107-5·P107-R3·P108A-R6·P111-1 완료, P108-1 「받아들임」, P112A-1–P112A-8 새, Q2·Q4·Q5·Q6·Q8 의 목표. P108-8 은 (6) 만 Phase 6 으로, (1)–(5) 는 P1-12), TEST_PLAN.

##### 보안

- 풀 연결의 드라이버 메시지(서버가 준 글: 호스트나 세션 정보)가 HikariCP 의 로그와 예외 원인에 더는 남지 않는다(P107-R3, 실제 Hikari 풀과 TRACE 로그로 확인). 덮지 않는 것: 스트림을 읽다 난 IOException(P112A-1), 서버 진단 글을 버리는 것의 정책(P112A-4).
- 응답 없는 서버에서 풀의 로그인도 connectTimeout 에 끝나고 풀 스레드, 드라이버 로그인 스레드, 소켓이 남지 않는다(네 드라이버, 통합 시험).
- SQL Server 의 disable → trust 가 이제 비밀번호를 다시 받는다(P111-1). trust 는 인증서를 확인하지 않아 disable 보다 약해질 수 있다(인증서 거부 자체는 관찰하지 않았다, P111-5).
- 남는 위험: Oracle 의 쓰기 거부(P1-12b, P110-1)와 SQL Server 의 쓰기 거부(P1-12c, P111-2)는 아직 없다. 그때까지 서버 쪽 방어는 읽기 전용 계정이다.

- 남은 것: P112A-1–P112A-8(스트림의 IOException, 드라이버 고유 클래스, Statement 실패의 WARN 수준, 서버 진단의 정책, 정리의 두 예외 모양, ojdbc17 의 오류 번호 284, 감싸지 않고 나가는 getObject 의 원시 값(리뷰 A-R1, P1-12b), 정리된 실패에서 사라지는 예외 하위 클래스(리뷰 A-R2, P1-12b)), 다음 하위 태스크 P1-12b → P1-12c → P1-12e → P1-08c → P1-12g → P1-12h, 이 코드의 CI 실행(push 뒤. 실행 48053561937 의 2회차에서 통과했다, 위 P1-12a1), Windows 의 런타임(PLAT-1), 실제 SQL Server(P111-5).

테스트(macOS arm64 로컬): 개발 run B2 의 `--offline` 실행에서 adapter-dbprovider 112, provider-mariadb 71, provider-postgresql 72, provider-oracle 135, provider-mssql 221, app 585, 통합 대상 실행 MariaDB 14·PostgreSQL 13·Oracle 17·`PoolLoginSilentServerIntegrationTest` 4 가 모두 통과했다(실패 0, 건너뜀 0). run C2 의 게이트 실행(macOS arm64, `test.sh` 와 `env -u CI -u GITHUB_ACTIONS integration.sh` 를 한 번씩, 둘 다 exit 0): runtime 단위 2366(P1-11 의 2310 에서 +56), 통합 102(95 에서 +7: `PoolLoginSilentServerIntegrationTest` 4, MariaDB·PostgreSQL·Oracle 컨테이너 시험에 상속한 `aPoolConnectionCompletesAServerSleepLongerThanTheConnectTimeout` 각 1, 게이트 186 초), vitest 44, cargo test 79(lib 79), `selftest.sh` 283 시나리오(PASS 283: `PASS (` 263 줄과 `PASS cargo (` 20 줄, P1-11 과 같다, 건너뜀 0). 모두 실패 0·건너뜀 0 이고 Gradle 캐시의 파일 수(546)와 로컬 이미지 세 개의 ID 는 실행 앞뒤로 같았다. 클래스별 수와 새 시험은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」에 있다. 관찰 값(응답 없는 서버, 4 초 잠, javap)은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「풀 연결의 읽기 제한」에 있다.

#### P1-11 MSSQL(SQL Server) Provider 와 P1-10·P1-10a 리뷰 후속 — 720bb64 (2026-12-08)

태스크 T-20261207-212402-bede. 사람의 결정(2026-12-07) (a)–(e)(다섯 가지 모두 권장 선택지)와 개발 run A 의 조사 뒤 다시 물은 Q-A1·Q-A2(2026-12-08)에 따랐다([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-7). 결정은 [ADR-031](docs/ADR/ADR-031-mssql-provider.md)(제안, 새)이다. 사람의 결정(2026-11-23) 「Oracle만, MSSQL은 테스트 생략」에 따라 드라이버만 더했고 통합 시험은 없다. 드라이버의 사실은 코드보다 먼저 내려받은 JAR 의 바이트코드(javap)와 127.0.0.1 의 가짜 서버로 확인했다.

##### 추가

- SQL Server Provider `runtime/provider-mssql`(`SqlServerJdbcProvider`, mssql-jdbc 13.4.0.jre11): URL 은 상수 `jdbc:sqlserver://` 이고 호스트·포트·데이터베이스는 고정 속성 `serverName`·`portNumber`·`databaseName` 으로 준다. 옵션은 Provider 가 해석하는 `sslMode` 하나(disable < trust < verify-full < strict, 기본 verify-full, (b))이고 드라이버 속성 `encrypt`·`trustServerCertificate` 로 바꾼다(disable 은 `false`·`false`, Q-A2). 고정 속성: `loginTimeout`·`socketTimeout`(connectTimeout), `integratedSecurity=false`, `authenticationScheme=NativeAuthentication`, `authentication=SqlPassword`(Q-A1), `columnEncryptionSetting=Disabled`, `applicationIntent=ReadWrite`, `multiSubnetFailover=false`, `connectRetryCount=0`, `applicationName=QueryHub`. 확인 쿼리 `SELECT 1`. 오류 코드 표(18456 → `AUTHENTICATION_FAILED`, 4060 → `DATABASE_NOT_FOUND`, 18470·18486·18487·18488 → `CONNECTION_FAILED`)를 먼저 보고 나머지는 표준 분류다.
- 사용자 이름 규칙((c)): 역슬래시가 든 이름은 새 `ProviderFieldRule.NO_WINDOWS_DOMAIN_USERNAME`(필드 `username`, 고정 메시지, 값은 밝히지 않는다)으로 거부한다. `user@domain` 은 받는다.
- 의존성((a)): `mssql-jdbc` 13.4.0.jre11 의 JAR(1,547,706 바이트, MIT)과 POM(25,921 바이트)만 승인대로 한 번 받았다. Gradle 캐시에 새로 생긴 파일은 그 둘뿐이고 전이 모듈은 없다(POM 의 의존성은 선택, provided, test 뿐). 크기와 SHA-256 은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「드라이버」에 있다.
- 시험: `SqlServerJdbcProviderTest`(URL, 모드마다 고정 속성의 글자 그대로, 드라이버 속성 enum 리플렉션과 실제 `getPropertyInfo`, 거부되는 옵션 이름과 값, TLS 순서, 사용자 이름, 오류 코드 표와 원인 사슬), 가짜 TDS 서버 시험 `SqlServerWireTest`(`FakeTdsServer`, 127.0.0.1: 모드와 서버의 ENCRYPTION 값마다 클라이언트가 보낸 바이트, 비밀번호가 TLS 전에 나가지 않음, 대조 시험, 오류 토큰의 실제 예외와 분류, 드라이버 로그 수집), `PasswordRebindPolicyTest` 의 SQL Server 11 행, `InvalidConnectionSettingsExceptionTest` +2.

##### 변경

- 앱의 `DatabaseProviderConfiguration` 이 SQL Server Provider 빈을 만들어 네 `DatabaseType` 을 모두 저장·시험할 수 있다. 배포되는 앱에서 `UNSUPPORTED_DATABASE_TYPE` 은 생기지 않는다(코드 경로는 남고 application 시험이 다룬다). `ConnectionAdminApiTest` 의 `MSSQL` 지원하지 않는 종류 사례를 지우고 SQL Server 의 만들기·PUT·시험·지우기 시험과 Provider 거부 시험(POST·PUT 각 다섯 행)을 더했다. `ConnectionCatalogConfigurationTest.theAppsUseCaseHandlesOracleAndStillAnswersUnsupportedForMssql` 을 `theAppsUseCaseHandlesEveryDatabaseTypeIncludingOracleAndMssql` 로 바꿨다. `DatabaseProviderConfigurationTest` 의 지원 종류는 넷이다.
- ArchUnit R6 에 mssql-jdbc 의 최상위 패키지 `microsoft.sql..`·`mssql..` 을 더했다. `BootJarClassVersionIntegrationTest` 는 `mssql-jdbc-13.4.0.jre11.jar` 와 `provider-mssql` 모듈 JAR 를 본다. `JavaBaselineTest` 에 `provider-mssql` 을 더했다.
- 통합 시험 이미지 규칙((d)+(e), P1-10a 리뷰 R2·R3): `ImagePolicies.pullOnlyOnCi()` 는 `CI` 와 `GITHUB_ACTIONS` 가 둘 다 정확히 `true` 일 때만 받고, MariaDB·PostgreSQL 통합 시험도 이 정책을 쓴다. `ImagePoliciesTest` 10 → 19. P1-10a 리뷰 R1: `runtime/app/build.gradle` 의 Oracle 이미지 주석이 「로컬에서는 받지 않고 CI 에서만 받는다」를 말한다.
- P1-10 리뷰 후속: RA1(`TestConnectionUseCase` 의 Javadoc 에 Provider 필드 거부의 `@throws`), RA2(ORACLE `sys as sysdba` 의 HTTP POST·PUT 400 시험), RB2(`OracleProviderIntegrationTest` 가 고정하지 않은 대조의 결과 `errorCode=1017` 을 단언), RB1·RB3·RB4(아래 문서).
- 문서: P1-10a 의 커밋 표시 13 개(5 파일 13 줄)를 1b30d29 (2026-12-07) 로 바꿨다. P1-10a 코드(공개 저장소의 8a6f4fc)의 CI 실행 47817723214(2026-12-07 UTC)는 세 작업이 모두 성공했다: `gates (ubuntu-24.04)` 의 selftest `--no-skip`, build, test(runtime 단위 2069, vitest 44, cargo test 79, cargo-test-check `lib=79` OK), lint, integration 86(147 초)이 모두 `GATE PASS`, `desktop (macos-15)` 의 build·test(vitest 44, cargo test 79)·lint, `desktop (windows-2025)` 의 build·test(selftest PASS, 건너뛴 시나리오 2 개, vitest 44, cargo test 41, `lib=41` OK)·lint. Oracle 이미지를 받은 시간은 그 요약에 없다. 기록은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1, ADR-030, ADR/README, DATABASE_SUPPORT 에 있다.
- 문서: ADR-031(새), ADR/README, ADR-027(구현 줄, 결정 1), ADR-029(Provider 가 없는 `type` 이름), ADR-030(구현 줄, 결정 9·10, 미검증), DATABASE_SUPPORT(SQL Server 의 드라이버, 내려받기, 연결 동작, 옵션 값, TLS 순서, 인증 방식, 이미지 규칙, 비교 표. RB1: CI 에서 통과한 이미지와 실행을 이름으로 적었다), SECURITY(「SQL Server 연결」), API_SPECIFICATION(`type`, `username`, `options`, SQL Server 의 `sslMode`), ARCHITECTURE, ERD(`database_type` 줄, RB4), REQUIREMENTS(AR-3 상태, AR-7), BACKLOG(P107-3 완료, P107-5 에 Oracle 과 SQL Server(RB3), P111-1–P111-6, CI-1), TEST_PLAN, README(계획 줄의 MSSQL).

##### 보안

- `authentication=SqlPassword` 때문에 모든 sslMode 에서 드라이버가 PRELOGIN 에 암호화를 요구한다. TLS 를 지원하지 않는 서버에는 LOGIN7 전에 포기하므로 비밀번호 바이트가 TLS 밖으로 나가지 않았다(가짜 TDS 서버 시험, 날 것·UTF-16LE·TDS 난독화의 세 모양으로 찾음). disable 도 verify-full 과 같은 확인하는 신뢰 관리자를 쓰고, TLS 가 없는 서버에는 연결할 수 없다. 세션 전체 암호화와 호스트 이름 확인은 javap 에서 본 것이다.
- Windows 통합 인증, Kerberos, Always Encrypted, 연결 재시도, 다중 서브넷 장애 조치를 고정 속성으로 끈다. 드라이버 로그(JUL `com.microsoft.sqlserver.jdbc`)를 ALL 로 켜도 비밀번호가 나오지 않았다(전체 실행마다 기록 1490 개). 패킷 덤프(`TDS.DATA`)는 16진수 칸을 줄을 이어 되살려 찾고, 대조 시험이 실제 덤프 속 데이터베이스 이름을 찾아 그 검사를 증명한다. 덤프에 비밀번호가 없는 것은 드라이버의 `setDataLoggable(false)` 가림에 기댄다(cycle 1 리뷰 RA1).
- 남는 위험: 선언한 순서는 disable < trust 인데 실제로는 trust 가 약할 수 있어(인증서 거부는 관찰하지 않았다) disable → trust 가 새 비밀번호 없이 다시 암호화된다(P111-1, 순서를 바꾸는 것은 사람의 결정). trust 에서는 중간자가 비밀번호를 받을 수 있다. 서버의 경로 바꾸기를 끌 수 없다(P111-3). 드라이버 옆의 `mssql-jdbc.properties` 를 연결마다 찾는다(P111-4). 풀의 readOnly 는 SQL Server 에서 쓰기를 막지 않는다(P111-2).

- 남은 것: SQL Server 의 읽기 전용 방식을 P1-12 에서 사람에게 묻기(P111-2), 순서와 실제 보호의 차이(P111-1), 경로 바꾸기와 장애 조치 짝(P111-3), 속성 파일(P111-4), 실제 서버로 확인하지 않은 동작(P111-5), 선택 의존성(P111-6), 네 Provider 의 socketTimeout(P107-5), 이 코드의 CI 실행(push 뒤. 실행 47959311733 에서 통과했다, 아래).

테스트(macOS arm64 로컬, 개발 run 의 대상 실행, `--offline`): `SqlServerJdbcProviderTest` 195, `SqlServerWireTest` 23(run C 의 22 는 모듈 전체를 세 번 연달아 통과, cycle 2 에 덤프 해석 시험 +1), `ConnectionAdminApiTest` 54(44 에서 +10), 통합 대상 실행 62 건(`ImagePoliciesTest` 19, `OracleProviderIntegrationTest` 16, `MariaDbProviderIntegrationTest` 13, `PostgreSqlProviderIntegrationTest` 12, `BootJarClassVersionIntegrationTest` 2) exit 0, 로컬 이미지 ID 는 실행 앞뒤로 같았다. cycle 2 의 게이트 실행(`env -u CI -u GITHUB_ACTIONS`, `test.sh`·`integration.sh` 둘 다 exit 0): runtime 단위 2310, 통합 95, vitest 44, cargo test 79, `selftest.sh` 283 시나리오(PASS 283: `PASS (` 263 줄과 `PASS cargo (` 20 줄, P1-10 과 같다), 모두 실패 0·건너뜀 0. 클래스별 수와 새 시험은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」에 있다. CI(P1-11 코드는 공개 저장소의 e69810b, 실행 47959311733, 2026-12-08 UTC): 세 작업이 모두 성공했다. `gates (ubuntu-24.04)` 의 selftest `--no-skip` PASS 와 build·test(runtime 단위 2310, vitest 44, cargo-test-check `passed=79 … lib=79` OK)·lint·integration 95(142 초)의 `GATE PASS`, `desktop (macos-15, --desktop-only)` 의 build·test(selftest PASS, vitest 44, cargo-test-check `passed=79 … lib=79` OK)·lint PASS, `desktop (windows-2025, --desktop-only)` 의 build PASS, test PASS(selftest PASS, 건너뛴 시나리오 2 개, vitest 44, cargo-test-check `passed=41 … lib=41` OK), lint PASS. runtime 단위 2310 과 통합 95 는 위 게이트의 로컬 수와 같다. 통합 시험은 건너뜀이 0 이라 `CI` 와 `GITHUB_ACTIONS` 가 둘 다 `true` 인 CI 러너가 MariaDB·PostgreSQL·Oracle 이미지를 받아 돈 것으로 본다(요약에 클래스별 목록과 이미지를 받은 시간은 없어 추론이다). Windows 의 런타임은 CI 에서 돌지 않아 여전히 미검증이다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1).

#### P1-10a Oracle 통합 시험의 이미지를 CI 에서만 받기 — 1b30d29 (2026-12-07)

태스크 T-20261207-183558-5f50. P1-10(a2b6c39 (2026-12-07), 공개 저장소의 164904e) 코드의 CI 실행 47789847400(2026-12-07 UTC)에서 `gates (ubuntu-24.04)` 작업이 `integration.sh` 에서 실패했다: `OracleProviderIntegrationTest > initializationError`, `ContainerLaunchException: Container startup failed for image gvenzl/oracle-free:23-slim`, 원인 `NotFoundException: Status 404: {"message":"No such image: gvenzl/oracle-free:23-slim"}`. P1-10 의 시험은 끌어오기 정책을 언제나 「받지 않음」(`withImagePullPolicy(image -> false)`)으로 두어 CI 러너도 이미지를 받지 않았다. P1-10 의 사람의 결정 Q1 의 선택지 글(「CI runners pull it themselves (약 715MB)」, [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-6)대로 CI 에서는 받고, 이 머신에서 받지 않는 규칙은 그대로다.

##### 수정

- 통합 시험 도우미 `ImagePolicies`(새, `com.queryhub.app.it.support`): `pullOnlyOnCi()` 는 환경 변수 `CI` 가 정확히 `true`(GitHub Actions 가 모든 단계에 둔다)일 때만 Testcontainers 의 기본 정책(`PullPolicy.defaultPolicy()`, 로컬에 없는 이미지만 받는다)이고, 그 밖에는(없음, 빈 값, `TRUE`, `1` 같은 것) 받지 않는 정책이다. 로컬에서는 이미지가 없으면 내려받지 않고 시험이 실패한다. 환경은 인자로도 받는다. `OracleProviderIntegrationTest` 가 이것을 쓴다. MariaDB·PostgreSQL 시험은 바꾸지 않았다(Testcontainers 의 기본 정책 그대로라 로컬에 없는 이미지면 로컬에서도 받는다).
- 시험: `ImagePoliciesTest`(새, 통합 시험 소스 세트, 10 건). 환경을 주입해 실제 환경 변수를 읽지 않는다. `CI` 가 없을 때와 `true` 가 아닌 값 일곱(빈 값, `false`, `TRUE`, `True`, `1`, 앞 공백 ` true`, 뒤 공백 `true `)은 받지 않는 정책(없는 이미지에도 false)이고, `CI=true` 는 Testcontainers 의 기본 정책 그 객체이며, 읽는 환경 변수는 `CI` 하나다. 도우미가 언제나 기본 정책을 돌려주게 바꾼 임시 사본에서는 8 건, 언제나 받지 않는 정책을 돌려주게 바꾼 사본에서는 1 건(`ciTrueUsesTheTestcontainersDefaultPolicy`)이 실패했고 되돌린 파일은 SHA-256 이 같다.

##### 변경

- 문서: P1-10 의 커밋 표시 50 개(13 파일 47 줄)를 a2b6c39 (2026-12-07) 로 바꿨다. BACKLOG 의 출처 목록에 이 태스크를 더했다. CI 실행 47789847400 의 결과를 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, [docs/BACKLOG.md](docs/BACKLOG.md) CI-1, ADR-030 에 적었다: `gates (ubuntu-24.04)` 의 selftest `--no-skip`, build, test(runtime 단위 2069, vitest 44, cargo test 79, cargo-test-check `lib=79` OK), lint 는 `GATE PASS`, integration 은 junit-check `tests=61 executed=61 skipped=0 failures=1` 로 `GATE FAIL`(실패는 위의 `initializationError` 하나), `desktop (macos-15)` 와 `desktop (windows-2025)` 의 desktop-only build·test·lint 는 성공. 이미지 규칙(로컬은 받지 않고 없으면 실패, CI 는 매 실행 약 715MB 를 받음)은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「시험한 이미지와 메모리」, TEST_PLAN 「CI」, ADR-030 결정 10 에 있다.

- 남은 것: 이 수정의 CI 실행(push 뒤. 실행 47817723214 에서 통과했다, 위 P1-11). CI 에서 받는 Oracle 이미지는 그때 `23-slim` 태그가 가리키는 이미지다(P110-6). 이미지를 받는 시간도 통합 시험 태스크의 제한 시간(10 분)에 들어간다(CI 에서 아직 재지 않았다). `runtime/app/build.gradle` 의 주석 「로컬 이미지 gvenzl/oracle-free:23-slim (내려받지 않는다)」은 빌드 파일이라 이 태스크에서 바꾸지 않았다(P1-11 이 고쳤다).

테스트(macOS arm64 로컬, 개발 중 대상 실행, `--offline`, 환경 변수 `CI` 를 지운 `env -u CI`): `:app:integrationTest --tests '*ImagePoliciesTest*'` 10 건 exit 0, `:app:integrationTest --tests '*OracleProviderIntegrationTest*'` 16 건 exit 0(실패·건너뜀 0, 클래스 46.6 초). 이미지 `gvenzl/oracle-free:23-slim` 의 ID 는 실행 앞뒤로 `sha256:48a3d9db7fa7c2a2fdbdf5fff7502c93e807349a2d625718fe61668cc3daa844` 로 같았다(받지 않았다). 이 태스크의 게이트 실행 수는 Queen 의 게이트가 센다.

#### P1-10 Oracle Provider 와 P1-09 리뷰 후속 C2-R1·C2-R2 — a2b6c39 (2026-12-07)

태스크 T-20261207-090631-62a8. 사람의 결정(2026-12-07) Q1–Q4([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-6, 네 가지 모두 권장 선택지)에 따랐다. 결정은 [ADR-030](docs/ADR/ADR-030-oracle-provider.md)(제안, 새)이고 ADR-027 을 고쳤다. 드라이버의 사실은 코드보다 먼저 내려받은 JAR 의 바이트코드(javap), 닫힌 루프백 포트의 실제 드라이버, 로컬 이미지의 통합 시험으로 확인했다.

##### 추가

- Oracle Provider `runtime/provider-oracle`(`OracleJdbcProvider`, ojdbc17 23.26.3.0.0): `databaseName` 은 서비스 이름이고 URL 은 sslMode 없음·disable 이면 `jdbc:oracle:thin:@//<호스트>:<포트>/<서비스>`, verify-ca·verify-full 이면 `@tcps://…` 다. 옵션은 Provider 가 해석하는 `sslMode` 하나(disable < verify-ca < verify-full, 기본 disable, Q2)이고 드라이버에 넘기지 않는다. 고정 속성: `oracle.net.CONNECT_TIMEOUT`·`oracle.jdbc.ReadTimeout`, `oracle.jdbc.fanEnabled=false`, `oracle.jdbc.config.file=""`, `oracle.jdbc.diagnostic.enableDiagnoseFirstFailure=false`, `oracle.jdbc.allowedLogonVersion=12`, TCPS 의 `oracle.net.ssl_server_dn_match`·`oracle.net.ssl_allow_weak_dn_match=false`. 확인 쿼리 `SELECT 1 FROM DUAL`. 오류 코드 표(1017·1005, 12514, 12541·12543·12545, 12170·12535, 28000·28001·1045, 17002 는 접속 실패 원인이 있을 때만)를 먼저 보고 나머지는 표준 분류다.
- SPI 훅(하위 호환, 기본 구현 있음): `JdbcProviderSpi.interpretedOptions()`(검사하되 드라이버에 넘기지 않는 옵션), `JdbcProviderSpi.checkFields(ConnectionSettings)`(Provider 의 필드 규칙), 도메인의 `InvalidConnectionSettingsException.providerRule(ProviderFieldRule)`(필드 이름과 고정 메시지의 상수, 지금은 `UNQUOTED_IDENTIFIER_USERNAME` 하나).
- 의존성(Q1): `ojdbc17` 23.26.3.0.0(7,781,120 바이트, Oracle FUTC)과 `testcontainers-oracle-free` 2.0.5(8,177 바이트, MIT, integrationTest 만)를 승인대로 한 번 받았다. Gradle 캐시에 새로 생긴 파일은 두 JAR 와 두 POM 뿐이고 SHA-1 은 Maven Central 과 같다. 이미지 `gvenzl/oracle-free:23-slim` 은 이미 로컬에 있었다(받지 않았다). `runtimeClasspath` 71 → 72 모듈, `integrationTestRuntimeClasspath` 122 → 124 모듈. 크기와 SHA-256 은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「드라이버」에 있다.
- 시험: `OracleJdbcProviderTest`(URL, 고정 속성의 글자 그대로와 `OracleConnection` 상수 리플렉션, 빈 `tns_admin` 의 17869 와 `config.file=""` 의 함정을 실제 드라이버로, 허용 목록·TLS 순서·해석하는 옵션, 거부되는 옵션 이름과 값, 사용자 이름, 오류 코드 표와 원인 사슬), `OracleProviderIntegrationTest`(상속 11 과 Oracle 5: `allowedLogonVersion12LogsInToThisServer`, 함정 TNS 관리 디렉터리 `aTnsAdminTrapDirectoryIsNeverUsedByTheProvider`, 실제 오류 코드, `SET TRANSACTION READ ONLY` 의 ORA-01456, 드라이버 로그를 켜도 비밀번호 없음), 공통 훅의 `ConnectionPropertiesTest`·`JdbcDatabaseProviderTest`·`InvalidConnectionSettingsExceptionTest`.

##### 변경

- 앱의 `DatabaseProviderConfiguration` 이 Oracle Provider 빈을 만들어 `ORACLE` 을 저장·시험할 수 있다. `MSSQL` 만 `UNSUPPORTED_DATABASE_TYPE` 이다(`ConnectionAdminApiTest` 의 지원하지 않는 종류 사례를 `MSSQL` 로 바꿨다). `DatabaseProviderConfigurationTest` 의 지원 종류에 `ORACLE` 을 더했고, `ConnectionCatalogConfigurationTest.theAppsUseCaseHandlesOracleAndStillAnswersUnsupportedForMssql` 을 더했다.
- `JdbcDatabaseProvider.testConnection` 은 Provider 의 필드 거부(`rejectedOption()` 이 null)를 `OPTION_REJECTED` 결과로 바꾸지 않고 드라이버를 부르지 않은 채 다시 던진다. 포트 `DatabaseProvider` 의 Javadoc 이 이것을 말한다.
- ArchUnit R6 에 ojdbc17 의 최상위 패키지(`oracle.core`, `oracle.jpub`, `oracle.net`, `oracle.security`, `oracle.sql`)를 더했다. `BootJarClassVersionIntegrationTest` 는 `ojdbc17-23.26.3.0.0.jar` 와 `provider-oracle` 모듈 JAR 를 본다. `JavaBaselineTest` 에 `provider-oracle` 을 더했다.
- 통합 시험의 공통 클래스 `DatabaseProviderContainerTest` 에 훅(`databaseName()`, `poolRefusesWrites()`, `expectedReaderAuthenticationMethod()`)을 더했다. MariaDB·PostgreSQL 은 기본값이라 시험 이름과 동작이 그대로다. `SecretCapture` 는 JUL 로거 `oracle`, `oracle.jdbc`, `oracle.net` 을 ALL 로 켜 jul-to-slf4j 다리로 잡는다.
- 시험(P1-09 리뷰 C2-R2): `MariaDbAuthenticationWireTest` 8 → 12. trust 에서 서버가 `mysql_clear_password` 를 고르는 두 길(첫 인사의 기본 플러그인, 인증 전환)이 인증 응답 없이 거부되는 행 둘과, 그 플러그인을 허용한 목록에서는 비밀번호가 나가는 대조 둘을 더했다. 거부 목록에 `mysql_clear_password` 를 넣은 임시 변형에서는 새 두 행만 실패했다. 메서드 이름을 `passwordSendingPluginsAreRefusedBeforeAnyPasswordDataInUnverifiedModes` 로 바꿨다.
- 문서(P1-09 리뷰 C2-R1): Connector/J 의 restrictedAuth 거부(08004/1251)가 `UNREACHABLE` 인 것을 「같은 분류일 것이다」가 아니라 가짜 서버 시험 `MariaDbAuthenticationWireTest` 가 고정한다고 적었다(ADR-029, BACKLOG P109-2, DATABASE_SUPPORT, 위 P1-09 의 「남은 것」. 실제 서버로는 보지 않았다, P107-6).
- 문서: P1-09 의 커밋 표시 34 개(15 파일)를 caf7a72 (2026-12-07) 로 바꿨다. P1-09 코드(공개 저장소의 fdffdaa)의 CI 실행 47720014539(2026-12-07 UTC)는 세 작업이 모두 성공했다: `gates (ubuntu-24.04)` 의 selftest `--no-skip`, build, test(runtime 단위 1913, vitest 44, cargo test 79, cargo-test-check `lib=79` OK), lint, integration 60 이 모두 `GATE PASS`, `desktop (macos-15)` 의 build·test·lint, `desktop (windows-2025)` 의 build·test(selftest PASS, 건너뛴 시나리오 2 개, vitest 44, cargo test 41, `lib=41` OK)·lint. 기록은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」, ADR-029, ADR/README, BACKLOG CI-1 에 있다.
- 문서: ADR-030(새), ADR/README, ADR-027(구현 줄, 결정 1, 3, 4, 8, 12, SPI 훅), ADR-029(Provider 가 없는 `type` 이름), DATABASE_SUPPORT(Oracle 의 드라이버, 내려받기, 클래스패스, 연결 동작, 옵션 값, TLS 순서, 인증 방식의 제한, 이미지와 메모리, 비교 표), SECURITY(「Oracle 연결」), API_SPECIFICATION(Oracle 의 `sslMode`, `databaseName`, `username`), ARCHITECTURE, ERD(`database_type` 줄), REQUIREMENTS(AR-3 상태, AR-6), BACKLOG(P107-2 완료, P110-1–P110-7, P109-2 의 Oracle 메모), TEST_PLAN.

##### 보안

- TNS 관리 디렉터리(`-Doracle.net.tns_admin`, `-DTNS_ADMIN`, 환경 변수 `TNS_ADMIN`)의 `ojdbc.properties` 를 고정 속성 `oracle.jdbc.config.file=""` 로 읽지 않는다. 함정 디렉터리(맞는 비밀번호를 담은 `ojdbc.properties`, `tnsnames.ora`, `sqlnet.ora`)의 통합 시험으로 확인했고, 그 고정을 지운 Provider 로는 시험이 실패했다. `oracle.net.tns_admin=""` 은 일반 TCP 를 드라이버 오류 17869 로 깨서 고정하지 않았다. `tnsnames.ora` 는 QueryHub 가 만들지 않는 별칭 URL 에만 쓰이고 `sqlnet.ora` 는 읽히지 않았다.
- 사용자 이름은 따옴표 없는 식별자만 받는다(Q4). 드라이버가 해석하는 `AS SYSDBA` 같은 관리자 로그온과 `a[b]` 프록시 로그온을 만들 수 없다. 거부는 드라이버를 부르기 전이고 값을 밝히지 않는다.
- `oracle.jdbc.allowedLogonVersion=12`(드라이버 기본값 8), 첫 실패 진단 끔, FAN 끔. `oracle.net.authentication_services` 는 드러내지 않는다. 드라이버 로그를 가장 낮은 수준까지 켜도(`-Doracle.jdbc.diagnostic.enableLogging=true`, JUL ALL) 비밀번호가 나오지 않았다.
- 풀의 readOnly 는 Oracle 에서 쓰기를 막지 않는다(통합 시험에서 INSERT 가 받아들여졌다). P1-12 가 모든 Oracle 조회를 autoCommit 을 끈 `SET TRANSACTION READ ONLY` 안에서 돌리기 전까지 서버 쪽 방어는 읽기 전용 계정뿐이다(Q3, P110-1).
- 남는 위험: 평문 TCP(sslMode 없음·disable)에서 중간자가 O3LOGON 으로 낮춰 약하게 암호화된 비밀번호를 받을 수 있고 이것을 막는 드라이버 속성은 없다(P110-7). 시험 이미지에 sslMode 없이 접속한 세션은 암호화되지 않았다.

- 남은 것: P1-12 의 Oracle 읽기 전용 트랜잭션(P110-1), orai18n(P110-2), 실제 TCPS 서버와 TLS 실패 코드(P110-3), 큰따옴표 사용자 이름(P110-4), ORA-28000·28001·1045 의 종류(P110-5), `23-slim` 태그(P110-6), O3LOGON 낮추기(P110-7), 인증 거부의 분류(P109-2), 이 코드의 CI 실행(실행 47789847400 에서 Oracle 통합 시험만 이미지가 없어 실패했다, 위 P1-10a).

테스트(macOS arm64 로컬, 개발 run E2 가 2026-12-07 마지막 트리에 돌린 게이트 스크립트 네 개, 모두 exit 0): runtime 단위 2069(P1-09 의 1913 에서 +156, 건너뜀 0), 통합 76(60 에서 +16: 새 Oracle 컨테이너 클래스 `OracleProviderIntegrationTest`), vitest 44, cargo test 79, `selftest.sh` 283 시나리오(P1-09 와 같다). 개발 중에 센 클래스별 수: `OracleJdbcProviderTest` 132, `OracleProviderIntegrationTest` 16, `MariaDbAuthenticationWireTest` 12(8 에서 +4, provider-mariadb 64 → 68), `BootJarClassVersionIntegrationTest` 2. 모듈 수와 새 시험은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」에 있다.

#### P1-09 관리 API 의 연결 리소스와 CORS 쓰기 메서드 — caf7a72 (2026-12-07)

태스크 T-20261206-190802-7617. 사람의 결정(2026-12-06) Q1–Q5([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-5, 다섯 가지 모두 권장 선택지)에 따랐다. 결정은 [ADR-029](docs/ADR/ADR-029-connection-admin-api.md)(제안, 새)이고 ADR-015 와 ADR-028 을 고쳤다. P1-08b 리뷰의 후속(RA1–RA3, RB1–RB6)과 P1-09 를 겨냥한 BACKLOG 항목(P107-1, P108-2, P108-3, P108-5, P108A-R3, P108A-R5)을 함께 처리했다.

##### 추가

- 관리 API 의 연결 리소스 `ConnectionAdminController`(`/admin/api/v1/connections`): 목록(`GET`), 만들기(`POST`, 201 과 `Location`), 읽기·고치기·지우기(`GET`·`PUT`·`DELETE /{id}`, DELETE 는 204), 저장된 연결의 시험(`POST /{id}/test`). P1-03 의 관리 체인(요청 ID → 방화벽 → 루프백·Host → CORS → 토큰)과 그 순서는 그대로다. 응답은 키 열네 개이고 비밀번호·암호문·키 id 필드가 없다. 목록은 다시 읽을 때 규칙을 어긴 행을 `{"valid": false, "id": …}` 로 보이고 그 행도 지울 수 있다([docs/API_SPECIFICATION.md](docs/API_SPECIFICATION.md) 「연결 리소스」).
- 요청 읽기 `ConnectionRequestReader`: POST·PUT 핸들러는 `@RequestBody` 대신 `InputStream` 을 받고, 전용 `JsonMapper` 가 비밀번호를 `char[]` 로 바로 읽는다(전역 Jackson 설정은 그대로). 알 수 없는 속성, 뒤따르는 토큰, 중복 키, Jackson 의 기본 타입 변환(문자열 → 숫자, 소수 → 정수 같은 것)을 거부하고 Jackson 예외는 원인 없는 새 예외로 바꾼다. `jdbcUrl` 은 알 수 없는 속성이라 400 `INVALID_REQUEST` 다(Q3).
- 오류 코드 여덟 개(14 → 22개): `NAME_TAKEN`·`VERSION_CONFLICT`·`STORED_CONNECTION_INVALID`·`PASSWORD_KEY_UNKNOWN`·`PASSWORD_DAMAGED` 409, `PASSWORD_REQUIRED` 400, `STORE_BUSY` 503, `STORE_FAILED` 500. 오류 본문에 선택 키 `field`(API 필드 이름만, 요청이 보낸 속성 이름은 넣지 않는다)가 생겼고 필드가 없는 오류의 본문은 전과 같다.
- 낙관적 동시성: PUT 본문의 `version` 이 저장된 버전과 다르면 409 `VERSION_CONFLICT` 이고 아무것도 쓰지 않는다. DELETE 는 버전을 보지 않는다([docs/BACKLOG.md](docs/BACKLOG.md) P109-3).
- Provider 의 인증 제한(Q4): 고정 속성 pgjdbc `requireAuth`(검증하지 않는 모드 `!password,!gss,!sspi`, verify-ca·verify-full `!gss,!sspi`)와 Connector/J `restrictedAuth`(검증하지 않는 모드 `mysql_native_password,client_ed25519,parsec`, verify-ca·verify-full 은 그 셋과 `caching_sha2_password,mysql_clear_password,dialog`. `caching_sha2_password` 는 trust 에서 전체 인증이면 평문 비밀번호를 보내므로 검증하지 않는 모드에서 막는다, 가짜 MariaDB 서버 시험 `MariaDbAuthenticationWireTest`). 드라이버가 막힌 방식에 아무것도 보내기 전에 거부한다([docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「인증 방식의 제한」).

##### 변경

- `ConnectionCatalogException` 의 종류마다 임시 ErrorCode 를 최종 ErrorCode 와 HTTP 상태로 바꿨다([docs/ADR/ADR-028-connection-storage.md](docs/ADR/ADR-028-connection-storage.md) 결정 8). `INTERNAL_ERROR` 로 가는 종류는 없다.
- CORS(Q1, Q2): desktop 프로파일의 Tauri 출처 두 개에 메서드 GET·POST·PUT·DELETE 와 요청 헤더 `Authorization`·`Content-Type` 을 허용한다(`AdminCorsConfiguration` 의 두 상수만 바꿨다). 쓰기에도 관리자 토큰이 필요하다. 거부된 CORS 요청의 본문은 Spring 의 403 `Invalid CORS request` 그대로이고 시험으로 고정했다. 보안 체인 코드는 바꾸지 않았다([docs/ADR/ADR-015-desktop-fixed-port-and-cors.md](docs/ADR/ADR-015-desktop-fixed-port-and-cors.md)).
- MariaDB 의 `allow` 는 계속 받지 않는다(Q5, 코드 변경 없음, 까닭은 [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「옵션 값」).
- Javadoc(P1-08b 리뷰 RA1, RA2, RA3): `JdbcConnectionRepository` 에 롤백의 다시 BEGIN(드문 창에서 409·404 가 503 `STORE_BUSY` 로 보인다)과 행 하나가 `find`·`findAll` 전체를 실패시키는 것을, `JdbcProviderSpi` 에 TLS 검증이나 접속 대상에 영향을 주는 옵션을 허용 목록에 더할 때의 규칙을 적었다. 코드는 그대로다.
- 시험(P1-08b 리뷰 RB1): 종류만 다른 수정(PG db-01:5432 → MariaDB db-01:5432, 같은 사용자·데이터베이스, 옵션 없음)이 `PASSWORD_REQUIRED` 이고 쓰기 0, 복호화 0 이다(`PasswordRebindPolicyTest`, `ConnectionCatalogTest`).
- `desktop/src/runtime/adminApi.ts` 는 머리 주석(CORS 메서드와 헤더)만, `.github/workflows/ci.yml` 은 머리 주석의 P1-07c 커밋 표시만 바꿨다.
- 문서: P1-08b 의 커밋 표시를 1b04434 (2026-12-06) 로 바꿨다. P1-08b 코드(공개 저장소의 9b65886)의 CI 실행 47635943964(2026-12-06 UTC)는 세 작업이 모두 성공했다: `gates (ubuntu-24.04)` 의 selftest `--no-skip`, build, test(runtime 단위 1537, vitest 44, cargo test 79, cargo-test-check OK), lint, integration 58 이 모두 `GATE PASS`, `desktop (macos-15)` 의 build·test·lint PASS, `desktop (windows-2025, --desktop-only)` 의 build PASS, test PASS(selftest PASS, 건너뛴 시나리오 2 개, vitest 44, `cargo test` 41 건 통과, cargo-test-check `lib=41` OK), lint PASS. Windows 의 runtime 은 CI 에서 돌지 않아 여전히 미검증이다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」).
- 문서(P1-08b 리뷰 RB2, RB4, RB5): P1-08b 항목과 P1-07c 항목이 서로를 가리키는 위·아래 낱말을 바로잡았고, TEST_PLAN 에 병렬 실행 주의 한 줄을, BACKLOG P106-6 과 ADR-026 의 BUSY 시간을 「한 실행에서 약 5.2 s」로 적었다.
- 문서: ADR-029(새), ADR/README, ADR-015, ADR-028(최종 매핑, RA1, RA2 와 sqlite3 로 고치는 절차), ADR-006, ADR-022(coyote TRACE 의 토큰), ADR-024, ADR-026, ADR-027(인증 제한 고정 속성), API_SPECIFICATION(연결 절, 오류 코드 22개 표, CORS 절), SECURITY, DATABASE_SUPPORT, DEPLOYMENT(RA2 의 절차를 가리키는 줄, TRACE 로그 주의), ERD, ARCHITECTURE, TEST_PLAN, BACKLOG(P107-1, P108-3, P108-5, P108A-R3, P108A-R5 완료, P107-6·P108-2·P108-4·P108-8 고침, P109-1–P109-3 추가), REQUIREMENTS(AR-5, AR-4 의 상태 표시).

##### 보안

- 비밀번호는 POST·PUT 본문에서만 받고 응답, 로그, 저장소 평문 어디에도 나오지 않는다. `ConnectionAdminApiTest` 가 모든 응답을, `ConnectionPasswordLeakTest` 가 `com.queryhub`·`org.springframework`(web, http, jdbc 포함)·`org.apache.catalina` 의 TRACE 출력과 응답과 저장소 파일 바이트(`queryhub.db`, `-wal`)를, `ConnectionParseErrorLeakTest` 가 깨진 본문과 타입이 틀린 본문을 본다. Tomcat 의 원시 소켓 로거(`org.apache.coyote`, `org.apache.tomcat`)는 단언 범위 밖이다(아래 「남은 것」의 P109-1).
- 서버를 검증하지 않는 TLS 모드에서는 평문 비밀번호를 보내는 인증(PostgreSQL `password`, MariaDB `mysql_clear_password`·`dialog`·`caching_sha2_password`)을, 모든 모드에서 GSS/SSPI 를 드라이버가 그 방식에 아무것도 보내기 전에 거부한다(P108-5, P108A-R3 완료). Connector/J 3.5.11 은 전에도 `mysql_clear_password`·`dialog` 를 TLS 나 유닉스 소켓 없이는 거부했으므로 MariaDB 에서 새로 막힌 것은 `trust` 의 세 플러그인과 disable 의 `caching_sha2_password`(평문은 원래 나가지 않았다)다.
- 연결 API 본문의 크기 상한: 64 KiB, 문자열 값 하나 4096 자(Jackson `StreamReadConstraints`). 넘으면 400 `INVALID_REQUEST`(고정 메시지, field 없음). 요청 스트림은 닫지 않는다.
- 쓰기 메서드도 관리자 토큰이 필요하다(허용 출처의 토큰 없는 쓰기는 401). 다른 출처는 토큰 검사 전에 403 이다.

- 남은 것: Tomcat 11.0.27 coyote 의 TRACE 가 관리자 토큰과 평문 비밀번호가 든 원시 요청을 DEBUG 표시로 적는 것(P109-1, 시험 두 개가 고정), requireAuth 거부가 연결 시험의 `UNREACHABLE` 로 보이는 것(P109-2), DELETE 의 버전(P109-3), Spring JDBC TRACE 의 암호문(P108-2, 확인됨, 안내), Tomcat·Jackson 버퍼의 지울 수 없는 사본, 신뢰 출처(P107-6), 행의 되돌리기(P108-1), 옵션을 더할 때의 분류(P108-4), BEGIN 을 지키지 않는 다른 경로(P108-6), kid 읽기(P108-7), 커밋·롤백의 BUSY 보고와 행 하나가 목록 전체를 실패시키는 것(P108-8), 이전 키 입력(P104-4). Windows 의 런타임과 Linux·Windows 의 실제 앱 실행(CI 실행은 아래 「테스트」), 실제 TLS 서버, Windows 출처 `http://tauri.localhost` 의 실제 WebView, 실제 MariaDB 서버의 인증 거부(가짜 서버 시험 `MariaDbAuthenticationWireTest` 만 있다, P109-2)는 미검증이다.

테스트(macOS arm64 로컬, cycle 2 의 개발 run C2b 가 2026-12-07 마지막 트리에 돌린 게이트 스크립트 네 개, 모두 exit 0): runtime 단위 1913(P1-08b 의 1537 에서 +376, 건너뜀 0), 통합 60(58 에서 +2: MariaDB·PostgreSQL 컨테이너 클래스에 HTTP 끝-끝 시험 1 건씩), vitest 44, cargo test 79, `selftest.sh` 283 시나리오(P1-08b 와 같다). 모듈 수와 새 시험은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」에 있다. CI(P1-09 코드는 공개 저장소의 fdffdaa, 실행 47720014539, 2026-12-07 UTC): 세 작업이 모두 성공했다. `gates (ubuntu-24.04)` 의 selftest `--no-skip` PASS, build, test(runtime 단위 1913, vitest 44, cargo test 79, cargo-test-check OK), lint, integration 60 이 모두 `GATE PASS`, `desktop (macos-15, --desktop-only)` 의 build·test(selftest PASS, vitest 44, cargo test 79, cargo-test-check `lib=79` OK)·lint PASS, `desktop (windows-2025, --desktop-only)` 의 build PASS, test PASS(selftest PASS, 건너뛴 시나리오 2 개, vitest 44, `cargo test` 41 건 통과, cargo-test-check `lib=41` OK), lint PASS. Windows 의 41 건과 건너뛴 시나리오 2 개는 그 desktop-only 작업이 돌리는 범위이고 회귀가 아니다(P1-08b 코드의 실행 47635943964 와 같다). Windows 의 런타임은 CI 에서 돌지 않아 여전히 미검증이다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1).

#### P1-08b 연결 저장 — 1b04434 (2026-12-06)

태스크 T-20261128-080107-692d. P1-08 요청의 B 부분이다(P1-08a 는 A 부분). 사람의 결정(2026-11-24) Q1 「계획안 + TLS 약화 시 재입력 (권장)」과 Q2 「나중에 (권장)」([docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-4)에 따랐다. 결정은 [ADR-028](docs/ADR/ADR-028-connection-storage.md)(제안)이다. HTTP API 는 없다(P1-09).

##### 추가

- 저장소 V2(`V2__create_database_connection.sql`): `database_connection`(STRICT, 모든 TEXT 는 `COLLATE BINARY`, 이름 키의 UNIQUE, CHECK: id 의 `ConnectionId` 규칙과 바이트 길이·ASCII, 종류, 포트, 한도, `qh<n>.<kid>.<본문>` 모양의 암호문, V1 과 같은 시각 GLOB 에 `julianday` 검사)와 `database_connection_option`(`ON DELETE CASCADE`). 원시 JDBC URL 과 질의 제한 시간 열은 없다([docs/ERD.md](docs/ERD.md)).
- 연결 카탈로그(`ConnectionCatalog`: create, get, list, update, delete, testStored, keyReport)와 포트 `ConnectionRepository`, 구현 `JdbcConnectionRepository`. 입력은 검증하지 않은 `ConnectionInput` 이고 저장소나 암호를 부르기 전에 도메인과 Provider 의 `checkSettings` 로 거부한다. 다시 읽을 때 규칙을 어긴 행은 `STORED_CONNECTION_INVALID`(필드 이름만)이고 목록은 그 행을 id 만으로 보이며 삭제는 된다. 오류는 `ConnectionCatalogException` 의 고정 종류(임시 ErrorCode, 원인 없음)이고 저장소 실패는 Queen 결정으로 `STORE_FAILED` 다.
- 비밀번호의 AAD 를 접속 대상에 묶었다(레코드 id `<connection_id>:b1:<SHA-256 hex>`, binding 은 종류, 호스트, 포트, 데이터베이스 이름, 사용자, 옵션). 저장소에서 그 필드를 바꾸면 복호화가 실패한다.
- 새 비밀번호 없는 수정의 정책 `PasswordRebindPolicy`(Q1): 종류·호스트·포트·사용자가 바뀌거나 TLS 모드가 약해지면 `PASSWORD_REQUIRED`, 데이터베이스 이름이나 TLS 가 아닌 옵션, 같거나 강한 TLS 는 다시 암호화, 나머지는 바이트 그대로 둔다. TLS 순서는 Provider 의 `tlsModeOrder()` 다(PostgreSQL `sslmode` disable < allow < prefer < require < verify-ca < verify-full, 기본 prefer. MariaDB `sslMode` disable < trust < verify-ca < verify-full, 기본 disable).
- 기동 때의 키 보고(Q2): 싱글턴을 모두 만든 뒤, 포트를 열기 전에 한 줄(INFO 「저장된 접속 비밀번호의 키 보고: 전체 N, 현재 마스터 키 N, 다른 키 0 {}, 읽지 못함 0」, 다른 키나 읽지 못한 값이 있으면 WARN 과 다시 입력하라는 글). 실패해도 기동은 계속한다.
- 앱 배선: 자동 구성 `ConnectionCatalogConfiguration`(`MetadataDatabaseAutoConfiguration` 다음, Boot 의 트랜잭션 자동 구성 앞, `OpenedMetadataStore` 가 있을 때만).
- `SecretCipher` 의 `char[]` 메서드(`encrypt(char[], …)`, `decryptChars`)와 도메인 형식 `ConnectionName`, `ConnectionDraft`, `StoredConnection`, `TlsModeOrder`, `ConnectionCatalogException`.

##### 변경

- 앱의 트랜잭션 관리자는 하나이고 BEGIN 을 지킨다(`JdbcConnectionRepository.transactionManager`). Boot 의 `DataSourceTransactionManagerAutoConfiguration` 은 물러나고 Boot 의 `TransactionTemplate` 도 그것을 쓴다. 까닭: sqlite-jdbc 3.53.4.0 은 `begin immediate;` 가 실패해도 자동 커밋 표시를 되돌리지 않아, 보통 Spring 관리자에서는 BUSY 한 번 뒤에 그 풀 연결의 다음 쓰기가 원자적이지 않았다(실제 저장소에서 재현, [docs/ADR/ADR-028-connection-storage.md](docs/ADR/ADR-028-connection-storage.md) 결정 5). 지키는 DataSource 는 다시 감싸지 않는다.
- `SecretCipherException.Reason.INVALID_PLAINTEXT`: 유효하지 않은 유니코드 평문은 이제 `IllegalArgumentException` 이 아니라 이 이유다(P104-R1 완료). 포트 Javadoc 이 모든 예외를 적는다.
- 도메인이 접속 이름, 사용자, 옵션 값, 비밀번호의 짝 없는 서로게이트를 거부한다. 이름을 거부하는 `InvalidConnectionSettingsException` 의 필드는 `name` 이다(Javadoc).
- Provider SPI 와 포트 `DatabaseProvider` 에 `tlsModeOrder()` 와 `checkSettings` 를 더했다. `JdbcDatabaseProvider` 의 생성자가 순서와 허용 값이 다르면 기동을 멈춘다([docs/ADR/ADR-027-database-provider.md](docs/ADR/ADR-027-database-provider.md) 결정 3).
- `BootJarIntegrationTest` 와 `MetadataStartupIntegrationTest` 는 Flyway 기록 `[1, 2]` 를 기대한다. `BootJarIntegrationTest` 는 키 보고 줄로 새 자동 구성이 실행 JAR 에 등록된 것도 본다.
- Javadoc 과 문서(P1-07c 리뷰 1회차 R1, low): Hikari 가 드라이버 메시지를 남기는 로그 수준은 어느 것이든이다(ERROR, WARN, INFO, DEBUG. 예: `PoolBase.checkValidationSupport` 는 연결 확인 실패의 메시지를 ERROR 로 남긴다). `ConnectionFailedException`, `DriverConnectDataSource`, `HikariConnectionPools`(주석만), ADR-027 결정 9, [docs/SECURITY.md](docs/SECURITY.md), 아래 P1-07c 항목, [docs/BACKLOG.md](docs/BACKLOG.md) P107-R3 을 고쳤다. P107-R3 은 HikariPool 의 `beginRequest`·`endRequest`, `abort`, `ProxyConnection.close` 의 `rollback` 을 더하고 javap 로 본 범위(HikariCP 7.0.2 의 `PoolBase`, `HikariPool`, `ProxyConnection`)를 적는다.
- 문서(P1-07c 리뷰 1회차 R2, info): BACKLOG CI-3 에 닮은꼴 `unittests srclib.rs` 시나리오를 (4)로 적었다. 보호 파일 `selftest.sh` 는 바꾸지 않았다.
- 문서: P1-07c 의 커밋 표시를 e842b66 (2026-11-28) 로 바꿨다. P1-07c 코드(공개 저장소의 04807f1)의 CI 실행 46079919055 는 세 작업이 모두 성공한 첫 실행이다: `gates (ubuntu-24.04)` 의 selftest `--no-skip`(c-w1–c-w4 포함), build, test(runtime 단위 1146, vitest 44, cargo test 79, cargo-test-check OK), lint, integration 54 가 모두 `GATE PASS`, `desktop (macos-15)` 의 build·test·lint PASS, `desktop (windows-2025, --desktop-only)` 의 build PASS, selftest PASS(건너뛴 시나리오 2 개, c-w1–c-w4 PASS), vitest 44, `cargo test` 41 건 통과와 cargo-test-check `lib=41` OK, 그리고 Windows 에서 처음 돈 `lint.sh` PASS. Windows 의 runtime 은 CI 에서 돌지 않아 여전히 미검증이다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」).
- 문서: ERD, ADR-028(새), ADR-024, ADR-006, ADR-026(트랜잭션 규칙과 `setReadOnly(true)` 의 관찰), ADR-027, DATABASE_SUPPORT, DEPLOYMENT(키 교체: 백업에는 암호문만, 키가 맞지 않으면 `PASSWORD_KEY_UNKNOWN` 과 기동 때의 개수 줄, P104-4 까지는 다시 입력), SECURITY, ARCHITECTURE, TEST_PLAN, BACKLOG(P104-3, P104-R1, P106-6 완료, P104-4 는 목표를 「Phase 1 마무리 전 (P1-12 또는 작은 P1-08c)」로, P108-1–P108-8 추가), REQUIREMENTS(AR-4 의 Q1·Q2).

##### 보안

- 비밀번호는 암호문으로만 저장되고(CHECK 가 평문을 거부한다) 평문은 `char[]` 로 다룬 뒤 지운다(최선 노력). 행의 대상 필드를 저장소에서 바꾸거나 암호문을 다른 행으로 옮기면 복호화가 실패한다. 새 비밀번호 없이 대상을 바꾸거나 TLS 를 약하게 하면 비밀번호를 다시 받는다.
- 암호화·복호화와 업무 DB 시험은 저장소 트랜잭션 밖에서 하고, 로그는 클래스 이름, SQLite 코드, 연결 id, 개수와 kid 만 적는다.

- 남은 것: 행의 되돌리기·재생 감지(P108-1), Spring JDBC TRACE 매개변수 로그의 암호문(P108-2, 확인하지 않았다), 호스트의 문자열 비교(P108-3), 대상·인증을 바꾸는 옵션을 더할 때의 분류(P108-4), verify-ca 아래 모드의 중간자 비밀번호 노출(P108-5, P1-09 에서 P108A-R3·P107-6 과 함께), BEGIN 을 지키지 않는 다른 트랜잭션 경로(P108-6), 키 보고의 kid 읽기(P108-7), 커밋된 쓰기가 드물게 BUSY 로 보고되는 창과 쓰기마다의 두 번째 잠금, 느슨한 날짜 해석, 버전 넘침(P108-8), 이전 키 입력과 일괄 재암호화(P104-4). CI 실행, Windows·Linux, 실제 TLS 서버, 실행 JAR 자식 프로세스의 `System.Logger` 경로는 미검증이다.

테스트(macOS arm64 로컬, 개발 run T6 이 마지막 트리에 돌린 게이트 스크립트 네 개, 모두 exit 0): runtime 단위 1537(P1-07c 의 1146 에서 +391, 건너뜀 0), 통합 58(54 에서 +4: `MetadataV2UpgradeIntegrationTest` 2, MariaDB·PostgreSQL 컨테이너 클래스에 연결 저장 순서 1 건씩), vitest 44, cargo test 79, `selftest.sh` 283 시나리오. 모듈 수와 새 시험은 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「테스트 수」에 있다.

#### P1-07c Windows CI 의 cargo-test-check(`src\lib.rs`)와 P1-08a 리뷰 후속 — e842b66 (2026-11-28)

태스크 T-20261124-153252-6be6. 사람의 결정(2026-11-24) 「작은 태스크 P1-07c (권장)」([REQUIREMENTS.md](docs/REQUIREMENTS.md))에 따라 보호 파일 `scripts/gate/cargo-test-check.sh` 의 lib 블록을 알아보는 줄(과 그 옆 주석 한 줄)과 `scripts/gate/selftest.sh` 의 Windows 형식 cargo 시나리오만 바꿨다. 사람은 이 태스크에서만, 이 목적에만 두 보호 파일을 바꾸는 데 동의했다. CI-3(P1-07a 리뷰 R1·R2, P1-07b 리뷰 R1)은 이 동의에 들지 않아 그대로다.

##### 수정

- `cargo-test-check.sh` 의 lib 블록 인식: Windows 의 cargo 는 머리 줄을 `Running unittests src\lib.rs (desktop\src-tauri\target\debug\deps\…exe)` 처럼 역슬래시로 찍는데 판정기는 `^unittests src\/lib\.rs` 만 맞췄다. 그래서 CI 실행 45291231932(P1-07b 코드)와 45341111870(P1-08a 코드)의 Windows 작업에서 `cargo test --locked` 가 lib 시험 41 건을 통과하고도 `--require-lib` 판정이 `lib=0` 으로 `[LIB_WITHOUT_TESTS]` 였다. 정규식을 `^unittests src(\/|\\)lib\.rs` 로 바꿔 `src` 와 `lib.rs` 사이에 `/` 나 `\` 한 글자만 받는다(`src_lib.rs`, `srcXlib.rs`, `src//lib.rs`, `src\\lib.rs`, `src\main.rs` 는 lib 블록이 아니다). 대괄호 식 안의 역슬래시를 awk 마다 다르게 읽을 수 있어 대안 묶음(`|`)을 썼다. `[LIB_WITHOUT_TESTS]` 의 글과 다른 판정은 그대로다.
- `selftest.sh` 의 cargo 블록에 Windows 형식 픽스처(`write_cargo_win`, 역슬래시가 그대로 들어가게 `printf '%s\n'`)와 시나리오 넷을 더했다: (c-w1) `unittests src\lib.rs` 머리 줄의 lib 3 건 출력은 `--require-lib` 로 통과, (c-w2) 같은 형식에서 lib 블록이 0 건이고 다른 바이너리(`tests\it.rs`)에만 3 건이면 `[LIB_WITHOUT_TESTS]`, (c-w3) 닮은꼴 `src_lib.rs` 와 (c-w4) 역슬래시 두 개 `src\\lib.rs` 는 lib 블록이 아니라서 `[LIB_WITHOUT_TESTS]`. 기존 시나리오와 기대, 마지막 SKIP·`--no-skip` 블록은 바이트 그대로다.

##### 변경

- Javadoc 과 문서(P1-08a 리뷰 1회차 R1, low): 드라이버 메시지가 남을 수 있는 풀의 경로를 예로 고쳤다. `Driver.connect` 뒤에 HikariCP 7.0.2 가 그 Connection 에 부르는 모든 호출(연결 준비의 `setReadOnly`, `getAutoCommit`, `getTransactionIsolation`, `getNetworkTimeout`/`setNetworkTimeout`, `isValid` 같은 것, 빌릴 때의 확인, 돌려받을 때의 상태 되돌리기, close)이 Hikari 의 로그(수준은 어느 것이든. 이 항목은 처음에 WARN·INFO·DEBUG 만 적었고 ERROR 를 빠뜨렸다. P1-08b 에서 고침, 위 P1-08b 「변경」)와 예외 원인에 드라이버 메시지를 남길 수 있고, P1-12 의 감싸기는 이름을 든 몇 메서드가 아니라 Connection 전체(또는 Hikari 가 부르는 모든 메서드)여야 한다(`ConnectionFailedException`, `DriverConnectDataSource`, `HikariConnectionPools`, ADR-027 결정 9, [docs/SECURITY.md](docs/SECURITY.md), [docs/BACKLOG.md](docs/BACKLOG.md) P107-R3). 주석만 바꿨고 Java 코드는 그대로다.
- 문서(P1-08a 리뷰 1회차 R2, low): Ryuk 노출의 범위를 좁혔다. 2026-11-24 한 번의 실행(Testcontainers 2.0.5, `testcontainers/ryuk:0.14.0`)에서 본 것이고 P1-07 부터의 통합 시험에 해당한다. 그 전 태스크는 더 오래된 Testcontainers 를 썼고 확인하지 않았다. LAN 에서 닿는지(호스트 방화벽)도 확인하지 않았다. 남은 위험: 같은 Docker 데몬에서 다른 프로젝트의 Testcontainers 실행은 여전히 자기 Ryuk 를 `0.0.0.0`·`::` 에 연다. 머신 수준의 설정(예: `~/.testcontainers.properties` 의 `ryuk.disabled`, 방화벽 규칙)은 이 프로젝트 밖의 사람의 결정이다([docs/BACKLOG.md](docs/BACKLOG.md) P107-11, P108A-R2).
- 문서(P1-08a 리뷰 1회차 R3–R6, info): BACKLOG 에 P108A-R3(pgjdbc 의 서버가 이끄는 GSS/JAAS 경로), P108A-R4(세션 검사는 Ryuk 를 이름으로만 찾는다), P108A-R5(Connector/J 의 주 값 `allow` 를 빼는 까닭, 연결 API 의 열린 선택. [docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「옵션 값」), P108A-R6(값 집합이 없거나 빈 옵션은 첫 `ConnectionProperties.build` 에서야 드러난다)을 적었다.
- 문서: P1-08a 의 커밋 표시를 5bd3315 (2026-11-24) 로 바꿨다. CI 실행 45291231932 의 Windows 결과와 사람의 결정, P1-08a 코드(공개 저장소의 e1ae6fb)의 실행 45341111870 결과를 적었다: `gates (ubuntu-24.04)` 성공(runtime 단위 1146, vitest 44, cargo test 79, 통합 54. CI 의 통합 시험이 처음으로 `TESTCONTAINERS_RYUK_DISABLED=true` 로 돌았고 세션 검사가 Linux 에서 통과했다), `desktop (macos-15)` 성공, `desktop (windows-2025)` 는 45291231932 와 같은 `[LIB_WITHOUT_TESTS]` 에서 실패([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」). `.github/workflows/ci.yml` 은 머리 주석만 바꿨다.

- 남은 것: 새 정규식은 macOS 의 BWK awk(`/usr/bin/awk` 20200816)에서만 확인했다. 이 머신에는 gawk·mawk 가 없어, ubuntu 의 mawk 와 Git Bash 의 gawk 에서의 판정은 P1-07c 를 push 한 뒤의 CI 실행까지 미검증이다. Windows 의 `test.sh` 다음 단계인 `lint.sh` 는 Windows 에서 한 번도 돌지 않았으므로 다음에 실패할 수 있다(그때 따로 정한다, PLAT-1). P1-12 의 Connection 감싸기(P107-R3), GSS/JAAS 결정(P108A-R3), Ryuk 꺼짐의 직접 단언(P108A-R4), MariaDB `allow`(P108A-R5), 생성자에서의 값 집합 검사(P108A-R6)는 적기만 했다.

테스트(macOS arm64 로컬): `selftest.sh` 는 인자 없이와 `--no-skip` 모두 283 시나리오(279 + 4), SKIP 0 으로 통과했고 출력은 5bd3315 의 출력에 c-w1–c-w4 네 줄만 더한 것이다. 5bd3315 의 lib 블록 줄로 되돌린 임시 사본에서는 c-w1 이 실패했고, 구분자 자리에 아무 글자나 받는 정규식(`src.lib\.rs`)은 c-w3 이, 구분자를 여러 글자 받는 정규식(`src(\/|\\)+lib\.rs`)은 c-w4 가 잡았다. 실행 45291231932 의 Windows 로그(타임스탬프만 뗀 것)를 새 판정기에 주면 `passed=41 … lib=41 (results=3)` 과 `cargo-test-check: OK` 이고, 5bd3315 의 판정기로는 CI 와 같은 `lib=0` 과 `[LIB_WITHOUT_TESTS]` 다. runtime 은 Javadoc 만 바꿔 `:adapter-dbprovider:compileJava` 만 돌렸다(통과). 이 태스크의 게이트 실행 수는 Queen 의 게이트가 센다.

#### P1-08a P1-07 리뷰 후속 R1–R7 — 5bd3315 (2026-11-24)

태스크 T-20261124-054704-a729. P1-08 요청의 A 부분이다: Queen 이 Planner 의 권고대로 P1-08 을 P1-08a(P1-07 리뷰 R1–R7 과 P1-07a 리뷰의 문서 후속)와 P1-08b(연결 저장)로 나눴다(2026-11-24). 결정은 [ADR-027](docs/ADR/ADR-027-database-provider.md)(제안)에 더했다.

##### 보안

- pgjdbc 의 클라이언트 인증서(P1-07 리뷰 R1): PostgreSQL Provider 의 고정 속성에 `sslcert=""`·`sslkey=""` 를 더했다. P1-07 까지 pgjdbc 42.7.14 의 기본 SSL 팩토리는 disable 밖의 모든 sslmode(기본 `prefer` 포함)에서 런타임 사용자의 `~/.postgresql/postgresql.crt`·`postgresql.pk8` 로 키 관리자를 만들어, 인증서를 요청하는 서버에 그 인증서를 보냈다(개인 키는 보내지 않는다). 이제 어떤 sslmode 에서도 두 파일을 읽지 않고, 옵션 `sslcert`·`sslkey` 는 대소문자와 상관없이 거부된다. `sslrootcert` 는 그대로다(verify 모드는 여전히 `~/.postgresql/root.crt` 를 읽는다, P107-6).
- 통합 시험의 Ryuk(P1-07 리뷰 R4): 2026-11-24 이 머신(Docker 29.5.2, Testcontainers 2.0.5)에서 한 번 돌린 실행에서 Ryuk(`testcontainers/ryuk:0.14.0`)가 8080/tcp 를 `0.0.0.0` 과 `::` 에 열었다(DB 컨테이너는 127.0.0.1 만). 이 관찰은 Testcontainers 2.0.5 를 쓴 P1-07 부터의 통합 시험에 해당한다: P1-08a 전에는 그 시험이 도는 동안 Docker 자원을 지우는 끝점이 모든 인터페이스에 열려 있었다. 그 전 태스크는 더 오래된 Testcontainers 를 썼고 바인딩을 확인하지 않았으며, LAN 에서 닿는지(호스트 방화벽)도 확인하지 않았다(P1-07c 에서 좁힘, P1-08a 리뷰 R2). `integrationTest` 는 이제 `TESTCONTAINERS_RYUK_DISABLED=true` 로 Ryuk 를 끄고, 새 세션 검사가 세션에 Ryuk 가 없고 모든 컨테이너가 127.0.0.1 에만 열리는지 본다([docs/BACKLOG.md](docs/BACKLOG.md) P107-11 닫힘, P0B-R6 의 남은 부분). 강제로 죽은 실행이 남긴 컨테이너는 사람이 세션 라벨로 지운다([docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「integration.sh」). 같은 Docker 데몬에서 다른 프로젝트의 Testcontainers 실행은 여전히 자기 Ryuk 를 `0.0.0.0`·`::` 에 연다(머신 수준의 설정은 사람의 결정, P108A-R2).

##### 변경

- 옵션 값의 허용 목록(P1-07 리뷰 R2): `JdbcProviderSpi.allowedOptions()` 가 옵션마다 허용 값을 함께 돌려준다(`Map<String, Set<String>>`). PostgreSQL `sslmode` 는 disable, allow, prefer, require, verify-ca, verify-full, MariaDB `sslMode` 는 disable, trust, verify-ca, verify-full 이고, 값은 대소문자까지 정확히 같아야 한다. 다른 값은 연결하기 전에 `OPTION_REJECTED` 로 거부되고 메시지는 옵션 이름만 말한다(「허용되지 않은 접속 옵션입니다: <옵션 이름>」, `ConnectionFailureKind` 는 그대로). 전에는 `sslmode=requir` 같은 값이 `UNREACHABLE` 이라는 틀린 안내가 되었다. 드라이버가 받는 별칭과 대소문자 변형은 받지 않는다([docs/DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md) 「옵션 값」). 값 집합이 없거나 빈 허용 옵션은 `IllegalStateException` 이다.
- Javadoc 과 문서(P1-07 리뷰 R3, R5, R6, R7): 드라이버 메시지 정리는 `Driver.connect` 실패에만 해당한다고 좁혔다(`ConnectionFailedException`, `DriverConnectDataSource`, `HikariConnectionPools`, ADR-027 결정 9. 풀의 연결 준비 실패는 P107-R3, P1-12). P1-07 항목의 「결과, 예외, 로그에 드라이버 메시지가 없다」도 연결 실패에 대한 말로 읽는다. ADR-027 결정 8 은 세션 읽기 전용이 한 겹이라고 적는다. TEST_PLAN 은 추적하지 않은 파일의 근거를 `git grep --untracked` 나 `grep -rn` 으로 남기라고 적는다. P107-5 에 풀 속성을 나누라는 R7 의 권고를 적었다. socketTimeout 코드는 바뀌지 않았다.
- 문서: P1-07b 의 커밋 표시(019a9b8)와 P1-07b 코드의 CI 실행 45291231932 의 결과를 적었다(Windows 에서 selftest 의 i6·d11 통과, 다음 막힘은 `cargo-test-check.sh` 의 `[LIB_WITHOUT_TESTS]` 로 사람의 결정 대기. [docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」). P1-07a 리뷰 R4(PLAT-1 의 통합 시험 괄호를 Linux 쪽으로)와 R5(i6 도 SKIP 될 수 있다)를 반영했다. P1-07a 리뷰 R1·R2 와 P1-07b 리뷰 R1 은 CI-3, P1-07b 리뷰 R2 는 CI-4 로 적었다. `.github/workflows/ci.yml` 은 머리 주석만 바꿨다.

- 남은 것: verify 모드의 신뢰 출처와 `sslrootcert`(P107-6), 풀의 연결 준비 실패의 드라이버 메시지(P107-R3), socketTimeout 과 풀 속성(P107-5). R1 의 근거는 단위 시험뿐이다(통합 시험의 PostgreSQL 은 서버 SSL 이 없다). `PostgreSqlClientCertificateTest` 는 Windows 에서 건너뛰므로, Windows 에서 runtime 단계까지 `test.sh` 를 돌리면 `[SKIPPED]` 로 실패한다(지금의 Windows CI 는 `--desktop-only` 라 닿지 않는다, PLAT-1). 보호 파일 `selftest.sh`, `junit-check.sh`, `cargo-test-check.sh` 는 바꾸지 않았다.

테스트(테스터가 2026-11-24 macOS arm64 에서 돌린 게이트 스크립트 네 개, 모두 exit 0): runtime 단위 1146(P1-07 의 1093 에서 +53, 건너뜀 0), 통합 54(52 에서 +2), vitest 44, cargo test 79, `selftest.sh` 279 시나리오. 개발 중의 대상 실행(macOS arm64, `--offline`)에서 adapter-dbprovider 35, provider-mariadb 38, provider-postgresql 46 건이 통과했고(P1-07 은 20, 20, 26), 통합은 `MariaDbProviderIntegrationTest` 11, `PostgreSqlProviderIntegrationTest` 10 건이 통과했다(P1-07 은 10, 9). 거짓 통과 확인: `sslcert`·`sslkey` 를 뺀 임시 사본에서 「인증서를 내지 않는다」 시험이 별칭 `user` 로 실패했고, Ryuk 설정을 뺀 임시 사본에서 세션 검사가 Ryuk 컨테이너로 실패했다(두 파일은 바이트 그대로 되돌렸다). `docker images` 는 실행 앞뒤가 같았다(받은 이미지 없음).

#### P1-07b Windows CI 의 selftest d11 과 흔들리던 감독 시험 — 019a9b8 (2026-11-24)

태스크 T-20261124-070034-0f4a. 사람의 결정(2026-11-24) 「작은 태스크 P1-07b (권장)」([REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-3)에 따라 보호 파일 `scripts/gate/selftest.sh` 의 d11 픽스처만 고쳤다. 사람은 이 태스크에서만, d11 픽스처에만 보호 파일을 바꾸는 데 동의했다.

##### 수정

- `selftest.sh` 의 d11 픽스처(`NO_SHA_BIN`): Git Bash(MSYS2)에서만(`uname -s` 가 `MINGW*` 나 `MSYS*`) 링크한 도구의 디렉터리에 있는 `msys-*.dll` 을 `NO_SHA_BIN` 에 복사한다. Git Bash 의 `ln -s` 는 도구(.exe)를 복사하고, PATH 가 `NO_SHA_BIN` 뿐이면 복사한 도구가 MSYS 런타임 DLL 을 찾지 못해 시작하지 못하는 것으로 본다(CI 실행 45262721122 의 Windows: `docs-check.sh: line 22: /lib.sh: No such file or directory`). DLL 은 해시 도구가 아니므로 `sha256sum` 과 `shasum` 은 여전히 없다. d11 의 기대와 `docs_without_sha` 는 그대로이고, macOS·Linux 에서는 아무것도 하지 않는다.
- desktop 감독 시험(`desktop/src-tauri/src/runtime/tests.rs`): 포트가 주제가 아닌 시험은 감독의 포트 확인으로 `always_free` 를 넣는다. 실행 45262721122 의 `gates (ubuntu-24.04)` 1회차에서 데이터 디렉터리 시험의 `file` 경우가 `free_port()` 가 고른 포트 27699 에서 `DataDirUnavailable` 대신 `PortInUse` 를 받았다(2회차는 성공). 사전 점검은 포트를 데이터 디렉터리보다 먼저 보므로, 고른 뒤 누가 그 포트를 잡으면 시험의 주제와 상관없이 실패한다. 실제 포트 확인(`launch::port_is_free`)은 포트가 주제인 두 시험(`a_bound_port_gives_port_in_use_without_spawning`, `a_wildcard_listener_gives_port_in_use_without_spawning`)만 거친다. 제품 코드는 바꾸지 않았다.

##### 변경

- 문서: P1-07a 의 커밋 표시(1bcf01b)와 P1-07a 코드의 CI 실행 45262721122 의 결과를 적었다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」). `.github/workflows/ci.yml` 은 머리 주석만 바꿨다.

- 남은 것: d11 의 DLL 복사가 Windows 에서 통하는지는 P1-07b 를 push 한 뒤의 CI 실행까지 미검증이다(CI-1, PLAT-1). selftest 뒤의 Windows 단계(vitest, cargo test 와 `#[cfg(windows)]` 시험, `lint.sh`)는 Windows 에서 한 번도 돌지 않았다. 포트 27699 를 무엇이 잡았는지는 로그로 알 수 없다.

테스트(macOS arm64 로컬): `selftest.sh` 는 인자 없이와 `--no-skip` 모두 279 시나리오, SKIP 0 으로 통과했고 출력이 1bcf01b 와 같다. `uname` 이 `MINGW64_NT-10.0-26100` 을 찍게 한 임시 사본(가짜 도구 디렉터리에 `msys-*.dll` 대역 7 개)에서는 `NO_SHA_BIN` 에 그 DLL 7 개가 들어가고 `sha256sum`·`shasum` 은 없었으며, d11 을 포함한 279 시나리오가 통과했고 출력이 1bcf01b 와 같았다. `cargo test --locked runtime::tests` 는 25 건 모두 통과했다.

#### P1-07a Windows CI 의 selftest i6 — 1bcf01b (2026-11-24)

태스크 T-20261123-234733-7f09. 사람의 결정(2026-11-23) 「별도 작은 태스크 (권장)」([REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-3)에 따라 보호 파일 `scripts/gate/selftest.sh` 의 i6 줄만 고쳤다. 사람은 이 태스크에서만 보호 파일을 바꾸는 데 동의했다.

##### 수정

- `selftest.sh` 의 i6 픽스처: 깨진 심볼릭 링크를 만드는 `ln -s` 한 명령에만 `MSYS=winsymlinks:native` 를 준다. Git Bash 의 `ln -s` 는 기본으로 대상을 복사하므로 대상이 없는 링크를 만들지 못했다(CI-1). macOS·Linux 의 `ln` 은 `MSYS` 를 읽지 않는다. 그 `ln` 이 실패해도 스크립트는 멈추지 않는다.
- i6 의 기대: 링크가 있으면(`[ -L ]`) 예전 그대로 `[INVALID]` 거부를 요구하고, 없으면 이유를 담은 `SKIP (i6)` 줄을 찍고 건너뛴 시나리오로 센다(i1 과 같은 방식). 그래서 `--no-skip`(CI 의 Linux `gates` 작업)에서는 i6 를 건너뛰면 실패하고, Windows 의 `desktop` 작업(`test.sh` 안의 인자 없는 selftest)에서는 SKIP 으로 지나간다.

##### 변경

- 문서: P1-07 의 커밋 표시(bb0cd8c)와 P1-07 코드의 CI 실행 45194878756 의 결과를 적었다([docs/BACKLOG.md](docs/BACKLOG.md) CI-1, PLAT-1, [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「CI」). `.github/workflows/ci.yml` 은 머리 주석만 바꿨다. `MSYS` 설정은 워크플로에 넣지 않았고 `workflow-check.sh` 의 `FORBIDDEN_ENV`(`MSYS*`)는 그대로다.

- 남은 것: Windows 에서 네이티브 링크가 만들어지는지와 junit-check 가 그 링크를 `[INVALID]` 로 거부하는지는 P1-07a 를 push 한 뒤의 CI 실행까지 미검증이다(CI-1, PLAT-1). Windows 의 나머지 단계(`test.sh` 의 cargo test 와 `#[cfg(windows)]` 시험, `lint.sh`)도 미검증이다.

테스트(macOS arm64 로컬): `selftest.sh` 는 인자 없이와 `--no-skip` 모두 279 시나리오, SKIP 0 으로 통과했고 출력이 bb0cd8c 와 같다(i6 실행). i6 의 `ln -s` 를 실패하게 한 임시 사본에서는 인자 없이 `SKIP (i6)` 하나로 exit 0, `--no-skip` 으로 exit 1 이었다. runtime·desktop 코드와 시험은 바뀌지 않았다.

#### P1-07 업무 DB Provider (MariaDB, PostgreSQL)와 P1-06 리뷰 후속 — bb0cd8c (2026-11-23)

태스크 T-20261123-164312-7774. 결정은 [ADR-027](docs/ADR/ADR-027-database-provider.md)(제안)에 있다. 사람의 결정(2026-11-23): PostgreSQL 드라이버와 Testcontainers PostgreSQL 모듈만 내려받기, CI-2 는 「Phase 1 마무리로 미룸」, Oracle·MSSQL 은 「Oracle만, MSSQL은 테스트 생략」([REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-3).

##### 추가

- `com.queryhub.domain.connection`: `DatabaseType`(4종), `ConnectionId`, 생성자에서 모든 필드를 허용 목록으로 검사하는 `ConnectionSettings`, 값을 `char[]` 에만 두는 `ConnectionPassword`, 고정 한국어 메시지의 결과 형식(`ConnectionFailureKind`, `ConnectionTestResult`).
- `com.queryhub.application.connection`: 포트 `DatabaseProvider`, `ConnectionPools` 와 `TestConnectionUseCase`(Provider 가 없는 ORACLE·MSSQL 은 `UNSUPPORTED_DATABASE_TYPE`).
- 새 모듈 `runtime/adapter-dbprovider`: Provider SPI(`JdbcProviderSpi`), 필드로 만든 URL(`JdbcUrls`, IPv6 대괄호), `Driver.connect` 하나뿐인 연결 경로(`DriverManager` 없음), 옵션 허용 목록과 이기는 고정 속성, connectTimeout + 2 초 마감, 연결마다 읽기 전용 Hikari 풀(`queryhub-conn-<id>`, MBean 없음, Spring 빈 아님).
- 새 모듈 `runtime/provider-mariadb`(Connector/J 3.5.11)와 `runtime/provider-postgresql`(pgjdbc 42.7.14). 받는 옵션은 TLS 모드 하나다. 고정 속성은 MariaDB `allowLocalInfile=false`·`readOnlyPropagatesToServer=true`·`permitRedirect=false`, PostgreSQL `readOnlyMode=always`·`loginTimeout`(connectTimeout + 3 초)이고 두 드라이버 모두 socketTimeout = connectTimeout 이다. MariaDB 의 1049·1044 는 `DATABASE_NOT_FOUND` 다.
- 앱 구성 `DatabaseProviderConfiguration`: 두 Provider, 사용 사례, `HikariConnectionPools`(컨텍스트를 닫으면 `closeAll`). DataSource 빈은 Metadata 저장소 하나 그대로이고 기동 때 업무 DB 에 연결하지 않는다.
- ArchUnit R11(Provider 끼리, 공통 코드에서 Provider 로의 의존 금지)과 R8 의 `org.springframework.boot.jdbc..`·`org.springframework.boot.flyway..`(P0B-R5).
- 업무 DB 통합 시험(Testcontainers 2.0.5, 로컬 `mariadb:12.3`·`postgres:16-alpine`, 포트는 127.0.0.1 에만, P0B-R6).
- 의존성: `postgresql` 42.7.14, `checker-qual` 3.55.1, `testcontainers-postgresql` 2.0.5 를 승인대로 한 번 받았다. 나머지(Connector/J 3.5.11, HikariCP 7.0.2, 다른 Testcontainers 모듈, 시험용 Logback)는 캐시에 있었다. `runtimeClasspath` 68 → 71 모듈, `integrationTestRuntimeClasspath` 103 → 122 모듈. `runtime/build.gradle` 과 `gradle.properties` 는 바뀌지 않았다. 드라이버의 버전, 크기, 라이선스는 [DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md)에 있다.

##### 수정 (P1-06 리뷰 N1–N7)

- N1: 롤백 저널 거부 메시지가 런타임은 WAL 만 쓰니 다른 도구가 남긴 저널이라고 잘못 말했다. 이제 런타임도 새 DB 나 롤백 모드 사본을 처음 WAL 로 바꿀 때 저널을 한 번 쓴다고 말하고, 저널 머리글의 원래 페이지 수가 0 이면 데이터가 없는 새 저장소의 해법(파일을 함께 옮기고 다시 시작)을, 아니면 `sqlite3` 의 `PRAGMA quick_check` 와 백업 해법을 안내한다. `-journal` 도 연결 전에 파일 규칙을 거친다.
- N2: [ADR-026](docs/ADR/ADR-026-sqlite-embedded-metadata-store.md) 의 결정 4, 5, 8, 9, 10 과 약점 표 3행을 지금의 기동 순서와 검사에 맞췄다.
- N3: `StoreLock` 이 `RuntimeException | Error` 에서도 JVM 표의 항목을 지운다.
- N4: unix 에서 저장소 파일에 소유자 읽기·쓰기 비트가 없으면(0400) `chmod 600` 을 안내하고 거부한다. Windows 는 쓸 수 없는 파일을 거부한다(미검증).
- N5: 런타임 URL 끝에 `open_mode=2`(만들기 없음)를 붙여 실행 중에 사라진 DB 를 다시 만들지 않는다. `open_mode` 를 `data-source-properties` 로 주면 거부한다. 거부 메시지의 설정 목록은 이제 `StorePragmas.MANAGED_KEYS` 에서 만든다(`open_mode` 포함).
- N6: 아무것도 만들기 전에 가장 가까운 있는 조상의 실제 경로가 UNC 공유인지 본다(심볼릭 링크·junction 조상). 실제 경로를 읽지 못하면 거부한다. 매핑한 드라이브 문자는 여전히 잡지 못한다(P106-4).
- N7: [DEPLOYMENT.md](docs/DEPLOYMENT.md) 「되살리기」 5단계가 롤백 모드 사본의 머리글이 WAL 모드로 바뀐다고 말한다.

##### 변경

- `DATABASE_NOT_FOUND` 의 메시지가 두 원인을 말한다: 「데이터베이스를 찾을 수 없거나 이 사용자에게 접근 권한이 없습니다. 데이터베이스 이름과 사용자 권한을 확인하세요.」(MariaDB 의 1044 는 없는 DB 와 권한 없는 DB 를 구별하지 않는다, P107-10).
- 문서: P1-06 과 MIT 라이선스의 커밋 표시를 바꿨다. CI 가 실행된 사실(Linux·macOS 통과, Windows 실패)을 적었다. BACKLOG 는 P0B-R5 를 닫고, P0B-R6 을 DB 컨테이너에 대해 닫고, P0A-I2 를 R5 로 좁히고, P107-1–P107-11 을 더했다.
- `.github/workflows/ci.yml` 은 머리 주석만 바꿨다. Windows 의 심볼릭 링크 실패를 고치는 `MSYS` 설정은 `workflow-check.sh` 의 `FORBIDDEN_ENV` 가 거부하므로 넣지 않았다(CI-1). 사람의 결정(2026-11-23) 「별도 작은 태스크 (권장)」: 점검기 규칙(`FORBIDDEN_ENV` 의 `MSYS*`)은 그대로 두고, P1-07 바로 다음의 작은 태스크가 보호 파일 `scripts/gate/selftest.sh` 의 i6 줄(92 행)만 고친다. 그 한 `ln -s` 명령에만 `MSYS=winsymlinks:native` 를 주고, 그래도 깨진 링크를 만들지 못하면 이유를 적고 i6 를 SKIP 한다. 사람은 이 선택으로 그 태스크에서만 보호 파일을 바꾸는 데 동의했다. 단계의 run 명령 안에 설정을 넣는 모양(`run: MSYS=… bash …`)은 점검기가 run 명령 안을 보지 않아 통과할 뿐이므로 쓰지 않는다. Windows 는 그 태스크를 push 한 뒤의 CI 실행까지 미검증이다(PLAT-1).

##### 보안

- 업무 DB 연결: 사용자가 준 문자열이 URL 구조나 드라이버 옵션이 되지 못한다. 결과, 예외, 로그에 비밀번호와 드라이버 메시지가 없다(통합 시험이 실행마다 새 비밀번호로 확인한다). 풀 연결의 쓰기는 서버가 거부한다. 거부·부정 시험은 닫힌 로컬 포트만 쓴다([TEST_PLAN.md](docs/TEST_PLAN.md)).

- 남은 것: 원시 JDBC URL 정책(P107-1), Oracle·MSSQL Provider(P107-2, P107-3), 쓰기 권한 경고(P107-4), socketTimeout 재설계(P107-5), pgjdbc `verify-ca`·`verify-full` 의 홈 파일(P107-6), `permitRedirect` 미시험(P107-7), 다른 서버 버전(P107-8), PostgreSQL 응답 없는 서버의 시간 차이(P107-9), 1044 의 모호함(P107-10), Ryuk 바인딩(P107-11), Windows CI(CI-1), Gradle 의존성 검증(CI-2, P1-12), PLAT-1.

테스트(macOS arm64 로컬의 게이트 실행, Java 17 toolchain, run D 의 최종 트리): runtime 단위 1093(adapter-crypto 77, adapter-dbprovider 20, adapter-metadata 135, adapter-web 249, app 422, application 35, domain 109, provider-mariadb 20, provider-postgresql 26), 통합 52, vitest 44, cargo test 79, 모두 통과, 건너뜀 0. build, test, lint, integration 게이트 모두 GATE PASS. CI(실행 45194878756, 2026-11-23): 1회차에서 `gates` 는 Maven Central 의 `429 Too Many Requests`(코드 문제가 아니다)로 `build.sh` 에서 실패했고 macOS 작업은 러너가 배정되지 않아 취소되었다. 실패한 작업만 다시 돌린 2회차에서 `gates (ubuntu-24.04)`(네 게이트, MariaDB·PostgreSQL 통합 시험 포함)와 `desktop (macos-15)` 가 성공했다. `desktop (windows-2025)` 는 두 회차 모두 selftest i6 에서 실패했다(P1-07a, CI-1).

#### MIT 라이선스 — 319c8ee (2026-11-23)

##### 추가

- 저장소 루트의 [LICENSE](LICENSE)(MIT, `Copyright (c) 2026 xgeekover`)와 README 의 「라이선스」 절. 사용자 결정(2026-11-23) 「MIT」에 따른 것이다. 코드와 테스트는 바뀌지 않았다.

#### P1-06 내장 SQLite Metadata 저장소 — 39c90e1 (2026-11-23)

사용자 결정(2026-11-23)에 따른 태스크다. 결정은 [ADR-026](docs/ADR/ADR-026-sqlite-embedded-metadata-store.md)(승인됨)에 있고, [ADR-009](docs/ADR/ADR-009-mariadb-metadata-db.md)(사용자 결정 D2), [ADR-011](docs/ADR/ADR-011-metadata-secrets-env-only.md), [ADR-017](docs/ADR/ADR-017-desktop-metadata-settings-from-env.md)을 대체한다. 명세 3절 「Metadata Database: MariaDB」와 다른 점은 [ARCHITECTURE.md](docs/ARCHITECTURE.md) 「설계와 다른 구현」 13, 사용자 문구와 항목별 대응은 [REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-2 에 있다. P1-05 리뷰의 후속 R1, R2, R3, R6, R8 도 함께 했다.

##### 추가

- runtime: `org.xerial:sqlite-jdbc` 3.53.4.0(Spring Boot 4.1.2 BOM 관리, 카탈로그 항목에 버전 없음, `adapter-metadata` 의 `runtimeOnly`). 클래스패스의 외부 모듈 추가는 이것 하나다. Flyway 모듈은 더하지 않았다(`flyway-core` 12.4.0 이 SQLite 를 지원한다). JAR 은 12,002,370 바이트, Apache-2.0(번들된 SQLite 는 public domain), 네이티브 20개(실행해 본 것은 Mac/aarch64 하나, [DATABASE_SUPPORT.md](docs/DATABASE_SUPPORT.md)).
- runtime: 새 패키지 `com.queryhub.adapter.metadata.store`(순수 Java, `org.sqlite` 참조 없음). 데이터 디렉터리 설정 검사(`?` 없는 절대 경로), 비공개 디렉터리·파일 규칙(만들면 0700/0600, 심볼릭 링크·종류·다른 소유자·그룹·기타 비트 거부, 저절로 고치지 않고 `chmod` 안내, Windows 는 확인하지 않음), 네트워크 파일 시스템 분류기, `queryhub.lock` 의 `FileChannel.tryLock`, 네이티브 디렉터리와 `org.sqlite.tmpdir`, `CREATE_NEW` 0600 DB 파일, SQLite 머리글 검사, `PRAGMA quick_check`, 부트스트랩 연결의 PRAGMA 검사, 네이티브 실패 분류기(`QUERYHUB_SQLITE_NATIVE_DIR`, `os.name`/`os.arch`, `noexec`·백신 안내).
- runtime: `MetadataStoreProperties`(`queryhub.data-dir` / `QUERYHUB_DATA_DIR` 필수, `queryhub.sqlite.native-dir` / `QUERYHUB_SQLITE_NATIVE_DIR` 선택). 환경변수, 외부 설정 파일(`spring.config.additional-location`), 명령행 어느 것으로든 받는다.
- runtime: `MetadataPoolCheck`(BeanPostProcessor). 주 DataSource 가 만들어진 직후, Flyway 를 포함해 누구도 풀을 쓰기 전에 `data-source-properties` 의 SQLite 설정 이름을 거부하고 최대 풀 크기만큼의 연결에서 PRAGMA 를 확인한다. 기동 검사는 Flyway 뒤에 다시 확인한다.
- runtime 시험: `StoreRulesTest`, `StoreBootstrapTest`, `SqliteAppSettingRepositoryTest`, `MetadataStorePropertiesTest`, 다시 쓴 `MetadataStartupFailureTest`·`MetadataFlywayConnectionTest`·통합 시험(아래 테스트 줄과 [TEST_PLAN.md](docs/TEST_PLAN.md)).
- desktop 셸: `runtime/data_dir.rs`(`<앱 로컬 데이터 디렉터리>/data` 준비, 절대 UTF-8 경로)와 `runtime/private_dir.rs`(마스터 키 디렉터리 규칙을 옮긴 공용 모듈. `master_key.rs` 의 동작과 시험은 그대로). 실패 종류 `data_dir_unavailable`(UI 의 `FailureKind` 도). 자식 환경 `QUERYHUB_DATA_DIR`.
- 문서: ADR-026, `docs/DEPLOYMENT.md` 「데이터 디렉터리」(외부 설정 파일, 네이티브 디렉터리, 로컬 디스크만, 런타임 하나)와 「백업·복구」, `docs/SECURITY.md` 「Metadata 저장소 파일」, `docs/DATABASE_SUPPORT.md` 의 Metadata 저장소, `docs/ERD.md` 의 SQLite DDL 과 파일 배치, ARCHITECTURE 「설계와 다른 구현」 13, [BACKLOG](docs/BACKLOG.md) P105-R3·R4·R5·R7, P106-1–P106-8.

##### 변경

- runtime: Flyway V1 `app_setting` 을 SQLite DDL 로 그 자리에서 다시 썼다(STRICT, `setting_key TEXT COLLATE BINARY` 1-100 자, UTC 고정 폭 TEXT 시각과 GLOB 검사, `pk_app_setting`). SQLite 저장소는 아직 어디에도 없었으므로 체크섬이 깨질 곳이 없다. `JdbcAppSettingRepository` 는 `ON CONFLICT … DO UPDATE` 로 쓰고 시각을 `uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'` 문자열로 바인딩한다. `MigrationScriptConventionTest` 는 STRICT 와 MariaDB 전용 문법 없음을 본다.
- runtime: `MetadataDatabaseAutoConfiguration` 이 `JdbcConnectionDetails` 빈을 만들 때 저장소를 검사하고 연다(DataSource·Flyway 빈보다 먼저, 포트를 열기 전). URL 은 `jdbc:sqlite:<data-dir>/queryhub.db?journal_mode=WAL&synchronous=FULL&foreign_keys=true&busy_timeout=5000&transaction_mode=IMMEDIATE`, 드라이버 `org.sqlite.JDBC`, 사용자·비밀번호 없음. 잠금은 컨텍스트가 닫힐 때 푼다. Flyway 고정([ADR-012](docs/ADR/ADR-012-flyway-connection-pin.md))은 그대로다. `application.yml`: `maximum-pool-size: 4`, SQLite 주석.
- runtime: ArchUnit R6 의 금지 드라이버 패키지에 `org.sqlite..` 를 더했고 `DriverLeakFixture` 는 `org.sqlite.JDBC` 를 참조한다.
- runtime 시험(P1-05 리뷰 R2): `BootJarIntegrationTest` 의 기동 줄 확인은 `using Java 17(\.[0-9][0-9.]*)? with ` 패턴으로 `using Java 17 with`(GA 빌드)와 `using Java 17.0.x with` 를 모두 받고, `Runtime.version().feature() == 17` 확인은 그대로다.
- 통합 시험: Testcontainers 와 MariaDB 를 쓰지 않는다. 컨텍스트마다 임시 데이터 디렉터리를 쓰고 실행 JAR 자식 프로세스로 새 저장소, 재시작 재사용, 네이티브 위치, 외부 설정 파일, 데이터 디렉터리 없음을 본다.
- desktop 셸: 사전 점검 순서가 java, JAR, 포트, 데이터 디렉터리, 마스터 키다. 자식이 받는 `QUERYHUB_*` 는 `QUERYHUB_DATA_DIR`, `QUERYHUB_ADMIN_TOKEN`, `QUERYHUB_MASTER_KEY`, `QUERYHUB_DESKTOP_PARENT_PID` 넷이다. 출력 가림 목록은 관리자 토큰과 마스터 키다. `java_too_old` 문구는 「JDK 17 이상의 java 경로」다(P1-05 리뷰 R8).
- 게이트: `scripts/gate/integration.sh` 는 머리 주석만 바꿨다. Docker 사전 점검은 다음 DB Provider 태스크를 위해 그대로 두었다. `junit-check.sh`, `cargo-test-check.sh`, `selftest.sh`, `lib.sh`, `Cargo.toml`, `Cargo.lock` 은 6ceef51 과 같다.
- `deploy/env.example`: 주석 줄만 둔다. `QUERYHUB_DATA_DIR`(주석 예시), 선택 `QUERYHUB_SQLITE_NATIVE_DIR`, 관리자 토큰과 마스터 키의 자리표시자, 저장소와 키를 함께 백업하라는 안내. `QUERYHUB_METADATA_DB_*` 줄은 없다.
- 문서: ADR-009·ADR-011·ADR-017 은 대체됨(ADR-026). ADR-012·ADR-013·ADR-016·ADR-018·ADR-020 에 P1-06 주. ADR-025 는 결과 줄을 시험한 것만 말하게 고쳤고(P1-05 리뷰 R1: JDK 를 내려받지 않는다, 의존성·Gradle 은 처음 한 번 네트워크나 미러가 필요하다, 닫힌 사내망에서는 시험하지 않았다, 캐시가 있으면 `--offline`), Windows 역슬래시 안내(R3)와 javac 17 lint 범위(R6)를 더했다. `docs/DEPLOYMENT.md` 준비물에도 R3 안내를 넣었다. REQUIREMENTS AR-0 D2·AR-2, ARCHITECTURE, ERD, DATABASE_SUPPORT, DEPLOYMENT, SECURITY, TEST_PLAN, BACKLOG, `README.md`. P1-05 를 아직 커밋하지 않은 것으로 적던 곳을 6ceef51 (2026-11-23) 로 바꿨다(`README.md`, `CHANGELOG.md`, `docs/REQUIREMENTS.md`, `docs/TEST_PLAN.md`, ADR-025, `docs/ADR/README.md`).

##### 삭제

- runtime: `QUERYHUB_METADATA_DB_*` 와 그 검사(`MetadataDatabaseProperties`, 시험 포함), ADR-011 의 Metadata 비밀번호·Hikari `password`·`jdbc-url`·`data-source-properties` 거부(프로세스에 보이는 출처 검사 `ProcessVisibleSources` 는 관리자 토큰과 마스터 키에 남는다), `flyway-mysql`, `mariadb-java-client`, `testcontainers-mariadb`(통합 시험 클래스패스에서 Testcontainers 와 그 의존성 전부), `MetadataMariaDb`, `MetadataSchemaIntegrationTest`. `ext['mariadb.version']` 과 카탈로그의 MariaDB·Testcontainers 별칭은 Provider 태스크를 위해 주석을 달아 남겼다(클래스패스에 아무것도 넣지 않는다).
- desktop 셸: `MetadataSettings`, Metadata 변수 상수, `metadata_settings_from_env`, `settings_missing_failure`, 실패 종류 `metadata_settings_missing`.
- `deploy/compose.dev.yml`(개발용 MariaDB).

##### 보안

- 저장소 파일은 unix 에서 런타임 사용자 전용(디렉터리 0700, 파일 0600)이고, 런타임이 DB 파일을 먼저 0600 으로 만들므로 SQLite 가 umask 기본값으로 만들지 않는다. 심볼릭 링크와 느슨한 권한은 거부하고 고치지 않는다. Windows 는 확인하지 않는다(PLAT-1).
- 네이티브 라이브러리는 공용 `java.io.tmpdir` 대신 런타임 사용자의 0700 디렉터리에 푼다.
- 거부 메시지와 실행 JAR 자식 프로세스의 출력에 관리자 토큰과 마스터 키가 없다(통합 시험). P1-03 의 관리자 토큰 층과 P1-04 의 마스터 키 규칙은 그대로이고 그 시험은 단언을 바꾸지 않았다.
- 리뷰 1회차 후속(2회차): 거부한 저장소를 바꾸지 않는다(R1). 내용 검사(`quick_check`)를 읽기 전용 연결(sqlite-jdbc 연결 속성 `open_mode=1`, `org.sqlite` 참조 없음)로 해서, 살아 있는 WAL 이 있는 손상 저장소를 거부할 때 SQLite 가 WAL 을 DB 파일로 옮기고 `-wal`·`-shm` 을 지우던 것을 막았다(리뷰어가 1회차 JAR 로 재현). DB 파일이 없거나 비었는데 데이터가 든 `-wal`·`-journal` 이 있으면 연결 전에 거부하고(SQLite 는 빈 DB 옆의 WAL 을 읽기 전용 연결에서도 지운다), 되돌리지 않은 롤백 저널은 재생하지 않고 거부한다. `-shm` 은 데이터 없는 색인이라 SQLite 가 만들거나 고쳐 쓴다(0600).
- 리뷰 1회차 후속: 같은 JVM 의 두 번째 열기는 `queryhub.lock` 을 열기 전에 거부한다(R2, JVM 전체 표, 열쇠는 장치와 inode). 1회차는 두 번째 채널을 열었다 닫아 첫 런타임의 OS 잠금을 조용히 풀었다. 풀 연결마다 `PRAGMA database_list` 로 연 파일이 검사한 `queryhub.db` 인지 본다(R3). 데이터·네이티브 디렉터리가 Windows UNC 경로이면 아무것도 만들기 전에 거부한다(R4, 매핑한 드라이브 문자는 여전히 못 잡는다). sqlite-jdbc 의 네이티브 찾는 순서를 알려진 빈 곳에 적었다(R6, P106-9).
- 남은 것: 네트워크 파일 시스템 감지는 최선 노력(P106-4), 내장 백업 없음(P106-2), Mac/aarch64 밖의 네이티브·`noexec`·백신 미검증(P106-3, PLAT-1), 저장소 백업에는 암호화한 비밀번호가 들어가므로 키와 같은 비밀 값으로 다룬다([docs/SECURITY.md](docs/SECURITY.md)).

테스트(macOS arm64 로컬의 게이트 실행, Java 17.0.19, 리뷰 1회차 후속의 최종 트리): runtime 단위 894(adapter-crypto 77, adapter-metadata 113, adapter-web 249, app 412, application 32, domain 11), 통합 33, vitest 44, cargo test 79, 모두 통과, 건너뜀 0. `selftest.sh` 는 279 시나리오다. 통합 게이트는 Docker 사전 점검만 Docker 를 쓴다. 수동 확인(AC33, Queen, macOS arm64): 환경변수와 MariaDB·Docker 없이 desktop 앱을 두 번 시작해 `data/` 0700, `queryhub.db` 0600, 같은 inode 재사용, running·health UP 을 확인했다. CI 의 수는 없다(미실행). Windows·Linux 는 미검증이다(PLAT-1).

#### P1-05 Java 17 — 6ceef51 (2026-11-23)

사용자 요청(2026-11-23)에 따른 태스크다. 결정은 [ADR-025](docs/ADR/ADR-025-java-17-baseline.md)(승인됨)에 있다. Spring Boot 4.1.2 는 그대로이고, [ADR-010](docs/ADR/ADR-010-spring-boot-4-java-21.md)(사용자 결정 D1)의 Java 21 부분을 대체한다. 설계 §0·§2 와 다른 점은 [ARCHITECTURE.md](docs/ARCHITECTURE.md) 「설계와 다른 구현」 12, 사용자 문구와 항목별 대응은 [REQUIREMENTS.md](docs/REQUIREMENTS.md) AR-2 에 있다.

##### 추가

- runtime: `JavaBaselineTest`(단위). 단위 테스트 JVM 이 Java 17 이고 domain, application, adapter-web, adapter-metadata, adapter-crypto, app 의 main 클래스가 클래스 파일 주 버전 61 인지 확인한다. 기대값은 일부러 17/61 로 고정했다.
- runtime: `BootJarClassVersionIntegrationTest`(통합, Docker 불필요). 실행 JAR 의 Boot 로더, `BOOT-INF/classes`, `BOOT-INF/lib/*.jar` 안의 모든 클래스가 주 버전 61 이하이고(멀티 릴리스 JAR 의 `META-INF/versions/18+` 만 뺀다) `com/queryhub` 클래스는 정확히 61 인지 확인한다. 어긋나면 JAR 과 항목을 모두 적는다. 검사기 자체의 음성 시험도 있다.
- desktop 셸: `java::is_supported`(순수 함수)와 플랫폼과 무관한 경계 시험(16 거부, 17·21 허용, `MIN_MAJOR == 17`, `parse_major("16.0.2") == Some(16)`). 감독 시험: 가짜 java 17.0.19 가 버전 확인을 통과하고 런타임을 띄운다.
- 문서: ADR-025, REQUIREMENTS AR-2 와 AR-0 D1·D2 의 주, ARCHITECTURE 「설계와 다른 구현」 12, [BACKLOG](docs/BACKLOG.md) P104-R1–P104-R7(P1-04 리뷰 1회차 지적. R7 은 사용자 문구 「키ID 방식은 나중에 도입」).

##### 변경

- runtime: Java toolchain 을 `JavaLanguageVersion.of(21)` 에서 `JavaLanguageVersion.of(17)` 로 바꿨다. 컴파일(`-Xlint:all -Werror -parameters` 그대로), 단위·통합 테스트, 통합 테스트가 띄우는 실행 JAR 이 JDK 17 에서 돈다.
- runtime: `runtime/settings.gradle` 에서 foojay resolver 플러그인을 뺐고 `runtime/gradle.properties` 에 `org.gradle.java.installations.auto-download=false` 를 더했다. JDK 를 내려받지 않고 로컬에 설치된 JDK 17 을 자동 감지로 찾는다. JDK 17 이 없으면 Gradle 의 toolchain 오류로 실패한다(실제 메시지는 [DEPLOYMENT.md](docs/DEPLOYMENT.md) 준비물).
- runtime 시험: `MetadataStartupFailureTest` 의 `Thread.join(Duration)`(Java 19)을 `Thread.join(long)` 으로 바꿨다(같은 5 초). `BootJarIntegrationTest` 는 통합 테스트 JVM 이 17 이고 실행 JAR 의 기동 줄에 `using Java 17.` 이 있는지도 확인한다. 주석의 Java 21 을 17 로 고쳤다(`ParentProcessWatch` 의 javadoc 포함, 동작 변경 없음).
- desktop 셸: `MIN_MAJOR` 21 → 17. 16 이하는 `java_too_old` 다. `launch.rs` 의 안내 문구 두 곳은 숫자를 `MIN_MAJOR` 에서 가져온다. 감독 시험 (9) 는 가짜 java 16.0.2 가 `java_too_old` 이고 메시지가 16.0.2, java 경로, `QUERYHUB_DESKTOP_JAVA`, 17 을 말하는지 본다(예전에는 17.0.2 를 거부했다).
- CI: `.github/workflows/ci.yml` 의 `setup-java` 단계 이름과 `java-version` 을 17 로 바꿨다. 정의됨·미실행 그대로다(CI-1).
- 문서: `README.md`, `docs/DEPLOYMENT.md`(준비물, desktop 준비물, `QUERYHUB_DESKTOP_JAVA` 예시), `docs/ARCHITECTURE.md`, `docs/TEST_PLAN.md`, ADR-001, ADR-010(상태 줄과 결과 줄의 주), ADR-020, `docs/ADR/README.md`. P1-04 를 아직 커밋하지 않은 것으로 적던 곳을 037385b (2026-11-23) 로 바꿨다(`README.md`, `CHANGELOG.md`, `docs/DEPLOYMENT.md`, `docs/SECURITY.md`, `docs/TEST_PLAN.md`, ADR-006, ADR-023, ADR-024, `docs/ADR/README.md`). `README.md` 의 「지금은 인증이 없다」를 P1-03 의 관리자 토큰에 맞게 고쳤다.

테스트(macOS 로컬의 게이트 실행, Java 17.0.19): runtime 단위 871, 통합 28, vitest 43, cargo test 71, 모두 통과, 건너뜀 0. `selftest.sh` 는 279 시나리오다. Java 21 이상에서는 이 변경 뒤에 다시 돌리지 않았다. CI 의 수는 없다(미실행). Windows·Linux 는 미검증이다(PLAT-1).

#### P1-04 마스터 키와 SecretCipher — 037385b (2026-11-23)

Phase 1 범위의 둘째 태스크다. 결정은 [ADR-023](docs/ADR/ADR-023-master-key-delivery.md)(제안. 키체인을 쓰지 않는다는 것은 2026-11-23 사용자 결정)과 [ADR-024](docs/ADR/ADR-024-secret-cipher-format-and-rotation.md)(제안)에 있다. 설계 §1.2·§7 과 다른 점은 [ARCHITECTURE.md](docs/ARCHITECTURE.md) 「설계와 다른 구현」 11 이다.

##### 추가

- runtime: 포트 `SecretCipher`, `SecretContext`, `SecretCipherException`(`com.queryhub.application.secret`)과 JDK 만 쓰는 새 모듈 `runtime/adapter-crypto`(`MasterKey`, `StoredSecretFormat`, `AesGcmSecretCipher`). AES-256-GCM, 96 비트 nonce, 128 비트 태그, 저장 형식 `qh1.<kid>.<base64url>`, AAD 는 헤더와 문맥(purpose, recordId)이다. 알려진 답 시험이 형식을 고정한다. 여러 키 복호화, `needsReencryption`, `reencrypt` 를 구현했다.
- runtime: `MasterKeySource` 와 `SecretCipherConfiguration`(`@Lazy(false)`). `QUERYHUB_MASTER_KEY` 와 `QUERYHUB_MASTER_KEY_FILE` 중 하나를 16진수 64 자로 받는다. 키가 없거나, 둘 다 있거나, 파일이나 형식이 틀리거나, 약한 키이거나, 관리자 토큰과 같거나, 명령행·`-D`·그 두 곳의 `spring.application.json` 에서 오면 두 프로파일 모두 포트를 열기 전에 기동을 거부한다. 기동 로그에는 kid 만 남긴다.
- runtime: ArchUnit R10(`javax.crypto..` 는 `adapter.crypto..` 만)과 자체 검증 픽스처.
- desktop 셸: `runtime/master_key.rs`. 첫 실행에 앱 로컬 데이터 디렉터리의 `secrets/master.key` 를 `create_new` 로 만들고(unix 0700/0600, `sync_all` 뒤 다시 읽어 비교한다) 시작마다 다시 읽는다. 있는 파일은 덮어쓰지 않는다. 심볼릭 링크, 일반 파일이 아닌 것, 4096 바이트 초과, 형식 오류, 약한 키, unix 의 다른 소유자와 그룹·기타 권한 비트는 거부하고 `chmod`·`chown` 명령을 안내한다. 새 크레이트는 없다(`std`, `getrandom`, unix 의 `libc`).
- desktop 셸: `SupervisorConfig.master_key_path`(운영 경로는 `lib.rs` 만 계산한다), 사전 점검의 마지막 단계, 자식 환경 `QUERYHUB_MASTER_KEY`, 출력 가림, 실패 종류 `master_key_unavailable`(UI 의 `FailureKind` 도).
- 문서: ADR-023, ADR-024, `docs/SECURITY.md` 「마스터 키」, `docs/DEPLOYMENT.md` 「마스터 키」, `docs/ARCHITECTURE.md` 「설계와 다른 구현」 11, `deploy/env.example` 의 주석 자리표시자 줄, [BACKLOG](docs/BACKLOG.md) P104-1–P104-8.

##### 변경

- `StartupFailureHalt` 의 stderr 알림이 ASCII 표식 `QUERYHUB_STARTUP_HALT exit=1 after=15s` 로 시작한다(P1-03 리뷰 C4-R1). LANG=C 에서도 읽힌다. 중단 동작은 그대로다.
- 컨텍스트를 띄우는 runtime 시험과 통합 시험은 시험용 키(NOT A SECRET)를 인라인 속성, 기본 속성, 자식 환경으로 준다(`-D` 는 쓰지 않는다).
- 문서: ADR-006, ADR-013, `docs/ADR/README.md`, `docs/TEST_PLAN.md`, `README.md`. P1-03 을 아직 커밋하지 않은 것으로 적던 곳을 2698115 (2026-11-22) 로 바꿨다(`README.md`, `CHANGELOG.md`, `docs/API_SPECIFICATION.md`, `docs/BACKLOG.md`, `docs/DEPLOYMENT.md`, `docs/SECURITY.md`, `docs/TEST_PLAN.md`, ADR-021, ADR-022, `docs/ADR/README.md`).

##### 보안

- 키는 argv, 로그, 오류 응답, 예외 메시지, `toString`·Debug, actuator 출력, 상태 JSON, WebView 에 나오지 않는다(누출 시험과 cargo 시험).
- 남은 것: desktop 의 키는 파일 권한만 지킨다(같은 사용자의 프로세스, 관리자·root, 백업과 복사본이 읽을 수 있다. P104-2). 이전 키 입력과 재암호화(P104-4), desktop 의 키 교체(P104-5), Windows 의 DACL 과 Windows·Linux 확인(P104-7, PLAT-1).

테스트(macOS 로컬의 게이트 실행): runtime 단위 868, 통합 26, vitest 43, cargo test 68, 모두 통과, 건너뜀 0. `selftest.sh` 는 279 시나리오다. 수동 확인(AC28)은 Queen 이 한다([docs/TEST_PLAN.md](docs/TEST_PLAN.md)).

#### P1-03 관리자 토큰 — 2698115 (2026-11-22)

Phase 1 범위의 첫 태스크다. 결정은 [ADR-021](docs/ADR/ADR-021-admin-token-bearer.md)(승인됨)과 [ADR-022](docs/ADR/ADR-022-admin-token-implementation.md)(제안)에 있다. [BACKLOG](docs/BACKLOG.md) P0A-I1 과 P0C-C2-2 를 닫는다.

##### 추가

- runtime: Spring Security(`spring-boot-starter-security`, BOM 관리)의 관리 보안 체인 하나(`com.queryhub.adapter.web.admin.security`). `/admin/**`(대소문자 무관)와 health 세 경로 밖의 `/actuator/**` 는 `Authorization: Bearer <토큰>` 을 요구한다. 비교는 SHA-256 다이제스트의 `MessageDigest.isEqual` 이고 ArchUnit R9 가 지킨다. 토큰 실패는 401 `UNAUTHORIZED`(`WWW-Authenticate: Bearer`), 네트워크 검사 실패는 403 `FORBIDDEN` 이고 둘 다 공통 오류 형식과 `X-Request-Id` 를 쓴다.
- runtime: 토큰 출처 `QUERYHUB_ADMIN_TOKEN` 또는 `QUERYHUB_ADMIN_TOKEN_FILE`(4 KiB 이하, 끝의 LF·CRLF 하나를 지운다). 32-512 자 RFC 6750 b64token. 없거나, 둘 다 있거나, 파일·형식이 틀리거나, 명령행·`-D`·그 두 곳의 `spring.application.json` 에서 오면 포트를 열기 전에 기동을 거부한다. ADR-011 의 프로세스 출처 검사는 공용 `ProcessVisibleSources` 로 옮겼다(Metadata DB 메시지는 그대로).
- runtime: desktop 의 관리 요청은 소켓 원격 주소가 루프백일 때만 받는다(`queryhub.admin.allow-remote`, server 는 true). allow-remote=false 이면 소켓 원격 주소를 바꾸는 설정을 기동에서 거부한다: `server.forward-headers-strategy` 가 none 이 아닌 값, 값이 있는 `server.tomcat.remoteip.*` 속성(접두사 전체), 만들어진 Tomcat 파이프라인의 RemoteIpValve 나 허용 목록 밖의 valve(`TomcatRemoteAddressGuard`, 포트를 열기 전의 `SmartLifecycle`). 그래서 이 조건에서 `X-Forwarded-For`·`Forwarded` 는 루프백 판정에 쓰이지 않는다(리뷰 1회차 R1 이 1회차 JAR 에서 `remote-ip-header`·`protocol-header` 만으로 판정이 바뀌는 것을 재현했다). Host 허용 목록(desktop 은 늘, server 는 `queryhub.admin.allowed-hosts` 를 설정할 때만).
- runtime: 두 프로파일 모두 `management.endpoints.web.base-path` 가 `/actuator` 가 아니거나, `management.server.port` 로 actuator 를 다른 포트에 열거나, `spring.mvc.servlet.path` 가 `/` 가 아니면 기동을 거부한다. 관리 체인은 그 경로와 포트를 보호하지 않는다(리뷰 1회차 R4. 2회차에 1회차 JAR 이 `spring.mvc.servlet.path=/qh` 에서 `/qh/admin/api/v1/runtime` 을 토큰 없이 200 으로 답하는 것을 확인했다).
- runtime (리뷰 2회차 후속): 관리 체인을 끄거나 핸들러를 체인 밖으로 옮기는 설정을 세 겹으로 막는다. 두 프로파일 모두 `spring.security.filter.dispatcher-types` 가 Boot 기본 다섯 가지를 다 갖지 않을 때, `management.endpoints.web.path-mapping.*` 에 값이 있을 때, health 추가 경로(`management.endpoint.health.probes.add-additional-paths=true`, `management.endpoint.health.group.*.additional-path`)가 있을 때, `server.tomcat.accesslog.pattern` 에 `Authorization` 이 들어가거나 `spring.mvc.log-request-details=true` 일 때 기동을 거부한다. 포트를 열기 전에 Spring Security 필터의 Tomcat 매핑(`/*`, dispatcher 다섯 가지, 앞의 필터는 허용 목록)을 검사한다(`TomcatSecurityFilterGuard`). 포트를 연 직후 readiness 전에 토큰 없는 요청으로 자기 점검을 하고, 관리 경로가 체인의 401·403 이 아니거나 열린 health 경로가 health 문서·404 가 아니면 멈춘다(`AdminChainSelfProbe`). 내장 TLS(`server.ssl.*`)는 점검할 수 없어 기동을 거부한다.
- desktop 셸: `runtime/token.rs` 의 `AdminToken`. 셸 프로세스마다 한 번 `getrandom`(0.3.4, Cargo.lock 에 이미 있던 버전을 직접 의존으로 더했다. 잠금 파일은 의존 한 줄만 바뀌었다)으로 32 바이트를 받아 소문자 16진수 64 자로 만든다. Debug·Display 는 값을 보이지 않고, 만들지 못하면 setup 이 실패한다. 자식 환경에 `QUERYHUB_ADMIN_TOKEN` 을 더하고(인자에는 넣지 않는다), Tauri 커맨드 `admin_token` 과 권한 `allow-admin-token`(main 창, 로컬 출처)을 더했다.
- UI: `shell.ts` 의 `adminToken()`, `useAdminToken` 훅(한 번, 메모리에만). `fetchRuntimeInfo(baseUrl, token, timeout)` 는 `Authorization: Bearer <토큰>` 헤더 하나만 더하고(`credentials: "omit"` 을 명시한다) 토큰이 없으면 요청하지 않는다. 401 과 403 은 서로 다른 고정 한국어 문장이다.
- 문서: ADR-021, ADR-022, `docs/SECURITY.md` 「관리자 토큰」, `docs/API_SPECIFICATION.md` 「관리자 토큰 인증」, `docs/DEPLOYMENT.md` 「관리자 토큰」, `deploy/env.example` 의 주석 자리표시자 줄(값 없음).

##### 변경

- CORS 는 `WebMvcConfigurer` 매핑 대신 관리 체인의 `CorsConfigurationSource` 다. 허용 요청 헤더는 `Authorization` 하나이고, 사전 요청은 토큰 없이 답하며 요청한 헤더가 모두 허용될 때만 통과한다. 허용 출처의 401 에도 `Access-Control-Allow-Origin` 이 한 번 붙는다([ADR-015](docs/ADR/ADR-015-desktop-fixed-port-and-cors.md)). 거부된 CORS 요청은 여전히 Spring 의 403 본문이다.
- StrictHttpFirewall 이 `;`, `//`, `/./` 같은 경로를 400 `INVALID_REQUEST` 로 거부한다. 관리 체인 경로의 퍼센트 인코딩은 모두 400 이다(`AdminPathFirewall`). 일부 깨진 요청 대상(`/admin%2Fapi/v1/runtime`, `/admin/api/v1/runtime%00`, 절대 형식 등)과 깨진 Host(대괄호 없는 IPv6, zone id, userinfo, 숫자가 아닌 포트, Host 둘, HTTP/1.1 의 Host 없음)는 Tomcat 이 애플리케이션보다 먼저 평문 400 으로 거부한다(공통 오류 형식과 `X-Request-Id` 없음, BACKLOG P103-4).
- `/actuator` 탐색(`management.endpoints.web.discovery.enabled: false`)과 health 의 하위 경로는 더는 제공하지 않는다(토큰이 있으면 404 `NOT_FOUND`, 없으면 401).
- desktop 셸의 출력 가림은 비밀 값 목록(Metadata DB 비밀번호와 관리자 토큰)을 가린다(`output.rs` 의 `mask_secrets`).
- desktop 셸의 감독 시험 `free_port()` 는 OS 임시 포트 범위 밖(20000-31999)에서 테스트마다 다른 포트를 고른다. 놓은 임시 포트를 다른 테스트 스레드의 나가는 연결이 로컬 포트로 받아 `port_in_use` 로 실패하던 경쟁(P1-02 리뷰 R4, P1-03 실행 중 한 번 관찰)을 없애려는 것이다.
- `README.md`, `docs/ARCHITECTURE.md`, `docs/TEST_PLAN.md`, `docs/BACKLOG.md`, ADR-013, ADR-015, ADR-019, `docs/ADR/README.md`. P1-02 의 커밋 표시를 9fc70db (2026-11-22) 로 채웠다. 게이트 스크립트는 바꾸지 않았다.

##### 보안

- 리뷰 3회차 후속(4회차): 관리 체인 자기 점검이 실패하면 이유(경로와 상태)를 먼저 ERROR 로그에 남기고, 컨텍스트 정리가 멈춰도(메타데이터 DB 가 멈춘 경우) 15 초 뒤 종료 코드 1 로 끝난다. health 경로가 5 초 안에 답하지 않으면 시간 초과로 따로 말한다. 응답 본문은 JSON 으로 읽어 `spring.jackson.serialization.indent-output=true` 에서도 기동한다. 내장 TLS(`server.ssl.*`)는 포트를 열기 전에 거부한다(사용자 결정 2026-11-22 「받아들임 (권장)」, TLS 는 앞단 리버스 프록시에서 끝낸다, 런타임 자체 HTTPS 는 P103-7). 필터 매핑 검사는 보안 필터가 DelegatingFilterProxy 인지도 보고, 점검 소켓은 프록시를 거치지 않는다. [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md)에 「기동 거부 설정」을 더했다.
- 남은 것: 바인딩 가드(P103-1), WebView 탐색 경화(P103-2), desktop 의 allow-remote 설정(P103-3), 컨테이너의 평문 400(P103-4), 비동기 관리 핸들러의 재디스패치 시험(P103-5). 토큰은 런타임 자식의 환경에 있으므로 같은 사용자의 프로세스가 읽을 수 있다(설계 §1.2 와 ADR-011 이 받아들인 경로). Windows·Linux 의 셸은 미검증이다(PLAT-1). CI 는 정의됨·미실행이다(CI-1).

테스트(macOS 로컬의 게이트 실행): runtime 단위 703, 통합 24, vitest 42, cargo test 50, 모두 통과, 건너뜀 0. `selftest.sh` 는 279 시나리오다. 수동 확인(AC16)의 GUI 부분은 사람이 한다([docs/TEST_PLAN.md](docs/TEST_PLAN.md)).

#### P1-02 P1-01 리뷰 5회차 후속과 포트 확인 — 9fc70db (2026-11-22)

##### 추가

- `workflow-check.sh` 의 새 코드 `FORBIDDEN_ENV`(P1-01 리뷰 5회차 C5-R1): 워크플로·job·단계 `env:` 바로 아래 변수 이름(대소문자 무시) 가운데 bash 로 시작하는 이름(`BASH_ENV`, `BASHOPTS`, `BASH_FUNC_*` 등), `LD_`·`DYLD_`·`GITHUB_`·`RUNNER_`·`ACTIONS_`·`MSYS` 로 시작하는 이름, `ENV`, `SHELLOPTS`, `POSIXLY_CORRECT`, `PS4`, `IFS`, `CDPATH`, `GLOBIGNORE`, `EXECIGNORE`, `PATH`, `PATHEXT`, `COMSPEC` 를 거부한다. 같은 세 자리의 한 줄 `env:` 값(`env: ${{ fromJSON(...) }}`)도 거부한다. `env:` 는 `이름: 값` 줄의 블록 매핑으로만 쓴다.
- `selftest.sh` 의 새 시나리오 52개 (w149)-(w200): `FORBIDDEN_ENV` 거부 28개, `FORBIDDEN_EXPR` 거부 16개, `UNSUPPORTED_SYNTAX` 거부 5개, 받는 픽스처 3개(w173, w190, w200). 99040c0 의 점검기는 새 거부 픽스처 49개를 모두 받는다(exit 0). `PATHEXT`·`COMSPEC` 과 첫 내용 줄 앞 빈 줄의 탭 규칙을 더하기 전의 점검기는 (w193)-(w199) 7개를 받는다.
- `launch.rs` 의 단위 테스트 6건(P101-T1, P0C-C2-1): 연결을 시간 초과로 바꿔 끼워도 0.0.0.0 리스너(a), [::] 리스너(b), 127.0.0.1 리스너(c)가 있는 포트는 사용 중이고, 빈 포트는 시간 초과와 거부 모두에서 비어 있으며(d), 자기 연결은 비어 있고 다른 소켓과의 연결은 사용 중이고(e), 서버 쪽 TIME_WAIT 만 남은 포트는 비어 있다(f). (a), (b), (f) 는 `#[cfg(not(windows))]` 다.

##### 변경

- `workflow-check.sh` 의 `FORBIDDEN_EXPR`(C5-R2): 원래의 세 부분 문자열 검사(`secrets.`, `github.event.`, `github.head_ref`)는 그대로 두고, 식별자 `secrets`(`secrets['X']`, `toJSON(secrets)`, job 의 `secrets: inherit`)를 주석을 포함한 어디서나 거부한다. 표현식 범위(줄의 첫 `${{` 부터 줄 끝까지. 블록 스칼라에서는 `${{` 가 든 내용 줄 다음의 같은 블록 내용 줄 전체) 안의 식별자 `github` 는 바로 뒤에 `.` 과 허용 속성(`ref`, `ref_name`, `ref_type`, `sha`, `repository`, `repository_owner`, `run_id`, `run_number`, `run_attempt`, `workflow`, `job`, `event_name`, `server_url`, `api_url`)이 와야 한다. 그래서 `github['event']`, `github . event`, `toJSON(github)`, `github.*`, `format('{0}', github)`, `github.token`, `github.actor` 를 거부한다. 범위 밖의 GitHub, `https://github.com`, `$GITHUB_OUTPUT`, `.github/` 경로는 받는다.
- `launch::port_is_free`(P101-T1): 127.0.0.1 바인딩(그대로) 다음에, macOS 에서만 0.0.0.0 과 [::] 에 SO_REUSEADDR 를 켠 libc 소켓을 바인딩만 하고(listen 하지 않는다) 닫으며 EADDRINUSE 면 사용 중으로 본다. 그 다음의 300 ms 연결 시험은 그대로이고 연결 실패(시간 초과 포함)는 비어 있다. Linux 는 2 단계를 두지 않았고 Windows 는 자기 연결 예외만 바뀌었다(둘 다 미검증, CI-1, PLAT-1).
- 문서: P1-01 을 아직 커밋하지 않은 것으로 적던 곳을 99040c0 (2026-11-21) 로 바꿨다(`CHANGELOG.md`, `README.md`, `docs/BACKLOG.md`, `docs/TEST_PLAN.md`, ADR-019). ADR-019 의 P1-01 항목에 리뷰 3회차의 규칙(`KEY_NOT_LOWERCASE`, 대소문자를 가리지 않는 `FORBIDDEN_TRIGGER`·`FORBIDDEN_EXPR`·`LATEST_RUNNER`, 빈 줄·주석 줄의 탭)을 더했다(C5-R3). `docs/BACKLOG.md` 에서 P101-T1 과 P0C-C2-1 을 닫았다. `docs/SECURITY.md`, `docs/TEST_PLAN.md`, ADR-019, ADR-020 에 새 규칙과 남은 한계를 적었다.

##### 수정

- macOS 에서 다른 프로세스의 0.0.0.0·[::] 리스너를 찾는 것이 루프백 연결 시간에 기댔다(P101-T1). 이제 바인딩만 하는 시험이 연결 시간과 상관없이 찾는다. 그 시험을 false 로 바꾼 임시 사본에서 (a), (b) 가 실패하는 것을 확인했다(macOS 로컬). 원래 실패의 원인(부하 아래의 연결 시간 초과)은 여전히 추정이다.
- 포트 확인의 연결 시험이 TCP 자기 연결(로컬 주소와 상대 주소가 같다)을 사용 중으로 읽을 수 있었다(P0C-C2-1). 이제 자기 연결은 비어 있다로 본다.
- `workflow-check.sh` 는 블록 스칼라 안의 공백·탭만 있는 줄에서 내용 열보다 앞의 탭을 받았다(C5-R4). 이제 `UNSUPPORTED_SYNTAX` 다. 첫 내용 줄 앞의 빈 줄(내용 열을 아직 모른다)에 있는 탭은 열과 상관없이 거부한다(libyaml 0.2.1 이 거부하는 것을 Ruby Psych 로 확인했다).

##### 보안

- bash 는 `BASH_ENV` 를 명령 치환까지 펼쳐 스크립트보다 먼저 읽으므로, 워크플로 `env:` 의 `BASH_ENV: $(...)` 한 줄이 게이트 네 단계를 실행하지 않고 exit 0 으로 끝낼 수 있었다(리뷰어가 로컬 bash 로 재현). `FORBIDDEN_ENV` 는 이런 셸·로더·러너 시작 변수, `PATH`(`run: bash scripts/gate/...` 의 bash 를 고른다), Windows 러너(windows-2025)의 명령 찾기를 바꾸는 `PATHEXT`·`COMSPEC`, 이름을 만들어 내는 한 줄 `env:` 를 거부한다.
- 남은 한계: `FORBIDDEN_ENV` 밖의 env 이름(`HOME`, `TMPDIR`, `LANG`·`LC_*`, `JAVA_TOOL_OPTIONS`·`NODE_OPTIONS`·`GRADLE_OPTS`·`RUSTC_WRAPPER` 같은 도구 옵션 변수)으로 도구를 바꿔치기하는 것과 `container:`·`services:` 의 env 는 확인하지 않는다. 앞 단계가 `$GITHUB_ENV`·`$GITHUB_PATH`·`$GITHUB_OUTPUT` 에 써서 뒤 단계를 바꾸는 것도 잡지 못한다. 표현식은 `secrets` 와 `github` 문맥만 본다: `inputs`, `vars`, `needs`, `steps`, `matrix`, `env`, `job`, `runner`, `strategy` 문맥의 값은 보지 않는다. GitHub 이 색인·공백 표현식, 한 줄 `env:`, `GITHUB_*` 같은 예약 이름을 어떻게 다루는지는 확인하지 않았다(CI-1. 새 규칙은 거부만 더한다). 한계는 [docs/SECURITY.md](docs/SECURITY.md)와 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「lint 의 저장소 단계」에 있다.

테스트 (macOS 로컬의 게이트 실행): runtime 단위 300, vitest 30, cargo test 38, 통합 23. 모두 통과, 건너뜀 0. selftest 279 시나리오(P1-01 의 227, 새로 52), SKIP 0. cargo test 의 새 테스트 6건은 macOS 에서 돌았고, Linux 와 Windows 에서는 실행하지 않았다(Windows 에서는 (a), (b), (f) 가 컴파일되지 않는다). 점검기의 awk 는 macOS `/usr/bin/awk` 에서만 돌렸다(mawk, gawk 는 CI-1 전까지 미검증). CI 는 실행되지 않았다(CI-1).

#### P1-01 P0-D 리뷰 후속: 점검기의 실패 닫힘 — 99040c0 (2026-11-21)

##### 추가

- `workflow-check.sh` 의 새 코드(P0D-R1, P0D-R3, P0D-R4): `UNSUPPORTED_SYNTAX`(블록 스칼라 내용 밖의 줄에서 따옴표로 감싼 키, 흐름 매핑, 평범한 값만 담지 않은 흐름 시퀀스, 앵커·별칭·병합 키, 태그, 문서 표시·지시자, `key :`, 명시적 키, 들여쓰기 숫자가 붙은 블록 머리, 줄을 넘기는 따옴표 문자열, 큰따옴표 안의 `\` 이스케이프, 들여쓰기의 탭. 블록 내용과 주석을 포함한 모든 줄에서 LF 가 아닌 줄바꿈 문자 CR·U+0085·U+2028·U+2029, 탭이 아닌 제어 문자, NUL), `CONTINUE_ON_ERROR`, `IF_CONDITION`, `SHELL_NOT_BASH`, `RUN_KEY`(단계 밖의 `run:` 과 한 단계의 둘째 `run:`), `RUN_EXPR`(단계의 run 값 안의 `${{`).
- P1-01 리뷰 2회차(C2-R1-R3)와 YAML 문법 전수 점검: `UNSUPPORTED_SYNTAX` 는 블록 스칼라 내용 밖의 줄을 허용 목록(`키:`, `키: 값`, `- 키:`, `- 키: 값`, `- 값`, `-`)과 들여쓰기 구조로 보고, 여러 줄에 걸친 평범한 스칼라(값이 있는 키나 `- 값` 다음의 더 깊은 줄), 맞지 않는 들여쓰기, 키가 없는 줄, 탭, `- - x`, 평범한 값을 시작할 수 없는 문자, 평범한 값 안의 `: `, 닫는 따옴표 뒤의 글자, BOM, 블록 스칼라 내용 열보다 덜 들여 쓴 줄을 거부한다. 새 코드 `DUPLICATE_KEY` 는 같은 매핑의 같은 키(대소문자 무시)를 거부한다.
- P1-01 리뷰 3회차(C3-R1, C3-R3): 새 코드 `KEY_NOT_LOWERCASE` 는 대문자가 든 키(`If:`, `Continue-On-Error:`, `Shell:`, `Uses:`, `Run:`, `Permissions:` 등)를 거부한다. 규칙이 키를 이름으로 찾으므로 대소문자만 다른 키가 규칙을 피했다. 예외는 워크플로·job·단계 `env:` 바로 아래의 변수 이름이다. `FORBIDDEN_TRIGGER`, `FORBIDDEN_EXPR`, `LATEST_RUNNER` 는 대소문자를 가리지 않고 찾는다. `UNSUPPORTED_SYNTAX` 는 블록 스칼라 내용 밖의 빈 줄과 주석 줄의 들여쓰기 자리의 탭도 거부한다.
- `selftest.sh` 의 새 시나리오 134개: docs-check (d13)-(d15), workflow-check (w18)-(w148). (w48)-(w64) 는 P1-01 리뷰 1회차(R1, R2, R4), (w65)-(w131) 은 2회차(C2-R1-R3, C2-R5)와 YAML 문법 전수 점검, (w132)-(w148) 은 3회차(C3-R1, C3-R3)의 재현이다. 받는 픽스처에는 저장소 `ci.yml` 의 바이트 사본(w47)과 CRLF 사본(w131), CRLF 픽스처(w57), 여러 단계 모양의 픽스처(w63, w130), `defaults.run` 의 `working-directory` 표현식(w129), `env:` 의 대문자 변수 이름(w148)이 있다. 새 거부 시나리오마다 d0b0f0f 의 점검기((w48)-(w64) 는 1회차, (w65)-(w128) 은 2회차, (w132)-(w147) 은 3회차의 점검기)나 그 규칙을 끈 사본에서는 그 시나리오가 실패한다.
- `docs/BACKLOG.md`: CI-2(Gradle 의존성 검증 없음, 목표 Phase 1 의 DB Provider 태스크 전). P101-T1(P1-01 테스트에서 한 번 실패하고 다시 돌리자 통과한 cargo 포트 확인 테스트, 원인은 추정, 목표 Phase 1 의 별도 태스크).

##### 변경

- `workflow-check.sh`: `CHECKOUT_PERSIST` 는 checkout 단계의 `with:` 바로 아래 항목인 `persist-credentials: false` 만 센다(P0D-R2). `FACTORY_COMMAND_MISSING` 은 팩토리 명령을 단계(`jobs.<job>.steps` 의 항목)의 한 줄짜리 `run: bash scripts/gate/<이름>.sh` 값으로만 센다(블록 안의 줄과 `env:`·`with:` 아래의 `run:` 은 세지 않는다, P0D-R3). checkout 은 owner/repo 의 대소문자를 가리지 않고 찾는다. 팩토리 명령 확인을 grep 에서 같은 awk 로 옮겼고, 그 awk 는 `LC_ALL=C` 로 돌려 바이트로 비교한다. `uses:` 의 고정 모양은 빈 경로 조각과 끝의 `/` 를 받지 않고 `.`·`..` 조각도 거부한다(C2-R2). 블록 스칼라는 첫 내용 줄의 열을 내용 열로 보고, 그보다 덜 들여 쓴 주석 줄이 블록을 끝낸다(libyaml 과 같다). 출력 형식(`file:line: [CODE] 설명`, `workflow-check: OK|FAIL`)과 종료 코드는 그대로다.
- 문서: P0-D 를 아직 커밋하지 않은 것으로 적던 곳을 d0b0f0f (2026-11-20) 로 바꾸고 Phase 0 을 완료로 적었다(`README.md`, ADR-019, `docs/ARCHITECTURE.md`, `docs/BACKLOG.md`, `docs/PHASE0-REPORT.md`, `docs/TEST_PLAN.md`). 두 점검기가 잡는 것과 잡지 못하는 것을 `docs/SECURITY.md`, `docs/TEST_PLAN.md`, ADR-020 에 적었다. `docs/BACKLOG.md` 에서 P0D-R1..P0D-R7 을 닫았다.
- 캐시 설명(P0D-R7): `ci.yml` 머리 주석, ADR-020, `docs/TEST_PLAN.md` 가 캐시는 의존성 캐시뿐이고 산출물은 없으며, Gradle 캐시에는 Gradle 이 만든 데이터도 있고 복원한 캐시는 검증하지 않는다(CI-2)고 적는다.

##### 수정

- `launch.rs`, `supervisor.rs` 의 Windows 주석이 「P0-D CI」 대신 첫 CI 실행(CI-1, PLAT-1)을 가리킨다(P0D-R6).

##### 보안

- `workflow-check.sh` 는 줄 단위 점검기가 다루지 않는 YAML 문법(따옴표로 감싼 키, 흐름 매핑 등)을 `UNSUPPORTED_SYNTAX` 로 거부한다(P0D-R1). 모든 줄의 LF 가 아닌 줄바꿈 문자(CR, U+0085, U+2028, U+2029), 탭이 아닌 제어 문자와 NUL 도 거부한다. 이런 것을 받으면 그 뒤의 키가 SHA 고정·권한 규칙과 아래 규칙을 피한다. 따옴표로 감싼 `write` 도 `PERMISSIONS_WRITE` 로 거부한다.
- `workflow-check.sh` 는 `continue-on-error:`, `if:`, bash 가 아닌 `shell:` 을 워크플로·job·단계 어디서나 거부하고(P0D-R3), 단계의 run 값 안의 `${{` 를 `RUN_EXPR` 로(P0D-R4), 단계 밖이나 한 단계에 두 번 있는 `run:` 을 `RUN_KEY` 로 거부한다. 팩토리 명령은 단계의 한 줄짜리 run 값만 센다.
- `workflow-check.sh` 는 값이 있는 키나 `- 값` 다음의 더 깊은 줄을 `UNSUPPORTED_SYNTAX` 로 거부한다(C2-R1). YAML 은 이 줄을 앞 값에 이어 붙이므로, 받으면 `shell: bash` 다음 줄의 `-c true {0}` 이 shell 을 `bash -c true {0}` 으로 바꾸고(libyaml 기준. 게이트 스크립트가 실행되지 않는다), 팩토리 run 줄 다음 줄의 `2>/dev/null || true` 나 `--desktop-only` 가 그 명령을 바꾼다. 같은 매핑의 같은 키는 `DUPLICATE_KEY` 로 거부한다(C2-R3. libyaml 은 뒤의 값을 쓰므로 두 번째 `with:` 나 `persist-credentials: true` 가 앞의 `persist-credentials: false` 를 가린다). `actions//checkout` 처럼 checkout 찾기를 피하는 `uses:` 경로는 `USES_NOT_SHA` 로 거부한다(C2-R2).
- 이 점검기는 YAML 파서가 아니고 `working-directory`, env 나 `PATH` 로 도구를 바꿔치기하는 것, 트리거와 브랜치 필터, action 입력 이름, 표현식의 뜻을 확인하지 않는다. 단계 명령이 무엇을 하는지도 보지 않는다: 앞 단계가 게이트 스크립트를 고쳐 쓰거나 `$GITHUB_ENV`·`$GITHUB_PATH` 에 써서(예: `BASH_ENV` 설정) 뒤 단계를 바꾸는 것, `container:` 와 `services:` 는 잡지 못한다(P1-01 리뷰 3회차 C3-R2). YAML 을 GitHub 와 같게 읽는지도 확인하지 않았다(전수 점검은 libyaml 0.2.1 과 견준 구성에서만 했다). 그래서 점검을 통과해도 이런 방법으로는 게이트 단계를 무력화할 수 있다. 한계는 [docs/SECURITY.md](docs/SECURITY.md)와 [docs/TEST_PLAN.md](docs/TEST_PLAN.md) 「lint 의 저장소 단계」에 있다.
- `docs-check.sh` 는 상대 링크를 저장소 루트 안에 가둔다. 루트 위로 올라가는 링크는 그 파일이 있어도 깨진 링크다(P0D-R5). 루트 밖을 가리키는 저장소 안의 심볼릭 링크는 잡지 못한다.

테스트 (macOS 로컬의 게이트 실행): runtime 단위 300, vitest 30, cargo test 32, 통합 23. 모두 통과, 건너뜀 0. selftest 227 시나리오(P0-D 의 93, 새로 134), SKIP 0. 점검기의 awk 는 macOS `/usr/bin/awk` 에서만 돌렸다(mawk, gawk 는 CI-1 전까지 미검증). CI 는 실행되지 않았다(CI-1).

### Phase 0 (완료, d0b0f0f)

남은 문제: [docs/BACKLOG.md](docs/BACKLOG.md). Phase 0 보고(통과 기준, 사람의 결정, 미검증 항목): [docs/PHASE0-REPORT.md](docs/PHASE0-REPORT.md)

#### P0-D CI 정의와 Phase 0 마무리 — d0b0f0f (2026-11-20)

##### 추가

- `.github/workflows/ci.yml` (**정의됨·미실행**: 원격 저장소가 없어 한 번도 실행되지 않았다, [BACKLOG](docs/BACKLOG.md) CI-1). `gates` 작업(ubuntu-24.04)은 새 checkout 에서 root 가 아닌지 확인하고 `selftest.sh --no-skip` 과 팩토리 게이트 네 개를 인자 없이 돌린 뒤 작업 트리가 깨끗한지 본다. `desktop` 작업(macos-15, windows-2025)은 build·test·lint 를 `--desktop-only` 로 돌린다([ADR-020](docs/ADR/ADR-020-ci-runs-gate-scripts.md), 제안).
- `scripts/gate/docs-check.sh` (DOC-1): 명세 원문 블록(689줄, SHA-256)과 `README.md`, `CHANGELOG.md`, `docs/**/*.md` 의 상대 링크를 검사한다. `lint.sh` 가 모든 범위에서 실행한다.
- `scripts/gate/workflow-check.sh`: 워크플로의 SHA 고정, 권한, 금지 표현, checkout 의 `persist-credentials: false`, 팩토리 명령 네 줄을 검사한다. 워크플로 파일이 없으면 실패한다. `lint.sh` 가 모든 범위에서 실행한다.
- 게이트 범위: `build.sh`, `test.sh`, `lint.sh` 의 선택 인자 `--desktop-only`. runtime(Gradle) 단계만 빼고 시작 안내와 마지막 `GATE PASS` 줄에 그 사실을 적는다. 그 밖의 인자는 어떤 도구도 실행하기 전에 exit 2 이고, `integration.sh` 는 인자를 받지 않는다. 인자 없는 실행의 단계와 출력 형식은 그대로다.
- `selftest.sh --no-skip` (P0A-N1)과 새 시나리오 58개: 범위 파서, 가짜 docker 로 Docker 사전 점검, docs-check 와 workflow-check 의 픽스처, junit-check 의 형식이 틀린 `tests` 속성(빈 값, 숫자가 아님)과 합계 형식 거부 분기(`valid_counts`, 가짜 awk 가 틀린 합계를 찍는다, P0A-N1).
- `desktop/src-tauri/src/runtime/launch.rs` 의 테스트 3건: 설정 없음 메시지의 두 문구, 대소문자 무시 모드에서만 `Path` 를 찾는 `env_value`(두 건 모두 모든 플랫폼), Windows 의 `Path` 에서 `java.exe` 찾기(`#[cfg(windows)]`, 미검증).
- `docs/ADR/ADR-020-ci-runs-gate-scripts.md`(제안)와 `docs/PHASE0-REPORT.md`.

##### 변경

- `launch.rs`: Metadata DB 설정이 없을 때의 메시지가 `docs/DEPLOYMENT.md` 와 하위 셸 명령 `(set -a; . deploy/.env; set +a; pnpm --dir desktop tauri dev)` 를 가리킨다.
- `docs/BACKLOG.md`: P0A-N1, P0B-R4, P0B-R7, P0C-C2-4, DOC-1 을 닫았다. P0B-R6 은 Phase 1 로 미뤘고, PLAT-1 의 목표를 「CI-1 첫 실행 / Phase 8」로 바꿨고, CI-1 을 더했다(ID 24개).
- `docs/TEST_PLAN.md`(CI 절, 게이트 범위, lint 의 저장소 단계, 새 사본 검사, 문서 점검 절차, 테스트 수), `docs/ARCHITECTURE.md`, `docs/SECURITY.md`, `docs/DEPLOYMENT.md`, `docs/ADR/README.md`, ADR-013, ADR-017, ADR-019, `README.md`. 문서 기준선을 아직 커밋하지 않은 것으로 적던 곳을 51141df (2026-11-20) 로 바꿨다.

##### 수정

- Windows 에서 `resolve_java` 가 `PATH` 를 대소문자 구분 없이 찾는다(`launch.rs` 의 `env_value`, 모든 플랫폼에서 컴파일하고 `cfg!(windows)` 로 고른다, P0C-C2-4). Windows 에서는 실행해 보지 않았다(미검증).
- Docker 사전 점검(`lib.sh` 의 `docker_preflight`)이 서버 버전을 stdout 에서만 읽고 숫자로 시작하는 한 줄만 받는다. stderr 는 실패 때만 보인다(P0B-R4).
- ADR-013 의 `java -version` 사전 점검 환경 설명을 코드(`inherited_env`)와 `docs/SECURITY.md` 에 맞췄다. 아래 P0-C 보안 항목의 가림 문구를 「출력에 그대로 나온 비밀번호」로 고쳤다.

##### 보안

- CI 워크플로는 비밀 값이 필요 없다. 최상위 권한은 `contents: read` 하나이고, 모든 checkout 이 `persist-credentials: false` 이며, action 은 40자 커밋 SHA 로 고정했다. `pull_request_target`, `secrets.`, `github.event.`, `github.head_ref` 를 쓰지 않는다. `workflow-check.sh` 가 lint 단계에서 이 규칙을 점검한다. 이 줄 단위 점검기는 P1-01 전까지 따옴표로 감싼 키와 흐름 매핑을 보지 못했다(P0D-R1, 위의 P1-01).
- 게이트 범위는 명시한 인자로만 고른다. 환경변수로는 게이트의 단계를 줄일 수 없다.

테스트 (macOS 로컬의 게이트 실행): runtime 단위 300, vitest 30, cargo test 32, 통합 23. 모두 통과, 건너뜀 0. selftest 93 시나리오, SKIP 0. `#[cfg(windows)]` 테스트 1건은 macOS 에서 컴파일되지 않아 미검증이다. CI 는 실행되지 않았다(CI-1).

#### 문서 기준선 — 51141df (2026-11-20)

##### 추가

- `docs/REQUIREMENTS.md`: 2026-11-15 명세 원문을 표시 사이에 그대로 보존하고, 승인된 변경을 추가 요구사항으로 적었다. AR-0 은 설계 결정 D1–D4, AR-1 은 2026-11-19 에 승인된 런타임 운영 지표(OM-1..OM-7, 계획: 화면 Phase 6, 수집 Phase 7)다.
- `docs/ADR/`: 상태 규칙, 템플릿, 목록과 ADR-001..ADR-019. 001–010 은 승인된 설계의 결정이고, 011–019 는 Phase 0 에서 정한 결정이다(015, 017, 018 은 제안).
- `docs/BACKLOG.md`: P0-A, P0-B, P0-C 리뷰에서 넘어온 후속 과제와 플랫폼·문서 과제.
- `docs/ARCHITECTURE.md`, `docs/ERD.md`, `docs/API_SPECIFICATION.md`, `docs/DATABASE_SUPPORT.md`, `docs/SECURITY.md`, `docs/DEPLOYMENT.md`, `docs/TEST_PLAN.md`: 명세 13절의 설계 문서. 지금 구현된 동작은 f84c628 의 코드에서 확인해 적었고, 나머지는 계획으로 적었다. `docs/ARCHITECTURE.md` 의 Phase 계획은 운영 지표의 화면을 Phase 6, 수집을 Phase 7 에 두고, 「설계와 다른 구현」 표가 승인된 설계와 달라진 10곳을 ADR 과 함께 적는다.
- 이 파일 `CHANGELOG.md`.

##### 변경

- `README.md`: 자세한 설명을 `docs/` 로 옮기고 소개, 현재 상태, 저장소 구조, 빠른 시작, 문서 목록만 남겼다.

테스트: 코드, 게이트 스크립트, 설정은 바뀌지 않았다.

#### P0-C Desktop 셸 스파이크 — f84c628 (2026-11-19)

##### 추가

- `desktop/`: pnpm 프로젝트(React 19, Vite 8, Tailwind 4, shadcn/ui)와 Tauri 2.11.5 크레이트. 버전은 정확히 고정했고, `Cargo.lock` 은 `--locked` 로만 쓴다.
- Rust 런타임 감독: java 21 이상과 런타임 JAR 찾기, 포트 확인(bind 와 연결 탐침), 기동·중지·재시작과 헬스 확인, 중지 때 SIGTERM 뒤 SIGKILL, 앱 종료 때 런타임 종료. Tauri 명령 네 개(`runtime_status`, `runtime_start`, `runtime_stop`, `runtime_restart`).
- Desktop UI: 상태, 헬스, 시작·중지·재시작 버튼, `GET /admin/api/v1/runtime` 의 런타임 정보 카드, 가린 출력 끝부분을 보이는 실패 카드.
- 런타임: `QUERYHUB_DESKTOP_PARENT_PID` 로 부모 셸을 감시해 앱이 죽으면 런타임도 끝난다. 값이 잘못되면 종료 코드 2 로 기동을 멈춘다([ADR-014](docs/ADR/ADR-014-runtime-parent-watch.md)).
- 게이트: build·test·lint 에 desktop 단계(frozen install, 타입 검사, eslint, vitest 와 junit-check, cargo build·test·fmt·clippy `--locked`), Tauri 버전 고정 검사, `scripts/gate/cargo-test-check.sh` 와 그 자체 검사. 서명하지 않은 디버그 번들 확인 절차.

##### 변경

- `README.md`: Desktop 준비물(JDK 21), 변수, 실행 절차, 게이트, 서명 없는 번들 확인.

##### 보안

- 자식 런타임에는 허용 목록의 환경변수만 넘긴다. 셸의 환경으로 런타임의 바인딩, 노출, 로깅, 프로파일을 바꿀 수 없다([ADR-013](docs/ADR/ADR-013-desktop-child-env-allowlist.md)).
- Metadata DB 설정은 환경변수로만 넘기고 명령행 인자에 넣지 않는다. 출력에 그대로 나온 비밀번호는 `********` 로 가린다([ADR-017](docs/ADR/ADR-017-desktop-metadata-settings-from-env.md)).
- 관리 API CORS 는 Tauri WebView 출처만, GET 만, 자격 증명 없이, desktop 프로파일에서만 허용한다. 출처 값이 잘못되면 기동을 멈춘다. WebView 는 엄격한 CSP 를 쓴다([ADR-015](docs/ADR/ADR-015-desktop-fixed-port-and-cors.md)).

테스트: runtime 단위 300, vitest 30, cargo test 30, 통합 23. 모두 통과, 건너뜀 0.

#### P0-B 메타데이터 기반 — f913239 (2026-11-18)

##### 추가

- `runtime/adapter-metadata` 모듈: application 계층에만 의존하고, `JdbcAppSettingRepository` 가 `AppSettingRepository` 포트를 구현한다([ADR-007](docs/ADR/ADR-007-spring-jdbc-metadata.md)).
- Flyway `V1__create_app_setting.sql`: utf8mb4, `utf8mb4_nopad_bin` 키, `DATETIME(6)`. 서버의 문자 집합, 정렬 규칙, 시간대와 무관하다. 마이그레이션 이름과 버전을 지키는 테스트.
- Metadata DB 연결: `QUERYHUB_METADATA_DB_*` 환경변수를 `queryhub.metadata.db.*` 에 바인딩한다. 값이 없거나 틀리거나, DB 에 닿지 않거나 인증이 실패하면 웹 서버가 열리기 전에 기동을 멈춘다. 메시지에는 비밀번호를 넣지 않는다([ADR-009](docs/ADR/ADR-009-mariadb-metadata-db.md)).
- 통합 테스트: Testcontainers 와 공유 `mariadb:12.3` 컨테이너. 기동, 스키마, LOCAL INFILE 거부, 저장소 왕복, 기동 실패, Flyway 고정, JAR 하위 프로세스 테스트.
- 게이트: `scripts/gate/integration.sh` (Docker 가 없으면 건너뛰지 않고 실패, junit-check 판정).
- 개발용 compose: `deploy/compose.dev.yml` 과 `deploy/env.example` (git 이 무시하는 `deploy/.env` 로 복사해서 쓴다, [ADR-016](docs/ADR/ADR-016-env-example-naming.md)).

##### 변경

- `build.sh` 와 `lint.sh` 가 통합 테스트 소스도 다룬다. 단위 테스트는 Docker 없이 돌고 물려받은 `QUERYHUB_*` 를 무시한다.
- `.gitignore`: 예시 파일 이름을 `deploy/env.example` 로 정하면서 쓰이지 않게 된 `!.env.example` 부정 패턴을 뺐다([ADR-016](docs/ADR/ADR-016-env-example-naming.md)).
- `README.md`: 모듈 목록, 의존 규칙, 환경변수 표, 비밀 값 처리, 통합 게이트, 개발용 compose.

##### 보안

- 프로세스에 보이는 출처(명령행 인자, JVM 시스템 속성, 그 둘로 넘어온 `spring.application.json`)의 Metadata 비밀번호와 Hikari `password`, `jdbc-url`, `data-source-properties` 키를 거부한다. 메시지는 키 이름만 말한다([ADR-011](docs/ADR/ADR-011-metadata-secrets-env-only.md)).
- Flyway 를 검사한 풀에 고정했다. `spring.flyway.url`, `user`, `password` 로 마이그레이션 연결을 돌릴 수 없다([ADR-012](docs/ADR/ADR-012-flyway-connection-pin.md)).
- MariaDB Connector/J 를 3.5.11 로 고정했다(GHSA-fhx5-2xqw-2cgm). 런타임 URL 에 `allowLocalInfile=false` 를 넣는다([ADR-018](docs/ADR/ADR-018-mariadb-connector-j-override.md)).

테스트: 단위 234, 통합 21. 모두 통과, 건너뜀 0.

#### P0-A 런타임 골격 — ee00165 (2026-11-17)

##### 추가

- `runtime/`: Gradle 9.7.1 멀티 모듈(domain, application, adapter-web, app), Java 21 toolchain, Spring Boot 4.1.2 BOM, 버전 카탈로그, 체크섬을 고정한 wrapper. 빌드 시점의 선언 의존 규칙이 Clean Architecture 방향을 강제한다([ADR-010](docs/ADR/ADR-010-spring-boot-4-java-21.md)).
- 공통 응답과 오류: 성공·오류 형식, HTTP 상태가 정해진 `ErrorCode`, 400/404/405/415/500 의 같은 형식 처리.
- 요청 ID: 유효한 `X-Request-Id` 는 그대로 쓰고 없으면 만든다. 모든 응답 헤더와 `meta.requestId` 에 싣는다.
- 프로파일: `desktop`(127.0.0.1:18580, 기본)과 `server`(0.0.0.0:8080). 모드 프로파일이 정확히 하나가 아니면 기동에 실패한다. health 프로브와 `GET /admin/api/v1/runtime`.
- ArchUnit: 계층, 슬라이스, domain·application 순수성, admin/api 분리, 패키지 위치 규칙과 일부러 위반하는 픽스처.
- 품질: Spotless 검사와 `javac -Xlint:all -Werror`. `scripts/gate/build.sh`, `test.sh`, `lint.sh`. `test.sh` 는 0건, 실패, 건너뜀, 이전 실행, 읽을 수 없는 JUnit 결과를 거부하고 selftest 로 판정기를 먼저 검사한다([ADR-019](docs/ADR/ADR-019-gate-scripts-judge-results.md)).
- 저장소 기본 파일: `.gitignore`, `.gitattributes`, `.editorconfig`, 한국어 `README.md`.

##### 보안

- 오류 응답에 스택 트레이스와 내부 메시지를 넣지 않는다. actuator 는 `health` 만 공개한다.
- desktop 프로파일은 기본으로 루프백(127.0.0.1)에만 바인딩한다.

테스트: 단위 107 (adapter-web 29, app 63, application 4, domain 11). 모두 통과, 건너뜀 0. 통합 게이트는 아직 없었다.
