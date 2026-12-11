package com.queryhub.domain.connection;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 접속 테스트 결과. 드라이버나 서버의 메시지는 담지 않는다.
 *
 * <p>성공이면 DB 제품 이름과 버전(DatabaseMetaData)을 담는다. 제어 문자를 빼고 {@link #MAX_PRODUCT_TEXT} 자로 자른다. 실패면 분류만
 * 담고, 사용자에게 보일 메시지는 {@link #message()} 가 분류에서 만든다.
 *
 * <p>경고 (P1-12c F15, AR-8 Q6 「경고만 (권장)」): 성공에만 붙는 {@link ConnectionTestWarning} 목록이다. 경고가 있어도 결과는
 * 성공이다. 목록은 null 이 아니고 바꿀 수 없으며 같은 경고가 두 번 오지 않는다. 실패의 목록은 언제나 비어 있다. 경고 없이 만드는 기존 생성자(인자 6 개)와
 * 팩토리는 그대로 빈 목록을 쓴다.
 *
 * @param outcome 성공 또는 실패
 * @param failureKind 실패 분류. 성공이면 null
 * @param productName DB 제품 이름. 실패면 null
 * @param productVersion DB 제품 버전. 실패면 null
 * @param elapsed 걸린 시간
 * @param rejectedOption 옵션 거부({@link ConnectionFailureKind#OPTION_REJECTED})일 때 옵션 이름. 아니면 null
 * @param warnings 경고 (성공에만, 나온 순서대로). 없으면 빈 목록
 */
public record ConnectionTestResult(
    ConnectionTestOutcome outcome,
    ConnectionFailureKind failureKind,
    String productName,
    String productVersion,
    Duration elapsed,
    String rejectedOption,
    List<ConnectionTestWarning> warnings) {

  /** 제품 이름과 버전의 최대 길이. */
  public static final int MAX_PRODUCT_TEXT = 128;

  private static final String SUCCESS_MESSAGE = "연결에 성공했습니다.";

  public ConnectionTestResult {
    Objects.requireNonNull(outcome, "outcome");
    Objects.requireNonNull(elapsed, "elapsed");
    if (elapsed.isNegative()) {
      throw new IllegalArgumentException("걸린 시간은 음수가 아니어야 한다.");
    }
    if (outcome == ConnectionTestOutcome.SUCCESS) {
      if (failureKind != null || rejectedOption != null) {
        throw new IllegalArgumentException("성공 결과에는 실패 분류가 없다.");
      }
      productName = productText(productName);
      productVersion = productText(productVersion);
    } else {
      Objects.requireNonNull(failureKind, "failureKind");
      if (productName != null || productVersion != null) {
        throw new IllegalArgumentException("실패 결과에는 제품 정보가 없다.");
      }
      if (rejectedOption != null
          && (failureKind != ConnectionFailureKind.OPTION_REJECTED
              || !ConnectionFieldRules.isOptionName(rejectedOption))) {
        throw new IllegalArgumentException("거부된 옵션 이름은 옵션 거부 결과에만 있다.");
      }
    }
    // null 목록이나 null 경고는 NullPointerException 이다 (List.copyOf).
    Objects.requireNonNull(warnings, "warnings");
    warnings = List.copyOf(warnings);
    if (Set.copyOf(warnings).size() != warnings.size()) {
      throw new IllegalArgumentException("같은 경고가 두 번 있다.");
    }
    if (outcome != ConnectionTestOutcome.SUCCESS && !warnings.isEmpty()) {
      throw new IllegalArgumentException("실패 결과에는 경고가 없다.");
    }
  }

  /** 경고 없는 결과 (P1-12c 전의 모양). */
  public ConnectionTestResult(
      ConnectionTestOutcome outcome,
      ConnectionFailureKind failureKind,
      String productName,
      String productVersion,
      Duration elapsed,
      String rejectedOption) {
    this(outcome, failureKind, productName, productVersion, elapsed, rejectedOption, List.of());
  }

  public static ConnectionTestResult success(
      String productName, String productVersion, Duration elapsed) {
    return success(productName, productVersion, elapsed, List.of());
  }

  /**
   * 경고가 붙은 성공 (P1-12c F15).
   *
   * @throws IllegalArgumentException 같은 경고가 두 번 있으면
   */
  public static ConnectionTestResult success(
      String productName,
      String productVersion,
      Duration elapsed,
      List<ConnectionTestWarning> warnings) {
    return new ConnectionTestResult(
        ConnectionTestOutcome.SUCCESS, null, productName, productVersion, elapsed, null, warnings);
  }

  public static ConnectionTestResult failure(ConnectionFailureKind kind, Duration elapsed) {
    return new ConnectionTestResult(ConnectionTestOutcome.FAILURE, kind, null, null, elapsed, null);
  }

  public static ConnectionTestResult optionRejected(String optionName, Duration elapsed) {
    return new ConnectionTestResult(
        ConnectionTestOutcome.FAILURE,
        ConnectionFailureKind.OPTION_REJECTED,
        null,
        null,
        elapsed,
        optionName);
  }

  public boolean succeeded() {
    return outcome == ConnectionTestOutcome.SUCCESS;
  }

  /** 사용자에게 보여도 되는 고정 메시지. */
  public String message() {
    return succeeded() ? SUCCESS_MESSAGE : failureKind.message(rejectedOption);
  }

  private static String productText(String text) {
    if (text == null) {
      return "";
    }
    StringBuilder clean = new StringBuilder(Math.min(text.length(), MAX_PRODUCT_TEXT));
    text.codePoints()
        .filter(codePoint -> !Character.isISOControl(codePoint))
        .limit(MAX_PRODUCT_TEXT)
        .forEach(clean::appendCodePoint);
    return clean.toString().strip();
  }
}
