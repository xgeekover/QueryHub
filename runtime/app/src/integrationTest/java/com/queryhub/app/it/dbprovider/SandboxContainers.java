package com.queryhub.app.it.dbprovider;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.ContainerPort;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.queryhub.app.it.support.DockerSandbox;
import com.queryhub.app.it.support.DockerSandbox.Decision;
import com.queryhub.app.it.support.DockerSandbox.Mode;
import com.queryhub.app.it.support.DockerSandbox.Owner;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.testcontainers.DockerClientFactory;

/**
 * P1-12f (K3): 업무 DB 컨테이너를 사용자의 샌드박스 규칙으로 띄운다 ({@link DockerSandbox} 의 판단을 Testcontainers 의 docker
 * 클라이언트에 잇는다). P1-07 AC19 의 {@code LoopbackPorts.only} (127.0.0.1 바인딩만 하던 수정기)를 바꾼다.
 *
 * <ul>
 *   <li>JVM 마다 한 번 ({@link Daemon#prepare()}): 방식을 정하고, 이 프로젝트가 남긴 샌드박스 컨테이너를 청소하고, 방식 줄({@code
 *       [it-docker] mode=…})을 한 번 찍는다.
 *   <li>컨테이너를 만들 때마다 ({@link Sandbox#modifier()}): 메모리 예산을 기다리고, 이름, 라벨(Testcontainers 의 라벨에 합친다),
 *       2 GiB/CPU 2 개 한도, 방식에 따른 포트 바인딩(LOCAL 127.0.0.1 의 Docker 가 고른 포트, REMOTE 데몬 LAN 주소의
 *       18000-18999)을 둔다. {@code publishAllPorts} 는 끈다.
 *   <li>바인딩 충돌 ({@link Sandbox#start(Runnable)}): 컨테이너 클래스의 {@code doStart()} 를 감싸 새 포트와 새 이름으로 모두
 *       3 번까지 띄운다. 실패한 시도의 컨테이너는 이름으로 지운다 (이 JVM 의 만든 JVM 라벨이 붙은 것만). 세 컨테이너 클래스 모두 Testcontainers
 *       자신의 기동 시도는 1 번이라 (MariaDB 는 Queen 의 결정으로 3 번에서 1 번으로 줄였다) 이 다시 띄우기가 유일한 재시도다.
 * </ul>
 *
 * <p>이 클래스가 Docker 에 하는 일은 목록, inspect, {@code docker info}(데몬의 시각), 그리고 이 프로젝트의 샌드박스 컨테이너(라벨과 이름
 * 앞부분이 맞는 것)를 지우는 것뿐이다.
 *
 * <p>남은 경쟁 (P1-12f 리뷰 A-R10): 예산 검사는 「검사한 뒤 만든다」라서, 두 JVM 이 같은 순간에 검사하면 둘 다 통과해 합계가 잠시 12 GiB 를 넘을
 * 수 있다 (두 실행이면 14 GiB 까지). 데몬 쪽에 잠금이 없어 이 시험이 막을 수 없다.
 */
final class SandboxContainers {

  /** 예산이 찰 때 기다리는 최대 시간. integrationTest 태스크의 13 분 제한 안에 끝나도록 짧게 둔다. */
  static final Duration BUDGET_WAIT = Duration.ofMinutes(3);

  private static final Duration BUDGET_POLL = Duration.ofSeconds(5);

  private SandboxContainers() {}

  /** 예산이 찼을 때의 메시지. 숫자는 검사하는 상수에서 만든다. {@code limits} 는 막는 컨테이너의 이름과 한도다. */
  static String budgetFull(Map<String, Long> limits) {
    String perContainer = gib(DockerSandbox.MEMORY_BYTES);
    return "샌드박스 메모리 예산("
        + gib(DockerSandbox.BUDGET_BYTES)
        + ")이 찼다. 새 컨테이너("
        + perContainer
        + ")를 만들지 않는다. 실행 중인 sandbox=claude 컨테이너의 한도 (0 은 한도 없음, "
        + perContainer
        + " 로 센다): "
        + limits;
  }

  private static String gib(long bytes) {
    return bytes / (1024L * 1024 * 1024) + " GiB";
  }

  /** 컨테이너를 만들 때 데몬에 묻는 일. 시험({@code SandboxContainersTest})은 Docker 없는 가짜를 준다. */
  interface Daemon {

