package com.queryhub.application.sqldefinition;

import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository.Saved;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow.Unreadable;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sqldefinition.SqlDefinition;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionException;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionVersion;
import com.queryhub.domain.sqldefinition.SqlParameterMatch;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 유스케이스: SQL 정의를 만들고, 읽고, 고치고, 지운다 (P2-06b, 사람의 결정 R7, R8, R9).
 *
 * <p>저장({@link #create}, {@link #update})은 설명만 바뀌어도 다음을 이 차례로 모두 본다. 하나라도 걸리면 아무것도 쓰지 않는다.
 *
 * <ol>
 *   <li>받은 값의 규칙 ({@link SqlDefinitionInput#toContent()}). 저장소에 닿지 않고 끝나는 거부라서 가장 먼저다.
 *   <li>고칠 때만, 정의가 있고 버전이 같은지. SQL 을 읽는 데는 몇 초가 걸릴 수 있으므로 어차피 거부할 저장에 쓰지 않는다. 저장소가 쓰기 트랜잭션 안에서 한 번
 *       더 본다.
 *   <li>연결이 있는지와 그 DB 종류. SQL 을 어느 방언으로 읽을지 정한다. 꺼진 연결도 된다: 켜져 있는지는 실행할 때 본다.
 *   <li>SQL 검사기. 그 종류로, 받은 원문 그대로, 트랜잭션 밖에서 본다: 저장소의 쓰기 잠금을 쥔 채 몇 초를 쓰지 않는다.
 *   <li>SQL 의 파라미터와 정의가 서로 맞는지 ({@link SqlParameterMatch}). 어긋난 것을 모두 알린다. 검사기가 받은 SQL 만 여기에 온다: 받지
 *       않으면 앞에서 끝나고, 검사기는 렉서의 발견 사항이 있는 SQL 을 받지 않으며, 여기서도 같은 렉서로 같은 종류와 같은 글을 읽는다. 검사기가 그 약속을 어기면
 *       견주는 쪽이 {@link IllegalStateException} 으로 멈춘다.
 *   <li>쓰기. 검사한 종류를 넘기고, 저장소가 그사이 연결이 지워졌거나 종류가 바뀌었는지 본다. 종류가 바뀌었으면 연결부터 한 번만 다시 한다. 또 바뀌면
 *       STORE_BUSY 다.
 * </ol>
 *
 * <p>저장하는 SQL 은 받은 원문이다: 검사기가 돌려준 실행할 글(주석을 공백으로 바꾼 것)은 저장하지 않는다 (P2-07a, 사람의 결정 Q11).
 *
 * <p>읽을 때는 저장된 값의 규칙만 다시 보고 SQL 은 다시 검사하지 않는다. 저장된 SQL 을 믿는 것이 아니라, 실행할 때마다 그 앞에서 검사하기 때문이다 (R9).
 *
 * <p>실패는 {@link SqlDefinitionException} 하나다. 저장이 읽는 연결의 행이 규칙을 어겼을 때만 {@link
 * ConnectionCatalogException} (STORED_CONNECTION_INVALID)이다: 고칠 것이 정의가 아니라 연결이다. 인자가 null 이면 {@link
 * NullPointerException} 이고 저장소에 닿지 않는다. 검사기가 계약을 어기고 던지거나 null 을 돌려주면 그 예외가 그대로 나가고 아무것도 쓰지 않는다.
 *
 * <p>로그는 남기지 않는다. 저장소의 실패는 저장소가 SQL 과 값 없이 남긴다. 트랜잭션은 저장소가 맡고 이 클래스는 상태가 없어서 여러 스레드에서 함께 써도 된다.
 */
public final class SqlDefinitionCatalog {

  private final SqlDefinitionRepository repository;
  private final ConnectionCatalog connections;
  private final SqlInspector inspector;

  /**
   * @param connections 정의가 쓸 연결을 읽는 곳
   */
  public SqlDefinitionCatalog(
      SqlDefinitionRepository repository, ConnectionCatalog connections, SqlInspector inspector) {
    this.repository = Objects.requireNonNull(repository, "repository");
    this.connections = Objects.requireNonNull(connections, "connections");
    this.inspector = Objects.requireNonNull(inspector, "inspector");
  }

  /**
   * 새 정의를 새 ID(UUID v4)와 버전 1 로 저장한다.
   *
   * @throws SqlDefinitionException INVALID_DEFINITION (없는 연결도), INVALID_PARAMETER_DEFINITION,
   *     SQL_REJECTED, PARAMETER_MISMATCH, CODE_TAKEN, STORE_BUSY, STORE_FAILED
   * @throws ConnectionCatalogException STORED_CONNECTION_INVALID
   */
  public SqlDefinition create(SqlDefinitionInput input) {
    SqlDefinitionContent content = Objects.requireNonNull(input, "input").toContent();
    SqlDefinitionId id = new SqlDefinitionId(UUID.randomUUID().toString());
    return save(id, content, type -> repository.create(id, type, content));
  }

  /**
   * 지금 버전을 읽는다.
   *
   * @throws SqlDefinitionException NOT_FOUND, STORED_DEFINITION_INVALID, STORE_BUSY, STORE_FAILED
   */
  public SqlDefinition get(SqlDefinitionId id) {
    StoredSqlDefinitionRow row = find(id);
    return new SqlDefinition(id, row.version(), readBack(row), row.createdAt(), row.savedAt());
  }

  /**
   * 모든 정의의 지금 버전을 코드 순으로 읽는다. SQL 과 파라미터는 읽지 않으므로, 그것만 규칙을 어긴 정의는 여기서 멀쩡해 보이고 {@link #get} 이 거부한다.
   *
   * @return 보이는 값이 규칙을 어긴 정의도 빠지지 않는다. 그 줄에는 ID 와 버전만 있고 나머지는 null 이다. 버전이 1 보다 작으면 버전도 읽지 못한 것이다
   * @throws SqlDefinitionException STORE_BUSY, STORE_FAILED
   */
  public List<StoredSqlDefinitionSummary> list() {
    return checked(inStore(repository::findAll));
  }

  /**
   * 내용 전체를 다음 버전으로 저장한다. 내용이 그대로여도 버전은 하나 는다. 지금 내용이 규칙을 어긴 정의도 고친다. 만든 시각을 읽지 못하는 정의만 고칠 수 없다
   * (STORED_DEFINITION_INVALID, 필드 {@code createdAt}).
   *
   * @param expectedVersion 부른 쪽이 읽은 지금 버전
   * @throws SqlDefinitionException NOT_FOUND, VERSION_CONFLICT, STORED_DEFINITION_INVALID, 그리고
   *     {@link #create} 의 것 모두
   * @throws ConnectionCatalogException STORED_CONNECTION_INVALID
   */
  public SqlDefinition update(SqlDefinitionId id, long expectedVersion, SqlDefinitionInput input) {
    Objects.requireNonNull(id, "id");
    SqlDefinitionContent content = Objects.requireNonNull(input, "input").toContent();
    long version = find(id).version();
    // 버전의 행을 잃은 정의는 여기서 버전을 알 수 없다 (1 보다 작다). 고칠 수 있어야 하므로 저장소가 견주게 둔다.
    if (version >= 1 && version != expectedVersion) {
      throw SqlDefinitionException.of(Kind.VERSION_CONFLICT);
    }
    return save(id, content, type -> repository.update(id, expectedVersion, type, content));
  }

  /**
   * 정의를 모든 버전과 함께 지운다. 규칙을 어긴 정의도 지운다.
   *
   * @param expectedVersion 부른 쪽이 읽은 지금 버전
   * @throws SqlDefinitionException NOT_FOUND, VERSION_CONFLICT, STORE_BUSY, STORE_FAILED
   */
  public void delete(SqlDefinitionId id, long expectedVersion) {
    Objects.requireNonNull(id, "id");
    inStore(
        () -> {
          repository.delete(id, expectedVersion);
          return null;
        });
  }

  /**
   * 정의의 모든 버전을 새것부터 읽는다. 보이는 값이 규칙을 어긴 버전은 {@link #list()} 와 같게 보인다.
   *
   * @return 버전의 행을 모두 잃은 정의면 비어 있다
   * @throws SqlDefinitionException NOT_FOUND, STORE_BUSY, STORE_FAILED
   */
  public List<StoredSqlDefinitionSummary> versions(SqlDefinitionId id) {
    Objects.requireNonNull(id, "id");
    List<StoredSqlDefinitionSummary> versions = checked(inStore(() -> repository.findVersions(id)));
    if (versions.isEmpty()) {
      find(id);
    }
    return versions;
  }

  /**
   * 정의의 버전 하나를 읽는다.
   *
   * @throws SqlDefinitionException NOT_FOUND (그 번호의 버전이 없을 때도), STORED_DEFINITION_INVALID,
   *     STORE_BUSY, STORE_FAILED
   */
  public SqlDefinitionVersion version(SqlDefinitionId id, long version) {
    Objects.requireNonNull(id, "id");
    StoredSqlDefinitionRow row = found(inStore(() -> repository.findVersion(id, version)));
    return new SqlDefinitionVersion(row.version(), readBack(row), row.savedAt());
  }

  // ---- 저장 ----

  private SqlDefinition save(
      SqlDefinitionId id, SqlDefinitionContent content, Function<DatabaseType, Saved> write) {
    Saved saved =
        inStore(
            () -> {
              try {
                return writeInspected(content, write);
              } catch (SqlDefinitionStoreException failure) {
                if (failure.kind() != SqlDefinitionStoreException.Kind.CONNECTION_TYPE_CHANGED) {
                  throw failure;
                }
                return writeInspected(content, write);
              }
            });
    return new SqlDefinition(id, saved.version(), content, saved.createdAt(), saved.savedAt());
  }

  /** 연결의 지금 종류로 SQL 을 검사하고 파라미터를 견준 다음 쓴다. */
  private Saved writeInspected(SqlDefinitionContent content, Function<DatabaseType, Saved> write) {
    DatabaseType type = connectionType(content.connectionId());
    SqlInspection inspection =
        Objects.requireNonNull(inspector.inspect(type, content.sql()), "inspector.inspect()");
    if (!inspection.accepted()) {
      throw SqlDefinitionException.sqlRejected(inspection.reason().orElseThrow());
    }
    SqlParameterMatch.of(NamedParameterSql.parse(type, content.sql()), content.parameters())
        .requireMatch();
    return write.apply(type);
  }

  private DatabaseType connectionType(ConnectionId id) {
    try {
      return connections.get(id).settings().type();
    } catch (ConnectionCatalogException failure) {
      throw switch (failure.kind()) {
        case NOT_FOUND -> SqlDefinitionException.unknownConnection();
        case STORE_BUSY -> SqlDefinitionException.of(Kind.STORE_BUSY);
        case STORE_FAILED -> SqlDefinitionException.of(Kind.STORE_FAILED);
        default -> failure;
      };
    }
  }

  // ---- 읽기 ----

  private StoredSqlDefinitionRow find(SqlDefinitionId id) {
    Objects.requireNonNull(id, "id");
    return found(inStore(() -> repository.find(id)));
  }

  private static StoredSqlDefinitionRow found(Optional<StoredSqlDefinitionRow> row) {
    return row.orElseThrow(() -> SqlDefinitionException.of(Kind.NOT_FOUND));
  }

  /** 읽은 행에서 정의의 내용을 다시 만든다. 규칙을 어겼으면 STORED_DEFINITION_INVALID (필드와 파라미터의 자리만). */
  private static SqlDefinitionContent readBack(StoredSqlDefinitionRow row) {
    if (!row.unreadable().isEmpty()) {
      Unreadable first = row.unreadable().get(0);
      throw SqlDefinitionException.storedInvalid(first.field(), first.parameterPosition());
    }
    try {
      return row.values().toContent();
    } catch (SqlDefinitionException invalid) {
      throw invalid.asStored();
    }
  }

  private static List<StoredSqlDefinitionSummary> checked(List<StoredSqlDefinitionSummary> rows) {
    return rows.stream().map(SqlDefinitionCatalog::checked).toList();
  }

  /** 보이는 값이 모두 규칙에 맞으면 그대로, 아니면 ID 와 버전만 남긴다. */
  private static StoredSqlDefinitionSummary checked(StoredSqlDefinitionSummary row) {
    if (row.version() >= 1 && row.enabled() != null && row.savedAt() != null) {
      try {
        new SqlDefinitionId(row.definitionId());
        SqlDefinitionInput.requireListable(
            row.code(), row.name(), row.description(), row.connectionId());
        return row;
      } catch (IllegalArgumentException | SqlDefinitionException damaged) {
        // 아래에서 ID 와 버전만 남긴다.
      }
    }
    return new StoredSqlDefinitionSummary(
        row.definitionId(), row.version(), null, null, null, null, null, null);
  }

  // ---- 저장소의 실패 ----

  private static <T> T inStore(Supplier<T> call) {
    try {
      return call.get();
    } catch (SqlDefinitionStoreException failure) {
      throw storeFailure(failure.kind());
    }
  }

  /** 저장소 실패의 분류. 원인 예외는 붙이지 않는다. */
  private static SqlDefinitionException storeFailure(SqlDefinitionStoreException.Kind kind) {
    return switch (kind) {
      case NOT_FOUND -> SqlDefinitionException.of(Kind.NOT_FOUND);
      case VERSION_CONFLICT -> SqlDefinitionException.of(Kind.VERSION_CONFLICT);
      case CREATED_AT_UNREADABLE -> SqlDefinitionException.storedInvalid("createdAt", 0);
      case CONNECTION_MISSING -> SqlDefinitionException.unknownConnection();
      case CODE_TAKEN -> SqlDefinitionException.of(Kind.CODE_TAKEN);
      // 다시 검사하는 동안 종류가 또 바뀌었다.
      case CONNECTION_TYPE_CHANGED, BUSY -> SqlDefinitionException.of(Kind.STORE_BUSY);
      case FAILED -> SqlDefinitionException.of(Kind.STORE_FAILED);
    };
  }
}
