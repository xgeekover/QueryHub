package com.queryhub.domain.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.domain.error.ErrorCode;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** P1-12b AC1 (F1), P2-05 AC6: 조회 실패 분류의 고정 메시지와 오류 코드, 원인 없는 실패 예외, SQL 거부와 그 이유. */
class QueryFailureKindTest {

  /** 테스트가 독립적으로 적은 고정 메시지. */
  private static final Map<QueryFailureKind, String> MESSAGES =
      new EnumMap<>(QueryFailureKind.class);

  static {
    MESSAGES.put(QueryFailureKind.TIMEOUT, "조회가 제한 시간 안에 끝나지 않았습니다.");
    MESSAGES.put(QueryFailureKind.READ_ONLY_VIOLATION, "읽기 전용 조회에서는 데이터를 바꿀 수 없습니다.");
    MESSAGES.put(QueryFailureKind.NOT_A_QUERY, "결과 집합을 돌려주지 않는 문장입니다. 조회만 실행할 수 있습니다.");
    MESSAGES.put(
        QueryFailureKind.MULTIPLE_STATEMENTS, "여러 결과를 돌려주는 호출입니다. 한 번에 조회 하나만 실행할 수 있습니다.");
    MESSAGES.put(QueryFailureKind.QUERY_FAILED, "조회를 실행하지 못했습니다.");
    MESSAGES.put(QueryFailureKind.CONNECTION_FAILED, "업무 DB 연결을 얻지 못했거나 조회 중에 연결이 끊겼습니다.");
    MESSAGES.put(QueryFailureKind.CONNECTION_DISABLED, "꺼진 접속 정보로는 조회할 수 없습니다.");
    MESSAGES.put(QueryFailureKind.UNSUPPORTED_DATABASE_TYPE, "이 버전은 아직 이 DB 종류에서 조회하지 못합니다.");
    MESSAGES.put(QueryFailureKind.SQL_REJECTED, "SQL 검사를 통과하지 못했습니다. SELECT 문장 하나만 실행할 수 있습니다.");
  }

  @Test
  void everyKindHasItsFixedMessage() {
    assertThat(MESSAGES).hasSize(QueryFailureKind.values().length);
    for (QueryFailureKind kind : QueryFailureKind.values()) {
      assertThat(kind.message()).as("%s", kind).isEqualTo(MESSAGES.get(kind));
      assertThat(kind.errorCode())
          .as("%s 의 오류 코드", kind)
          .isEqualTo(
              switch (kind) {
                case TIMEOUT -> ErrorCode.QUERY_TIMEOUT;
                case SQL_REJECTED -> ErrorCode.SQL_REJECTED;
                default -> ErrorCode.QUERY_FAILED;
              });
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = QueryFailureKind.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = "SQL_REJECTED")
  void theExceptionCarriesOnlyTheKindASafeSqlStateAndTheVendorCode(QueryFailureKind kind) {
    QueryFailedException failure = QueryFailedException.of(kind, "57014", 1013);

    assertThat(failure.kind()).isEqualTo(kind);
    assertThat(failure.getMessage()).isEqualTo(MESSAGES.get(kind));
    assertThat(failure.clientMessage()).isEqualTo(MESSAGES.get(kind));
    assertThat(failure.errorCode()).isEqualTo(kind.errorCode());
    assertThat(failure.sqlState()).isEqualTo("57014");
    assertThat(failure.vendorCode()).isEqualTo(1013);
    assertThat(failure.rejectionReason()).as("SQL 거부가 아니면 이유가 없다").isEmpty();
    assertThat(QueryFailedException.of(kind).rejectionReason()).isEmpty();
    assertThat(failure.getCause()).isNull();
    assertThat(failure.getSuppressed()).isEmpty();
    assertThat(failure.toString())
        .isEqualTo(QueryFailedException.class.getName() + ": " + MESSAGES.get(kind));
  }

  /** P2-05 AC6: 거부 예외는 이유마다 분류 SQL_REJECTED, 그 이유, 고정 메시지뿐이다. SQLState, 오류 코드, 원인은 없다. */
  @ParameterizedTest
  @EnumSource(SqlRejectionReason.class)
  void aSqlRejectionCarriesItsReasonAndNothingElse(SqlRejectionReason reason) {
    QueryFailedException failure = QueryFailedException.sqlRejected(reason);

    assertThat(failure.kind()).isEqualTo(QueryFailureKind.SQL_REJECTED);
    assertThat(failure.rejectionReason()).contains(reason);
    assertThat(failure.errorCode()).isEqualTo(ErrorCode.SQL_REJECTED);
    assertThat(failure.getMessage()).isEqualTo(MESSAGES.get(QueryFailureKind.SQL_REJECTED));
    assertThat(failure.clientMessage()).isEqualTo(MESSAGES.get(QueryFailureKind.SQL_REJECTED));
    assertThat(failure.toString())
        .isEqualTo(
            QueryFailedException.class.getName()
                + ": "
                + MESSAGES.get(QueryFailureKind.SQL_REJECTED));
    assertThat(failure.sqlState()).isNull();
    assertThat(failure.vendorCode()).isZero();
    assertThat(failure.getCause()).isNull();
    assertThat(failure.getSuppressed()).isEmpty();
  }

  /** P2-05: 분류와 이유가 어긋난 예외는 만들 수 없다. 이유 없는 SQL_REJECTED 를 만드는 길이 없고, 공개 팩토리도 셋뿐이다. */
  @Test
  void aRejectionWithoutAReasonCannotBeBuilt() {
    assertThatThrownBy(() -> QueryFailedException.of(QueryFailureKind.SQL_REJECTED))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(QueryFailedException.REASON_REQUIRED);
    assertThatThrownBy(() -> QueryFailedException.of(QueryFailureKind.SQL_REJECTED, "42000", 1))
        .isExactlyInstanceOf(IllegalArgumentException.class)
        .hasMessage(QueryFailedException.REASON_REQUIRED);
    assertThatThrownBy(() -> QueryFailedException.sqlRejected(null))
        .isInstanceOf(NullPointerException.class);
    assertThat(QueryFailedException.class.getConstructors()).as("공개 생성자").isEmpty();
    assertThat(
            Arrays.stream(QueryFailedException.class.getDeclaredMethods())
                .filter(method -> method.getReturnType() == QueryFailedException.class)
                .map(method -> method.getName() + method.getParameterCount()))
        .containsExactlyInAnyOrder("of1", "of3", "sqlRejected1");
  }

  @Test
  void aSqlStateThatIsNotFiveAlphanumericsIsDropped() {
    assertThat(QueryFailedException.of(QueryFailureKind.QUERY_FAILED, "SENTINEL drv", 1).sqlState())
        .isNull();
    assertThat(QueryFailedException.of(QueryFailureKind.QUERY_FAILED, "2500", 1).sqlState())
        .isNull();
    assertThat(QueryFailedException.of(QueryFailureKind.QUERY_FAILED, "25006x", 1).sqlState())
        .isNull();
    assertThat(QueryFailedException.of(QueryFailureKind.QUERY_FAILED, "hy000", 1).sqlState())
        .isNull();
    assertThat(QueryFailedException.of(QueryFailureKind.QUERY_FAILED, null, 0).sqlState()).isNull();
    QueryFailedException plain = QueryFailedException.of(QueryFailureKind.NOT_A_QUERY);
    assertThat(plain.sqlState()).isNull();
    assertThat(plain.vendorCode()).isZero();
  }
}