    /**
     * JVM 마다 한 번: 방식, 청소, 방식 줄. 그 뒤로는 같은 결과를 돌려준다. 실패도 기억한다(실제 데몬의 {@code prepareFailure}, 리뷰
     * A2-R1): 처음 준비가 실패하면(예: 목록의 실패) 그 뒤의 호출은 청소를 다시 하지 않고 그 실패를 원인으로 실패한다.
     */
    Decision prepare();

    /** 실행 중인 컨테이너가 데몬에서 연 호스트 포트 (PublicPort). */
    Set<Integer> publishedHostPorts();

    /** 실행 중인 샌드박스 컨테이너의 한도 합에 2 GiB 를 더해 12 GiB 이하가 될 때까지 기다린다. 기다린 끝에도 넘으면 실패한다. */
    void awaitMemoryBudget();

    /**
     * 이 프로젝트의 샌드박스 컨테이너를 이름으로 지운다. 먼저 inspect 해서 라벨 {@value DockerSandbox#OWNER_LABEL} 가 이
     * JVM({@link #owner()})일 때만 지운다 (이름이 우연히 겹친 남의 컨테이너는 남긴다). 없으면 그냥 넘어간다.
     */
    void removeByName(String name);

    /** 컨테이너 라벨의 만든 JVM. */
    Owner owner();

    /** 게이트 출력에 넘기는 한 줄 ({@code [it-docker] } 로 시작한다. runtime/app/build.gradle 의 onOutput 이 넘긴다). */
    default void report(String line) {
      System.out.println(line);
    }
  }

  /** 컨테이너 클래스 하나의 샌드박스 (DB 이름과 컨테이너 포트). */
  static final class Sandbox {
    private final String role;
    private final int containerPort;
    private final Daemon daemon;

    /** 지금 기동(start) 안에서 만든 이름들. 실패하면 모두 지우고, 성공하면 마지막(실행 중인 컨테이너) 앞의 것을 지운다. */
    private final List<String> attemptNames = new CopyOnWriteArrayList<>();

    Sandbox(String role, int containerPort, Daemon daemon) {
      if (!DockerSandbox.ROLES.contains(role)) {
        throw new IllegalArgumentException("알 수 없는 DB 이름: " + role);
      }
      this.role = role;
      this.containerPort = containerPort;
      this.daemon = Objects.requireNonNull(daemon);
    }

    /** {@code withCreateContainerCmdModifier} 에 넘긴다. Testcontainers 는 기동 시도마다 다시 부른다. */
    Consumer<CreateContainerCmd> modifier() {
      return command -> {
        Decision decision = daemon.prepare();
        daemon.awaitMemoryBudget();
        Integer hostPort =
            decision.mode() == Mode.REMOTE
                ? DockerSandbox.choosePort(daemon.publishedHostPorts(), ThreadLocalRandom.current())
                : null;
        String name = DockerSandbox.containerName(role, ThreadLocalRandom.current());
        attemptNames.add(name);
        apply(command, decision, containerPort, hostPort, name, daemon.owner());
      };
    }

    /**
     * 컨테이너 클래스의 {@code doStart()} 에서 {@code super.doStart()} 를 넘겨 부른다. 바인딩 충돌만 모두 {@value
     * DockerSandbox#MAX_START_ATTEMPTS} 번까지 다시 한다. 실패한 시도마다 그 시도에서 만든 이름의 컨테이너를 지운다. 성공하면 한 {@code
     * doStart()} 안에서 수정기가 여러 번 불렸을 때(Testcontainers 자신의 재시도) 마지막 이름 앞의 컨테이너도 지운다.
     */
    void start(Runnable doStart) {
      try {
        DockerSandbox.startWithBindRetry(
            DockerSandbox.MAX_START_ATTEMPTS, doStart, failure -> removeAttempts());
        removeEarlierAttemptsBestEffort();
      } finally {
        attemptNames.clear();
      }
    }

