package com.queryhub.application.sqldefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.queryhub.application.sqldefinition.SqlDefinitionRepository.Saved;
import com.queryhub.application.sqldefinition.SqlDefinitionStoreException.Kind;
import com.queryhub.application.sqldefinition.StoredSqlDefinitionRow.Unreadable;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Parameter;
import com.queryhub.domain.sqldefinition.SqlDefinitionInput.Rule;
import java.util.Arrays;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * {@link SqlDefinitionRepository} 의 계약 시험 (P2-06b). 유스케이스 시험이 쓰는 메모리 구현과 진짜 SQLite 구현이 같은 시험을 돌린다:
 * 답과 검사의 차례가 어긋나면 여기서 드러난다.
 *
 * <p>처음 상태: 연결 pg(PostgreSQL)와 maria(MariaDB)가 있고 정의는 없다.
 */
public abstract class SqlDefinitionRepositoryContract {

  protected static final DatabaseType PG = DatabaseType.POSTGRESQL;
  protected static final DatabaseType MARIA = DatabaseType.MARIADB;
  protected static final SqlDefinitionId D1 = new SqlDefinitionId("d1");
  protected static final SqlDefinitionId D2 = new SqlDefinitionId("d2");
  protected static final SqlDefinitionId MISSING = new SqlDefinitionId("missing");

  protected abstract SqlDefinitionRepository repository();

  /** 저장된 것 전부. 앞뒤를 견주어 아무것도 쓰지 않았는지 본다. */
  protected abstract Object everything();

  /** 저장소 밖에서 d1 의 만든 시각을 읽지 못하게 바꾼다. */
  protected abstract void damageCreatedAtOfD1() throws Exception;

  /** 저장소 밖에서 d1 의 지금 버전의 행을 지운다. */
  protected abstract void loseCurrentVersionOfD1() throws Exception;

