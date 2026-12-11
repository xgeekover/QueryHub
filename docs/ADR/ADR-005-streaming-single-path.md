# ADR-005 스트리밍 단일 경로, 행 제한은 setMaxRows

- 상태: 승인됨
- 날짜: 2026-11-15
- 구현: 일부 구현 (P1-12b (48fd558 (2026-12-09))). 포트 `QueryExecutor` 와 `RowConsumer`(열 목록 한 번, 행마다 한 번, List 없음), `setMaxRows(maxRows + 1)`(넘는 행은 주지 않고 잘림 표시), fetchSize(기본 500, 1–5,000)가 MariaDB·PostgreSQL·Oracle 의 내부 조회 경로에 있다([ADR-032](ADR-032-read-only-query-path.md)). `ResultWriter`, 첫 행 뒤의 응답 시작, HTTP 는 계획 (Phase 4, 5)

## 맥락

명세 10절은 대용량 조회와 추출을 요구한다. 결과를 모두 메모리에 올린 뒤 변환하면 힙이 결과 크기에 비례해 커진다.

## 결정

- 조회는 한 경로만 쓴다. `QueryExecutor` 는 행을 `RowConsumer` 콜백으로 넘기고 List 를 돌려주지 않는다. `ResultWriter` 는 컬럼 정보, 행, 종료 메타를 `OutputStream` 에 바로 쓴다.
- fetchSize 와 스트리밍 ResultSet 조건은 DB Provider 가 DB 마다 적용한다.
- 행 수 제한은 SQL 을 감싸는 재작성 대신 `Statement.setMaxRows(maxRows + 1)` 로 건다. 한 행을 더 받아 초과 여부를 안다.
- 응답은 첫 행을 받은 뒤 시작한다. 실행 전 오류는 정상적인 오류 응답이 되고, 스트리밍 도중의 실패는 HTTP 상태를 바꿀 수 없으므로 연결을 끊고 이력에 실패로 남긴다.

## 결과

- 힙 사용량이 결과 크기와 무관해진다. Phase 5 통과 기준은 제한된 힙(예: 256 MB)에서 10만 행 추출이다.
- 사용자 SQL 재작성을 피하므로 SQL Server 의 ORDER BY 제약에 걸리지 않는다.
- 도중 실패를 클라이언트가 상태 코드로 알 수 없다(설계 §11 4번). 이력과 끊긴 응답으로 알린다.
- DB 별 스트리밍 동작: P1-12b (48fd558 (2026-12-09))의 통합 시험이 세 DB 에서 maxRows + 1 의 잘림(15 행에 최대 10 → 10 행과 잘림 표시, 10 행 → 잘림 아님)과 fetchSize 5,000(7,005 행에 최대 7,000 → 7,000 행)을 확인했다. 힙이 결과 크기와 무관한지(대량 조회의 메모리)는 여전히 미실측이고 Phase 5 의 통과 기준에서 잰다. PostgreSQL 이 fetchSize 만큼씩 가져오는 조건(autoCommit 끔, forward-only)은 실행 틀이 갖추지만 메모리로 재지 않았다. 서버가 오류 없이 자른 결과(MariaDB 의 `max_recursive_iterations`)는 잘림으로 표시되지 않는다(BACKLOG P112B-3). 한 호출의 여러 결과 확인(사람의 결정 B5, ADR-032 결정 9)은 MariaDB 에서 행 뒤에 한다: Connector/J 3.5.11 의 행 전 확인(`getMoreResults(KEEP_CURRENT_RESULT)`)은 첫 결과 전체(최대 maxRows + 1 행)를 첫 행 전에 버퍼에 올려 이 결정의 스트리밍을 깨기 때문이다(javap, Queen 의 정함). 그래서 MariaDB 의 결과 집합을 돌려주는 CALL 은 행을 준 뒤 실패한다(P112B-14). PostgreSQL 의 행 전 확인은 메모리에 있는 결과 사슬만 넘긴다.

## 근거

- 승인된 설계 §3.1, §6, §8 과 §10 의 ADR 005 (List 적재 금지, SQL 재작성 회피).
