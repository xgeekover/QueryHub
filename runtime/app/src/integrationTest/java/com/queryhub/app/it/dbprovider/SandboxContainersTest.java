package com.queryhub.app.it.dbprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.queryhub.app.it.support.DockerSandbox;
import com.queryhub.app.it.support.DockerSandbox.Decision;
import com.queryhub.app.it.support.DockerSandbox.Owner;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.shaded.com.github.dockerjava.core.command.CreateContainerCmdImpl;
import org.testcontainers.utility.DockerImageName;

/**
 * P1-12f AC3 (F2, F4, F7): {@link SandboxContainers.Sandbox#modifier()} 를 Docker 없이 만들기 명령에 적용한다.
 * 명령은 Testcontainers 가 실제로 수정기에 넘기는 docker-java 의 {@code CreateContainerCmdImpl} (Testcontainers
 * 2.0.5 안에 들어 있다)이고, 실행하면 실패하는 가짜 실행기를 준다. 데몬은 가짜({@link FakeDaemon})다.
 *
 * <p>주의: {@code CreateContainerCmdImpl} 은 Testcontainers 가 안에 넣은(shaded) 내부 클래스다. Testcontainers 를
 * 올릴 때 위치가 바뀌면 이 시험만 컴파일되지 않는다 (리뷰 A-R7).
 */
class SandboxContainersTest {

  private static final String SESSION_LABEL = "org.testcontainers.sessionId";
  private static final String NAME_PATTERN =
      "^sbx-queryhub-it-(mariadb|postgresql|oracle)-[0-9a-f]{8}$";

  /** Docker 에 닿지 않는 데몬. 부른 횟수를 센다. */
  private static final class FakeDaemon implements SandboxContainers.Daemon {
    private final Decision decision;
    private final Set<Integer> published;
    final AtomicInteger prepared = new AtomicInteger();
    final AtomicInteger budgetChecks = new AtomicInteger();
    final List<String> removed = new ArrayList<>();
    final List<String> reported = new ArrayList<>();

    /** 이 이름들을 지우려 하면 실패한다 (Docker 오류). */
    final Set<String> failingRemovals = new HashSet<>();

    FakeDaemon(String dockerHostIpAddress, Set<Integer> published) {
      this.decision = DockerSandbox.decide(dockerHostIpAddress);
      this.published = published;
    }

    @Override
    public Decision prepare() {
      prepared.incrementAndGet();
      return decision;
    }

    @Override
    public Set<Integer> publishedHostPorts() {
      return published;
    }

    @Override
    public void awaitMemoryBudget() {
      budgetChecks.incrementAndGet();
    }

    @Override
    public void removeByName(String name) {
      if (failingRemovals.contains(name)) {
        throw new DockerException("driver failed to remove root filesystem: secret detail", 500);
      }
      removed.add(name);
    }

    @Override
    public Owner owner() {
      return new Owner("qh-mac", 4242, 1765612800123L);
    }

    @Override
    public void report(String line) {
      reported.add(line);
    }
  }

  /** Testcontainers 가 수정기 앞에 두는 값(모든 인터페이스의 무작위 포트 바인딩, publishAllPorts=true)이 있는 포트. */
  private static final List<Integer> PREBOUND_PORTS = List.of(3306, 5432, 1521, 9000);

  /**
   * Testcontainers 의 세션 라벨과 Testcontainers 식 바인딩(0.0.0.0 의 무작위 포트, {@code publishAllPorts=true})이
   * 이미 있는 만들기 명령 (실행하면 실패한다: 데몬이 없다). 수정기는 이것을 더하지 않고 바꿔야 한다 (리뷰 A-R7).
   */
  private static CreateContainerCmd command() {
    CreateContainerCmd command =
        new CreateContainerCmdImpl(
            unused -> {
              throw new AssertionError("Docker 에 닿으면 안 된다");
            },
            null,
            "mariadb:12.3");
    Map<String, String> labels = new HashMap<>();
    labels.put(SESSION_LABEL, "X");
    labels.put("org.testcontainers", "true");
    List<PortBinding> prebound = new ArrayList<>();
    for (int port : PREBOUND_PORTS) {
      prebound.add(new PortBinding(Ports.Binding.bindIp("0.0.0.0"), ExposedPort.tcp(port)));
    }
    command.getHostConfig().withPublishAllPorts(true).withPortBindings(prebound);
    return command.withLabels(labels);
  }

