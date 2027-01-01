package com.queryhub.application.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionPools;
import com.queryhub.application.connection.ConnectionStoreException;
import com.queryhub.application.connection.DatabaseProvider;
import com.queryhub.application.connection.InMemoryConnectionRepository;
import com.queryhub.application.connection.StoredConnectionRow;
import com.queryhub.application.connection.TestConnectionUseCase;
import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow.Unreadable;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.TlsModeOrder;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.ParameterName;
import com.queryhub.domain.sql.SqlRejectionReason;
import com.queryhub.domain.sqldefinition.SqlDefinition;
import com.queryhub.domain.sqldefinition.SqlDefinitionException;
import com.queryhub.domain.sqldefinition.SqlDefinitionException.Kind;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionVersion;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * P2-06b AC13, AC16, AC21: 메모리 저장소와 가짜 검사기로 저장의 차례, 연결의 경쟁, 규칙을 어긴 저장된 정의를 본다. 메모리 저장소가 진짜와 같은 답을
 * 내는지는 SqlDefinitionRepositoryContract 가 본다.
 *
 * <p>처음 상태: 연결 pg(PostgreSQL), maria(MariaDB)와 정의 둘. {@link #id} 는 코드 first, 버전 1 이고 다른 하나의 코드는
 * taken 이다. 암호기와 풀은 부르면 실패한다: 저장은 비밀번호를 풀지도 업무 DB 에 닿지도 않는다.
 */
class SqlDefinitionCatalogTest {

  private static final ConnectionId PG = new ConnectionId("pg");
  private static final ConnectionId MARIA = new ConnectionId("maria");
  private static final SqlDefinitionId MISSING = new SqlDefinitionId("missing");

  // 사건 기록의 글.
  private static final String READ = "definitions.find";
  private static final String CONNECTION = "repository.FIND";
  private static final String INSPECT_PG = "inspect.POSTGRESQL";
  private static final String INSPECT_MARIA = "inspect.MARIADB";
  private static final String CREATE = "definitions.create";
  private static final String UPDATE = "definitions.update";

  private final List<String> events = new ArrayList<>();
  private final InMemoryConnectionRepository connections =
      new InMemoryConnectionRepository(events::add);
  private final InMemorySqlDefinitionRepository repository =
      new InMemorySqlDefinitionRepository(
          id -> connections.row(id).map(row -> row.values().databaseType()), events::add);
  private final FakeInspector inspector = new FakeInspector();
  private final SqlDefinitionCatalog catalog =
      new SqlDefinitionCatalog(
          repository,
          new ConnectionCatalog(
              connections,
              untouchable(SecretCipher.class),
              new TestConnectionUseCase(
                  List.of(
                      new FakeProvider(DatabaseType.POSTGRESQL),
                      new FakeProvider(DatabaseType.MARIADB))),
              untouchable(ConnectionPools.class)),
          inspector);

  private SqlDefinitionId id;
  private Object before;

  @BeforeEach
  void twoConnectionsAndTwoDefinitions() {
    connections.insert(PG, connection("pg", "POSTGRESQL", true));
    connections.insert(MARIA, connection("maria", "MARIADB", true));
    id = catalog.create(input("first", "pg", "SELECT 1")).id();
    catalog.create(input("taken", "pg", "SELECT 2"));
    events.clear();
    inspector.sqls.clear();
    before = repository.everything();
  }

  // ---- 저장 ----

  @Test
  void aNewDefinitionIsInspectedAsWrittenAndSavedAsVersionOne() {
    String sql = "SELECT a,\r\n\tb  \nFROM t WHERE a = :p AND b IN (:ids) \n ";
    SqlDefinitionInput input =
        new SqlDefinitionInput(
            "Code",
            "한",
            "설명",
            "maria",
            sql,
            false,
            List.of(parameter("p", false), parameter("ids", true)));

    SqlDefinition created = catalog.create(input);

    assertThat(events).containsExactly(CONNECTION, INSPECT_MARIA, CREATE);
    assertThat(inspector.sqls).containsExactly(sql);
    assertThat(created.id().value())
        .matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    assertThat(created.version()).isEqualTo(1);
    assertThat(created.content()).isEqualTo(input.toContent());
    assertThat(created.content().name()).as("NFC").isEqualTo("한");
    assertThat(created.updatedAt()).isEqualTo(created.createdAt());
    assertThat(catalog.get(created.id())).isEqualTo(created);
    assertThat(catalog.version(created.id(), 1))
        .isEqualTo(new SqlDefinitionVersion(1, created.content(), created.createdAt()));
  }

  /** P2-07a (Q11): 저장하는 것은 받은 원문이다. 검사기가 돌려준 실행할 글(주석을 뺀 것)은 저장하지 않는다. */
  @Test
  void theOriginalWithItsCommentsIsStoredAndNotTheExecutableText() {
    String sql = "SELECT a /* why */ -- where\n  FROM t /*+ x */";

    SqlDefinition created = catalog.create(input("commented", "pg", sql));

    assertThat(inspector.sqls).last().isEqualTo(sql);
    assertThat(NamedParameterSql.parse(DatabaseType.POSTGRESQL, sql).sqlWithoutComments())
        .doesNotContain("why", "where");
    assertThat(created.content().sql()).isEqualTo(sql);
    assertThat(catalog.get(created.id()).content().sql()).isEqualTo(sql);
  }

  /** 설명이나 켜짐만 바뀌어도, 아무것도 바뀌지 않아도 검사하고 버전이 하나 는다. */
  @Test
  void everyUpdateIsInspectedWithTheTypeOfItsConnection() {
    SqlDefinition first = catalog.get(id);
    List<SqlDefinitionInput> saves =
        List.of(
            input("first", "pg", "SELECT 1"),
            new SqlDefinitionInput("first", "name", "설명만", "pg", "SELECT 1", true, List.of()),
            new SqlDefinitionInput("first", "name", "설명만", "pg", "SELECT 1", false, List.of()),
            input("FIRST", "maria", "SELECT 1"));
    for (int i = 0; i < saves.size(); i++) {
      events.clear();

      SqlDefinition saved = catalog.update(id, i + 1, saves.get(i));

      assertThat(events)
          .containsExactly(READ, CONNECTION, i < 3 ? INSPECT_PG : INSPECT_MARIA, UPDATE);
      assertThat(saved.version()).isEqualTo(i + 2);
      assertThat(saved.content()).isEqualTo(saves.get(i).toContent());
      assertThat(saved.createdAt()).isEqualTo(first.createdAt());
      assertThat(saved.updatedAt()).isAfter(first.updatedAt());
      assertThat(catalog.get(id)).isEqualTo(saved);
    }
    assertThat(catalog.versions(id))
        .extracting(StoredSqlDefinitionSummary::version)
        .containsExactly(5L, 4L, 3L, 2L, 1L);
    assertThat(catalog.version(id, 1).content()).isEqualTo(first.content());
  }

  @Test
  void aDisabledConnectionCanBeUsed() {
    connections.replaceValues(PG, connection("pg", "POSTGRESQL", false));

    assertThat(catalog.create(input("other", "pg", "SELECT 1")).version()).isEqualTo(1);
    assertThat(catalog.update(id, 1, input("first", "pg", "SELECT 1")).version()).isEqualTo(2);
  }

  // ---- 차례 (AC13): 입력마다 그 단계와 뒤의 단계가 함께 틀리다 ----

  @Test
  void createStopsAtTheFirstFailingStepAndWritesNothing() {
    assertRefused(
        () -> catalog.create(input("1x", "none", "DROP")), Kind.INVALID_DEFINITION, "code");
    assertRefused(
        () -> catalog.create(input("taken", "none", "DROP :a")),
        Kind.INVALID_DEFINITION,
        "connectionId",
        CONNECTION);
    assertRefused(
        () -> catalog.create(input("taken", "pg", "DROP :a")),
        Kind.SQL_REJECTED,
        null,
        CONNECTION,
        INSPECT_PG);
    assertRefused(
        () -> catalog.create(input("taken", "pg", "SELECT :a")),
        Kind.PARAMETER_MISMATCH,
        "parameters",
        CONNECTION,
        INSPECT_PG);
    assertRefused(
        () -> catalog.create(input("TAKEN", "pg", "SELECT 1")),
        Kind.CODE_TAKEN,
        null,
        CONNECTION,
        INSPECT_PG,
        CREATE);
  }

  @Test
  void updateStopsAtTheFirstFailingStepAndWritesNothing() {
    assertRefused(
        () -> catalog.update(MISSING, 7, input("1x", "none", "DROP")),
        Kind.INVALID_DEFINITION,
        "code");
    assertRefused(
        () -> catalog.update(MISSING, 7, input("taken", "none", "DROP")),
        Kind.NOT_FOUND,
        null,
        READ);
    for (long wrong : new long[] {0, 2, -1}) {
      assertRefused(
          () -> catalog.update(id, wrong, input("taken", "none", "DROP")),
          Kind.VERSION_CONFLICT,
          null,
          READ);
    }
    assertRefused(
        () -> catalog.update(id, 1, input("taken", "none", "DROP")),
        Kind.INVALID_DEFINITION,
        "connectionId",
        READ,
        CONNECTION);
    assertRefused(
        () -> catalog.update(id, 1, input("taken", "pg", "DROP :a")),
        Kind.SQL_REJECTED,
        null,
        READ,
        CONNECTION,
        INSPECT_PG);
    assertRefused(
        () -> catalog.update(id, 1, input("taken", "pg", "SELECT :a")),
        Kind.PARAMETER_MISMATCH,
        "parameters",
        READ,
        CONNECTION,
        INSPECT_PG);
    assertRefused(
        () -> catalog.update(id, 1, input("Taken", "pg", "SELECT 1")),
        Kind.CODE_TAKEN,
        null,
        READ,
        CONNECTION,
        INSPECT_PG,
        UPDATE);
  }

  /** 까닭은 검사기의 것 그대로다. 자리표가 있는 SQL 은 파라미터를 견주기 전에 끝난다. */
  @Test
  void aRejectedSqlCarriesTheReasonOfTheInspector() {
    assertThat(refusal(() -> catalog.create(input("c", "pg", "DROP"))).rejectionReason())
        .contains(SqlRejectionReason.NOT_SELECT);
    for (String sql : List.of("SELECT ?", "SELECT :1", "SELECT ? + :a")) {
      for (SqlDefinitionException refused :
          List.of(
              refusal(() -> catalog.create(input("c", "maria", sql))),
              refusal(() -> catalog.update(id, 1, input("c", "maria", sql))))) {
        assertThat(refused.kind()).isEqualTo(Kind.SQL_REJECTED);
        assertThat(refused.rejectionReason()).contains(SqlRejectionReason.POSITIONAL_PARAMETER);
      }
    }
    assertThat(repository.everything()).isEqualTo(before);
  }

  @Test
  void everyDifferenceOfTheParametersIsReportedAtOnce() {
    SqlDefinitionInput input =
        new SqlDefinitionInput(
            "c",
            "name",
            null,
            "pg",
            "SELECT :A, :b FROM t WHERE x = :ids",
            true,
            List.of(parameter("ids", true), parameter("a", false), parameter("c", false)));

    SqlDefinitionException refused = refusal(() -> catalog.create(input));

    assertThat(refused.mismatch().missing()).containsExactly(name("A"), name("b"));
    assertThat(refused.mismatch().unused()).containsExactly(name("a"), name("c"));
    assertThat(refused.mismatch().misplacedCollections()).containsExactly(name("ids"));
  }

  /** 같은 글을 DB 마다 다르게 읽는다: 견주는 쪽도 연결의 종류로 읽는다. */
  @Test
  void theParametersAreReadWithTheTypeOfTheConnection() {
    String sql = "SELECT 1 # :a";

    assertThat(catalog.create(input("c", "maria", sql)).version()).isEqualTo(1);
    assertThat(refusal(() -> catalog.create(input("d", "pg", sql))).kind())
        .isEqualTo(Kind.PARAMETER_MISMATCH);
  }

  @Test
  void anInspectorThatBreaksItsContractStopsTheSave() {
    SqlDefinitionInput input = input("c", "pg", "SELECT ?");
    IllegalStateException broken = new IllegalStateException();
    inspector.answer = (type, sql) -> null;
    assertThatThrownBy(() -> catalog.create(input)).isInstanceOf(NullPointerException.class);
    inspector.answer = (type, sql) -> SqlInspection.accept(List.of(), sql);
    assertThatThrownBy(() -> catalog.create(input)).isInstanceOf(IllegalStateException.class);
    inspector.answer =
        (type, sql) -> {
          throw broken;
        };
    assertThatThrownBy(() -> catalog.update(id, 1, input)).isSameAs(broken);

    assertThat(repository.everything()).isEqualTo(before);
  }

  // ---- 연결의 행 ----

  @Test
  void aBrokenConnectionIsAFailureOfTheConnection() {
    connections.replaceValues(PG, connection("pg", "SYBASE", true));
    for (ThrowingCallable save : saves("pg")) {
      events.clear();
      assertThatThrownBy(save)
          .isInstanceOfSatisfying(
              ConnectionCatalogException.class,
              failure ->
                  assertThat(failure.kind())
                      .isEqualTo(ConnectionCatalogException.Kind.STORED_CONNECTION_INVALID));
      assertThat(events).endsWith(CONNECTION);
    }
    assertThat(repository.everything()).isEqualTo(before);
  }

  @Test
  void aFailureOfTheStoreWhileReadingTheConnectionIsAStoreFailure() {
    Map.of(
            ConnectionStoreException.Kind.BUSY, Kind.STORE_BUSY,
            ConnectionStoreException.Kind.FAILED, Kind.STORE_FAILED)
        .forEach(
            (stored, expected) -> {
              connections.failNext(InMemoryConnectionRepository.Method.FIND, stored);
              assertRefused(
                  () -> catalog.create(input("c", "pg", "SELECT 1")), expected, null, CONNECTION);
            });
  }

  // ---- 검사하는 동안의 변경 (AC16) ----

  @Test
  void aConnectionThatIsDeletedDuringTheInspectionIsUnknown() {
    for (ThrowingCallable save : saves("maria")) {
      inspector.during = type -> connections.delete(MARIA);
      SqlDefinitionException refused = refusal(save);
      assertThat(refused.kind()).isEqualTo(Kind.INVALID_DEFINITION);
      assertThat(refused.field()).isEqualTo("connectionId");
      connections.insert(MARIA, connection("maria", "MARIADB", true));
    }
    assertThat(repository.everything()).isEqualTo(before);
  }

  @Test
  void aTypeThatChangesOnceIsInspectedAgain() {
    for (ThrowingCallable save : saves("pg")) {
      connections.replaceValues(PG, connection("pg", "POSTGRESQL", true));
      events.clear();
      changeTypeDuringInspections(1);
      assertThat(catchThrowable(save)).isNull();
      assertThat(events)
          .filteredOn(event -> !event.equals(READ))
          .satisfiesExactly(
              event -> assertThat(event).isEqualTo(CONNECTION),
              event -> assertThat(event).isEqualTo(INSPECT_PG),
              event -> assertThat(event).isIn(CREATE, UPDATE),
              event -> assertThat(event).isEqualTo(CONNECTION),
              event -> assertThat(event).isEqualTo(INSPECT_MARIA),
              event -> assertThat(event).isIn(CREATE, UPDATE));
    }
    assertThat(catalog.get(id).version()).isEqualTo(2);
    assertThat(catalog.list()).hasSize(3);
  }

  @Test
  void aTypeThatChangesTwiceIsBusyAndWritesNothing() {
    for (ThrowingCallable save : saves("pg")) {
      connections.replaceValues(PG, connection("pg", "POSTGRESQL", true));
      events.clear();
      changeTypeDuringInspections(3);
      assertThat(refusal(save).kind()).isEqualTo(Kind.STORE_BUSY);
      assertThat(events)
          .filteredOn(event -> event.startsWith("inspect."))
          .containsExactly(INSPECT_PG, INSPECT_MARIA);
    }
    assertThat(repository.everything()).isEqualTo(before);
  }

  /** 새 종류로는 받을 수 없는 SQL 이면 그 답이 나간다. */
  @Test
  void theSecondInspectionDecides() {
    inspector.answer =
        (type, sql) ->
            type == DatabaseType.POSTGRESQL
                ? SqlInspection.accept(List.of(), sql)
                : SqlInspection.reject(SqlRejectionReason.PARSE_FAILED);
    for (ThrowingCallable save : saves("pg")) {
      connections.replaceValues(PG, connection("pg", "POSTGRESQL", true));
      changeTypeDuringInspections(1);
      assertThat(refusal(save).rejectionReason()).contains(SqlRejectionReason.PARSE_FAILED);
    }
    assertThat(repository.everything()).isEqualTo(before);
  }

  @Test
  void aDefinitionThatIsSavedOrDeletedDuringTheInspectionIsNotOverwritten() {
    SqlDefinitionInput mine = input("mine", "pg", "SELECT 1");
    inspector.during = type -> catalog.update(id, 1, input("theirs", "pg", "SELECT 3"));
    assertThat(refusal(() -> catalog.update(id, 1, mine)).kind()).isEqualTo(Kind.VERSION_CONFLICT);
    assertThat(catalog.get(id).content().code().value()).isEqualTo("theirs");

    inspector.during = type -> catalog.delete(id, 2);
    assertThat(refusal(() -> catalog.update(id, 2, mine)).kind()).isEqualTo(Kind.NOT_FOUND);
    assertThat(catalog.list()).hasSize(1);
  }

  // ---- 저장소의 실패와 없는 것 ----

  @ParameterizedTest
  @EnumSource(SqlDefinitionStoreException.Kind.class)
  void everyFailureOfTheStoreHasItsOwnKind(SqlDefinitionStoreException.Kind stored) {
    Kind expected =
        switch (stored) {
          case NOT_FOUND -> Kind.NOT_FOUND;
          case VERSION_CONFLICT -> Kind.VERSION_CONFLICT;
          case CREATED_AT_UNREADABLE -> Kind.STORED_DEFINITION_INVALID;
          case CONNECTION_MISSING -> Kind.INVALID_DEFINITION;
          case CODE_TAKEN -> Kind.CODE_TAKEN;
          case CONNECTION_TYPE_CHANGED, BUSY -> Kind.STORE_BUSY;
          case FAILED -> Kind.STORE_FAILED;
        };
    String field =
        switch (stored) {
          case CREATED_AT_UNREADABLE -> "createdAt";
          case CONNECTION_MISSING -> "connectionId";
          default -> null;
        };
    Map<String, ThrowingCallable> calls =
        Map.of(
            "definitions.find", () -> catalog.get(id),
            "definitions.findAll", catalog::list,
            "definitions.findVersions", () -> catalog.versions(id),
            "definitions.findVersion", () -> catalog.version(id, 1),
            "definitions.delete", () -> catalog.delete(id, 1));
    calls.forEach(
        (event, call) -> {
          repository.failNext(stored);
          assertRefused(call, expected, field, event);
        });
  }

  @Test
  void whatDoesNotExistIsNotFound() {
    assertRefused(() -> catalog.get(MISSING), Kind.NOT_FOUND, null, READ);
    assertRefused(
        () -> catalog.versions(MISSING), Kind.NOT_FOUND, null, "definitions.findVersions", READ);
    assertRefused(
        () -> catalog.version(MISSING, 1), Kind.NOT_FOUND, null, "definitions.findVersion");
    for (long unknown : new long[] {0, 2, -1, Long.MAX_VALUE}) {
      assertRefused(
          () -> catalog.version(id, unknown), Kind.NOT_FOUND, null, "definitions.findVersion");
    }
    assertRefused(() -> catalog.delete(MISSING, 1), Kind.NOT_FOUND, null, "definitions.delete");
    for (long wrong : new long[] {0, 2, -1}) {
      assertRefused(
          () -> catalog.delete(id, wrong), Kind.VERSION_CONFLICT, null, "definitions.delete");
    }

    catalog.delete(id, 1);

    assertThat(refusal(() -> catalog.get(id)).kind()).isEqualTo(Kind.NOT_FOUND);
    assertThat(catalog.list()).hasSize(1);
  }

  @Test
  void nullArgumentsReachNoStore() {
    SqlDefinitionInput input = input("c", "pg", "SELECT 1");
    for (ThrowingCallable call :
        List.<ThrowingCallable>of(
            () -> catalog.create(null),
            () -> catalog.get(null),
            () -> catalog.update(null, 1, input),
            () -> catalog.update(id, 1, null),
            () -> catalog.delete(null, 1),
            () -> catalog.versions(null),
            () -> catalog.version(null, 1))) {
      assertThatThrownBy(call).isInstanceOf(NullPointerException.class);
    }
    assertThat(events).isEmpty();
  }

  // ---- 규칙을 어긴 저장된 정의 (AC21) ----

  /** 저장소가 표시한 것이 값의 규칙보다 먼저다. 필드와 자리만 알리고, 고치거나 지울 수 있다. */
  @Test
  void aDefinitionThatBreaksARuleIsRefusedByFieldAndCanBeRepairedOrDeleted() {
    SqlDefinitionInput badCode = input("1x", "pg", "SELECT 1");
    SqlDefinitionInput badParameter =
        new SqlDefinitionInput(
            "first",
            "name",
            null,
            "pg",
            "SELECT :a, :b",
            true,
            List.of(
                parameter("a", false),
                new Parameter("b", "LONG", true, false, "MARKER", null, null)));
    assertDamaged(badCode, List.of(), "code", 0);
    assertDamaged(badParameter, List.of(), "defaultValue", 2);
    assertDamaged(
        badCode,
        List.of(new Unreadable("validationRule", 3), new Unreadable("parameters", 0)),
        "validationRule",
        3);

    catalog.delete(id, catalog.list().get(0).version());
    assertThat(catalog.list()).hasSize(1);
  }

  private void assertDamaged(
      SqlDefinitionInput values, List<Unreadable> unreadable, String field, int position) {
    long version = catalog.list().get(0).version();
    repository.damage(
        id,
        row -> new StoredSqlDefinitionRow(id, version, values, null, row.savedAt(), unreadable));

    for (ThrowingCallable read :
        List.<ThrowingCallable>of(() -> catalog.get(id), () -> catalog.version(id, version))) {
      SqlDefinitionException refused = refusal(read);
      assertThat(refused.kind()).isEqualTo(Kind.STORED_DEFINITION_INVALID);
      assertThat(refused.field()).isEqualTo(field);
      assertThat(refused.parameterPosition().orElse(0)).isEqualTo(position);
      assertThat(refused.parameterNames()).isEmpty();
    }
    assertThat(catalog.list()).hasSize(2);
    assertThat(catalog.versions(id)).hasSize((int) version);
    assertThat(catalog.update(id, version, input("first", "pg", "SELECT 1")).version())
        .isEqualTo(version + 1);
    assertThat(catalog.get(id).version()).isEqualTo(version + 1);
  }

  @Test
  void aDefinitionWhoseCreationTimeIsUnreadableCanOnlyBeDeleted() {
    repository.damageCreatedAt(id);
    before = repository.everything();

    assertRefused(() -> catalog.get(id), Kind.STORED_DEFINITION_INVALID, "createdAt", READ);
    assertRefused(
        () -> catalog.update(id, 1, input("first", "pg", "SELECT 1")),
        Kind.STORED_DEFINITION_INVALID,
        "createdAt",
        READ,
        CONNECTION,
        INSPECT_PG,
        UPDATE);

    assertThat(catalog.list().get(0).code()).isEqualTo("first");
    catalog.delete(id, 1);
    assertThat(catalog.list()).hasSize(1);
  }

  /** 읽은 행에는 버전이 없지만 목록이 보인 버전으로 고칠 수 있다. */
  @Test
  void aDefinitionThatLostItsVersionCanBeRepaired() {
    repository.damage(id, row -> null);
    before = repository.everything();

    assertRefused(() -> catalog.get(id), Kind.STORED_DEFINITION_INVALID, "version", READ);
    assertThat(catalog.versions(id)).isEmpty();
    assertThat(catalog.list().get(0)).isEqualTo(idOnly(id.value(), 1));
    assertRefused(
        () -> catalog.update(id, 2, input("first", "pg", "SELECT 1")),
        Kind.VERSION_CONFLICT,
        null,
        READ,
        CONNECTION,
        INSPECT_PG,
        UPDATE);

    assertThat(catalog.update(id, 1, input("first", "pg", "SELECT 1")).version()).isEqualTo(2);
    assertThat(catalog.get(id).version()).isEqualTo(2);
  }

  /** 두 목록이 같은 규칙을 쓴다. 규칙을 어긴 줄은 그 자리에 ID 와 버전으로 남고, 나머지 줄은 그대로다. */
  @Test
  void aListedLineThatBreaksARuleShowsItsIdAndVersionOnly() {
    Instant at = Instant.EPOCH;
    StoredSqlDefinitionSummary good =
        new StoredSqlDefinitionSummary("d1", 1, "Code", "name", null, "gone", false, at);
    StoredSqlDefinitionSummary described =
        new StoredSqlDefinitionSummary(
            "d2", Long.MAX_VALUE, "c", "이름", "글".repeat(1_000), "pg", true, at);
    List<StoredSqlDefinitionSummary> damaged =
        List.of(
            new StoredSqlDefinitionSummary("a b", 3, "c", "name", null, "pg", true, at),
            new StoredSqlDefinitionSummary(null, 3, "c", "name", null, "pg", true, at),
            new StoredSqlDefinitionSummary("d", 0, "c", "name", null, "pg", true, at),
            new StoredSqlDefinitionSummary("d", 3, "1x", "name", null, "pg", true, at),
            new StoredSqlDefinitionSummary("d", 3, null, "name", null, "pg", true, at),
            new StoredSqlDefinitionSummary("d", 3, "c", " ", null, "pg", true, at),
            new StoredSqlDefinitionSummary("d", 3, "c", null, null, "pg", true, at),
            new StoredSqlDefinitionSummary("d", 3, "c", "name", "a\u0000", "pg", true, at),
            new StoredSqlDefinitionSummary("d", 3, "c", "name", "글".repeat(1_001), "pg", true, at),
            new StoredSqlDefinitionSummary("d", 3, "c", "name", null, "p g", true, at),
            new StoredSqlDefinitionSummary("d", 3, "c", "name", null, null, true, at),
            new StoredSqlDefinitionSummary("d", 3, "c", "name", null, "pg", null, at),
            new StoredSqlDefinitionSummary("d", 3, "c", "name", null, "pg", true, null));
    repository.showRaw(
        Stream.of(List.of(good), damaged, List.of(described)).flatMap(List::stream).toList());
    List<StoredSqlDefinitionSummary> expected =
        Stream.of(
                Stream.of(good),
                damaged.stream().map(row -> idOnly(row.definitionId(), row.version())),
                Stream.of(described))
            .flatMap(lines -> lines)
            .toList();

    assertThat(catalog.list()).isEqualTo(expected);
    assertThat(catalog.versions(id)).isEqualTo(expected);
  }

  // ---- 도우미 ----

  private static StoredSqlDefinitionSummary idOnly(String id, long version) {
    return new StoredSqlDefinitionSummary(id, version, null, null, null, null, null, null);
  }

  private static ParameterName name(String value) {
    return new ParameterName(value);
  }

  private static Parameter parameter(String name, boolean multiple) {
    return new Parameter(name, "LONG", true, multiple, null, null, null);
  }

  private static SqlDefinitionInput input(String code, String connectionId, String sql) {
    return new SqlDefinitionInput(code, "name", null, connectionId, sql, true, List.of());
  }

  private static StoredConnectionRow.Values connection(String name, String type, boolean enabled) {
    return new StoredConnectionRow.Values(
        name, name, type, "h", 5432, "d", "u", 5_000L, 5, enabled, Map.of(), "qh1.k1.abc");
  }

  /** 같은 연결에 저장하는 두 길. */
  private List<ThrowingCallable> saves(String connectionId) {
    return List.of(
        () -> catalog.create(input("new", connectionId, "SELECT 1")),
        () -> catalog.update(id, 1, input("first", connectionId, "SELECT 1")));
  }

  /** 앞으로 times 번의 검사가 저마다 그사이에 pg 의 종류를 다른 것으로 바꾼다. */
  private void changeTypeDuringInspections(int times) {
    inspector.during =
        type -> {
          String other = type == DatabaseType.POSTGRESQL ? "MARIADB" : "POSTGRESQL";
          connections.replaceValues(PG, connection("pg", other, true));
          if (times > 1) {
            changeTypeDuringInspections(times - 1);
          }
        };
  }

  /** 거부의 분류와 필드, 그때까지 부른 것 모두를 보고, 아무것도 쓰지 않았는지 본다. */
  private void assertRefused(
      ThrowingCallable call, Kind kind, String field, String... expectedEvents) {
    events.clear();
    SqlDefinitionException refused = refusal(call);
    assertThat(refused.kind()).isEqualTo(kind);
    assertThat(refused.field()).isEqualTo(field);
    assertThat(events).isEqualTo(Arrays.asList(expectedEvents));
    assertThat(repository.everything()).isEqualTo(before);
  }

  private static SqlDefinitionException refusal(ThrowingCallable call) {
    Throwable thrown = catchThrowable(call);
    assertThat(thrown).isInstanceOf(SqlDefinitionException.class).hasNoCause();
    return (SqlDefinitionException) thrown;
  }

  private static <T> T untouchable(Class<T> port) {
    return port.cast(
        Proxy.newProxyInstance(
            port.getClassLoader(),
            new Class<?>[] {port},
            (proxy, method, arguments) -> {
              throw new AssertionError(method);
            }));
  }

  /** 기본 답은 렉서로 정한다: DROP 은 SELECT 가 아니고, 발견 사항은 이 시험에서 모두 자리표다. */
  private final class FakeInspector implements SqlInspector {
    final List<String> sqls = new ArrayList<>();
    BiFunction<DatabaseType, String, SqlInspection> answer =
        (type, sql) -> {
          NamedParameterSql read = NamedParameterSql.parse(type, sql);
          return sql.startsWith("DROP")
              ? SqlInspection.reject(SqlRejectionReason.NOT_SELECT)
              : read.hasFindings()
                  ? SqlInspection.reject(SqlRejectionReason.POSITIONAL_PARAMETER)
                  : SqlInspection.accept(read.parameterNames(), read.sqlWithoutComments());
        };

    /** 다음 검사 하나를 하는 동안 일어나는 일. */
    Consumer<DatabaseType> during = type -> {};

    @Override
    public SqlInspection inspect(DatabaseType type, String sql) {
      events.add("inspect." + type);
      sqls.add(sql);
      Consumer<DatabaseType> change = during;
      during = ignored -> {};
      change.accept(type);
      return answer.apply(type, sql);
    }
  }

  private record FakeProvider(DatabaseType type) implements DatabaseProvider {

    @Override
    public ConnectionTestResult testConnection(
        ConnectionSettings settings, ConnectionPassword password) {
      throw new AssertionError();
    }

    @Override
    public void checkSettings(ConnectionSettings settings) {}

    @Override
    public Optional<TlsModeOrder> tlsModeOrder() {
      return Optional.empty();
    }
  }
}
