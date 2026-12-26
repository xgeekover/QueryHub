package com.queryhub.application.sqldefinition;

import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 출력 포트: SQL 정의와 그 버전의 저장소 (P2-06b). 구현의 기준은 Metadata 저장소의 sql_definition, sql_definition_version,
 * sql_parameter 테이블이다 (Flyway V3).
 *
 * <p>쓰는 값은 검사를 마친 도메인 값이고, 읽은 값은 검사하지 않은 값이다: 저장 파일은 밖에서 고칠 수 있으므로 읽은 쪽이 다시 검사한다. 저장된 내용 때문에 읽기가
 * 실패하지는 않는다. 실패는 {@link SqlDefinitionStoreException} 하나이고, 인자가 null 이면 저장소에 닿기 전에 {@link
 * NullPointerException} 이다.
 *
 * <ul>
 *   <li>쓰기({@link #create}, {@link #update}, {@link #delete})는 저마다 짧은 트랜잭션 하나다. 시작할 때 쓰기 잠금을 잡으므로 그
 *       안에서 본 것은 쓸 때까지 그대로다. SQL 의 검사는 밖에서 하고, 검사한 DB 종류를 넘겨받아 연결의 종류와 견준다. 실패하면 아무것도 남지 않는다.
 *   <li>읽기({@link #find}, {@link #findVersion}, {@link #findVersions}, {@link #findAll})는 트랜잭션 없는
 *       문장 하나다. 쓰기 잠금을 기다리지 않고, 한 번의 저장을 반만 보는 일이 없다.
 *   <li>어느 것이든 {@code BUSY} 와 {@code FAILED} 로 실패할 수 있다.
 * </ul>
 */
public interface SqlDefinitionRepository {

  /**
   * 새 정의를 버전 1 로 저장한다.
   *
   * @param inspectedType SQL 을 검사한 DB 종류
   * @throws SqlDefinitionStoreException 이 순서로 본다. {@code FAILED}: 같은 ID 의 정의가 이미 있다. {@code
   *     CONNECTION_MISSING}, {@code CONNECTION_TYPE_CHANGED}, {@code CODE_TAKEN}
   */
  Saved create(SqlDefinitionId id, DatabaseType inspectedType, SqlDefinitionContent content);

  /**
   * 내용 전체를 다음 버전으로 저장한다. 내용이 그대로여도 버전은 하나 는다. 지난 버전은 바뀌지 않는다. 지금 내용이 규칙을 어긴 정의도 고칠 수 있다. 만든 시각을 읽지
   * 못하는 정의만 고칠 수 없다: 그 시각은 저장해도 바뀌지 않는다.
   *
   * <p>검사의 순서에는 까닭이 있다. 버전이 다르면 사용자가 보고 고친 정의가 아니므로 나머지는 볼 필요가 없다. 만든 시각을 읽지 못하면 무엇을 고쳐 보내도 저장할 수
   * 없다. 연결이 없거나 종류가 바뀌었으면 SQL 의 검사가 쓸모없어진 것이라 코드보다 먼저다: 종류가 바뀐 것은 부른 쪽이 다시 검사해서 풀 수 있고, 코드는 사용자가
   * 골라야 한다.
   *
   * @param expectedVersion 부른 쪽이 읽은 지금 버전
   * @param inspectedType SQL 을 검사한 DB 종류
   * @throws SqlDefinitionStoreException 이 순서로 본다. {@code NOT_FOUND}, {@code VERSION_CONFLICT},
   *     {@code CREATED_AT_UNREADABLE}, {@code CONNECTION_MISSING}, {@code CONNECTION_TYPE_CHANGED},
   *     {@code CODE_TAKEN}
   */
  Saved update(
      SqlDefinitionId id,
      long expectedVersion,
      DatabaseType inspectedType,
      SqlDefinitionContent content);

  /**
   * 정의를 모든 버전과 함께 지운다. 규칙을 어긴 정의도 지운다.
   *
   * @param expectedVersion 부른 쪽이 읽은 지금 버전
   * @throws SqlDefinitionStoreException 이 순서로 본다. {@code NOT_FOUND}, {@code VERSION_CONFLICT}
   */
  void delete(SqlDefinitionId id, long expectedVersion);

  /** 정의의 지금 버전을 읽는다. 정의가 없으면 빈 값이다. */
  Optional<StoredSqlDefinitionRow> find(SqlDefinitionId id);

  /** 정의의 버전 하나를 읽는다. 정의나 그 버전이 없으면 빈 값이다. */
  Optional<StoredSqlDefinitionRow> findVersion(SqlDefinitionId id, long version);

  /** 정의의 모든 버전을 새것부터 읽는다. 정의가 없으면 비어 있다. */
  List<StoredSqlDefinitionSummary> findVersions(SqlDefinitionId id);

  /** 모든 정의의 지금 버전을 코드 순(대소문자를 가리지 않는다)으로 읽는다. 값이 잘못된 정의도 빠지지 않는다. */
  List<StoredSqlDefinitionSummary> findAll();

  /**
   * 저장한 결과.
   *
   * @param version 저장한 버전
   * @param createdAt 정의를 만든 시각
   * @param savedAt 이 버전을 저장한 시각
   */
  record Saved(long version, Instant createdAt, Instant savedAt) {}
}
