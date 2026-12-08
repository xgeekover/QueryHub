package com.queryhub.application.connection;

import com.queryhub.application.secret.SecretCipher;
import com.queryhub.application.secret.SecretCipherException;
import com.queryhub.application.secret.SecretContext;
import com.queryhub.domain.connection.ConnectionCatalogException;
import com.queryhub.domain.connection.ConnectionCatalogException.Kind;
import com.queryhub.domain.connection.ConnectionDraft;
import com.queryhub.domain.connection.ConnectionId;
import com.queryhub.domain.connection.ConnectionName;
import com.queryhub.domain.connection.ConnectionPassword;
import com.queryhub.domain.connection.ConnectionSettings;
import com.queryhub.domain.connection.ConnectionTestResult;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.connection.InvalidConnectionSettingsException;
import com.queryhub.domain.connection.StoredConnection;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 유스케이스: 업무 DB 접속 정보를 저장, 조회, 수정, 삭제, 시험한다 (P1-08b F4, F6, F8, F9, F10, F11).
 *
 * <p>비밀번호는 {@link SecretCipher} 로 암호화해 저장한다. 문맥(AAD)은 접속 ID 와 접속 대상 필드에 묶인다 ({@link
 * ConnectionSecretContexts}). 평문은 char[] 경로로만 다루고 쓴 배열은 0 으로 덮는다. 복호화는 {@link #testStored} 와 {@link
 * #update} 의 다시 암호화 갈래에서만 한다.
 *
 * <p>트랜잭션은 저장소 어댑터가 맡는다 (F8). 이 클래스는 트랜잭션을 열지 않고, 저장소 호출 사이에 암호화와 업무 DB 접속을 한다. 그래서 저장소 쓰기 안에서 암호화,
 * 업무 DB 입출력, 풀 닫기가 일어나지 않는다. 고친 뒤와 지운 뒤에는 쓰기가 성공한 다음에만 그 접속 정보의 풀을 닫는다 (F9). 풀을 닫지 못해도 저장은 그대로이고
 * 로그에는 접속 ID 와 예외 클래스 이름만 남는다.
 *
 * <p>던지는 실패는 {@link ConnectionCatalogException} 하나다. 메시지는 분류마다 고정이고 입력 값, 비밀번호, 암호문, 드라이버 문장을 담지
 * 않으며 원인 예외도 없다. 저장소 실패({@link ConnectionStoreException.Kind})와 암호기 실패({@link
 * SecretCipherException.Reason})는 모두 정해진 분류로 바뀐다. 그 밖에는 호출한 쪽의 프로그램 오류(null 인자, 지운 비밀번호)와 실행 환경의
 * 문제(JDK 에 AES-GCM 이 없다, Provider 를 잘못 만들었다)만 그대로 나간다.
 *
 * <p>호출한 쪽이 넘긴 {@link ConnectionPassword} 는 호출한 쪽이 소유한다. 카탈로그는 그것을 지우지 않고 사본을 써서 지운다.
 *
 * <p>여러 스레드에서 함께 써도 된다 (상태가 없다).
 */
public final class ConnectionCatalog {

  private static final System.Logger LOG = System.getLogger(ConnectionCatalog.class.getName());

  /** 저장 값에서 보고할 키 ID 의 글자. 저장 형식(ADR-024 {@code qh1.<kid>.…})의 두 번째 조각이다. */
  private static final Pattern KEY_ID = Pattern.compile("[0-9A-Za-z_-]{1,64}");

  /** 키 ID 를 읽지 못한 행의 자리 표시. */
  static final String UNKNOWN_KEY_ID = "?";

  private final ConnectionRepository repository;
  private final SecretCipher cipher;
  private final TestConnectionUseCase providers;
  private final ConnectionPools pools;
  private final Supplier<ConnectionId> idGenerator;

  /**
   * @param repository 접속 정보 저장소
   * @param cipher 비밀번호 암호기
   * @param providers Provider 등록부 (설정 검사, TLS 모드 순서, 접속 시험)
   * @param pools 업무 DB 풀. 고치거나 지운 뒤 닫기만 한다 (여는 것은 P1-12b 의 질의 경로다. SQL Server 는 P1-12c)
   */
  public ConnectionCatalog(
      ConnectionRepository repository,
      SecretCipher cipher,
      TestConnectionUseCase providers,
      ConnectionPools pools) {
    this(
        repository, cipher, providers, pools, () -> new ConnectionId(UUID.randomUUID().toString()));
  }

  /** 테스트용: 새 접속 ID 를 주는 쪽을 바꾼다. */
  ConnectionCatalog(
      ConnectionRepository repository,
      SecretCipher cipher,
      TestConnectionUseCase providers,
      ConnectionPools pools,
      Supplier<ConnectionId> idGenerator) {
    this.repository = Objects.requireNonNull(repository, "repository");
    this.cipher = Objects.requireNonNull(cipher, "cipher");
    this.providers = Objects.requireNonNull(providers, "providers");
    this.pools = Objects.requireNonNull(pools, "pools");
    this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
  }

  /**
   * 새 접속 정보를 저장한다. 순서: 입력을 도메인 규칙과 Provider 의 허용 목록(값 포함)으로 검사하고(저장소, 암호기 호출 전), 새 UUID v4 접속 ID 를
   * 만들고, 비밀번호를 그 ID 와 설정의 문맥으로 암호화한 다음 넣는다.
   *
   * @param password 호출한 쪽이 소유한다. 지우지 않는다
   * @return 저장된 접속 정보 (버전 1)
   * @throws ConnectionCatalogException INVALID_SETTINGS, OPTION_REJECTED,
   *     UNSUPPORTED_DATABASE_TYPE, INVALID_PASSWORD, NAME_TAKEN, STORE_BUSY, STORE_FAILED
   * @throws NullPointerException input 이나 password 가 null 이면
   */
  public StoredConnection create(ConnectionInput input, ConnectionPassword password) {
    Objects.requireNonNull(input, "input");
    Objects.requireNonNull(password, "password");
    ConnectionDraft draft = validatedDraft(input);
    ConnectionId id = Objects.requireNonNull(idGenerator.get(), "idGenerator.get()");
    String encrypted = encrypt(password, ConnectionSecretContexts.password(id, draft.settings()));
    StoredConnectionRow row =
        inStore(() -> repository.insert(id, StoredConnectionRow.Values.of(draft, encrypted)));
    return view(id, draft, row);
  }

  /**
   * 접속 정보 하나를 읽는다. 저장된 행을 도메인 규칙과 Provider 의 허용 목록으로 다시 검사한다 (F10).
   *
   * @throws ConnectionCatalogException NOT_FOUND, STORED_CONNECTION_INVALID (필드 이름만), STORE_BUSY,
   *     STORE_FAILED
   */
  public StoredConnection get(ConnectionId id) {
    Objects.requireNonNull(id, "id");
    return readBack(find(id));
  }

  /**
   * 모든 접속 정보를 이름 키 순으로 읽는다. 규칙을 어긴 행은 빼지 않고 ID 만 가진 항목으로 그 자리에 둔다 (F10).
   *
   * @throws ConnectionCatalogException STORE_BUSY, STORE_FAILED
   */
  public List<ListEntry> list() {
    List<StoredConnectionRow> rows = inStore(repository::findAll);
    List<ListEntry> entries = new ArrayList<>(rows.size());
    for (StoredConnectionRow row : rows) {
      entries.add(listEntry(row));
    }
    return Collections.unmodifiableList(entries);
  }

  /**
   * 접속 정보를 고친다. 입력은 모든 필드를 바꾼다.
   *
   * <p>순서: 입력 검사(저장소, 암호기 호출 전) → 행 읽기 → 버전 확인(복호화 전) → 비밀번호 결정 → 쓰기(저장소가 버전을 한 번 더 확인한다) → 풀 닫기.
   *
   * <p>새 비밀번호가 있으면 비교 없이 새 문맥으로 암호화한다. 저장된 행이 규칙을 어겨도 되므로 이것이 고치는 길이다. 새 비밀번호가 없으면 저장된 행을 다시
   * 검사하고(어기면 STORED_CONNECTION_INVALID) {@link PasswordRebindPolicy} 가 정한다: KEEP 은 저장 값을 그대로 두고,
   * REENCRYPT 는 옛 문맥으로 복호화해 새 문맥으로 암호화하며, PASSWORD_REQUIRED 는 실패다. 실패하면 아무것도 쓰지 않고 풀을 닫지 않는다.
   *
   * @param expectedVersion 호출한 쪽이 읽은 버전
   * @param newPassword 새 비밀번호. null 이면 저장된 비밀번호를 쓴다. 호출한 쪽이 소유한다
   * @return 고친 접속 정보 (버전 + 1)
   * @throws ConnectionCatalogException INVALID_SETTINGS, OPTION_REJECTED,
   *     UNSUPPORTED_DATABASE_TYPE, NOT_FOUND, VERSION_CONFLICT, STORED_CONNECTION_INVALID,
   *     PASSWORD_REQUIRED, PASSWORD_KEY_UNKNOWN, PASSWORD_DAMAGED, INVALID_PASSWORD, NAME_TAKEN,
   *     STORE_BUSY, STORE_FAILED
   * @throws NullPointerException id 나 input 이 null 이면
   */
  public StoredConnection update(
      ConnectionId id,
      long expectedVersion,
      ConnectionInput input,
      ConnectionPassword newPassword) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(input, "input");
    ConnectionDraft draft = validatedDraft(input);
    StoredConnectionRow current = find(id);
    if (current.version() != expectedVersion) {
      throw ConnectionCatalogException.of(Kind.VERSION_CONFLICT);
    }
    SecretContext newContext = ConnectionSecretContexts.password(id, draft.settings());
    String encrypted;
    if (newPassword != null) {
      encrypted = encrypt(newPassword, newContext);
    } else {
      ConnectionSettings stored = readBack(current).settings();
      PasswordRebindPolicy.Decision decision =
          PasswordRebindPolicy.decide(
              stored, draft.settings(), providers.tlsModeOrder(draft.settings().type()));
      encrypted =
          switch (decision) {
            case PASSWORD_REQUIRED -> throw ConnectionCatalogException.of(Kind.PASSWORD_REQUIRED);
            case KEEP -> current.values().encryptedPassword();
            case REENCRYPT ->
                reencrypt(
                    current.values().encryptedPassword(),
                    ConnectionSecretContexts.password(id, stored),
                    newContext);
          };
    }
    StoredConnectionRow updated =
        inStore(
            () ->
                repository.update(
                    id, expectedVersion, StoredConnectionRow.Values.of(draft, encrypted)));
    closePool(id);
    return view(id, draft, updated);
  }

  /**
   * 접속 정보를 지운다. 규칙을 어긴 행도 지운다. 지운 다음 그 풀을 닫는다.
   *
   * @throws ConnectionCatalogException NOT_FOUND, STORE_BUSY, STORE_FAILED
   */
  public void delete(ConnectionId id) {
    Objects.requireNonNull(id, "id");
    inStore(
        () -> {
          repository.delete(id);
          return null;
        });
    closePool(id);
  }

  /**
   * 저장된 접속 정보로 연결을 시험한다. 행을 읽고(자동 커밋의 문장 하나, 저장소 연결을 쥐고 있지 않다) 다시 검사한 다음 비밀번호를 복호화해 시험한다. 행이 규칙을
   * 어기면 복호화하지 않는다. 복호화한 배열과 카탈로그가 만든 {@link ConnectionPassword} 는 성공, 실패 결과, 예외 어느 경우에도 지운다.
   *
   * @return 시험 결과. 접속 실패도 결과다
   * @throws ConnectionCatalogException NOT_FOUND, STORED_CONNECTION_INVALID, PASSWORD_KEY_UNKNOWN,
   *     PASSWORD_DAMAGED, STORE_BUSY, STORE_FAILED
   */
  public ConnectionTestResult testStored(ConnectionId id) {
    Objects.requireNonNull(id, "id");
    StoredConnectionRow row = find(id);
    ConnectionSettings settings = readBack(row).settings();
    char[] chars = null;
    ConnectionPassword password = null;
    try {
      try {
        chars =
            cipher.decryptChars(
                row.values().encryptedPassword(), ConnectionSecretContexts.password(id, settings));
      } catch (SecretCipherException failure) {
        throw cipherFailure(failure.reason());
      }
      try {
        password = ConnectionPassword.of(chars);
      } catch (IllegalArgumentException notAPassword) {
        // 복호화는 되었지만 비밀번호 규칙(1-1024 자, 올바른 유니코드)에 맞지 않는다: 이 카탈로그가 만든 값이 아니다.
        throw ConnectionCatalogException.of(Kind.PASSWORD_DAMAGED);
      }
      return providers.test(settings, password);
    } finally {
      if (chars != null) {
        Arrays.fill(chars, '\0');
      }
      if (password != null) {
        password.destroy();
      }
    }
  }

  /**
   * 저장된 비밀번호의 키 보고 (F6, 시작할 때 로그로만 쓴다). 저장 값의 키 ID 만 보고 복호화하지 않는다 ({@link
   * SecretCipher#needsReencryption}). 행의 다른 값은 검사하지 않는다.
   *
   * @throws ConnectionCatalogException STORE_BUSY, STORE_FAILED
   */
  public KeyReport keyReport() {
    List<StoredConnectionRow> rows = inStore(repository::findAll);
    int currentKey = 0;
    int unreadable = 0;
    TreeMap<String, Integer> otherKeys = new TreeMap<>();
    for (StoredConnectionRow row : rows) {
      String stored = row.values().encryptedPassword();
      try {
        if (cipher.needsReencryption(stored)) {
          otherKeys.merge(keyIdOf(stored), 1, Integer::sum);
        } else {
          currentKey++;
        }
      } catch (SecretCipherException unreadableValue) {
        unreadable++;
      }
    }
    return new KeyReport(rows.size(), currentKey, otherKeys, unreadable);
  }

  // ---- 입력과 저장된 행의 검사 ----

  private ConnectionDraft validatedDraft(ConnectionInput input) {
    ConnectionName name;
    ConnectionSettings settings;
    try {
      name = new ConnectionName(input.name());
      settings =
          new ConnectionSettings(
              input.type(),
              input.host(),
              input.port(),
              input.databaseName(),
              input.username(),
              input.connectTimeout(),
              input.maxPoolSize(),
              input.options());
    } catch (InvalidConnectionSettingsException invalid) {
      throw ConnectionCatalogException.invalidSettings(invalid.field());
    }
    if (!providers.supportedTypes().contains(settings.type())) {
      throw ConnectionCatalogException.of(Kind.UNSUPPORTED_DATABASE_TYPE);
    }
    try {
      providers.checkSettings(settings);
    } catch (InvalidConnectionSettingsException refused) {
      if (refused.rejectedOption() != null) {
        throw ConnectionCatalogException.optionRejected(refused.rejectedOption());
      }
      throw ConnectionCatalogException.invalidSettings(refused.field());
    }
    return new ConnectionDraft(name, settings, input.enabled());
  }

  /** 저장된 행을 도메인 타입으로 다시 만들고 Provider 의 허용 목록으로 검사한다. 어기면 STORED_CONNECTION_INVALID (필드 이름만). */
  private StoredConnection readBack(StoredConnectionRow row) {
    StoredConnectionRow.Values values = row.values();
    DatabaseType type;
    try {
      type = DatabaseType.valueOf(values.databaseType());
    } catch (IllegalArgumentException unknownType) {
      throw ConnectionCatalogException.storedConnectionInvalid("type");
    }
    ConnectionName name;
    ConnectionSettings settings;
    try {
      name = new ConnectionName(values.name());
      settings =
          new ConnectionSettings(
              type,
              values.host(),
              values.port(),
              values.databaseName(),
              values.username(),
              Duration.ofMillis(values.connectTimeoutMillis()),
              values.maxPoolSize(),
              values.options());
    } catch (InvalidConnectionSettingsException invalid) {
      throw ConnectionCatalogException.storedConnectionInvalid(invalid.field());
    }
    if (!name.key().equals(values.nameKey())) {
      // 이름이나 이름 키를 저장소 밖에서 고쳤다: 이름의 유일성을 더는 믿을 수 없다.
      throw ConnectionCatalogException.storedConnectionInvalid("name");
    }
    if (!providers.supportedTypes().contains(type)) {
      throw ConnectionCatalogException.storedConnectionInvalid("type");
    }
    try {
      providers.checkSettings(settings);
    } catch (InvalidConnectionSettingsException refused) {
      throw ConnectionCatalogException.storedConnectionInvalid(
          refused.rejectedOption() != null ? "options" : refused.field());
    }
    return new StoredConnection(
        row.connectionId(),
        name,
        settings,
        values.enabled(),
        row.version(),
        row.createdAt(),
        row.updatedAt());
  }

  private ListEntry listEntry(StoredConnectionRow row) {
    try {
      return ListEntry.ofValid(readBack(row));
    } catch (ConnectionCatalogException invalid) {
      if (invalid.kind() != Kind.STORED_CONNECTION_INVALID) {
        throw invalid;
      }
      return ListEntry.ofInvalid(row.connectionId());
    }
  }

  private static StoredConnection view(
      ConnectionId id, ConnectionDraft draft, StoredConnectionRow row) {
    return new StoredConnection(
        id,
        draft.name(),
        draft.settings(),
        draft.enabled(),
        row.version(),
        row.createdAt(),
        row.updatedAt());
  }

  // ---- 암호화 ----

  private String encrypt(ConnectionPassword password, SecretContext context) {
    char[] chars = password.copyChars();
    try {
      return cipher.encrypt(chars, context);
    } catch (SecretCipherException failure) {
      throw cipherFailure(failure.reason());
    } finally {
      Arrays.fill(chars, '\0');
    }
  }

  private String reencrypt(String stored, SecretContext oldContext, SecretContext newContext) {
    char[] chars = null;
    try {
      chars = cipher.decryptChars(stored, oldContext);
      return cipher.encrypt(chars, newContext);
    } catch (SecretCipherException failure) {
      throw cipherFailure(failure.reason());
    } finally {
      if (chars != null) {
        Arrays.fill(chars, '\0');
      }
    }
  }

  /** 암호기 실패의 분류 (F6). 원인 예외는 붙이지 않는다. */
  private static ConnectionCatalogException cipherFailure(SecretCipherException.Reason reason) {
    Kind kind =
        switch (reason) {
          case UNKNOWN_KEY -> Kind.PASSWORD_KEY_UNKNOWN;
          case AUTHENTICATION_FAILED, MALFORMED, UNSUPPORTED_VERSION -> Kind.PASSWORD_DAMAGED;
          case PLAINTEXT_TOO_LONG, INVALID_PLAINTEXT -> Kind.INVALID_PASSWORD;
        };
    return ConnectionCatalogException.of(kind);
  }

  /** 저장 값의 키 ID. 형식을 이미 확인한 값({@link SecretCipher#needsReencryption} 이 답한 값)에만 쓴다. */
  private static String keyIdOf(String stored) {
    int first = stored.indexOf('.');
    int second = first < 0 ? -1 : stored.indexOf('.', first + 1);
    if (second < 0) {
      return UNKNOWN_KEY_ID;
    }
    String keyId = stored.substring(first + 1, second);
    return KEY_ID.matcher(keyId).matches() ? keyId : UNKNOWN_KEY_ID;
  }

  // ---- 저장소와 풀 ----

  private StoredConnectionRow find(ConnectionId id) {
    return inStore(() -> repository.find(id))
        .orElseThrow(() -> ConnectionCatalogException.of(Kind.NOT_FOUND));
  }

  private static <T> T inStore(Supplier<T> call) {
    try {
      return call.get();
    } catch (ConnectionStoreException failure) {
      throw storeFailure(failure.kind());
    }
  }

  /** 저장소 실패의 분류. 원인 예외는 붙이지 않는다. */
  private static ConnectionCatalogException storeFailure(ConnectionStoreException.Kind kind) {
    Kind mapped =
        switch (kind) {
          case NOT_FOUND -> Kind.NOT_FOUND;
          case NAME_TAKEN -> Kind.NAME_TAKEN;
          case VERSION_CONFLICT -> Kind.VERSION_CONFLICT;
          case BUSY -> Kind.STORE_BUSY;
          case FAILED -> Kind.STORE_FAILED;
        };
    return ConnectionCatalogException.of(mapped);
  }

  /** 쓰기가 성공한 다음에만 부른다. 닫지 못해도 저장은 그대로이고, 로그에는 접속 ID 와 예외 클래스 이름만 남긴다 (드라이버 문장 없음). */
  private void closePool(ConnectionId id) {
    try {
      pools.close(id);
    } catch (RuntimeException failure) {
      LOG.log(
          Level.WARNING,
          "업무 DB 풀을 닫지 못했다. 저장은 그대로다: id="
              + id.value()
              + ", exception="
              + failure.getClass().getName());
    }
  }

  // ---- 입력과 결과 타입 ----

  /**
   * 만들거나 고칠 접속 정보의 입력: 검사하지 않은 값이다. 카탈로그가 도메인 규칙과 Provider 의 허용 목록으로 검사한다. 비밀번호는 따로 넘긴다.
   *
   * <p>toString 은 옵션 값을 보이지 않는다 (이름만).
   *
   * @param name 보이는 이름 ({@link ConnectionName} 의 규칙)
   * @param type DB 종류
   * @param host 호스트
   * @param port 포트
   * @param databaseName 데이터베이스 이름
   * @param username 사용자
   * @param connectTimeout 접속 제한 시간
   * @param maxPoolSize 풀 크기
   * @param options 드라이버 옵션. null 이면 없음. 바꿀 수 없는 사본으로 둔다
   * @param enabled 사용 여부
   */
  public record ConnectionInput(
      String name,
      DatabaseType type,
      String host,
      int port,
      String databaseName,
      String username,
      Duration connectTimeout,
      int maxPoolSize,
      Map<String, String> options,
      boolean enabled) {

    public ConnectionInput {
      // null 이름이나 값도 그대로 옮긴다: 거부는 ConnectionSettings 가 필드 이름으로 한다.
      options = options == null ? null : Collections.unmodifiableMap(new HashMap<>(options));
    }

    @Override
    public String toString() {
      return "ConnectionInput[name="
          + name
          + ", type="
          + type
          + ", host="
          + host
          + ", port="
          + port
          + ", databaseName="
          + databaseName
          + ", username="
          + username
          + ", connectTimeout="
          + connectTimeout
          + ", maxPoolSize="
          + maxPoolSize
          + ", options="
          + (options == null ? null : new TreeMap<>(options).keySet())
          + ", enabled="
          + enabled
          + "]";
    }
  }

  /**
   * 목록의 한 항목. 규칙에 맞는 행은 {@code connection} 이 있고, 규칙을 어긴 행은 ID 만 있다 (F10).
   *
   * @param id 접속 ID
   * @param connection 규칙에 맞으면 그 접속 정보, 어기면 null
   */
  public record ListEntry(ConnectionId id, StoredConnection connection) {

    public ListEntry {
      Objects.requireNonNull(id, "id");
      if (connection != null && !connection.id().equals(id)) {
        throw new IllegalArgumentException("목록 항목의 ID 가 접속 정보의 ID 와 다르다.");
      }
    }

    static ListEntry ofValid(StoredConnection connection) {
      return new ListEntry(connection.id(), connection);
    }

    static ListEntry ofInvalid(ConnectionId id) {
      return new ListEntry(id, null);
    }

    /** 행이 규칙에 맞으면 true. */
    public boolean valid() {
      return connection != null;
    }
  }

  /**
   * 저장된 비밀번호의 키 보고. 수와 키 ID 만 담는다 (암호문 없음).
   *
   * @param total 행 수
   * @param currentKey 현재 마스터 키로 암호화한 행 수
   * @param otherKeys 다른 키로 암호화한 행 수, 키 ID 별 (키 ID 순). 키 ID 를 읽지 못하면 {@code ?}
   * @param unreadable 저장 값의 형식이나 버전을 읽지 못한 행 수
   */
  public record KeyReport(
      int total, int currentKey, Map<String, Integer> otherKeys, int unreadable) {

    public KeyReport {
      otherKeys = Collections.unmodifiableMap(new TreeMap<>(otherKeys));
    }

    /** 다른 키로 암호화한 행 수의 합. */
    public int otherKeyCount() {
      return otherKeys.values().stream().mapToInt(Integer::intValue).sum();
    }
  }
}
