package com.queryhub.app.it.support;

import java.util.function.Function;
import org.testcontainers.images.ImagePullPolicy;
import org.testcontainers.images.PullPolicy;

/**
 * 통합 테스트 도우미 (P1-10a, P1-11 R2): 컨테이너 이미지의 끌어오기 정책을 한곳에서 고른다. 통합 시험의 모든 Testcontainers 컨테이너
 * (MariaDB, PostgreSQL, Oracle, P1-11 R3)가 이 정책을 쓴다.
 *
 * <ul>
 *   <li>CI(환경 변수 {@value #CI} 와 {@value #GITHUB_ACTIONS} 가 둘 다 정확히 {@code "true"}. GitHub Actions 가
 *       모든 단계에 둘 다 둔다): Testcontainers 의 기본 정책({@link PullPolicy#defaultPolicy()}, 로컬에 없는 이미지만
 *       받는다)을 쓴다. CI 러너는 매 실행 새 머신이라 이미지를 받는다.
 *   <li>그 밖의 모든 경우(로컬): 이미지를 받지 않는다. 이미지가 로컬에 있어야 하고, 없으면 받지 않고 컨테이너 기동이 실패한다 (Docker 의 「No such
 *       image」). {@value #CI} 만 {@code "true"} 인 경우도 여기에 든다 (P1-11 사람의 결정 (d)): 다른 도구 때문에 셸 전역에
 *       CI=true 를 둔 로컬 셸에서 큰 이미지(Oracle 약 715 MB)를 받지 않는다.
 * </ul>
 *
 * <p>환경은 인자로도 받는다. {@code ImagePoliciesTest} 는 실제 환경을 읽지 않고 갈래마다 본다.
 */
public final class ImagePolicies {

  /** GitHub Actions 가 모든 단계에 {@code true} 로 두는 환경 변수의 이름 (다른 CI 도구도 흔히 둔다). */
  static final String CI = "CI";

  /** GitHub Actions 만 모든 단계에 {@code true} 로 두는 환경 변수의 이름 (P1-11 R2). */
  static final String GITHUB_ACTIONS = "GITHUB_ACTIONS";

  /** 받지 않는다. Docker 에 묻지 않고 언제나 false 다. */
  private static final ImagePullPolicy NEVER_PULL = image -> false;

  private ImagePolicies() {}

  /** 이 프로세스의 환경({@link System#getenv(String)})으로 고른 정책. */
  public static ImagePullPolicy pullOnlyOnCi() {
    return pullOnlyOnCi(System::getenv);
  }

  /**
   * {@code environment.apply("CI")} 와 {@code environment.apply("GITHUB_ACTIONS")} 가 둘 다 정확히 {@code
   * "true"} 면 Testcontainers 의 기본 정책, 그 밖에는(하나만 true, 없음, 빈 값, {@code "TRUE"}, {@code "1"} 등) 받지 않는
   * 정책이다. 두 변수를 언제나 둘 다 읽고 다른 환경 변수는 읽지 않는다.
   */
  static ImagePullPolicy pullOnlyOnCi(Function<String, String> environment) {
    String ci = environment.apply(CI);
    String githubActions = environment.apply(GITHUB_ACTIONS);
    return "true".equals(ci) && "true".equals(githubActions)
        ? PullPolicy.defaultPolicy()
        : NEVER_PULL;
  }
}
