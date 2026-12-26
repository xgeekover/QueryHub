package com.queryhub.adapter.metadata.sqldefinition;

import com.queryhub.adapter.metadata.StoreFailures;
import com.queryhub.adapter.metadata.StoreTimestamps;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.queryhub.application.sqldefinition.SqlDefinitionStoreException;
import com.queryhub.application.sqldefinition.SqlDefinitionStoreException.Kind;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow.Unreadable;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionSummary;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlCode;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import com.queryhub.domain.sqldefinition.SqlParameterDefinition;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/**
 * {@link SqlDefinitionRepository} 의 JDBC 구현 (Flyway V3 의 세 테이블, P2-06b).
 *
 * <ul>
 *   <li>쓰기는 주입받은 {@link TransactionOperations} 의 트랜잭션 하나다. 저장소는 transaction_mode=IMMEDIATE 라서 시작할 때
 *       쓰기 잠금을 잡는다. 트랜잭션은 {@code JdbcConnectionRepository.transactionManager} 의 관리자로 돌려야 한다. 그 까닭과,
 *       롤백이 드물게 {@code BUSY} 로 끝나는 것은 그 클래스에 적었다.
 *   <li>포트의 분류는 모두 쓰기 전에 직접 본다. 드라이버의 결과 코드는 모든 제약에서 같아서, 실패한 뒤에는 무엇이 막았는지 가릴 수 없다. 그래서 검사를 통과했는데
 *       V3 의 트리거나 제약이 막으면 {@code FAILED} 이고 아무것도 쓰지 않는다. 손으로 넣고 공개하지 않은 다음 버전이 남아 있을 때가 그렇다.
 *   <li>저장은 V3 가 정한 순서로 쓴다: (만들 때만 정의), 버전, 파라미터, 그리고 정의를 그 버전으로 옮겨 공개한다.
 *   <li>읽기는 자동 커밋의 문장 하나다. 읽기 전용 트랜잭션도 쓰기 잠금을 잡으므로 쓰지 않고, 둘로 나누면 그 사이의 삭제나 저장 때문에 반쪽을 읽을 수 있다.
 *   <li>공개하지 않은 버전은 읽지 않는다.
 * </ul>
 *
 * <p>정의 하나를 읽는 문장은 정의, 버전, 파라미터를 이어서 파라미터마다 한 행을 낸다. SQL 원문은 첫 행에만 있고 나머지 행에서는 NULL 이다: CASE 의 고르지
 * 않은 갈래는 계산하지 않으므로 SQLite 도 원문을 한 번만 읽는다. 되풀이되는 나머지 열은 짧다.
 */
public final class JdbcSqlDefinitionRepository implements SqlDefinitionRepository {

  // 뒤에 버전을 고르는 조건이 붙는다. 정의가 가리키는 버전의 행이 없어도 정의는 나오도록 LEFT JOIN 이다.
  private static final String SELECT_ROWS =
      "SELECT d.created_at, v.version, v.sql_code, v.sql_name, v.description, v.connection_id,"
          + " v.enabled, v.parameter_count, v.saved_at,"
          + " CASE WHEN p.position IS (SELECT MIN(f.position) FROM sql_parameter f"
          + " WHERE f.definition_id = v.definition_id AND f.version = v.version)"
          + " THEN v.sql_content END AS sql_content,"
          + " p.position, p.parameter_name, p.data_type, p.required, p.multiple, p.default_value,"
          + " p.description AS parameter_description, p.validation_rule"
          + " FROM sql_definition d"
          + " LEFT JOIN sql_definition_version v"
          + " ON v.definition_id = d.definition_id AND v.version = %s"
          + " LEFT JOIN sql_parameter p"
          + " ON p.definition_id = v.definition_id AND p.version = v.version"
          + " WHERE d.definition_id = :id%s ORDER BY p.position";

  static final String FIND = SELECT_ROWS.formatted("d.current_version", "");

  static final String FIND_VERSION =
      SELECT_ROWS.formatted(":version", " AND v.version <= d.current_version");

  private static final String SUMMARY_COLUMNS =
      ", v.sql_code, v.sql_name, v.description, v.connection_id, v.enabled, v.saved_at";

  private static final String FIND_VERSIONS =
      "SELECT v.definition_id, v.version"
          + SUMMARY_COLUMNS
          + " FROM sql_definition d"
          + " JOIN sql_definition_version v"
          + " ON v.definition_id = d.definition_id AND v.version <= d.current_version"
          + " WHERE d.definition_id = :id ORDER BY v.version DESC";

