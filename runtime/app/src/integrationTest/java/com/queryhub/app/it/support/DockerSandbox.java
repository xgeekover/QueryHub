package com.queryhub.app.it.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/**
 * 통합 시험 도우미 (P1-12f, K3): 업무 DB 컨테이너의 샌드박스 규칙. Docker 에 묻지 않는 순수한 판단만 모았다. Docker 를 쓰는 쪽은 {@code
 * it.dbprovider.SandboxContainers} 다. {@code DockerSandboxTest} 가 Docker 없이 갈래마다 본다.
 *
 * <ul>
 *   <li>방식 ({@link #decide}): Testcontainers 의 호스트 주소 {@code
 *       DockerClientFactory.dockerHostIpAddress()} (컨테이너의 {@code getHost()} 와 같은 값. {@code
 *       TESTCONTAINERS_HOST_OVERRIDE} 가 있으면 그 값, 없으면 {@code docker.host}/{@code DOCKER_HOST} 가
 *       {@code tcp://} 일 때 그 호스트)가 사설 IPv4 리터럴(10/8, 172.16/12, 192.168/16)일 때만 REMOTE 이고 그 주소에
 *       묶는다. 그 밖의 모든 값(null, 빈 값, localhost, 127/8, ::1, 0.0.0.0, 호스트 이름, 공인 IPv4, 모든 IPv6. unix
 *       소켓이나 전달된 소켓은 localhost 가 된다)은 LOCAL 이다 (지금처럼 127.0.0.1). 이름을 찾지(DNS) 않는다. 시험 JVM 자신이 컨테이너
 *       안에서 돌고 unix 소켓을 쓰면 Testcontainers 가 주는 값은 브리지 네트워크의 게이트웨이(보통 사설 172.x)라 REMOTE 가 된다.
 *   <li>포트 ({@link #choosePort}): REMOTE 는 18000-18999 가운데 데몬에서 이미 열린 포트를 뺀 무작위 포트. LOCAL 은 Docker
 *       가 고른다.
 *   <li>이름, 라벨, 한도: 두 방식 모두 {@code sbx-queryhub-it-<db>-<16 진 8 자>}, 라벨 {@code sandbox=claude},
 *       프로젝트 라벨, 만든 JVM 의 라벨, 2 GiB 메모리, CPU 2 개 (Queen 결정 A1).
 *   <li>예산 ({@link #budgetAllows}): 실행 중인 {@code sandbox=claude} 컨테이너의 메모리 한도 합에 새 컨테이너의 2 GiB 를 더해
 *       12 GiB 이하일 때만 만든다. 한도가 없는 컨테이너는 2 GiB 로 센다 (규칙은 Queen 결정 A2, 12 GiB 는 사람의 결정 2027-01-01).
 *   <li>바인딩 충돌 ({@link #isBindConflict}, {@link #startWithBindRetry}): 원인 사슬의 「port is already
 *       allocated」, 「address already in use」만 새 포트와 새 이름으로 다시 띄운다 (모두 3 번까지). 다른 실패는 다시 하지 않는다.
 *   <li>청소 ({@link #shouldSweep}): 샌드박스 라벨, 프로젝트 라벨, 이름 앞부분이 모두 맞고, 만든 JVM 이 이 호스트에서 이미 끝났고 15 분 이상
 *       됐거나, (만든 JVM 을 알 수 없거나 다른 호스트면) 60 분보다 오래된 컨테이너만 지운다. 살아 있는 JVM 의 컨테이너는 지우지 않는다. 나이는 데몬의
 *       시계로 잰다 ({@link #daemonNow}).
 * </ul>
 */
public final class DockerSandbox {

  /** 컨테이너 포트를 어디에 묶는가. */
  public enum Mode {
    /** 로컬 데몬 (CI 등): 127.0.0.1 의 Docker 가 고른 포트. */
    LOCAL,
    /** 원격 데몬: 데몬 호스트의 LAN 주소의 18000-18999 포트. */
    REMOTE
  }