    /**
     * 성공한 기동 뒤: 실행 중인 마지막 이름 앞의 컨테이너를 지운다. 지우기의 실패는 기동을 실패로 만들지 않고 {@code [it-docker] cleanup-skip
     * <이름>: <상태>} 한 줄만 남긴다 (리뷰 A2-R3). 남은 것은 다음 실행의 청소가 맡는다.
     */
    private void removeEarlierAttemptsBestEffort() {
      List<String> all = List.copyOf(attemptNames);
      attemptNames.clear();
      for (String name : all.subList(0, Math.max(0, all.size() - 1))) {
        try {
          daemon.removeByName(name);
        } catch (RuntimeException failure) {
          daemon.report(
              DockerSandbox.MODE_LINE_PREFIX + "cleanup-skip " + name + ": " + status(failure));
        }
      }
    }

    /** 실패한 시도 뒤: 지금 기동에서 만든 이름의 컨테이너를 모두 지운다. */
    private void removeAttempts() {
      List<String> names = List.copyOf(attemptNames);
      attemptNames.clear();
      RuntimeException first = null;
      for (String name : names) {
        try {
          daemon.removeByName(name);
        } catch (RuntimeException failure) {
          if (first == null) {
            first = failure;
          } else {
            first.addSuppressed(failure);
          }
        }
      }
      if (first != null) {
        throw first;
      }
    }
  }

  /** Testcontainers 의 docker 클라이언트를 쓰는 샌드박스. */
  static Sandbox sandbox(String role, int containerPort) {
    return new Sandbox(role, containerPort, TestcontainersDaemon.INSTANCE);
  }

  /** 이 JVM 의 방식 (처음 부르면 청소하고 방식 줄을 찍는다). */
  static Decision decision() {
    return TestcontainersDaemon.INSTANCE.prepare();
  }

  /** 시험이 컨테이너에 접속하는 주소: LOCAL 은 127.0.0.1 그대로, REMOTE 는 묶은 LAN 주소 (= 컨테이너의 getHost()). */
  static String connectHost() {
    return decision().bindIp();
  }

  /**
   * 만들기 명령에 샌드박스 설정을 둔다: 이름, 라벨(있는 라벨에 합친다. {@code withLabels} 는 맵을 바꾸므로 Testcontainers 의 라벨이 사라지지
   * 않게 한다. 맵은 Testcontainers 가 뒤에 라벨을 더 넣을 수 있게 바꿀 수 있는 맵이다), 2 GiB/CPU 2 개 한도(MemorySwap 은 두지
   * 않는다), 포트 바인딩 하나, {@code publishAllPorts=false}.
   *
   * @param hostPort REMOTE 의 호스트 포트 (18000-18999). LOCAL 은 null (Docker 가 고른다)
   */
  static void apply(
      CreateContainerCmd command,
      Decision decision,
      int containerPort,
      Integer hostPort,
      String name,
      Owner owner) {
    Ports.Binding binding;
    if (decision.mode() == Mode.REMOTE) {
      Decision recheck = DockerSandbox.decide(decision.bindIp());
      if (recheck.mode() != Mode.REMOTE || !recheck.bindIp().equals(decision.bindIp())) {
        throw new IllegalArgumentException(
            "REMOTE 의 묶는 주소는 사설 IPv4 리터럴이어야 한다: " + decision.bindIp());
      }
      if (hostPort == null
          || hostPort < DockerSandbox.PORT_MIN
          || hostPort > DockerSandbox.PORT_MAX) {
        throw new IllegalArgumentException("REMOTE 의 호스트 포트는 18000-18999 여야 한다: " + hostPort);
      }
      binding = Ports.Binding.bindIpAndPort(decision.bindIp(), hostPort);
    } else {
      binding = Ports.Binding.bindIp(DockerSandbox.LOOPBACK);
    }
    HostConfig hostConfig =
        Objects.requireNonNullElseGet(command.getHostConfig(), HostConfig::newHostConfig);
    hostConfig
        .withPublishAllPorts(false)
        .withPortBindings(new PortBinding(binding, ExposedPort.tcp(containerPort)))
        .withMemory(DockerSandbox.MEMORY_BYTES)
        .withNanoCPUs(DockerSandbox.NANO_CPUS);
    command.withHostConfig(hostConfig);
    Map<String, String> labels = new LinkedHashMap<>();
    if (command.getLabels() != null) {
      labels.putAll(command.getLabels());
    }
    labels.putAll(DockerSandbox.labels(owner));
    command.withLabels(labels);
    command.withName(name);
  }

