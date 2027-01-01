# ADR-004 SELECT 전용 3중 방어, 파싱 실패는 거부

- 상태: 승인됨
- 날짜: 2026-11-15
- 구현: 일부 구현 (P1-12b (48fd558 (2026-12-09)), P2-04 (927352a (2026-12-23)), P2-05 (57ab428 (2026-12-24))). 층 2(결정 2, 실행 때의 읽기 전용 트랜잭션)는 MariaDB·PostgreSQL·Oracle 의 내부 조회 경로에 구현됐다: 조회마다 autoCommit 끔, `SET TRANSACTION READ ONLY`, 끝은 늘 rollback, MariaDB·PostgreSQL 은 세션 읽기 전용이 한 겹 더([ADR-032](ADR-032-read-only-query-path.md)). SQL Server 는 P1-12c (78eb16b (2026-12-11))부터 늘 롤백하는 트랜잭션(AR-8 Q2)으로 조회한다: autoCommit 끔, `SET TRANSACTION READ ONLY` 없음, 끝은 늘 rollback(ADR-032 결정 8, 11). 서버가 쓰기를 거부하지는 않고 실제 서버로는 미검증이다(P112C-1–P112C-5). 층 1(결정 1, 파서와 `SqlInspector`)은 P2-04 (927352a (2026-12-23))에서 구현했다: JSqlParser 5.4 와 자체 렉서([ADR-037](ADR-037-named-parameters-and-binding.md))를 함께 쓰는 SQL 검사기가 SELECT 한 문장만 받고, 파싱에 실패하면 `PARSE_FAILED` 로 거부한다([ADR-036](ADR-036-sql-inspector-select-only-rules.md)). JSqlParser 는 원문이 아니라 렉서가 만든 파서용 글(DB 의 주석은 공백, 문자열은 자리표)을 읽고, 파서의 경계가 렉서와 어긋나면 `LEXICAL_ERROR` 로 거부한다(사람의 결정 Q3, 2026-12-20, ADR-036 결정 10). 실행하는 SQL 은 원문에서 주석만 공백으로 바꾼, 검사한 글이다(사람의 결정 Q11, P2-07a (커밋 전)부터. 전에는 원문 그대로였다, ADR-036 결정 13). P2-05 (57ab428 (2026-12-24))부터 조회 유스케이스가 모든 실행 전에, 복호화와 풀보다 먼저 이 검사를 한다(ADR-032 결정 12). 결정 1 이 말한 저장할 때의 검사는 P2-06b (b6cd4f6 (2026-12-26))가 저장 유스케이스에 넣었다([ADR-039](ADR-039-sql-definition-storage.md) 결정 8). 조회 경로는 아직 내부 전용이라(AR-8 Q1) HTTP 로 SQL 을 주는 길은 없다. 층 3(결정 3)의 쓰기 권한 경고는 P1-12c (78eb16b (2026-12-11))가 연결 시험에 더했다(AR-8 Q6 「경고만 (권장)」, [ADR-033](ADR-033-connection-test-write-privilege-warning.md)). 경고는 권고일 뿐 시험을 실패시키지 않는다. 층 2 만의 실측(실행기 수준): 단일 INSERT·UPDATE·DELETE(Oracle 은 MERGE 도)는 세 DB 모두 거부된다. 그래도 층 2 만으로는 한 호출이 쓰기를 커밋할 수 있다(P2-05 부터 층 1 이 아래 SQL 을 모두 `SQL_REJECTED` 로 먼저 거부하고, 통합 시험이 부수 효과 없음을 본다. 행은 닫혔다): Oracle 의 DDL(암묵 커밋, BACKLOG P112B-1)과 PL/SQL 안의 COMMIT 뒤의 DML(P112B-10), PostgreSQL 의 여러 문장 `…; COMMIT; BEGIN READ WRITE; INSERT …`(MULTIPLE_STATEMENTS 로 실패하고 연결을 내보내지만 쓰기는 이미 커밋됐다, P112B-11), MariaDB 의 `SET STATEMENT transaction_read_only=0 FOR <DDL>`(P112B-12, 사람의 결정 B6). MariaDB 의 여러 문장은 드라이버가 거부한다(42000/1064)

## 맥락

명세 9절 1·2·3·5항은 SELECT 전용 실행, DML·DDL 차단, 허용된 SQL 만 실행, SQL Injection 방지를 요구한다. 명세는 「SQL 문자열 검사만으로 SELECT 전용 정책을 완벽하게 구현할 수 있다고 가정하지 않습니다.」라고 적는다.

## 결정

1. 저장할 때 SQL 파서(JSqlParser)로 단일 SELECT 문인지 검증한다. 파싱에 실패하면 거부한다.
2. 실행할 때 읽기 전용 트랜잭션을 건다. 수단은 DB 마다 다르다([DATABASE_SUPPORT.md](../DATABASE_SUPPORT.md)).
3. 읽기 전용 DB 계정을 권장하고, 연결 테스트에서 쓰기 권한이 보이면 경고한다.

- 저장되고 활성화된 SQL 만 실행한다.
- 파라미터는 PreparedStatement 바인딩으로만 넣는다. 문자열 치환은 금지한다.

## 결과

- 파서의 방언 커버리지가 위험이다(설계 §11 2번). 파싱 실패는 거부가 기본이고, DB 별 SQL 모음으로 테스트한다.
- SQL Server 는 읽기 전용을 트랜잭션으로 강제할 수 없다(설계 §11 3번). 계정 권한과 파서에 의존한다. 파서 쪽은 P2-05 부터 조회 경로에서 돈다(시험은 단위 시험만이고, 기대는 T-SQL 의 읽기는 SQL Server 2022 에서 한 번 확인했다, ADR-036 결정 11). 늘 롤백하는 트랜잭션(AR-8 Q2)은 P1-12c (78eb16b (2026-12-11))에 구현됐다(ADR-032 결정 8, 11, 실제 서버로 미검증).
- 층 2 만으로는 커밋하는 문장(Oracle 의 DDL 은 암묵 커밋 P112B-1, Oracle PL/SQL 안의 COMMIT P112B-10, PostgreSQL 의 여러 문장 안의 COMMIT P112B-11, MariaDB 의 겹친 `SET STATEMENT` 의 DDL P112B-12)과 트랜잭션 밖의 부수 효과(P112B-6)를 막지 못한다(P1-12b 의 관찰). 실행 뒤의 여러 결과 감지(ADR-032 결정 9, 사람의 결정 B5)는 그런 호출이 성공으로 보이지 않게 하고 연결을 내보낼 뿐 커밋을 되돌리지 못한다. 층 1 과 층 3 이 그 몫이다. 층 1 은 P2-05 (57ab428 (2026-12-24))부터 조회 경로에 있다. 층 1 도 완전하지 않다: 사용자 정의 함수와 자율 트랜잭션(P112B-4, P112B-6), 아직 찾지 못한 파서와 서버의 차이(P205-1)가 남으므로 층 3 의 읽기 전용 계정이 필요하다.
- Phase 2 통과 기준: 명세 12절 Parameter Test 7종, 인젝션 문자열이 값으로만 바인딩됨을 4개 DB 에서 확인, DML·DDL·다중문 거부.

## 근거

- 승인된 설계 §7 과 §10 의 ADR 004 (문자열 검사만으로는 부족하다, 명세 9절).
