package com.queryhub.application.sqldefinition;

import com.queryhub.application.sqldefinition.SqlDefinitionStoreException.Kind;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow.Unreadable;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlParameterDefinition;
import com.queryhub.domain.sqldefinition.ValidationRule;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * 메모리 안의 {@link SqlDefinitionRepository} (테스트용). 진짜 구현과 같은 답을 같은 차례로 내는지는 {@link
 * SqlDefinitionRepositoryContract} 가 둘에 똑같이 묻는다.
 *
 * <p>호출은 모두 사건 기록에 남는다 ({@code definitions.create} 처럼). 실패한 쓰기는 아무것도 바꾸지 않는다.
 */
public final class InMemorySqlDefinitionRepository implements SqlDefinitionRepository {

  // 버전의 행이 없는 정의를 읽은 것.
  private static final SqlDefinitionInput NOTHING =
      new SqlDefinitionInput(null, null, null, null, null, false, List.of());

  private static final List<Unreadable> LOST =
      List.of(
          new Unreadable("version", 0), new Unreadable("savedAt", 0), new Unreadable("enabled", 0));

  /**
   * 정의 하나.
   *
   * @param versions 버전마다 저장된 행. 행의 createdAt 은 쓰지 않는다
   */
  private record Definition(
      String code, long version, Instant createdAt, Map<Long, StoredSqlDefinitionRow> versions) {}

  private final Map<SqlDefinitionId, Definition> definitions = new HashMap<>();
  private final Function<ConnectionId, Optional<String>> connectionTypes;
  private final Consumer<String> events;
  private Instant now = Instant.parse("2026-12-25T00:00:00Z");
  private Kind nextFailure;
  private List<StoredSqlDefinitionSummary> rawSummaries;

  /**
   * @param connectionTypes 연결의 저장된 DB 종류. 연결이 없으면 빈 값
   */
  public InMemorySqlDefinitionRepository(
      Function<ConnectionId, Optional<String>> connectionTypes, Consumer<String> events) {
    this.connectionTypes = Objects.requireNonNull(connectionTypes, "connectionTypes");
    this.events = Objects.requireNonNull(events, "events");
  }

  @Override
  public Saved create(
      SqlDefinitionId id, DatabaseType inspectedType, SqlDefinitionContent content) {
    enter("create");
    if (definitions.containsKey(id)) {
      throw new SqlDefinitionStoreException(Kind.FAILED);
    }
    now = now.plus(Duration.ofSeconds(1));
    return save(id, new Definition(null, 0, now, Map.of()), inspectedType, content);
  }

  @Override
  public Saved update(
      SqlDefinitionId id,
      long expectedVersion,
      DatabaseType inspectedType,
      SqlDefinitionContent content) {
    enter("update");
    Definition current = requireCurrent(id, expectedVersion);
    if (current.createdAt == null) {
      throw new SqlDefinitionStoreException(Kind.CREATED_AT_UNREADABLE);
    }
    now = now.plus(Duration.ofSeconds(1));
    return save(id, current, inspectedType, content);
  }

  @Override
  public void delete(SqlDefinitionId id, long expectedVersion) {
    enter("delete");
    requireCurrent(id, expectedVersion);
    definitions.remove(id);
  }

  @Override
  public Optional<StoredSqlDefinitionRow> find(SqlDefinitionId id) {
    enter("find");
    Definition definition = definitions.get(id);
    if (definition == null) {
      return Optional.empty();
    }
    StoredSqlDefinitionRow row = definition.versions.get(definition.version);
    return Optional.of(
        read(
            definition,
            row != null ? row : new StoredSqlDefinitionRow(id, 0, NOTHING, null, null, LOST)));
  }

  @Override
  public Optional<StoredSqlDefinitionRow> findVersion(SqlDefinitionId id, long version) {
    enter("findVersion");
    return Optional.ofNullable(definitions.get(id))
        .flatMap(
            definition ->
                Optional.ofNullable(definition.versions.get(version))
                    .map(row -> read(definition, row)));
  }

  @Override
  public List<StoredSqlDefinitionSummary> findVersions(SqlDefinitionId id) {
    enter("findVersions");
    if (rawSummaries != null) {
      return rawSummaries;
    }
    Definition definition = definitions.get(id);
    return definition == null
        ? List.of()
        : definition.versions.values().stream()
            .sorted(Comparator.comparingLong(StoredSqlDefinitionRow::version).reversed())
            .map(row -> summary(id, row.version(), row))
            .toList();
  }

  @Override
  public List<StoredSqlDefinitionSummary> findAll() {
    enter("findAll");
    if (rawSummaries != null) {
      return rawSummaries;
    }
    return definitions.entrySet().stream()
        .sorted(Comparator.comparing(entry -> entry.getValue().code, String.CASE_INSENSITIVE_ORDER))
        .map(
            entry -> {
              Definition definition = entry.getValue();
              return summary(
                  entry.getKey(), definition.version, definition.versions.get(definition.version));
            })
        .toList();
  }

  // ---- 테스트 도우미 (호출 기록에 남지 않는다) ----