  /**
   * 라벨이 이 프로젝트의 샌드박스이고 {@code owner} 가 만든 것인가 ({@link Daemon#removeByName} 이 남의 컨테이너를 지우지 않게 한다).
   */
  static boolean ownedBy(Map<String, String> labels, Owner owner) {
    return labels != null
        && DockerSandbox.SANDBOX_VALUE.equals(labels.get(DockerSandbox.SANDBOX_LABEL))
        && DockerSandbox.PROJECT_VALUE.equals(labels.get(DockerSandbox.PROJECT_LABEL))
        && owner.label().equals(labels.get(DockerSandbox.OWNER_LABEL));
  }

  /**
   * 청소가 보는 목록의 한 줄 (docker 목록의 Id, 라벨, 이름들, Created).
   *
   * @param names docker 목록의 이름들 (앞에 /)
   */
  record Listed(String id, Map<String, String> labels, String[] names, Long created) {}

  /**
   * F8 의 청소 (Docker 없이 시험할 수 있게 목록, 시각, 지우기를 받는다): {@link DockerSandbox#shouldSweep} 인 것만 {@code
   * remover} 로 지우고 지운 수를 돌려준다. 지우기는 컨테이너마다 할 수 있는 만큼만 한다 (리뷰 A2-R1): 이미 없거나 지우는 중이면(NotFound,
   * Conflict) 조용히 넘어가고, 다른 Docker 오류면 {@code [it-docker] sweep-skip <이름>: <상태>} 한 줄을 남기고 넘어간다. 어느
   * 쪽도 지운 수에 넣지 않는다. Docker 오류가 아닌 실패는 그대로 던진다.
   */
  static int sweep(
      List<Listed> listed,
      Instant now,
      String thisHost,
      DockerSandbox.Liveness liveness,
      Consumer<String> remover,
      Consumer<String> report) {
    int swept = 0;
    for (Listed container : listed) {
      if (!DockerSandbox.shouldSweep(
          container.labels(), container.names(), container.created(), now, thisHost, liveness)) {
        continue;
      }
      try {
        remover.accept(container.id());
        swept++;
      } catch (NotFoundException | ConflictException gone) {
        // 그사이 다른 곳에서 지워졌거나 지우는 중이다 (같이 시작한 다른 JVM 의 청소).
      } catch (DockerException failure) {
        report.accept(
            DockerSandbox.MODE_LINE_PREFIX
                + "sweep-skip "
                + sweptName(container)
                + ": "
                + status(failure));
      }
    }
    return swept;
  }

  /**
   * {@code sweep-skip} 줄의 이름 (리뷰 C3-R2): 청소가 본 이름, 곧 {@code /sbx-queryhub-it-} 로 시작하는 첫 이름이다. 목록의 첫
   * 이름은 다른 컨테이너의 옛 링크 별명({@code /<다른 컨테이너>/<별명>})일 수 있어 쓰지 않는다. 맞는 이름이 없으면 짧은 Id(12 자)다.
   */
  static String sweptName(Listed container) {
    if (container.names() != null) {
      for (String name : container.names()) {
        if (name != null && name.startsWith("/" + DockerSandbox.NAME_PREFIX)) {
          return name;
        }
      }
    }
    String id = container.id();
    return id.length() > 12 ? id.substring(0, 12) : id;
  }

  /** 경고 줄의 상태: Docker 오류면 HTTP 상태 번호, 아니면 예외 클래스 이름 (메시지는 넣지 않는다). */
  static String status(RuntimeException failure) {
    return failure instanceof DockerException docker && docker.getHttpStatus() > 0
        ? "status=" + docker.getHttpStatus()
        : failure.getClass().getSimpleName();
  }

  // ---- 세션 검사 (F7) ----

  /** 실행 중인 컨테이너가 실제로 연 바인딩의 HostIp 들 (docker inspect 의 NetworkSettings.Ports). */
  static List<String> publishedHostIps(InspectContainerResponse info) {
    List<String> hostIps = new ArrayList<>();
    for (Ports.Binding binding : bindings(info)) {
      hostIps.add(String.valueOf(binding.getHostIp()));
    }
    return hostIps;
  }

  /** 실행 중인 컨테이너가 실제로 연 바인딩의 HostPort 들. */
  static List<String> publishedHostPorts(InspectContainerResponse info) {
    List<String> hostPorts = new ArrayList<>();
    for (Ports.Binding binding : bindings(info)) {
      hostPorts.add(String.valueOf(binding.getHostPortSpec()));
    }
    return hostPorts;
  }

