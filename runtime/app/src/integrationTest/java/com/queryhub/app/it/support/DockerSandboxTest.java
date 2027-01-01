package com.queryhub.app.it.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.queryhub.app.it.support.DockerSandbox.Decision;
import com.queryhub.app.it.support.DockerSandbox.Mode;
import com.queryhub.app.it.support.DockerSandbox.Owner;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * P1-12f (K3): {@link DockerSandbox} 의 순수한 판단을 Docker 없이 본다 (AC1, AC2, AC4, AC5, AC6). 이름을 찾지(DNS)
 * 않고 Docker 에 묻지 않는다.
 */
class DockerSandboxTest {

  private static final long GIB = 1024L * 1024 * 1024;
  private static final long MIB = 1024L * 1024;
  private static final String HOST = "qh-mac";
  private static final Instant NOW = Instant.parse("2026-12-13T08:00:00Z");

  // ---- AC1: 방식 ----

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "localhost",
        "LOCALHOST",
        "127.0.0.1",
        "127.1.2.3",
        "::1",
        "0.0.0.0",
        "::",
        "169.254.1.1",
        "224.0.0.1",
        "8.8.8.8",
        "fe80::1",
        "2001:db8::1",
        "qh-no-such-host.invalid",
        "172.15.0.1",
        "172.32.0.1",
        "192.169.0.1",
        "11.0.0.1",
        "192.168.0.256",
        "192.168.0",
        "192.168.0.10.1",
        "192.168.00.10",
        " 192.168.0.10",
        "192.168.0.10 ",
        "+192.168.0.10",
        "tcp://192.168.0.10:2375",
        "192.168.0.١٠"
      })
  void everythingButAPrivateIpv4LiteralIsLocalOnLoopback(String value) {
    long start = System.nanoTime();
    Decision decision = DockerSandbox.decide(value);
    Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

    assertThat(decision.mode()).isEqualTo(Mode.LOCAL);
    assertThat(decision.bindIp()).isEqualTo("127.0.0.1");
    assertThat(decision.dockerHostIpAddress()).isEqualTo(value);
    assertThat(elapsed).as("이름을 찾지 않는다 (DNS 지연 없음)").isLessThan(Duration.ofMillis(500));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "192.168.0.10",
        "10.1.2.3",
        "172.16.0.1",
        "172.31.255.255",
        "10.0.0.0",
        "192.168.255.254"
      })
  void aPrivateIpv4LiteralIsRemoteAndBindsExactlyThatAddress(String value) {
    Decision decision = DockerSandbox.decide(value);

    assertThat(decision.mode()).isEqualTo(Mode.REMOTE);
    assertThat(decision.bindIp()).isEqualTo(value);
  }

  @Test
  void theModeLineHasTheFixedPrefixAndNoLineBreak() {
    assertThat(DockerSandbox.modeLine(DockerSandbox.decide("192.168.0.10"), 2))
        .isEqualTo(
            "[it-docker] mode=remote bind=192.168.0.10 ports=18000-18999 swept=2"
                + " (dockerHostIpAddress=192.168.0.10)");
    assertThat(DockerSandbox.modeLine(DockerSandbox.decide("localhost"), 0))
        .isEqualTo(
            "[it-docker] mode=local bind=127.0.0.1 ports=docker-random swept=0"
                + " (dockerHostIpAddress=localhost)");
    assertThat(DockerSandbox.modeLine(DockerSandbox.decide("a\nb"), 0))
        .doesNotContain("\n")
        .endsWith("(dockerHostIpAddress=a?b)");
    assertThat(DockerSandbox.modeLine(DockerSandbox.decide(null), 0))
        .endsWith("(dockerHostIpAddress=null)");
  }

  // ---- AC2: 포트 ----

  @Test
  void theChosenPortIsAlwaysInTheRangeAndNeverAlreadyPublished() {
    RandomGenerator random = new SplittableRandom(20261213L);
    Set<Integer> published = new HashSet<>();
    for (int port = 18000; port <= 18999; port += 2) {
      published.add(port);
    }
    published.addAll(List.of(8080, 9000, 9001, 17999, 19000));
    Set<Integer> seen = new HashSet<>();

    for (int i = 0; i < 5000; i++) {
      int port = DockerSandbox.choosePort(published, random);
      assertThat(port).isBetween(18000, 18999).isOdd();
      assertThat(published).doesNotContain(port);
      seen.add(port);
    }
    assertThat(seen).as("무작위로 고른다").hasSizeGreaterThan(400);
  }

  @Test
  void theOnlyFreePortIsChosen() {
    Set<Integer> published = new HashSet<>();
    for (int port = 18000; port <= 18999; port++) {
      published.add(port);
    }
    published.remove(18765);

    assertThat(DockerSandbox.choosePort(published, new SplittableRandom(1))).isEqualTo(18765);
  }

  @Test
  void whenAllThousandPortsAreTakenTheChooserFailsClearly() {
    Set<Integer> published = new HashSet<>();
    for (int port = 18000; port <= 18999; port++) {
      published.add(port);
    }

    assertThatThrownBy(() -> DockerSandbox.choosePort(published, new SplittableRandom(1)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("18000-18999");
  }

  // ---- 이름과 라벨 (F4) ----

  @Test
  void namesFollowTheSandboxPatternAndDifferPerAttempt() {
    RandomGenerator random = new SplittableRandom(7);
    Set<String> names = new HashSet<>();
    for (String role : List.of("mariadb", "postgresql", "oracle")) {
      for (int i = 0; i < 50; i++) {
        String name = DockerSandbox.containerName(role, random);
        assertThat(name).matches("^sbx-queryhub-it-(mariadb|postgresql|oracle)-[0-9a-f]{8}$");
        names.add(name);
      }
    }
    assertThat(names).hasSize(150);
    assertThatThrownBy(() -> DockerSandbox.containerName("mssql", random))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void ownerLabelsRoundTripAndMalformedOnesAreUnreadable() {
    Owner owner = new Owner("qh-mac.local", 4242, 1765612800123L);

    assertThat(DockerSandbox.labels(owner))
        .containsEntry("sandbox", "claude")
        .containsEntry("queryhub.it", "true")
        .containsEntry("queryhub.it.owner", "qh-mac.local:4242:1765612800123");
    assertThat(Owner.parse(owner.label())).contains(owner);
    for (String malformed :
        new String[] {
          null, "", "qh-mac", "qh-mac:1", ":1:2", "qh-mac:x:2", "qh-mac:1:y", "h:0:1"
        }) {
      assertThat(Owner.parse(malformed)).as("%s", malformed).isEmpty();
    }
  }

  // ---- AC4: 바인딩 충돌 ----

  @Test
  void bindConflictsAreRecognisedAlsoDeepInTheCauseChain() {
    assertThat(
            DockerSandbox.isBindConflict(
                new RuntimeException(
                    "Status 500: driver failed programming external connectivity on endpoint"
                        + " sbx-queryhub-it-mariadb-0a1b2c3d: Bind for 192.168.0.10:18123 failed:"
                        + " port is already allocated")))
        .isTrue();
    assertThat(
            DockerSandbox.isBindConflict(
                new IllegalStateException(
                    "Container startup failed",
                    new RuntimeException(
                        "Could not create/start container",
                        new RuntimeException(
                            "listen tcp4 192.168.0.10:18123: bind: Address already in use")))))
        .isTrue();
  }

  @Test
  void otherStartFailuresAreNotBindConflicts() {
    assertThat(
            DockerSandbox.isBindConflict(
                new RuntimeException(
                    "Status 404: No such image: gvenzl/oracle-free:23-slim",
                    new RuntimeException("No such image"))))
        .isFalse();
    assertThat(
            DockerSandbox.isBindConflict(
                new IllegalStateException(
                    "Wait strategy failed. Container exited with code 1",
                    new RuntimeException(
                        "Timed out waiting for log output matching '.*DATABASE IS READY TO USE!.*'"))))
        .isFalse();
    assertThat(
            DockerSandbox.isBindConflict(
                new IllegalStateException(
                    "Wait strategy failed. Container crashed with out-of-memory (OOMKilled)")))
        .isFalse();
    assertThat(DockerSandbox.isBindConflict(new RuntimeException((String) null))).isFalse();

    RuntimeException loop = new RuntimeException("first");
    RuntimeException second = new RuntimeException("second", loop);
    loop.initCause(second);
    assertThat(DockerSandbox.isBindConflict(loop)).as("원인 사슬의 고리에서 멈춘다").isFalse();
  }

  @Test
  void theRetryStopsAfterThreeAttemptsAndCleansUpEachFailedAttempt() {
    AtomicInteger attempts = new AtomicInteger();
    List<String> cleaned = new ArrayList<>();

    assertThatThrownBy(
            () ->
                DockerSandbox.startWithBindRetry(
                    DockerSandbox.MAX_START_ATTEMPTS,
                    () -> {
                      throw new RuntimeException(
                          "attempt " + attempts.incrementAndGet() + ": port is already allocated");
                    },
                    failure -> cleaned.add(failure.getMessage())))
        .hasMessage("attempt 3: port is already allocated");
    assertThat(attempts).hasValue(3);
    assertThat(cleaned).hasSize(3);
  }

  @Test
  void otherFailuresAreNeverRetriedButStillCleanedUp() {
    AtomicInteger attempts = new AtomicInteger();
    List<String> cleaned = new ArrayList<>();

    assertThatThrownBy(
            () ->
                DockerSandbox.startWithBindRetry(
                    3,
                    () -> {
                      attempts.incrementAndGet();
                      throw new IllegalStateException(
                          "Wait strategy failed. Container crashed with out-of-memory (OOMKilled)");
                    },
                    failure -> {
                      cleaned.add("removed");
                      throw new RuntimeException("cleanup failed");
                    }))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("OOMKilled")
        .satisfies(
            failure ->
                assertThat(failure.getSuppressed())
                    .singleElement()
                    .extracting(Throwable::getMessage)
                    .isEqualTo("cleanup failed"));
    assertThat(attempts).hasValue(1);
    assertThat(cleaned).containsExactly("removed");
  }

  @Test
  void aBindConflictFollowedBySuccessStartsOnTheSecondAttempt() {
    AtomicInteger attempts = new AtomicInteger();

    int attempt =
        DockerSandbox.startWithBindRetry(
            3,
            () -> {
              if (attempts.incrementAndGet() == 1) {
                throw new RuntimeException("address already in use");
              }
            },
            failure -> {});

    assertThat(attempt).isEqualTo(2);
    assertThat(attempts).hasValue(2);
  }

  // ---- AC5: 청소 ----

  private static Map<String, String> sandboxLabels(String owner) {
    Map<String, String> labels = new HashMap<>();
    labels.put("sandbox", "claude");
    labels.put("queryhub.it", "true");
    labels.put("org.testcontainers.sessionId", "x");
    if (owner != null) {
      labels.put("queryhub.it.owner", owner);
    }
    return labels;
  }

  private static Long minutesAgo(long minutes) {
    return NOW.minus(Duration.ofMinutes(minutes)).getEpochSecond();
  }

  private static final String[] OUR_NAME = {"/sbx-queryhub-it-mariadb-0a1b2c3d"};
  private static final DockerSandbox.Liveness ALL_DEAD = (pid, start) -> false;
  private static final DockerSandbox.Liveness ALL_ALIVE = (pid, start) -> true;

  /**
   * A-R1: 같은 호스트 이름의 끝난 JVM 이라도 15 분이 되기 전에는 남긴다 (같은 이름의 다른 머신에서 도는 실행일 수 있다). 15 분은
   * integrationTest 태스크 제한(13 분)보다 길다.
   */
  @Test
  void aContainerWhoseOwnerOnThisHostIsDeadIsSweptOnlyFromFifteenMinutes() {
    for (long minutes : new long[] {0, 1, 10, 14}) {
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(HOST + ":4242:1000"),
                  OUR_NAME,
                  minutesAgo(minutes),
                  NOW,
                  HOST,
                  ALL_DEAD))
          .as("끝난 JVM, %d 분", minutes)
          .isFalse();
    }
    for (long minutes : new long[] {15, 16, 59}) {
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(HOST + ":4242:1000"),
                  OUR_NAME,
                  minutesAgo(minutes),
                  NOW,
                  HOST,
                  ALL_DEAD))
          .as("끝난 JVM, %d 분", minutes)
          .isTrue();
    }
    assertThat(
            DockerSandbox.shouldSweep(
                sandboxLabels(HOST + ":4242:1000"), OUR_NAME, null, NOW, HOST, ALL_DEAD))
        .as("Created 를 모르면 젊은 것으로 본다")
        .isFalse();
  }

  /**
   * A-R3: 나이는 데몬의 시계로 잰다. 이 머신의 시계가 앞서도 데몬의 SystemTime 을 쓰면 젊은 컨테이너를 지우지 않고, 데몬의 시계가 Created 보다 뒤처져
   * 나이가 음수면 젊은 것으로 본다.
   */
  @Test
  void theAgeUsesTheDaemonClockAndANegativeAgeIsYoung() {
    Instant clientTwoHoursAhead = NOW.plus(Duration.ofHours(2));
    Instant daemon =
        DockerSandbox.daemonNow("2026-12-13T17:00:00.123456789+09:00", clientTwoHoursAhead);

    assertThat(daemon).isEqualTo(Instant.parse("2026-12-13T08:00:00.123456789Z"));
    for (String owner : new String[] {HOST + ":4242:1000", "other-mac:4242:1000", null}) {
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(owner), OUR_NAME, minutesAgo(10), daemon, HOST, ALL_DEAD))
          .as("데몬 시계로 10 분, owner %s", owner)
          .isFalse();
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(owner),
                  OUR_NAME,
                  minutesAgo(10),
                  clientTwoHoursAhead,
                  HOST,
                  ALL_DEAD))
          .as("이 머신의 시계(2 시간 앞섬)였다면 지웠을 것이다, owner %s", owner)
          .isTrue();
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(owner),
                  OUR_NAME,
                  NOW.plus(Duration.ofHours(3)).getEpochSecond(),
                  NOW,
                  HOST,
                  ALL_DEAD))
          .as("음수 나이(Created 가 지금보다 3 시간 뒤), owner %s", owner)
          .isFalse();
    }
  }

  @Test
  void theDaemonTimeFallsBackToTheClientClockWhenUnreadable() {
    assertThat(DockerSandbox.daemonNow("2026-12-13T08:00:00Z", NOW.plusSeconds(99))).isEqualTo(NOW);
    for (String unreadable : new String[] {null, "", "  ", "yesterday", "2026-12-13 08:00:00"}) {
      assertThat(DockerSandbox.daemonNow(unreadable, NOW)).as("%s", unreadable).isEqualTo(NOW);
    }
  }

  @Test
  void anOldContainerIsSweptWhateverItsOwnerIfThatOwnerIsNotALiveJvmHere() {
    for (String owner :
        new String[] {HOST + ":4242:1000", "other-mac:4242:1000", null, "unreadable"}) {
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(owner), OUR_NAME, minutesAgo(61), NOW, HOST, ALL_DEAD))
          .as("owner %s, 61 분", owner)
          .isTrue();
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(owner), OUR_NAME, minutesAgo(61), NOW, HOST, ALL_ALIVE))
          .as("owner %s (다른 호스트이거나 읽을 수 없으면 생사를 묻지 않는다), 61 분", owner)
          .isEqualTo(owner == null || !owner.startsWith(HOST + ":"));
    }
  }

  @Test
  void aYoungContainerFromAnotherHostOrWithoutAReadableOwnerIsKept() {
    for (String owner : new String[] {"other-mac:4242:1000", null, "unreadable"}) {
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(owner), OUR_NAME, minutesAgo(59), NOW, HOST, ALL_DEAD))
          .as("owner %s, 59 분", owner)
          .isFalse();
    }
  }

  @Test
  void aContainerOfThisLiveJvmIsKeptEvenWhenOld() {
    Owner self = DockerSandbox.currentOwner();

    for (long minutes : new long[] {1, 61, 600}) {
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(self.label()),
                  OUR_NAME,
                  minutesAgo(minutes),
                  NOW,
                  self.host(),
                  DockerSandbox::processAlive))
          .as("이 JVM, %d 분", minutes)
          .isFalse();
    }
  }

  @Test
  void containersWithoutTheSandboxLabelProjectLabelOrOurNameAreNeverSwept() {
    Map<String, String> noSandbox = sandboxLabels(HOST + ":4242:1000");
    noSandbox.remove("sandbox");
    Map<String, String> otherSandbox = sandboxLabels(HOST + ":4242:1000");
    otherSandbox.put("sandbox", "human");
    Map<String, String> noProject = sandboxLabels(HOST + ":4242:1000");
    noProject.remove("queryhub.it");

    for (Map<String, String> labels : List.of(noSandbox, otherSandbox, noProject)) {
      assertThat(DockerSandbox.shouldSweep(labels, OUR_NAME, minutesAgo(600), NOW, HOST, ALL_DEAD))
          .as("%s", labels)
          .isFalse();
    }
    for (String[] names :
        new String[][] {
          {"/sbx-otherproject-db"},
          {"/sbx-queryhub-db"},
          {"/other-app"},
          {"sbx-queryhub-it-mariadb-0a1b2c3d"},
          {"/x/sbx-queryhub-it-mariadb-0a1b2c3d"},
          {},
          null
        }) {
      assertThat(
              DockerSandbox.shouldSweep(
                  sandboxLabels(HOST + ":4242:1000"), names, minutesAgo(600), NOW, HOST, ALL_DEAD))
          .as("%s", (Object) names)
          .isFalse();
    }
    assertThat(DockerSandbox.shouldSweep(null, OUR_NAME, minutesAgo(600), NOW, HOST, ALL_DEAD))
        .isFalse();
  }

  @Test
  void processLivenessChecksThePidAndItsStartTime() {
    Owner self = DockerSandbox.currentOwner();

    assertThat(self.host()).doesNotContain(":").isNotBlank();
    assertThat(DockerSandbox.processAlive(self.pid(), self.startMillis())).isTrue();
    assertThat(DockerSandbox.processAlive(self.pid(), 0)).isTrue();
    assertThat(DockerSandbox.processAlive(self.pid(), self.startMillis() - 3_600_000))
        .as("같은 pid 라도 시작 시각이 다르면 다른 프로세스다")
        .isEqualTo(self.startMillis() == 0);
    assertThat(DockerSandbox.processAlive(Long.MAX_VALUE, 0)).isFalse();
  }

  // ---- AC6: 메모리 예산 ----

  /** 상한은 12 GiB 다 (사람의 결정, 2027-01-01). 10 GiB 가 돌고 있으면 새 2 GiB 가 꼭 들어간다. */
  @Test
  void theNewTwoGibFitsNextToAtMostTenGib() {
    assertThat(DockerSandbox.budgetAllows(List.of())).isTrue();
    assertThat(DockerSandbox.budgetAllows(List.of(2 * GIB))).isTrue();
    assertThat(DockerSandbox.budgetAllows(List.of(2 * GIB + GIB / 2, GIB + GIB / 2))).isTrue();
    assertThat(DockerSandbox.budgetAllows(List.of(10 * GIB))).isTrue();
    assertThat(DockerSandbox.budgetAllows(List.of(4 * GIB, 3 * GIB, 3 * GIB))).isTrue();
  }

  @Test
  void moreThanTwelveGibInTotalIsRefused() {
    assertThat(DockerSandbox.budgetAllows(List.of(10 * GIB + MIB))).isFalse();
    assertThat(DockerSandbox.budgetAllows(List.of(10 * GIB, MIB))).isFalse();
    assertThat(DockerSandbox.budgetAllows(List.of(4 * GIB, 4 * GIB, 4 * GIB))).isFalse();
    assertThat(DockerSandbox.budgetAllows(List.of(Long.MAX_VALUE))).isFalse();
    assertThat(DockerSandbox.budgetAllows(List.of(2 * GIB, Long.MAX_VALUE))).isFalse();
  }

  /** 한도가 없는(0) 컨테이너와 한도를 모르는(null) 컨테이너는 2 GiB 로 센다: 다섯이면 새 것이 들어가고 여섯이면 아니다. */
  @Test
  void containersWithoutAKnownLimitFillTheBudgetAsTwoGibEach() {
    List<Long> mixed = new ArrayList<>(Arrays.asList(0L, null, 2 * GIB, null, 0L));

    assertThat(DockerSandbox.budgetAllows(Collections.nCopies(5, 0L))).isTrue();
    assertThat(DockerSandbox.budgetAllows(Collections.nCopies(6, 0L))).isFalse();
    assertThat(DockerSandbox.budgetAllows(Collections.nCopies(5, null))).isTrue();
    assertThat(DockerSandbox.budgetAllows(Collections.nCopies(6, null))).isFalse();
    assertThat(DockerSandbox.budgetAllows(mixed)).isTrue();
    mixed.add(MIB);
    assertThat(DockerSandbox.budgetAllows(mixed)).isFalse();
  }

  @Test
  void unlimitedOrUnknownLimitsCountAsTwoGib() {
    assertThat(DockerSandbox.countedBytes(0L)).isEqualTo(2 * GIB);
    assertThat(DockerSandbox.countedBytes(-1L)).isEqualTo(2 * GIB);
    assertThat(DockerSandbox.countedBytes(null)).isEqualTo(2 * GIB);
    assertThat(DockerSandbox.countedBytes(GIB)).isEqualTo(GIB);
  }
}