  /** 저장된 것 전부. 앞의 것과 견주어 아무것도 쓰지 않았는지 본다. */
  Object everything() {
    return Map.copyOf(definitions);
  }

  /** 저장소 밖에서 지금 버전의 행을 바꾼다. null 로 바꾸면 그 행이 없어진다. */
  void damage(SqlDefinitionId id, UnaryOperator<StoredSqlDefinitionRow> change) {
    Definition current = definitions.get(id);
    Map<Long, StoredSqlDefinitionRow> versions = new TreeMap<>(current.versions);
    versions.compute(current.version, (version, row) -> change.apply(row));
    definitions.put(id, new Definition(current.code, current.version, current.createdAt, versions));
  }

  /** 저장소 밖에서 만든 시각을 읽지 못하게 바꾼다. */
  void damageCreatedAt(SqlDefinitionId id) {
    Definition current = definitions.get(id);
    definitions.put(id, new Definition(current.code, current.version, null, current.versions));
  }

  /** 지금부터 두 목록이 저장된 것 대신 이 줄들을 돌려준다. */
  void showRaw(List<StoredSqlDefinitionSummary> rows) {
    rawSummaries = rows;
  }

  /** 다음 호출 하나를 이 분류로 실패시킨다. */
  void failNext(Kind kind) {
    nextFailure = kind;
  }

  // ---- 안쪽 ----

  private void enter(String method) {
    events.accept("definitions." + method);
    Kind failure = nextFailure;
    nextFailure = null;
    if (failure != null) {
      throw new SqlDefinitionStoreException(failure);
    }
  }

  private Definition requireCurrent(SqlDefinitionId id, long expectedVersion) {
    Definition current = definitions.get(id);
    if (current == null) {
      throw new SqlDefinitionStoreException(Kind.NOT_FOUND);
    }
    if (current.version != expectedVersion) {
      throw new SqlDefinitionStoreException(Kind.VERSION_CONFLICT);
    }
    return current;
  }

  private Saved save(
      SqlDefinitionId id, Definition current, DatabaseType type, SqlDefinitionContent content) {
    String stored =
        connectionTypes
            .apply(content.connectionId())
            .orElseThrow(() -> new SqlDefinitionStoreException(Kind.CONNECTION_MISSING));
    if (!stored.equals(type.name())) {
      throw new SqlDefinitionStoreException(Kind.CONNECTION_TYPE_CHANGED);
    }
    String code = content.code().value();
    definitions.forEach(
        (other, definition) -> {
          if (!other.equals(id) && definition.code.equalsIgnoreCase(code)) {
            throw new SqlDefinitionStoreException(Kind.CODE_TAKEN);
          }
        });
    long version = current.version + 1;
    Map<Long, StoredSqlDefinitionRow> versions = new TreeMap<>(current.versions);
    versions.put(
        version, new StoredSqlDefinitionRow(id, version, values(content), null, now, List.of()));
    definitions.put(id, new Definition(code, version, current.createdAt, versions));
    return new Saved(version, current.createdAt, now);
  }

  /** 저장된 행에 정의의 만든 시각을 붙인 것. 읽지 못한 값의 차례는 진짜 저장소와 같다: 버전 다음이다. */
  private static StoredSqlDefinitionRow read(Definition definition, StoredSqlDefinitionRow row) {
    List<Unreadable> unreadable = new ArrayList<>(row.unreadable());
    if (definition.createdAt == null) {
      unreadable.add(row.version() < 1 ? 1 : 0, new Unreadable("createdAt", 0));
    }
    return new StoredSqlDefinitionRow(
        row.id(), row.version(), row.values(), definition.createdAt, row.savedAt(), unreadable);
  }

  private static StoredSqlDefinitionSummary summary(
      SqlDefinitionId id, long version, StoredSqlDefinitionRow row) {
    SqlDefinitionInput values = row == null ? NOTHING : row.values();
    return new StoredSqlDefinitionSummary(
        id.value(),
        version,
        values.code(),
        values.name(),
        values.description(),
        values.connectionId(),
        row == null ? null : values.enabled(),
        row == null ? null : row.savedAt());
  }

  private static SqlDefinitionInput values(SqlDefinitionContent content) {
    return new SqlDefinitionInput(
        content.code().value(),
        content.name(),
        content.description(),
        content.connectionId().value(),
        content.sql(),
        content.enabled(),
        content.parameters().stream().map(InMemorySqlDefinitionRepository::values).toList());
  }

  private static SqlDefinitionInput.Parameter values(SqlParameterDefinition parameter) {
    ValidationRule rule = parameter.validationRule();
    return new SqlDefinitionInput.Parameter(
        parameter.name().value(),
        parameter.dataType().name(),
        parameter.required(),
        parameter.multiple(),
        parameter.defaultValue(),
        parameter.description(),
        new SqlDefinitionInput.Rule(
            rule.minLength(),
            rule.maxLength(),
            rule.pattern(),
            rule.min(),
            rule.max(),
            rule.allowedValues()));
  }
}