  private static List<Ports.Binding> bindings(InspectContainerResponse info) {
    List<Ports.Binding> all = new ArrayList<>();
    Ports ports = info.getNetworkSettings() == null ? null : info.getNetworkSettings().getPorts();
    if (ports == null) {
      return all;
    }
    for (Ports.Binding[] perPort : ports.getBindings().values()) {
      if (perPort != null) {
        all.addAll(List.of(perPort));
      }
    }
    return all;
  }

  /** 이 JVM 의 Testcontainers 세션이 쓰는 Ryuk 컨테이너 이름 (Testcontainers 2.0.5 RyukContainer). */
  static String ryukContainerName() {
    return "testcontainers-ryuk-" + DockerClientFactory.SESSION_ID;
  }

  /**
   * 이 시험 세션의 모든 컨테이너 (P1-08a A-AC5): 라벨 {@code org.testcontainers.sessionId} 가 이 JVM 의 {@link
   * DockerClientFactory#SESSION_ID} 인 컨테이너와 이름이 {@link #ryukContainerName()} 인 컨테이너. 멈춘 컨테이너도 넣는다.
   * Testcontainers 의 docker 클라이언트로 docker inspect 한 결과를 이름(앞의 / 포함) 순으로 돌려준다. 다른 세션이나 다른 프로젝트의
   * 컨테이너는 보지 않는다.
   */
  static List<InspectContainerResponse> sessionContainers() {
    DockerClient client = DockerClientFactory.instance().client();
    Set<String> ids = new LinkedHashSet<>();
    for (Container listed :
        client
            .listContainersCmd()
            .withShowAll(true)
            .withLabelFilter(
                Map.of(
                    DockerClientFactory.TESTCONTAINERS_SESSION_ID_LABEL,
                    DockerClientFactory.SESSION_ID))
            .exec()) {
      ids.add(listed.getId());
    }
    for (Container listed :
        client
            .listContainersCmd()
            .withShowAll(true)
            .withNameFilter(List.of(ryukContainerName()))
            .exec()) {
      ids.add(listed.getId());
    }
    List<InspectContainerResponse> containers = new ArrayList<>();
    for (String id : ids) {
      containers.add(client.inspectContainerCmd(id).exec());
    }
    containers.sort(Comparator.comparing(InspectContainerResponse::getName));
    return containers;
  }

  /** 이름(앞의 / 포함)별 HostIp 들. 세션 줄에 찍는다. */
  static Map<String, List<String>> hostIpsByName(List<InspectContainerResponse> containers) {
    Map<String, List<String>> published = new TreeMap<>();
    for (InspectContainerResponse info : containers) {
      published.put(info.getName(), publishedHostIps(info));
    }
    return published;
  }

  // ---- Testcontainers 의 docker 클라이언트 ----

  /** 실제 데몬. 처음 쓸 때까지 Docker 에 닿지 않는다. */
  private enum TestcontainersDaemon implements Daemon {
    INSTANCE;

    private Decision decision;
    private RuntimeException prepareFailure;
    private Owner owner;
    private boolean budgetExhausted;

    @Override
    public synchronized Decision prepare() {
      if (prepareFailure != null) {
        throw new IllegalStateException("이 JVM 의 샌드박스 준비(방식, 청소)가 이미 실패했다", prepareFailure);
      }
      if (decision == null) {
        try {
          Decision decided =
              DockerSandbox.decide(DockerClientFactory.instance().dockerHostIpAddress());
          int swept = sweep();
          System.out.println(DockerSandbox.modeLine(decided, swept));
          decision = decided;
        } catch (RuntimeException failure) {
          // 목록 실패 등은 그대로 실패로 둔다. connectHost() 마다 청소를 다시 하지 않도록 JVM 에 한 번 기억한다 (리뷰 A2-R1).
          prepareFailure = failure;
          throw failure;
        }
      }
      return decision;
    }

    @Override
    public synchronized Owner owner() {
      if (owner == null) {
        owner = DockerSandbox.currentOwner();
      }
      return owner;
    }

    private static DockerClient client() {
      return DockerClientFactory.instance().client();
    }

