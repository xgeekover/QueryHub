package com.queryhub.app.it.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.images.ImagePullPolicy;
import org.testcontainers.images.PullPolicy;
import org.testcontainers.utility.DockerImageName;

/**
 * P1-10a, P1-11 R2: {@link ImagePolicies} 의 갈래를 주입한 환경으로 본다. 실제 환경 변수를 읽지 않고 Docker 에 묻지 않는다 (CI
 * 갈래는 정책이 무엇인지만 보고 그 정책을 부르지 않는다).
 */
class ImagePoliciesTest {

  /** 어디에도 없는 이미지 이름. 받지 않는 정책은 이 이름에도 false 다. */
  private static final DockerImageName MISSING =
      DockerImageName.parse("queryhub-it/no-such-image:p1-10a");

  @Test
  void withoutTheCiVariablesTheImageIsNeverPulled() {
    ImagePullPolicy policy = ImagePolicies.pullOnlyOnCi(Map.<String, String>of()::get);

    assertNeverPulls(policy);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "false", "TRUE", "True", "1", " true", "true "})
  void ciValuesOtherThanExactlyTrueNeverPull(String value) {
    assertNeverPulls(
        ImagePolicies.pullOnlyOnCi(Map.of("CI", value, "GITHUB_ACTIONS", "true")::get));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "false", "TRUE", "True", "1", " true", "true "})
  void githubActionsValuesOtherThanExactlyTrueNeverPull(String value) {
    assertNeverPulls(
        ImagePolicies.pullOnlyOnCi(Map.of("CI", "true", "GITHUB_ACTIONS", value)::get));
  }

  /** P1-11 사람의 결정 (d): 셸 전역의 CI=true 만으로는 받지 않는다. */
  @Test
  void ciTrueWithoutGithubActionsNeverPulls() {
    assertNeverPulls(ImagePolicies.pullOnlyOnCi(Map.of("CI", "true")::get));
  }

  @Test
  void githubActionsTrueWithoutCiNeverPulls() {
    assertNeverPulls(ImagePolicies.pullOnlyOnCi(Map.of("GITHUB_ACTIONS", "true")::get));
  }

  @Test
  void ciAndGithubActionsTrueUseTheTestcontainersDefaultPolicy() {
    ImagePullPolicy policy =
        ImagePolicies.pullOnlyOnCi(Map.of("CI", "true", "GITHUB_ACTIONS", "true")::get);

    assertThat(policy).isSameAs(PullPolicy.defaultPolicy());
  }

  @Test
  void onlyTheCiAndGithubActionsVariablesAreRead() {
    List<String> asked = new ArrayList<>();

    ImagePolicies.pullOnlyOnCi(
        name -> {
          asked.add(name);
          return null;
        });

    assertThat(asked).containsExactly("CI", "GITHUB_ACTIONS");
  }

  private static void assertNeverPulls(ImagePullPolicy policy) {
    assertThat(policy).isNotSameAs(PullPolicy.defaultPolicy());
    assertThat(policy.shouldPull(MISSING)).isFalse();
  }
}
