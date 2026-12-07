package com.queryhub.app.it.support;

import java.util.function.Function;
import org.testcontainers.images.ImagePullPolicy;
import org.testcontainers.images.PullPolicy;

/**
 * 통합 테스트 도우미 (P1-10a): 컨테이너 이미지의 끌어오기 정책을 한곳에서 고른다.
 *
 * <ul>
 *   <li>로컬(환경 변수 {@value #CI} 가 없거나 정확히 {@code "true"} 가 아님): 이미지를 받지 않는다. 이미지가 로컬에 있어야 하고, 없으면 받지
 *       않고 컨테이너 기동이 실패한다 (Docker 의 「No such image」).
 *   <li>CI({@value #CI} 가 정확히 {@code "true"}. GitHub Actions 가 모든 단계에 둔다): Testcontainers 의 기본
 *       정책({@link PullPolicy#defaultPolicy()}, 로컬에 없는 이미지만 받는다)을 쓴다. CI 러너는 매 실행 새 머신이라 이미지를 받는다.
 * </ul>
 *
 * <p>환경은 인자로도 받는다. {@code ImagePoliciesTest} 는 실제 환경을 읽지 않고 두 갈래를 본다.
 */
public final class ImagePolicies {

  /** GitHub Actions 가 모든 단계에 {@code true} 로 두는 환경 변수의 이름. */
  static final String CI = "CI";

  /** 받지 않는다. Docker 에 묻지 않고 언제나 false 다. */
  private static final ImagePullPolicy NEVER_PULL = image -> false;

  private ImagePolicies() {}

  /** 이 프로세스의 환경({@link System#getenv(String)})으로 고른 정책. */
  public static ImagePullPolicy pullOnlyOnCi() {
    return pullOnlyOnCi(System::getenv);
  }

  /**
   * {@code environment.apply("CI")} 가 정확히 {@code "true"} 면 Testcontainers 의 기본 정책, 그 밖에는(없음, 빈 값,
   * {@code "TRUE"}, {@code "1"} 등) 받지 않는 정책이다. 다른 환경 변수는 읽지 않는다.
   */
  static ImagePullPolicy pullOnlyOnCi(Function<String, String> environment) {
    return "true".equals(environment.apply(CI)) ? PullPolicy.defaultPolicy() : NEVER_PULL;
  }
}