    /**
     * F8: 라벨 {@code sandbox=claude} 와 프로젝트 라벨, 이름 {@code sbx-queryhub-it-} 로 서버에서 거른 목록(멈춘 것 포함)
     * 가운데 {@link DockerSandbox#shouldSweep} 인 것만 지운다 (서버의 거르기는 덧댄 방어이고, 판단은 shouldSweep 이 다시 한다).
     * 나이는 데몬의 시각으로 잰다.
     */
    private int sweep() {
      Instant now = DockerSandbox.daemonNow(daemonSystemTime(), Instant.now());
      List<Listed> listed = new ArrayList<>();
      for (Container container :
          client()
              .listContainersCmd()
              .withShowAll(true)
              .withLabelFilter(
                  Map.of(
                      DockerSandbox.SANDBOX_LABEL, DockerSandbox.SANDBOX_VALUE,
                      DockerSandbox.PROJECT_LABEL, DockerSandbox.PROJECT_VALUE))
              .withNameFilter(List.of(DockerSandbox.NAME_PREFIX))
              .exec()) {
        listed.add(
            new Listed(
                container.getId(),
                container.getLabels(),
                container.getNames(),
                container.getCreated()));
      }
      return SandboxContainers.sweep(
          listed,
          now,
          owner().host(),
          DockerSandbox::processAlive,
          id -> client().removeContainerCmd(id).withForce(true).withRemoveVolumes(true).exec(),
          this::report);
    }

    /** {@code docker info} 의 SystemTime. 읽지 못하면 null (그러면 이 머신의 시각을 쓴다). */
    private static String daemonSystemTime() {
      try {
        return client().infoCmd().exec().getSystemTime();
      } catch (RuntimeException unreadable) {
        return null;
      }
    }

    @Override
    public Set<Integer> publishedHostPorts() {
      Set<Integer> published = new HashSet<>();
      for (Container running : client().listContainersCmd().exec()) {
        if (running.getPorts() == null) {
          continue;
        }
        for (ContainerPort port : running.getPorts()) {
          if (port.getPublicPort() != null) {
            published.add(port.getPublicPort());
          }
        }
      }
      return published;
    }

    @Override
    public void awaitMemoryBudget() {
      long deadline = System.nanoTime() + BUDGET_WAIT.toNanos();
      while (true) {
        Map<String, Long> limits = runningSandboxLimits();
        if (DockerSandbox.budgetAllows(limits.values())) {
          return;
        }
        synchronized (this) {
          if (budgetExhausted || System.nanoTime() - deadline >= 0) {
            budgetExhausted = true;
            throw new IllegalStateException(budgetFull(limits));
          }
        }
        try {
          Thread.sleep(BUDGET_POLL.toMillis());
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("샌드박스 메모리 예산을 기다리다 중단됐다", interrupted);
        }
      }
    }

    /** 실행 중인 {@code sandbox=claude} 컨테이너(모든 프로젝트)의 이름과 HostConfig.Memory. */
    private static Map<String, Long> runningSandboxLimits() {
      Map<String, Long> limits = new TreeMap<>();
      for (Container running :
          client()
              .listContainersCmd()
              .withLabelFilter(Map.of(DockerSandbox.SANDBOX_LABEL, DockerSandbox.SANDBOX_VALUE))
              .exec()) {
        Long memory;
        try {
          InspectContainerResponse info = client().inspectContainerCmd(running.getId()).exec();
          memory = info.getHostConfig() == null ? null : info.getHostConfig().getMemory();
        } catch (NotFoundException gone) {
          continue;
        }
        String name =
            running.getNames() == null || running.getNames().length == 0
                ? running.getId()
                : running.getNames()[0];
        limits.put(name, memory == null ? 0L : memory);
      }
      return limits;
    }

    @Override
    public void removeByName(String name) {
      if (!name.startsWith(DockerSandbox.NAME_PREFIX)) {
        throw new IllegalArgumentException("샌드박스 이름이 아니다: " + name);
      }
      try {
        InspectContainerResponse info = client().inspectContainerCmd(name).exec();
        Map<String, String> labels = info.getConfig() == null ? null : info.getConfig().getLabels();
        if (!ownedBy(labels, owner())) {
          return;
        }
        client().removeContainerCmd(info.getId()).withForce(true).withRemoveVolumes(true).exec();
      } catch (NotFoundException | ConflictException gone) {
        // Testcontainers 가 이미 지웠거나(실패한 시도는 stop() 으로 치운다) 지우는 중이다.
      }
    }
  }
}
