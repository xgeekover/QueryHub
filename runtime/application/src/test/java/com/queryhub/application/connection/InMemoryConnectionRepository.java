package com.queryhub.application.connection;

import com.queryhub.domain.connection.ConnectionId;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 메모리 안의 {@link ConnectionRepository} (테스트용). 포트의 Javadoc 이 정한 실패 분류를 그대로 따른다: 이름 키가 겹치면
 * NAME_TAKEN, 같은 ID 를 다시 넣으면 FAILED, 없는 행은 NOT_FOUND, 버전이 다르면 VERSION_CONFLICT, SQL 정의가 쓰는 행
 * ({@link #use})을 지우거나 DB 종류를 바꾸면 IN_USE, 비밀번호만 바꾸기는 버전이나 저장 값이 다르면 false. 값은 검사하지 않으므로 {@link
 * #putRaw} 로 저장소 밖에서 고친 행(도메인 규칙을 어긴 행)을 둘 수 있다.
 *
 * <p>호출은 모두 {@link #calls()} 와 함께 쓰는 사건 기록({@code events})에 남는다. {@link #failNext} 로 다음 호출 하나를 정한
 * 분류로 실패시킨다. 실패한 쓰기는 아무것도 바꾸지 않는다.
 *
 * <p>조회와 SQL 정의의 유스케이스 시험(application.query, application.sqldefinition)도 쓰므로 그 시험이 부르는 것만 public
 * 이다.
 */
public final class InMemoryConnectionRepository implements ConnectionRepository {

  /** 실패시킬 수 있는 메서드. */
  public enum Method {
    INSERT,
    FIND,
    FIND_ALL,
    UPDATE,
    REPLACE_PASSWORD,
    DELETE
  }

  private final Map<ConnectionId, StoredConnectionRow> rows = new LinkedHashMap<>();
  private final Set<ConnectionId> used = new HashSet<>();
  private final List<Method> calls = new ArrayList<>();
  private final Map<Method, ConnectionStoreException.Kind> failures = new EnumMap<>(Method.class);
  private final Consumer<String> events;
  private Runnable beforeReplace = () -> {};
  private Instant now = Instant.parse("2026-11-28T00:00:00Z");

  public InMemoryConnectionRepository(Consumer<String> events) {
    this.events = Objects.requireNonNull(events, "events");
  }

  @Override
  public StoredConnectionRow insert(ConnectionId id, StoredConnectionRow.Values values) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(values, "values");
    enter(Method.INSERT);
    if (rows.containsKey(id)) {
      throw new ConnectionStoreException(ConnectionStoreException.Kind.FAILED);
    }
    requireNameKeyFree(id, values);
    Instant at = tick();
    StoredConnectionRow row = new StoredConnectionRow(id, values, 1, at, at);
    rows.put(id, row);
    return row;
  }

  @Override
  public Optional<StoredConnectionRow> find(ConnectionId id) {
    Objects.requireNonNull(id, "id");
    enter(Method.FIND);
    return Optional.ofNullable(rows.get(id));
  }

  @Override
  public List<StoredConnectionRow> findAll() {
    enter(Method.FIND_ALL);
    List<StoredConnectionRow> all = new ArrayList<>(rows.values());
    all.sort(
        Comparator.comparing((StoredConnectionRow row) -> row.values().nameKey())
            .thenComparing(row -> row.connectionId().value()));
    return all;
  }

  @Override
  public StoredConnectionRow update(
      ConnectionId id, long expectedVersion, StoredConnectionRow.Values values) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(values, "values");
    enter(Method.UPDATE);
    StoredConnectionRow current = rows.get(id);
    if (current == null) {
      throw new ConnectionStoreException(ConnectionStoreException.Kind.NOT_FOUND);
    }
    if (current.version() != expectedVersion) {
      throw new ConnectionStoreException(ConnectionStoreException.Kind.VERSION_CONFLICT);
    }
    if (used.contains(id) && !values.databaseType().equals(current.values().databaseType())) {
      throw new ConnectionStoreException(ConnectionStoreException.Kind.IN_USE);
    }
    requireNameKeyFree(id, values);
    StoredConnectionRow row =
        new StoredConnectionRow(id, values, current.version() + 1, current.createdAt(), tick());
    rows.put(id, row);
    return row;
  }

  @Override
  public boolean replaceEncryptedPassword(
      ConnectionId id, long expectedVersion, String expectedEncrypted, String newEncrypted) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(expectedEncrypted, "expectedEncrypted");
    Objects.requireNonNull(newEncrypted, "newEncrypted");
    enter(Method.REPLACE_PASSWORD);
    beforeReplace.run();
    StoredConnectionRow current = rows.get(id);
    if (current == null
        || current.version() != expectedVersion
        || !current.values().encryptedPassword().equals(expectedEncrypted)) {
      return false;
    }
    StoredConnectionRow.Values v = current.values();
    StoredConnectionRow.Values replaced =
        new StoredConnectionRow.Values(
            v.name(),
            v.nameKey(),
            v.databaseType(),
            v.host(),
            v.port(),
            v.databaseName(),
            v.username(),
            v.connectTimeoutMillis(),
            v.maxPoolSize(),
            v.enabled(),
            v.options(),
            newEncrypted);
    // JdbcConnectionRepository 와 같다: 버전만 늘고 updated_at 은 그대로다.
    rows.put(
        id,
        new StoredConnectionRow(
            id, replaced, current.version() + 1, current.createdAt(), current.updatedAt()));
    return true;
  }

  @Override
  public void delete(ConnectionId id) {
    Objects.requireNonNull(id, "id");
    enter(Method.DELETE);
    if (!rows.containsKey(id)) {
      throw new ConnectionStoreException(ConnectionStoreException.Kind.NOT_FOUND);
    }
    if (used.contains(id)) {
      throw new ConnectionStoreException(ConnectionStoreException.Kind.IN_USE);
    }
    rows.remove(id);
  }

  // ---- 테스트 도우미 ----

  /** 저장소 밖에서 행을 바꾼다 (직접 SQL 에 해당). 호출 기록에 남지 않는다. */
  void putRaw(StoredConnectionRow row) {
    rows.put(row.connectionId(), row);
  }

  /** 저장소 밖에서 한 행의 값만 바꾼다. 버전과 시각은 그대로다. */
  public void replaceValues(ConnectionId id, StoredConnectionRow.Values values) {
    StoredConnectionRow current = Objects.requireNonNull(rows.get(id), "row");
    putRaw(
        new StoredConnectionRow(
            id, values, current.version(), current.createdAt(), current.updatedAt()));
  }

  /** SQL 정의가 이 접속을 쓰게 한다. 호출 기록에 남지 않는다. */
  void use(ConnectionId id) {
    used.add(id);
  }

  /** 이 접속을 쓰는 SQL 정의를 모두 지운 것과 같다. */
  void release(ConnectionId id) {
    used.remove(id);
  }

  /** 지금 저장된 행 (호출 기록에 남지 않는다). */
  public Optional<StoredConnectionRow> row(ConnectionId id) {
    return Optional.ofNullable(rows.get(id));
  }

  int size() {
    return rows.size();
  }

  /**
   * replaceEncryptedPassword 를 부를 때마다 행을 보기 전에 이것을 돌린다 (호출 기록과 failNext 다음). 다시 암호화가 행을 읽은 뒤와 쓰기 전
   * 사이의 다른 쓰기, 또는 중간에 멈춘 실행(예외)을 흉내 낸다.
   */
  void beforeReplace(Runnable action) {
    beforeReplace = Objects.requireNonNull(action, "action");
  }

  /** 다음 그 메서드 호출 하나를 이 분류로 실패시킨다 (아무것도 바꾸지 않고). */
  public void failNext(Method method, ConnectionStoreException.Kind kind) {
    failures.put(method, kind);
  }

  /** 지금까지의 호출 (실패한 호출 포함). */
  public List<Method> calls() {
    return List.copyOf(calls);
  }

  /** 쓰기 호출(insert, update, replaceEncryptedPassword, delete) 수. 실패한 호출도 센다. */
  long writes() {
    return calls.stream()
        .filter(
            call ->
                call == Method.INSERT
                    || call == Method.UPDATE
                    || call == Method.REPLACE_PASSWORD
                    || call == Method.DELETE)
        .count();
  }

  void clearCalls() {
    calls.clear();
  }

  private void enter(Method method) {
    calls.add(method);
    events.accept("repository." + method);
    ConnectionStoreException.Kind failure = failures.remove(method);
    if (failure != null) {
      throw new ConnectionStoreException(failure);
    }
  }

  private void requireNameKeyFree(ConnectionId id, StoredConnectionRow.Values values) {
    for (StoredConnectionRow other : rows.values()) {
      if (!other.connectionId().equals(id) && other.values().nameKey().equals(values.nameKey())) {
        throw new ConnectionStoreException(ConnectionStoreException.Kind.NAME_TAKEN);
      }
    }
  }

  private Instant tick() {
    now = now.plus(Duration.ofSeconds(1));
    return now;
  }
}