  // 버전의 행이 없는 정의도 나온다. 버전은 정의의 것이라서 그 정의도 지울 수 있다.
  private static final String FIND_ALL =
      "SELECT d.definition_id, d.current_version AS version"
          + SUMMARY_COLUMNS
          + " FROM sql_definition d"
          + " LEFT JOIN sql_definition_version v"
          + " ON v.definition_id = d.definition_id AND v.version = d.current_version"
          + " ORDER BY d.sql_code COLLATE NOCASE";

  private static final String CURRENT =
      "SELECT current_version, created_at FROM sql_definition WHERE definition_id = :id";

  private static final String CONNECTION_TYPE =
      "SELECT database_type FROM database_connection WHERE connection_id = :connectionId";

  // 그 정의 자신은 빼고 본다: 자기 코드의 대소문자만 바꾸는 것은 허용한다.
  private static final String CODE_TAKEN =
      "SELECT COUNT(*) FROM sql_definition"
          + " WHERE sql_code = :code COLLATE NOCASE AND definition_id <> :id";

  private static final String INSERT_DEFINITION =
      "INSERT INTO sql_definition (definition_id, sql_code, connection_id, current_version,"
          + " created_at) VALUES (:id, :code, :connectionId, 0, :now)";

  private static final String INSERT_VERSION =
      "INSERT INTO sql_definition_version (definition_id, version, sql_code, sql_name, description,"
          + " connection_id, database_type, enabled, parameter_count, saved_at, sql_content)"
          + " VALUES (:id, :version, :code, :name, :description, :connectionId, :databaseType,"
          + " :enabled, :parameterCount, :now, :sql)";

  private static final String INSERT_PARAMETER =
      "INSERT INTO sql_parameter (definition_id, version, position, parameter_name, data_type,"
          + " required, multiple, default_value, description, validation_rule)"
          + " VALUES (:id, :version, :position, :name, :dataType, :required, :multiple,"
          + " :defaultValue, :description, :validationRule)";

  private static final String PUBLISH =
      "UPDATE sql_definition SET current_version = :version, sql_code = :code,"
          + " connection_id = :connectionId WHERE definition_id = :id";

  // 버전과 파라미터는 외래 키의 ON DELETE CASCADE 가 지운다. 드라이버의 행 수에는 함께 지운 행도 들어가므로 보지 않는다.
  private static final String DELETE = "DELETE FROM sql_definition WHERE definition_id = :id";

  private static final System.Logger LOG =
      System.getLogger(JdbcSqlDefinitionRepository.class.getName());

  private final JdbcClient jdbcClient;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * @param jdbcClient Metadata 저장소 풀의 JdbcClient
   * @param transactions 같은 풀(DataSource)의 트랜잭션. 쓰기 하나마다 한 번 쓴다
   * @param clock created_at, saved_at 의 시각
   */
  public JdbcSqlDefinitionRepository(
      JdbcClient jdbcClient, TransactionOperations transactions, Clock clock) {
    this.jdbcClient = Objects.requireNonNull(jdbcClient, "jdbcClient");
    this.transactions = Objects.requireNonNull(transactions, "transactions");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  @Override
  public Saved create(
      SqlDefinitionId id, DatabaseType inspectedType, SqlDefinitionContent content) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(inspectedType, "inspectedType");
    Objects.requireNonNull(content, "content");
    return inTransaction(
        () -> {
          if (current(id).isPresent()) {
            throw new SqlDefinitionStoreException(Kind.FAILED);
          }
          requireConnection(content.connectionId(), inspectedType);
          requireFreeCode(id, content.code());
          String now = StoreTimestamps.format(clock.instant());
          jdbcClient
              .sql(INSERT_DEFINITION)
              .param("id", id.value())
              .param("code", content.code().value())
              .param("connectionId", content.connectionId().value())
              .param("now", now)
              .update();
          publish(id, 1, inspectedType, content, now);
          return new Saved(1, instant(now), instant(now));
        });
  }