  private static void assertSandboxIdentity(CreateContainerCmd command, String role) {
    assertThat(command.getName()).matches(NAME_PATTERN).startsWith("sbx-queryhub-it-" + role + "-");
    assertThat(command.getLabels())
        .containsEntry("sandbox", "claude")
        .containsEntry("queryhub.it", "true")
        .containsEntry("queryhub.it.owner", "qh-mac:4242:1765612800123")
        .containsEntry(SESSION_LABEL, "X")
        .containsEntry("org.testcontainers", "true");
    command.getLabels().put("org.testcontainers.version", "2.0.5");
    assertThat(command.getLabels())
        .as("Testcontainers 가 뒤에 라벨을 더 넣을 수 있다")
        .containsKey("org.testcontainers.version");
    HostConfig hostConfig = command.getHostConfig();
    assertThat(hostConfig.getMemory()).isEqualTo(2147483648L);
    assertThat(hostConfig.getNanoCPUs()).isEqualTo(2000000000L);
    assertThat(hostConfig.getMemorySwap()).as("--memory 2g 처럼 MemorySwap 은 두지 않는다").isNull();
    assertThat(hostConfig.getPublishAllPorts()).isFalse();
  }

  private static Ports.Binding onlyBinding(CreateContainerCmd command, int containerPort) {
    Map<ExposedPort, Ports.Binding[]> bindings =
        command.getHostConfig().getPortBindings().getBindings();
    assertThat(bindings).containsOnlyKeys(ExposedPort.tcp(containerPort));
    assertThat(bindings.get(ExposedPort.tcp(containerPort))).hasSize(1);
    return bindings.get(ExposedPort.tcp(containerPort))[0];
  }

  @Test
  void localBindsOnLoopbackWithADockerChosenPortAndIsStillASandbox() {
    FakeDaemon daemon = new FakeDaemon("localhost", Set.of());
    CreateContainerCmd command = command();

    new SandboxContainers.Sandbox("mariadb", 3306, daemon).modifier().accept(command);

    Ports.Binding binding = onlyBinding(command, 3306);
    assertThat(binding.getHostIp()).isEqualTo("127.0.0.1");
    assertThat(binding.getHostPortSpec()).as("Docker 가 고른다").isNull();
    assertSandboxIdentity(command, "mariadb");
    assertThat(daemon.prepared).hasValue(1);
    assertThat(daemon.budgetChecks).hasValue(1);
  }

  @Test
  void remoteBindsOnTheLanAddressWithAPortInTheSandboxRange() {
    FakeDaemon daemon = new FakeDaemon("192.168.0.10", Set.of(8080, 9000, 18000, 18001));
    CreateContainerCmd command = command();

    new SandboxContainers.Sandbox("postgresql", 5432, daemon).modifier().accept(command);

    Ports.Binding binding = onlyBinding(command, 5432);
    assertThat(binding.getHostIp()).isEqualTo("192.168.0.10");
    assertThat(Integer.parseInt(binding.getHostPortSpec()))
        .isBetween(18000, 18999)
        .isNotIn(18000, 18001);
    assertSandboxIdentity(command, "postgresql");
  }

  @Test
  void remoteNeverPicksAPortTheDaemonAlreadyPublishes() {
    Set<Integer> published = new HashSet<>();
    for (int port = 18000; port <= 18999; port++) {
      published.add(port);
    }
    published.remove(18421);
    FakeDaemon daemon = new FakeDaemon("10.1.2.3", published);
    CreateContainerCmd command = command();

    new SandboxContainers.Sandbox("oracle", 1521, daemon).modifier().accept(command);

    Ports.Binding binding = onlyBinding(command, 1521);
    assertThat(binding.getHostIp()).isEqualTo("10.1.2.3");
    assertThat(binding.getHostPortSpec()).isEqualTo("18421");
    assertSandboxIdentity(command, "oracle");
  }