  /**
   * 방식 판단의 결과.
   *
   * @param mode 방식
   * @param bindIp 컨테이너 포트를 묶고 시험이 접속하는 주소 (LOCAL 은 {@value #LOOPBACK})
   * @param dockerHostIpAddress 판단에 쓴 값 (출력용)
   */
  public record Decision(Mode mode, String bindIp, String dockerHostIpAddress) {}

  /**
   * 컨테이너를 만든 JVM (라벨 {@value #OWNER_LABEL} 의 값 {@code <호스트>:<pid>:<시작 시각 epoch ms>}).
   *
   * @param host 호스트 이름 (콜론 없음)
   * @param pid 프로세스 번호
   * @param startMillis 프로세스 시작 시각 (epoch ms), 모르면 0
   */
  public record Owner(String host, long pid, long startMillis) {

    /** 라벨 값. */
    public String label() {
      return host + ":" + pid + ":" + startMillis;
    }

    /** 라벨 값을 읽는다. 형식이 틀리면 빈 값이다. */
    public static Optional<Owner> parse(String label) {
      if (label == null) {
        return Optional.empty();
      }
      int last = label.lastIndexOf(':');
      int middle = last <= 0 ? -1 : label.lastIndexOf(':', last - 1);
      if (middle <= 0) {
        return Optional.empty();
      }
      try {
        long pid = Long.parseLong(label.substring(middle + 1, last));
        long start = Long.parseLong(label.substring(last + 1));
        return pid > 0 && start >= 0
            ? Optional.of(new Owner(label.substring(0, middle), pid, start))
            : Optional.empty();
      } catch (NumberFormatException malformed) {
        return Optional.empty();
      }
    }
  }

  /** 프로세스가 기록한 시작 시각 그대로 아직 살아 있는가. */
  @FunctionalInterface
  public interface Liveness {
    boolean isAlive(long pid, long startMillis);
  }

  public static final String LOOPBACK = "127.0.0.1";

  /** REMOTE 의 호스트 포트 범위 (사용자의 샌드박스 규칙). */
  public static final int PORT_MIN = 18000;

  public static final int PORT_MAX = 18999;

  public static final String SANDBOX_LABEL = "sandbox";
  public static final String SANDBOX_VALUE = "claude";
  public static final String PROJECT_LABEL = "queryhub.it";
  public static final String PROJECT_VALUE = "true";
  public static final String OWNER_LABEL = "queryhub.it.owner";

  /** 컨테이너 이름의 앞부분 (docker 목록의 이름은 앞에 / 가 붙는다). */
  public static final String NAME_PREFIX = "sbx-queryhub-it-";

  /** 컨테이너 이름의 DB 부분. */
  public static final Set<String> ROLES = Set.of("mariadb", "postgresql", "oracle");

  /** {@code --memory 2g}. */
  public static final long MEMORY_BYTES = 2L * 1024 * 1024 * 1024;

  /** {@code --cpus 2}. */
  public static final long NANO_CPUS = 2_000_000_000L;

  /** 실행 중인 샌드박스 컨테이너 한도의 합 (새 컨테이너 포함)의 상한. 모든 프로젝트의 컨테이너를 함께 센다. */
  public static final long BUDGET_BYTES = 12L * 1024 * 1024 * 1024;

  /** 바인딩 충돌 때 컨테이너 기동을 모두 몇 번까지 하는가. */
  public static final int MAX_START_ATTEMPTS = 3;

  /** 만든 JVM 을 확인할 수 없는 컨테이너(다른 호스트, 읽을 수 없는 라벨)를 청소하는 나이. */
  public static final Duration SWEEP_AGE = Duration.ofMinutes(60);