  @Override
  public Saved update(
      SqlDefinitionId id,
      long expectedVersion,
      DatabaseType inspectedType,
      SqlDefinitionContent content) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(inspectedType, "inspectedType");
    Objects.requireNonNull(content, "content");
    return inTransaction(
        () -> {
          Instant createdAt = instant(requireCurrent(id, expectedVersion).createdAt());
          if (createdAt == null) {
            throw new SqlDefinitionStoreException(Kind.CREATED_AT_UNREADABLE);
          }
          requireConnection(content.connectionId(), inspectedType);
          requireFreeCode(id, content.code());
          String now = StoreTimestamps.format(clock.instant());
          long next = expectedVersion + 1;
          publish(id, next, inspectedType, content, now);
          return new Saved(next, createdAt, instant(now));
        });
  }

  @Override
  public void delete(SqlDefinitionId id, long expectedVersion) {
    Objects.requireNonNull(id, "id");
    inTransaction(
        () -> {
          requireCurrent(id, expectedVersion);
          return jdbcClient.sql(DELETE).param("id", id.value()).update();
        });
  }

  @Override
  public Optional<StoredSqlDefinitionRow> find(SqlDefinitionId id) {
    Objects.requireNonNull(id, "id");
    return readOne(id, jdbcClient.sql(FIND));
  }

  @Override
  public Optional<StoredSqlDefinitionRow> findVersion(SqlDefinitionId id, long version) {
    Objects.requireNonNull(id, "id");
    return readOne(id, jdbcClient.sql(FIND_VERSION).param("version", version));
  }

  @Override
  public List<StoredSqlDefinitionSummary> findVersions(SqlDefinitionId id) {
    Objects.requireNonNull(id, "id");
    return guarded(
        () ->
            jdbcClient
                .sql(FIND_VERSIONS)
                .param("id", id.value())
                .query((rs, rowNum) -> summary(rs))
                .list());
  }

  @Override
  public List<StoredSqlDefinitionSummary> findAll() {
    return guarded(() -> jdbcClient.sql(FIND_ALL).query((rs, rowNum) -> summary(rs)).list());
  }

  // ---- 쓰기: 모두 쓰기 트랜잭션 안에서 부른다 ----

  private Optional<Current> current(SqlDefinitionId id) {
    return jdbcClient
        .sql(CURRENT)
        .param("id", id.value())
        .query((rs, rowNum) -> new Current(rs.getLong(1), rs.getString(2)))
        .optional();
  }

  private Current requireCurrent(SqlDefinitionId id, long expectedVersion) {
    Current current =
        current(id).orElseThrow(() -> new SqlDefinitionStoreException(Kind.NOT_FOUND));
    if (current.version() != expectedVersion) {
      throw new SqlDefinitionStoreException(Kind.VERSION_CONFLICT);
    }
    return current;
  }

  private void requireConnection(ConnectionId connectionId, DatabaseType inspectedType) {
    String type =
        jdbcClient
            .sql(CONNECTION_TYPE)
            .param("connectionId", connectionId.value())
            .query(String.class)
            .optional()
            .orElseThrow(() -> new SqlDefinitionStoreException(Kind.CONNECTION_MISSING));
    if (!type.equals(inspectedType.name())) {
      throw new SqlDefinitionStoreException(Kind.CONNECTION_TYPE_CHANGED);
    }
  }

  private void requireFreeCode(SqlDefinitionId id, SqlCode code) {
    long others =
        jdbcClient
            .sql(CODE_TAKEN)
            .param("id", id.value())
            .param("code", code.value())
            .query(Long.class)
            .single();
    if (others > 0) {
      throw new SqlDefinitionStoreException(Kind.CODE_TAKEN);
    }
  }

  /** 버전 하나와 그 파라미터를 넣고 정의를 그 버전으로 옮긴다. */
  private void publish(
      SqlDefinitionId id,
      long version,
      DatabaseType inspectedType,
      SqlDefinitionContent content,
      String now) {
    jdbcClient
        .sql(INSERT_VERSION)
        .param("id", id.value())
        .param("version", version)
        .param("code", content.code().value())
        .param("name", content.name())
        .param("description", content.description(), Types.VARCHAR)
        .param("connectionId", content.connectionId().value())
        .param("databaseType", inspectedType.name())
        .param("enabled", content.enabled() ? 1 : 0)
        .param("parameterCount", content.parameters().size())
        .param("now", now)
        .param("sql", content.sql())
        .update();
    int position = 0;
    for (SqlParameterDefinition parameter : content.parameters()) {
      position++;
      jdbcClient
          .sql(INSERT_PARAMETER)
          .param("id", id.value())
          .param("version", version)
          .param("position", position)
          .param("name", parameter.name().value())
          .param("dataType", parameter.dataType().name())
          .param("required", parameter.required() ? 1 : 0)
          .param("multiple", parameter.multiple() ? 1 : 0)
          .param("defaultValue", parameter.defaultValue(), Types.VARCHAR)
          .param("description", parameter.description(), Types.VARCHAR)
          .param(
              "validationRule", ValidationRuleJson.write(parameter.validationRule()), Types.VARCHAR)
          .update();
    }
    jdbcClient
        .sql(PUBLISH)
        .param("id", id.value())
        .param("version", version)
        .param("code", content.code().value())
        .param("connectionId", content.connectionId().value())
        .update();
  }

  // ---- 읽기: 값의 규칙은 보지 않는다 ----

  private static Optional<StoredSqlDefinitionRow> readOne(
      SqlDefinitionId id, JdbcClient.StatementSpec statement) {
    ResultSetExtractor<Optional<StoredSqlDefinitionRow>> extractor = rs -> row(id, rs);
    return guarded(() -> statement.param("id", id.value()).query(extractor));
  }

  /** 파라미터마다 한 행인 결과를 모은다. 파라미터가 없으면 파라미터의 열이 모두 NULL 인 한 행이다. */
  private static Optional<StoredSqlDefinitionRow> row(SqlDefinitionId id, ResultSet rs)
      throws SQLException {
    if (!rs.next()) {
      return Optional.empty();
    }
    List<Unreadable> unreadable = new ArrayList<>();
    long version = rs.getLong("version");
    if (version < 1) {
      unreadable.add(new Unreadable("version", 0));
    }
    Instant createdAt = instant(rs.getString("created_at"));
    note(createdAt, "createdAt", 0, unreadable);
    Instant savedAt = instant(rs.getString("saved_at"));
    note(savedAt, "savedAt", 0, unreadable);
    Boolean enabled = flag(rs, "enabled");
    note(enabled, "enabled", 0, unreadable);
    String code = rs.getString("sql_code");
    String name = rs.getString("sql_name");
    String description = rs.getString("description");
    String connectionId = rs.getString("connection_id");
    String sql = rs.getString("sql_content");
    long parameterCount = rs.getLong("parameter_count");
    List<Parameter> parameters = new ArrayList<>();
    long last = 0;
    do {
      long position = rs.getLong("position");
      if (position > 0) {
        parameters.add(parameter(rs, parameters.size() + 1, unreadable));
        last = position;
      }
    } while (rs.next());
    if (parameters.size() != parameterCount || last != parameterCount) {
      unreadable.add(new Unreadable("parameters", 0));
    }
    return Optional.of(
        new StoredSqlDefinitionRow(
            id,
            version,
            new SqlDefinitionInput(
                code,
                name,
                description,
                connectionId,
                sql,
                Boolean.TRUE.equals(enabled),
                parameters),
            createdAt,
            savedAt,
            unreadable));
  }

  private static Parameter parameter(ResultSet rs, int position, List<Unreadable> unreadable)
      throws SQLException {
    Rule rule = null;
    try {
      rule = ValidationRuleJson.read(rs.getString("validation_rule"));
    } catch (IllegalArgumentException notARule) {
      unreadable.add(new Unreadable("validationRule", position));
    }
    Boolean required = flag(rs, "required");
    note(required, "required", position, unreadable);
    Boolean multiple = flag(rs, "multiple");
    note(multiple, "multiple", position, unreadable);
    return new Parameter(
        rs.getString("parameter_name"),
        rs.getString("data_type"),
        Boolean.TRUE.equals(required),
        Boolean.TRUE.equals(multiple),
        rs.getString("default_value"),
        rs.getString("parameter_description"),
        rule);
  }

  private static StoredSqlDefinitionSummary summary(ResultSet rs) throws SQLException {
    return new StoredSqlDefinitionSummary(
        rs.getString("definition_id"),
        rs.getLong("version"),
        rs.getString("sql_code"),
        rs.getString("sql_name"),
        rs.getString("description"),
        rs.getString("connection_id"),
        flag(rs, "enabled"),
        instant(rs.getString("saved_at")));
  }

  /** 읽지 못한 값(null)이면 그 자리를 적는다. */
  private static void note(Object value, String field, int position, List<Unreadable> unreadable) {
    if (value == null) {
      unreadable.add(new Unreadable(field, position));
    }
  }

  /** 0 이나 1 이 아니면 null. */
  private static Boolean flag(ResultSet rs, String column) throws SQLException {
    String value = rs.getString(column);
    return "1".equals(value) ? Boolean.TRUE : "0".equals(value) ? Boolean.FALSE : null;
  }

  /** 저장된 시각. 읽을 수 없거나 NULL 이면 null. */
  private static Instant instant(String text) {
    try {
      return text == null ? null : StoreTimestamps.parse(text);
    } catch (DateTimeException notATime) {
      return null;
    }
  }

  // ---- 트랜잭션과 실패 ----

  private <T> T inTransaction(Supplier<T> work) {
    return guarded(() -> transactions.execute(status -> work.get()));
  }

  private static <T> T guarded(Supplier<T> work) {
    return StoreFailures.translate(
        work,
        LOG,
        "SQL 정의",
        () -> new SqlDefinitionStoreException(Kind.BUSY),
        () -> new SqlDefinitionStoreException(Kind.FAILED));
  }

  /** 정의의 지금 상태. createdAt 은 저장된 글 그대로다. */
  private record Current(long version, String createdAt) {}
}