  @Test
  void remoteWithEveryPortTakenRefusesToBuildTheCommand() {
    Set<Integer> published = new HashSet<>();
    for (int port = 18000; port <= 18999; port++) {
      published.add(port);
    }
    FakeDaemon daemon = new FakeDaemon("192.168.0.10", published);

    assertThatThrownBy(
            () ->
                new SandboxContainers.Sandbox("mariadb", 3306, daemon).modifier().accept(command()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("18000-18999");
  }

  @Test
  void aBindConflictRetriesWithAFreshNameAndPortAndRemovesEveryFailedAttempt() {
    FakeDaemon daemon = new FakeDaemon("192.168.0.10", Set.of());
    SandboxContainers.Sandbox sandbox = new SandboxContainers.Sandbox("mariadb", 3306, daemon);
    List<String> names = new ArrayList<>();
    AtomicInteger starts = new AtomicInteger();

    sandbox.start(
        () -> {
          CreateContainerCmd command = command();
          sandbox.modifier().accept(command);
          names.add(command.getName());
          if (starts.incrementAndGet() < 3) {
            throw new IllegalStateException(
                "Could not create/start container",
                new RuntimeException(
                    "Bind for 192.168.0.10:"
                        + onlyBinding(command, 3306).getHostPortSpec()
                        + " failed: port is already allocated"));
          }
        });

    assertThat(starts).hasValue(3);
    assertThat(names).hasSize(3).doesNotHaveDuplicates();
    assertThat(daemon.removed).as("실패한 두 시도의 컨테이너").containsExactly(names.get(0), names.get(1));
  }

  @Test
  void aNonConflictFailureIsNotRetriedButItsContainerIsRemoved() {
    FakeDaemon daemon = new FakeDaemon("localhost", Set.of());
    SandboxContainers.Sandbox sandbox = new SandboxContainers.Sandbox("oracle", 1521, daemon);
    List<String> names = new ArrayList<>();

    assertThatThrownBy(
            () ->
                sandbox.start(
                    () -> {
                      CreateContainerCmd command = command();
                      sandbox.modifier().accept(command);
                      names.add(command.getName());
                      throw new IllegalStateException(
                          "Wait strategy failed. Container crashed with out-of-memory (OOMKilled)");
                    }))
        .hasMessageContaining("OOMKilled");

    assertThat(names).hasSize(1);
    assertThat(daemon.removed).containsExactlyElementsOf(names);
  }

  @Test
  void remoteRejectsAHostPortOutsideTheRange() {
    Decision remote = DockerSandbox.decide("192.168.0.10");
    Owner owner = new Owner("qh-mac", 1, 0);

    for (Integer port : new Integer[] {null, 17999, 19000, 8080}) {
      assertThatThrownBy(
              () ->
                  SandboxContainers.apply(
                      command(), remote, 3306, port, "sbx-queryhub-it-mariadb-00000000", owner))
          .as("%s", port)
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  /** A-R7: 수정기 앞의 0.0.0.0 바인딩과 publishAllPorts=true 를 두 방식 모두 바꾼다 (더하지 않는다). */
  @Test
  void testcontainersStyleBindingsAreReplacedNotExtended() {
    for (String host : new String[] {"localhost", "192.168.0.10"}) {
      CreateContainerCmd command = command();
      assertThat(command.getHostConfig().getPublishAllPorts()).isTrue();
      assertThat(command.getHostConfig().getPortBindings().getBindings())
          .hasSize(PREBOUND_PORTS.size());

      new SandboxContainers.Sandbox("postgresql", 5432, new FakeDaemon(host, Set.of()))
          .modifier()
          .accept(command);

      assertThat(command.getHostConfig().getPublishAllPorts()).as(host).isFalse();
      assertThat(onlyBinding(command, 5432).getHostIp())
          .as(host)
          .isNotEqualTo("0.0.0.0")
          .isEqualTo(host.equals("localhost") ? "127.0.0.1" : host);
    }
  }

  /** A-R10: REMOTE 의 묶는 주소를 apply() 가 다시 확인한다. 사설 IPv4 리터럴이 아니면 명령을 만들지 않는다. */
  @Test
  void remoteRejectsABindAddressThatIsNotAPrivateIpv4Literal() {
    Owner owner = new Owner("qh-mac", 1, 0);

    for (String bindIp :
        new String[] {
          "0.0.0.0", "::", "127.0.0.1", "8.8.8.8", "localhost", " 192.168.0.10", null
        }) {
      Decision forged = new Decision(DockerSandbox.Mode.REMOTE, bindIp, bindIp);
      assertThatThrownBy(
              () ->
                  SandboxContainers.apply(
                      command(), forged, 3306, 18100, "sbx-queryhub-it-mariadb-00000000", owner))
          .as("%s", bindIp)
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  /** A-R2: 실패한 시도를 이름으로 지울 때 이 JVM 이 만든 이 프로젝트의 샌드박스만 지운다. */
  @Test
  void onlyContainersCreatedByThisJvmCountAsOwned() {
    Owner self = new Owner("qh-mac", 4242, 1765612800123L);
    Map<String, String> ours = new HashMap<>(DockerSandbox.labels(self));

    assertThat(SandboxContainers.ownedBy(ours, self)).isTrue();
    assertThat(SandboxContainers.ownedBy(ours, new Owner("qh-mac", 4243, 1765612800123L)))
        .isFalse();
    assertThat(SandboxContainers.ownedBy(ours, new Owner("other-mac", 4242, 1765612800123L)))
        .isFalse();
    Map<String, String> noSandbox = new HashMap<>(ours);
    noSandbox.remove("sandbox");
    Map<String, String> noProject = new HashMap<>(ours);
    noProject.remove("queryhub.it");
    Map<String, String> noOwner = new HashMap<>(ours);
    noOwner.remove("queryhub.it.owner");
    for (Map<String, String> labels :
        List.of(noSandbox, noProject, noOwner, Map.<String, String>of())) {
      assertThat(SandboxContainers.ownedBy(labels, self)).as("%s", labels).isFalse();
    }
    assertThat(SandboxContainers.ownedBy(null, self)).isFalse();
  }

  /**
   * B-R2: 한 doStart() 안에서 수정기가 여러 번 불리고(Testcontainers 자신의 재시도) 성공하면, 실행 중인 마지막 컨테이너만 남기고 앞의 이름들은
   * 지운다.
   */
  @Test
  void aSuccessfulStartRemovesTheContainersOfEarlierInnerAttempts() {
    FakeDaemon daemon = new FakeDaemon("192.168.0.10", Set.of());
    SandboxContainers.Sandbox sandbox = new SandboxContainers.Sandbox("mariadb", 3306, daemon);
    List<String> names = new ArrayList<>();

    sandbox.start(
        () -> {
          for (int inner = 0; inner < 3; inner++) {
            CreateContainerCmd command = command();
            sandbox.modifier().accept(command);
            names.add(command.getName());
          }
        });

    assertThat(names).hasSize(3).doesNotHaveDuplicates();
    assertThat(daemon.removed).containsExactly(names.get(0), names.get(1));
  }

  /**
   * B-R2/A-R9 (Queen 의 결정), 리뷰 A2-R2/B2-R7: Testcontainers 자신의 기동 시도는 세 DB 모두 1 번이다. 실제 세 필드의 값을
   * 보고, 그 필드의 클래스로 새 컨테이너를 만들어(Docker 에 닿지 않는다) 만든 직후와 configure() 뒤의 값을 본다. MariaDBContainer 의
   * configure() 는 3 으로 덮어쓰므로 MariaDB 의 익명 하위 클래스가 그 뒤에 1 로 되돌린다.
   */
  @Test
  void testcontainersItselfStartsEachDbContainerOnlyOnce() throws Exception {
    Map<GenericContainer<?>, String> fields = new LinkedHashMap<>();
    fields.put(MariaDbProviderIntegrationTest.MARIADB, "mariadb:12.3");
    fields.put(PostgreSqlProviderIntegrationTest.POSTGRES, "postgres:16-alpine");
    fields.put(OracleProviderIntegrationTest.ORACLE, "gvenzl/oracle-free:23-slim");

    for (Map.Entry<GenericContainer<?>, String> field : fields.entrySet()) {
      String image = field.getValue();
      assertThat(field.getKey().getStartupAttempts()).as("%s 필드", image).isEqualTo(1);

      Constructor<?> constructor =
          field.getKey().getClass().getDeclaredConstructor(DockerImageName.class);
      constructor.setAccessible(true);
      GenericContainer<?> fresh =
          (GenericContainer<?>) constructor.newInstance(DockerImageName.parse(image));
      assertThat(fresh.getStartupAttempts()).as("%s 만든 직후", image).isEqualTo(1);
      Method configure = GenericContainer.class.getDeclaredMethod("configure");
      configure.setAccessible(true);
      configure.invoke(fresh);
      assertThat(fresh.getStartupAttempts()).as("%s configure() 뒤", image).isEqualTo(1);
    }
  }

  /**
   * 리뷰 A2-R1: 청소의 지우기는 컨테이너마다 할 수 있는 만큼만 한다. Docker 오류는 상태 번호만 담은 {@code sweep-skip} 한 줄을 남기고 넘어가며,
   * 이미 없거나 지우는 중이면 조용히 넘어간다. 어느 쪽도 지운 수에 넣지 않는다. 남길 컨테이너는 지우려 하지 않는다.
   */
  @Test
  void aSweepRemovalFailureIsSkippedWithOneLineAndNotCounted() {
    Instant now = Instant.parse("2026-12-13T08:00:00Z");
    Long old = now.minusSeconds(3 * 3600).getEpochSecond();
    Map<String, String> deadOwner = new HashMap<>(DockerSandbox.labels(new Owner("qh-mac", 7, 0)));
    Map<String, String> liveOwner = new HashMap<>(DockerSandbox.labels(new Owner("qh-mac", 8, 0)));
    List<SandboxContainers.Listed> listed =
        List.of(
            new SandboxContainers.Listed(
                "id-ok", deadOwner, new String[] {"/sbx-queryhub-it-mariadb-00000001"}, old),
            new SandboxContainers.Listed(
                "id-busy", deadOwner, new String[] {"/sbx-queryhub-it-oracle-00000002"}, old),
            new SandboxContainers.Listed(
                "id-gone", deadOwner, new String[] {"/sbx-queryhub-it-postgresql-00000003"}, old),
            new SandboxContainers.Listed(
                "id-racing", deadOwner, new String[] {"/sbx-queryhub-it-postgresql-00000004"}, old),
            new SandboxContainers.Listed(
                "id-live", liveOwner, new String[] {"/sbx-queryhub-it-mariadb-00000005"}, old));
    List<String> removed = new ArrayList<>();
    List<String> reported = new ArrayList<>();

    int swept =
        SandboxContainers.sweep(
            listed,
            now,
            "qh-mac",
            (pid, start) -> pid == 8,
            id -> {
              switch (id) {
                case "id-busy" ->
                    throw new DockerException(
                        "driver failed to remove root filesystem: secret detail", 500);
                case "id-gone" -> throw new NotFoundException("No such container");
                case "id-racing" -> throw new ConflictException("removal already in progress");
                default -> removed.add(id);
              }
            },
            reported::add);

    assertThat(swept).isEqualTo(1);
    assertThat(removed).containsExactly("id-ok");
    assertThat(reported)
        .containsExactly("[it-docker] sweep-skip /sbx-queryhub-it-oracle-00000002: status=500");
  }

  /**
   * 리뷰 C3-R2: {@code sweep-skip} 줄은 청소가 본 이름({@code /sbx-queryhub-it-} 로 시작하는 이름)을 찍는다. 목록의 첫 이름이
   * 다른 컨테이너의 옛 링크 별명이어도 그것을 찍지 않는다. 맞는 이름이 없으면(청소는 그런 컨테이너를 지우지 않는다) 짧은 Id 다.
   */
  @Test
  void theSweepSkipLineNamesTheSandboxNameNotALegacyLinkAlias() {
    Instant now = Instant.parse("2026-12-13T08:00:00Z");
    Long old = now.minusSeconds(3 * 3600).getEpochSecond();
    Map<String, String> deadOwner = new HashMap<>(DockerSandbox.labels(new Owner("qh-mac", 7, 0)));
    SandboxContainers.Listed aliased =
        new SandboxContainers.Listed(
            "0123456789abcdef0123456789abcdef",
            deadOwner,
            new String[] {"/other-app/db", "/sbx-queryhub-it-oracle-00000002"},
            old);
    List<String> reported = new ArrayList<>();

    int swept =
        SandboxContainers.sweep(
            List.of(aliased),
            now,
            "qh-mac",
            (pid, start) -> false,
            id -> {
              throw new DockerException("driver failed to remove root filesystem", 500);
            },
            reported::add);

    assertThat(swept).isZero();
    assertThat(reported)
        .containsExactly("[it-docker] sweep-skip /sbx-queryhub-it-oracle-00000002: status=500");
    assertThat(
            SandboxContainers.sweptName(
                new SandboxContainers.Listed(
                    "0123456789abcdef0123456789abcdef",
                    deadOwner,
                    new String[] {"/other-app/db"},
                    old)))
        .isEqualTo("0123456789ab");
    assertThat(
            SandboxContainers.sweptName(
                new SandboxContainers.Listed("id-short", deadOwner, null, old)))
        .isEqualTo("id-short");
  }

  /** 리뷰 A2-R1: Docker 오류가 아닌 실패는 청소를 실패로 둔다 (목록의 실패와 같이). */
  @Test
  void aSweepFailureThatIsNotADockerErrorStillFails() {
    Instant now = Instant.parse("2026-12-13T08:00:00Z");
    List<SandboxContainers.Listed> listed =
        List.of(
            new SandboxContainers.Listed(
                "id-x",
                new HashMap<>(DockerSandbox.labels(new Owner("qh-mac", 7, 0))),
                new String[] {"/sbx-queryhub-it-mariadb-00000001"},
                now.minusSeconds(3 * 3600).getEpochSecond()));

    assertThatThrownBy(
            () ->
                SandboxContainers.sweep(
                    listed,
                    now,
                    "qh-mac",
                    (pid, start) -> false,
                    id -> {
                      throw new IllegalStateException("transport broke");
                    },
                    line -> {}))
        .isInstanceOf(IllegalStateException.class);
  }

  /** 메시지의 숫자는 검사하는 상한과 같고, 막는 컨테이너와 그 한도를 말한다. */
  @Test
  void theBudgetMessageNamesTheCheckedLimitAndTheContainersInTheWay() {
    assertThat(SandboxContainers.budgetFull(Map.of("/sbx-other", 11_811_160_064L)))
        .isEqualTo(
            "샌드박스 메모리 예산(12 GiB)이 찼다. 새 컨테이너(2 GiB)를 만들지 않는다. 실행 중인 sandbox=claude"
                + " 컨테이너의 한도 (0 은 한도 없음, 2 GiB 로 센다): {/sbx-other=11811160064}");
  }

  /** 리뷰 A2-R3: 성공한 기동 뒤 앞선 시도의 컨테이너를 지우지 못해도 기동은 성공이다. 상태 번호만 담은 {@code cleanup-skip} 한 줄을 남긴다. */
  @Test
  void aCleanupFailureAfterASuccessfulStartIsOnlyAWarning() {
    FakeDaemon daemon = new FakeDaemon("192.168.0.10", Set.of());
    SandboxContainers.Sandbox sandbox = new SandboxContainers.Sandbox("mariadb", 3306, daemon);
    List<String> names = new ArrayList<>();

    sandbox.start(
        () -> {
          for (int inner = 0; inner < 3; inner++) {
            CreateContainerCmd command = command();
            sandbox.modifier().accept(command);
            names.add(command.getName());
            if (inner == 0) {
              daemon.failingRemovals.add(command.getName());
            }
          }
        });

    assertThat(daemon.removed).containsExactly(names.get(1));
    assertThat(daemon.reported)
        .containsExactly("[it-docker] cleanup-skip " + names.get(0) + ": status=500");
  }
}