  @Test
  void updateChecksInTheDocumentedOrderAndWritesNothingWhenItFails() {
    repository().create(D1, PG, content("Code", "pg", "SELECT 1", true, null, "p"));
    repository().create(D2, PG, content("Other", "pg", "SELECT 2", true, null));
    Object before = everything();

    // 뒤의 것이 모두 함께 틀려도 앞의 것으로 끝난다.
    SqlDefinitionContent noConnection = content("oTHER", "none", "SELECT 3", true, null);
    SqlDefinitionContent takenCode = content("oTHER", "maria", "SELECT 3", true, null);
    assertFailure(() -> repository().update(MISSING, 7, PG, noConnection), Kind.NOT_FOUND);
    for (long wrong : new long[] {0, 2, -1}) {
      assertFailure(() -> repository().update(D1, wrong, PG, noConnection), Kind.VERSION_CONFLICT);
    }
    assertFailure(() -> repository().update(D1, 1, PG, noConnection), Kind.CONNECTION_MISSING);
    assertFailure(() -> repository().update(D1, 1, PG, takenCode), Kind.CONNECTION_TYPE_CHANGED);
    assertFailure(() -> repository().update(D1, 1, MARIA, takenCode), Kind.CODE_TAKEN);

    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void createChecksInTheDocumentedOrderAndWritesNothingWhenItFails() {
    repository().create(D1, PG, content("Code", "pg", "SELECT 1", true, null));
    Object before = everything();

    SqlDefinitionContent noConnection = content("CODE", "none", "SELECT 3", true, null);
    SqlDefinitionContent takenCode = content("cODE", "maria", "SELECT 3", true, null);
    assertFailure(() -> repository().create(D1, PG, noConnection), Kind.FAILED);
    assertFailure(() -> repository().create(D2, PG, noConnection), Kind.CONNECTION_MISSING);
    assertFailure(() -> repository().create(D2, PG, takenCode), Kind.CONNECTION_TYPE_CHANGED);
    assertFailure(() -> repository().create(D2, MARIA, takenCode), Kind.CODE_TAKEN);

    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void deleteChecksInTheDocumentedOrderAndWritesNothingWhenItFails() {
    repository().create(D1, PG, content("Code", "pg", "SELECT 1", true, null));
    Object before = everything();

    assertFailure(() -> repository().delete(MISSING, 7), Kind.NOT_FOUND);
    for (long wrong : new long[] {0, 2, -1}) {
      assertFailure(() -> repository().delete(D1, wrong), Kind.VERSION_CONFLICT);
    }
    assertThat(everything()).isEqualTo(before);

    repository().delete(D1, 1);
    assertThat(repository().find(D1)).isEmpty();
    assertThat(repository().findVersion(D1, 1)).isEmpty();
    assertThat(repository().findVersions(D1)).isEmpty();
    assertThat(repository().findAll()).isEmpty();
  }

  @Test
  void savedValuesAreReadBackAndEverySaveIsANewVersion() {
    SqlDefinitionInput first =
        new SqlDefinitionInput(
            "beta",
            "이름",
            "설명",
            "pg",
            "SELECT a \r\n FROM t WHERE b IN (:P) AND c = :p ",
            false,
            List.of(
                new Parameter(
                    "p",
                    "STRING",
                    false,
                    false,
                    "x",
                    "글",
                    new Rule(0, 9, "x", null, null, List.of("x"))),
                new Parameter("P", "LONG", true, true, null, null, rule("1", "9"))));
    Saved created = repository().create(D1, PG, first.toContent());
    repository().create(D2, PG, content("alpha", "pg", "SELECT 2", true, null));
    StoredSqlDefinitionRow firstRow =
        new StoredSqlDefinitionRow(D1, 1, first, created.createdAt(), created.savedAt(), List.of());
    assertThat(created.version()).isEqualTo(1);
    assertThat(repository().find(D1)).contains(firstRow);

    Saved updated =
        repository().update(D1, 1, MARIA, content("BETA", "maria", "SELECT 3", true, null));

    assertThat(updated.version()).isEqualTo(2);
    assertThat(updated.createdAt()).isEqualTo(created.createdAt());
    StoredSqlDefinitionRow current = repository().find(D1).orElseThrow();
    assertThat(current.version()).isEqualTo(2);
    assertThat(current.createdAt()).isEqualTo(created.createdAt());
    assertThat(current.savedAt()).isEqualTo(updated.savedAt());
    assertThat(repository().findVersion(D1, 2)).contains(current);
    assertThat(repository().findVersion(D1, 1)).contains(firstRow);
    for (long unknown : new long[] {0, 3, -1}) {
      assertThat(repository().findVersion(D1, unknown)).isEmpty();
    }
    StoredSqlDefinitionSummary currentLine =
        new StoredSqlDefinitionSummary(
            "d1", 2, "BETA", "name", null, "maria", true, updated.savedAt());
    assertThat(repository().findVersions(D1))
        .containsExactly(
            currentLine,
            new StoredSqlDefinitionSummary(
                "d1", 1, "beta", "이름", "설명", "pg", false, created.savedAt()));
    assertThat(repository().findAll())
        .hasSize(2)
        .endsWith(currentLine)
        .extracting(StoredSqlDefinitionSummary::code)
        .containsExactly("alpha", "BETA");
    assertThat(repository().find(MISSING)).isEmpty();
    assertThat(repository().findVersion(MISSING, 1)).isEmpty();
    assertThat(repository().findVersions(MISSING)).isEmpty();
  }

  /** 저장해도 만든 시각은 고쳐지지 않는다. 그래서 쓰기 전에 거부하고, 지우는 길만 남는다 (D-P206b-5). */
  @Test
  void aDefinitionWhoseCreationTimeIsUnreadableCanOnlyBeDeleted() throws Exception {
    repository().create(D1, PG, content("Code", "pg", "SELECT 1", true, null));
    repository().create(D2, PG, content("Other", "pg", "SELECT 2", true, null));
    damageCreatedAtOfD1();
    Object before = everything();

    StoredSqlDefinitionRow row = repository().find(D1).orElseThrow();
    assertThat(row.createdAt()).isNull();
    assertThat(row.unreadable()).containsExactly(new Unreadable("createdAt", 0));
    assertThat(repository().findVersion(D1, 1)).contains(row);
    SqlDefinitionContent noConnection = content("oTHER", "none", "SELECT 3", true, null);
    assertFailure(() -> repository().update(D1, 2, PG, noConnection), Kind.VERSION_CONFLICT);
    assertFailure(() -> repository().update(D1, 1, PG, noConnection), Kind.CREATED_AT_UNREADABLE);
    assertThat(everything()).isEqualTo(before);

    repository().delete(D1, 1);
    assertThat(repository().findAll()).hasSize(1);
  }

  /** 읽은 행의 버전은 1 보다 작지만, 목록에는 정의의 버전이 있고 그 버전으로 고치거나 지울 수 있다. */
  @Test
  void aDefinitionThatLostItsVersionIsListedAndCanBeRepaired() throws Exception {
    SqlDefinitionContent content = content("Code", "pg", "SELECT 1", true, null);
    repository().create(D1, PG, content);
    loseCurrentVersionOfD1();

    StoredSqlDefinitionRow row = repository().find(D1).orElseThrow();
    assertThat(row.version()).isLessThan(1);
    assertThat(row.unreadable()).startsWith(new Unreadable("version", 0));
    assertThat(repository().findVersion(D1, 1)).isEmpty();
    assertThat(repository().findVersions(D1)).isEmpty();
    assertThat(repository().findAll())
        .containsExactly(
            new StoredSqlDefinitionSummary("d1", 1, null, null, null, null, null, null));
    assertFailure(() -> repository().update(D1, 0, PG, content), Kind.VERSION_CONFLICT);

    assertThat(repository().update(D1, 1, PG, content).version()).isEqualTo(2);
    assertThat(repository().find(D1).orElseThrow().unreadable()).isEmpty();
    loseCurrentVersionOfD1();
    repository().delete(D1, 2);
    assertThat(repository().findAll()).isEmpty();
  }

  /** 파라미터가 LONG 인 내용. 이름은 언제나 name 이고, 파라미터마다 규칙과 기본값이 있다. */
  protected static SqlDefinitionContent content(
      String code,
      String connectionId,
      String sql,
      boolean enabled,
      String description,
      String... parameters) {
    return new SqlDefinitionInput(
            code,
            "name",
            description,
            connectionId,
            sql,
            enabled,
            Arrays.stream(parameters)
                .map(name -> new Parameter(name, "LONG", true, false, "5", null, rule("1", "9")))
                .toList())
        .toContent();
  }

  protected static Rule rule(String min, String max) {
    return new Rule(null, null, null, min, max, null);
  }

  protected static void assertFailure(ThrowingCallable call, Kind kind) {
    assertKind(catchThrowable(call), kind);
  }

  protected static void assertKind(Throwable failure, Kind kind) {
    assertThat(failure)
        .isExactlyInstanceOf(SqlDefinitionStoreException.class)
        .hasMessage(kind.message())
        .hasNoCause()
        .hasNoSuppressedExceptions();
    assertThat(((SqlDefinitionStoreException) failure).kind()).isEqualTo(kind);
  }
}