  /**
   * 이 호스트 이름의 JVM 이 끝난 컨테이너도 이 나이가 되기 전에는 지우지 않는다 (P1-12f 리뷰 A-R1). integrationTest 태스크 제한(13 분)보다
   * 길다. 같은 호스트 이름의 다른 머신에서 아직 도는 실행의 컨테이너를 지우지 않기 위해서다.
   */
  public static final Duration DEAD_OWNER_MIN_AGE = Duration.ofMinutes(15);

  /** 방식 줄의 앞부분. runtime/app/build.gradle 이 이 앞부분의 줄만 게이트 출력으로 넘긴다. */
  public static final String MODE_LINE_PREFIX = "[it-docker] ";

  private DockerSandbox() {}

  // ---- 방식 (F1) ----

  /** {@code dockerHostIpAddress} 로 방식을 정한다. 이름을 찾지 않는다 (DNS 없음). */
  public static Decision decide(String dockerHostIpAddress) {
    int[] octets = ipv4Literal(dockerHostIpAddress);
    if (octets != null && isPrivate(octets)) {
      return new Decision(Mode.REMOTE, dockerHostIpAddress, dockerHostIpAddress);
    }
    return new Decision(Mode.LOCAL, LOOPBACK, dockerHostIpAddress);
  }

  /** 점 네 개로 나눈 10 진 IPv4 리터럴 (앞의 0, 공백, 부호는 받지 않는다). 아니면 null. */
  private static int[] ipv4Literal(String value) {
    if (value == null) {
      return null;
    }
    String[] parts = value.split("\\.", -1);
    if (parts.length != 4) {
      return null;
    }
    int[] octets = new int[4];
    for (int i = 0; i < 4; i++) {
      String part = parts[i];
      if (part.isEmpty() || part.length() > 3 || (part.length() > 1 && part.charAt(0) == '0')) {
        return null;
      }
      for (int c = 0; c < part.length(); c++) {
        if (part.charAt(c) < '0' || part.charAt(c) > '9') {
          return null;
        }
      }
      octets[i] = Integer.parseInt(part);
      if (octets[i] > 255) {
        return null;
      }
    }
    return octets;
  }

  /** RFC 1918 사설 범위. loopback, 0.0.0.0, link-local, multicast 는 여기에 들지 않는다. */
  private static boolean isPrivate(int[] octets) {
    return octets[0] == 10
        || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
        || (octets[0] == 192 && octets[1] == 168);
  }

  /** 게이트 출력에 넘기는 한 줄 (비밀 없음). */
  public static String modeLine(Decision decision, int swept) {
    String ports = decision.mode() == Mode.REMOTE ? PORT_MIN + "-" + PORT_MAX : "docker-random";
    return MODE_LINE_PREFIX
        + "mode="
        + decision.mode().name().toLowerCase(Locale.ROOT)
        + " bind="
        + decision.bindIp()
        + " ports="
        + ports
        + " swept="
        + swept
        + " (dockerHostIpAddress="
        + printable(decision.dockerHostIpAddress())
        + ")";
  }

