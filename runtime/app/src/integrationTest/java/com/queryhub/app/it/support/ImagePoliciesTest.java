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
 * P1-10a: {@link ImagePolicies} 의 두 갈래를 주입한 환경으로 본다. 실제 환경 변수를 읽지 않고 Docker 에 묻지 않는다 (CI=true 갈래는
 * 정책이 무엇인지만 보고 그 정책을 부르지 않는다).
 */
class ImagePoliciesTest {

  /** 어디에도 없는 이미지 이름. 받지 않는 정책은 이 이름에도 false 다. */
  private static final DockerImageName MISSING =
      DockerImageName.parse("queryhub-it/no-such-image:p1-10a");

  @Test
  void withoutTheCiVariableTheImageIsNeverPulled() {
    ImagePullPolicy policy = ImagePolicies.pullOnlyOnCi(Map.<String, String>of()::get);

    assertThat(policy).isNotSameAs(PullPolicy.defaultPolicy());
    assertThat(policy.shouldPull(MISSING)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "false", "TRUE", "True", "1", " true", "true "})
  void ciValuesOtherThanExactlyTrueNeverPull(String value) {
    ImagePullPolicy policy = ImagePolicies.pullOnlyOnCi(Map.of("CI", value)::get);

    assertThat(policy).isNotSameAs(PullPolicy.defaultPolicy());
    assertThat(policy.shouldPull(MISSING)).isFalse();
  }

  @Test
  void ciTrueUsesTheTestcontainersDefaultPolicy() {
    ImagePullPolicy policy = ImagePolicies.pullOnlyOnCi(Map.of("CI", "true")::get);

    assertThat(policy).isSameAs(PullPolicy.defaultPolicy());
  }

  @Test
  void onlyTheCiVariableIsRead() {
    List<String> asked = new ArrayList<>();

    ImagePolicies.pullOnlyOnCi(
        name -> {
          asked.add(name);
          return null;
        });

    assertThat(asked).containsExactly("CI");
  }
}
