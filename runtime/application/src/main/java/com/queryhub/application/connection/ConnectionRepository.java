package com.queryhub.application.connection;

import com.queryhub.domain.connection.ConnectionId;
import java.util.List;
import java.util.Optional;

/**
 * 출력 포트: 업무 DB 접속 정보의 저장소 (P1-08b F3). 구현의 기준은 Metadata 저장소(내장 SQLite)의 database_connection 과
 * database_connection_option 테이블이다 (adapter-metadata 의 JdbcConnectionRepository).
 *
 * <p>값은 원시 값 행({@link StoredConnectionRow})이다. JDBC, Spring 타입을 쓰지 않는다 (ArchUnit R4). 실패는 {@link
 * ConnectionStoreException} 하나이고 저장소 라이브러리의 예외는 밖으로 나오지 않는다. 인자가 null 이면 {@link
 * NullPointerException} 이다 (저장소에 접근하기 전에).
 *
 * <p>트랜잭션 규칙 (F8):
 *
 * <ul>
 *   <li>읽기({@link #find}, {@link #findAll})는 자동 커밋의 문장 하나다. 명시적 트랜잭션이나 읽기 전용 트랜잭션을 쓰지 않으므로 쓰기 잠금을
 *       기다리지 않고, 커밋되지 않은 쓰기를 보지 않는다.
 *   <li>쓰기({@link #insert}, {@link #update}, {@link #replaceEncryptedPassword}, {@link #delete})는
 *       저마다 짧은 명시적 트랜잭션 하나다. 이름 키와 버전, SQL 정의가 쓰는지의 검사는 그 안에서 한다. 저장소 SQL 만 돌리고 암호화, 업무 DB 입출력, 풀
 *       닫기는 하지 않는다 (호출한 쪽이 트랜잭션 밖에서 한다). 실패하면 아무것도 남지 않는다.
 *   <li>잠금 대기 시간(busy_timeout) 안에 잠금을 얻지 못하면 {@link ConnectionStoreException.Kind#BUSY} 다. 트랜잭션을
 *       시작하다 실패한 경우도 같다.
 * </ul>
 *
 * <p>시각은 저장소의 시계가 정한다. 저장소는 값의 형식을 검사하지 않는다 (카탈로그가 도메인 타입으로 검사한다). 테이블의 CHECK 제약을 어기는 값은 {@link
 * ConnectionStoreException.Kind#FAILED} 다.
 */
public interface ConnectionRepository {

  /**
   * 새 행과 옵션 행을 넣는다. row_version 은 1, created_at 과 updated_at 은 지금이다.
   *
   * @return 저장된 행
   * @throws ConnectionStoreException {@code NAME_TAKEN}: 다른 행이 같은 이름 키를 가진다. {@code FAILED}: 같은 ID
   *     의 행이 이미 있거나 다른 실패. {@code BUSY}
   */
  StoredConnectionRow insert(ConnectionId id, StoredConnectionRow.Values values);

  /**
   * 한 행과 그 옵션을 읽는다. 없으면 빈 값이다.
   *
   * @throws ConnectionStoreException {@code FAILED}, {@code BUSY}
   */
  Optional<StoredConnectionRow> find(ConnectionId id);

  /**
   * 모든 행을 이름 키(name_key) 순, 같으면 ID 순으로 읽는다 (둘 다 바이트 순서).
   *
   * @throws ConnectionStoreException {@code FAILED}, {@code BUSY}
   */
  List<StoredConnectionRow> findAll();

  /**
   * 한 트랜잭션에서 버전을 확인하고 행의 모든 값과 옵션 행을 바꾼다. row_version 은 1 늘고 updated_at 은 지금이며 created_at 은 그대로다.
   *
   * @param expectedVersion 호출한 쪽이 읽은 row_version
   * @return 바뀐 행
   * @throws ConnectionStoreException 이 순서로 본다. {@code NOT_FOUND}: 행이 없다. {@code VERSION_CONFLICT}:
   *     row_version 이 expectedVersion 과 다르다. {@code IN_USE}: SQL 정의가 쓰는 행의 database_type 을 바꾼다.
   *     {@code NAME_TAKEN}: 다른 행이 같은 이름 키를 가진다. 그리고 {@code FAILED}, {@code BUSY}
   */
  StoredConnectionRow update(
      ConnectionId id, long expectedVersion, StoredConnectionRow.Values values);

  /**
   * 비밀번호 저장 값만 바꾼다 (키 교체의 다시 암호화, P1-08c F5). 한 트랜잭션에서 문장 하나다: row_version 과 encrypted_password 가 둘
   * 다 기대한 값일 때만 encrypted_password 를 바꾸고 row_version 을 1 늘린다. updated_at, created_at, 다른 열, 옵션 행은
   * 그대로다 (사용자의 수정이 아니다). 버전이 늘었으므로 그 사이에 같은 행을 읽은 수정은 VERSION_CONFLICT 다.
   *
   * @param expectedVersion 호출한 쪽이 읽은 row_version
   * @param expectedEncrypted 호출한 쪽이 읽은 저장 값
   * @param newEncrypted 새 저장 값
   * @return 바꿨으면 true. 행이 없거나 버전이나 저장 값이 다르면 false 이고 아무것도 쓰지 않는다
   * @throws ConnectionStoreException {@code FAILED}, {@code BUSY}
   */
  boolean replaceEncryptedPassword(
      ConnectionId id, long expectedVersion, String expectedEncrypted, String newEncrypted);

  /**
   * 행과 그 옵션 행을 지운다. 값이 규칙을 어긴 행도 지운다.
   *
   * @throws ConnectionStoreException 이 순서로 본다. {@code NOT_FOUND}: 행이 없다. 그 ID 를 쓰는 SQL 정의가 남아 있어도
   *     그렇다. {@code IN_USE}: SQL 정의가 쓰는 행이다. 그리고 {@code FAILED}, {@code BUSY}
   */
  void delete(ConnectionId id);
}