  /** 한 줄을 지키도록 제어 문자와 ASCII 밖의 문자를 ? 로 바꾸고 100 자로 자른다. */
  private static String printable(String value) {
    if (value == null) {
      return "null";
    }
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < value.length() && i < 100; i++) {
      char c = value.charAt(i);
      text.append(c < 0x20 || c > 0x7e ? '?' : c);
    }
    return text.toString();
  }

  // ---- 포트, 이름, 라벨 (F2, F4) ----

  /** 18000-18999 가운데 {@code published} 에 없는 무작위 포트. 남은 포트가 없으면 다른 범위로 물러서지 않고 실패한다. */
  public static int choosePort(Set<Integer> published, RandomGenerator random) {
    List<Integer> free = new ArrayList<>();
    for (int port = PORT_MIN; port <= PORT_MAX; port++) {
      if (!published.contains(port)) {
        free.add(port);
      }
    }
    if (free.isEmpty()) {
      throw new IllegalStateException(
          "원격 Docker 데몬의 호스트 포트 "
              + PORT_MIN
              + "-"
              + PORT_MAX
              + " 가 모두 이미 열려 있다. 빈 포트가 없어 컨테이너를 만들지 않는다");
    }
    return free.get(random.nextInt(free.size()));
  }

  /** {@code sbx-queryhub-it-<role>-<16 진 8 자>}. 시도마다 새 이름이다. */
  public static String containerName(String role, RandomGenerator random) {
    if (!ROLES.contains(role)) {
      throw new IllegalArgumentException("알 수 없는 DB 이름: " + role);
    }
    return NAME_PREFIX + role + "-" + String.format(Locale.ROOT, "%08x", random.nextInt());
  }

  /** 컨테이너에 더하는 라벨 (Testcontainers 의 라벨에 합친다). */
  public static Map<String, String> labels(Owner owner) {
    Map<String, String> labels = new LinkedHashMap<>();
    labels.put(SANDBOX_LABEL, SANDBOX_VALUE);
    labels.put(PROJECT_LABEL, PROJECT_VALUE);
    labels.put(OWNER_LABEL, owner.label());
    return labels;
  }

  // ---- 바인딩 충돌 (F3) ----

  /** 원인 사슬의 어느 메시지에 「port is already allocated」나 「address already in use」가 있는가. */
  public static boolean isBindConflict(Throwable failure) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
      String message = cause.getMessage();
      if (message != null) {
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("port is already allocated")
            || lower.contains("address already in use")) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * {@code attempt} 를 바인딩 충돌일 때만 다시 한다 (모두 {@code maxAttempts} 번까지). 실패한 시도마다 {@code afterFailure}
   * 로 그 시도의 컨테이너를 치운다 (치우기의 실패는 원래 실패에 덧붙인다). 다른 실패와 마지막 시도의 실패는 그대로 던진다.
   *
   * @return 성공한 시도의 번호 (1 부터)
   */
  public static int startWithBindRetry(
      int maxAttempts, Runnable attempt, Consumer<RuntimeException> afterFailure) {
    for (int number = 1; ; number++) {
      try {
        attempt.run();
        return number;
      } catch (RuntimeException failure) {
        try {
          afterFailure.accept(failure);
        } catch (RuntimeException cleanup) {
          failure.addSuppressed(cleanup);
        }
        if (number >= maxAttempts || !isBindConflict(failure)) {
          throw failure;
        }
      }
    }
  }

  // ---- 메모리 예산 (F5) ----

  /** 예산에 세는 크기: 한도가 없으면(null, 0 이하) 2 GiB. */
  public static long countedBytes(Long memoryLimit) {
    return memoryLimit == null || memoryLimit <= 0 ? MEMORY_BYTES : memoryLimit;
  }

  /** 실행 중인 샌드박스 컨테이너의 한도들에 새 컨테이너의 2 GiB 를 더해 {@link #BUDGET_BYTES} 이하인가. */
  public static boolean budgetAllows(Collection<Long> runningSandboxLimits) {
    long total = MEMORY_BYTES;
    for (Long limit : runningSandboxLimits) {
      long counted = countedBytes(limit);
      if (counted > BUDGET_BYTES - total) {
        return false;
      }
      total += counted;
    }
    return true;
  }

  // ---- 시작 때의 청소 (F8) ----

  /**
   * 청소할 컨테이너인가. 라벨 {@code sandbox=claude} 와 프로젝트 라벨이 있고 이름이 {@code /sbx-queryhub-it-} 로 시작해야 한다.
   * 그다음 만든 JVM 이 이 호스트 이름의 것이면 그 JVM 이 끝났고 컨테이너가 {@link #DEAD_OWNER_MIN_AGE} 이상 됐을 때만 지운다 (살아 있으면
   * 나이와 상관없이 남긴다). 만든 JVM 을 알 수 없거나 다른 호스트의 것이면 {@link #SWEEP_AGE} 보다 오래됐을 때만 지운다. 나이를 모르거나 음수면(시계가
   * 어긋남) 젊은 것으로 본다.
   *
   * @param names docker 목록의 이름들 (앞에 /)
   * @param createdEpochSeconds docker 목록의 Created (데몬의 시계)
   * @param now 지금 (데몬의 시계, {@link #daemonNow})
   */
  public static boolean shouldSweep(
      Map<String, String> labels,
      String[] names,
      Long createdEpochSeconds,
      Instant now,
      String thisHost,
      Liveness liveness) {
    if (labels == null
        || !SANDBOX_VALUE.equals(labels.get(SANDBOX_LABEL))
        || !PROJECT_VALUE.equals(labels.get(PROJECT_LABEL))) {
      return false;
    }
    if (names == null
        || Arrays.stream(names)
            .noneMatch(name -> name != null && name.startsWith("/" + NAME_PREFIX))) {
      return false;
    }
    Duration age =
        createdEpochSeconds == null
            ? Duration.ZERO
            : Duration.between(Instant.ofEpochSecond(createdEpochSeconds), now);
    if (age.isNegative()) {
      age = Duration.ZERO;
    }
    Optional<Owner> owner = Owner.parse(labels.get(OWNER_LABEL));
    if (owner.isPresent() && owner.get().host().equals(thisHost)) {
      return age.compareTo(DEAD_OWNER_MIN_AGE) >= 0
          && !liveness.isAlive(owner.get().pid(), owner.get().startMillis());
    }
    return age.compareTo(SWEEP_AGE) > 0;
  }

  /**
   * 청소의 「지금」: 데몬의 시각({@code docker info} 의 SystemTime, RFC 3339)을 읽을 수 있으면 그것, 아니면 이 머신의 시각. 컨테이너의
   * Created 도 데몬의 시계라 두 시계가 어긋나도 나이가 틀리지 않는다 (P1-12f 리뷰 A-R3).
   */
  public static Instant daemonNow(String daemonSystemTime, Instant clientNow) {
    if (daemonSystemTime == null || daemonSystemTime.isBlank()) {
      return clientNow;
    }
    try {
      return OffsetDateTime.parse(daemonSystemTime.trim()).toInstant();
    } catch (DateTimeParseException unreadable) {
      return clientNow;
    }
  }

  // ---- 이 JVM (로컬 프로세스, Docker 아님) ----

  /** 이 호스트에서 프로세스 {@code pid} 가 기록한 시작 시각(1 초 오차)으로 살아 있는가. 시작 시각을 모르면 살아 있는 것만 본다. */
  public static boolean processAlive(long pid, long startMillis) {
    Optional<ProcessHandle> handle = ProcessHandle.of(pid);
    if (handle.isEmpty() || !handle.get().isAlive()) {
      return false;
    }
    if (startMillis <= 0) {
      return true;
    }
    Optional<Instant> started = handle.get().info().startInstant();
    return started.isEmpty() || Math.abs(started.get().toEpochMilli() - startMillis) <= 1000;
  }

  /** 이 JVM. 호스트 이름은 {@code hostname} 명령으로 읽는다 (DNS 없음). 읽지 못하면 다른 어떤 호스트와도 같지 않은 이름이다. */
  public static Owner currentOwner() {
    ProcessHandle self = ProcessHandle.current();
    long start = self.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
    return new Owner(hostName(), self.pid(), start);
  }

  private static String hostName() {
    String name = "";
    try {
      Process process = new ProcessBuilder("hostname").redirectErrorStream(true).start();
      try (InputStream output = process.getInputStream()) {
        byte[] bytes = output.readNBytes(256);
        if (process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0) {
          name = new String(bytes, StandardCharsets.UTF_8).trim();
        }
      } finally {
        process.destroy();
      }
    } catch (IOException failure) {
      name = "";
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      name = "";
    }
    String safe = name.replaceAll("[^A-Za-z0-9._-]", "_");
    return safe.isEmpty() ? "unknown-" + UUID.randomUUID() : safe;
  }
}
