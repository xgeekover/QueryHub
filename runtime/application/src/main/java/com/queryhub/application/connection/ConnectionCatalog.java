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
import com.queryhub.domain.query.QueryFailedException;
import com.queryhub.domain.query.QueryFailureKind;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 유스케이스: 업무 DB 접속 정보를 저장, 조회, 수정, 삭제, 시험한다 (P1-08b F4, F6, F8, F9, F10, F11).
 *
 * <p>비밀번호는 {@link SecretCipher} 로 암호화해 저장한다. 문맥(AAD)은 접속 ID 와 접속 대상 필드에 묶인다 ({@link
 * ConnectionSecretContexts}). 평문은 char[] 경로로만 다루고 쓴 배열은 0 으로 덮는다. 복호화는 네 곳에서만 한다: {@link
 * #testStored}, {@link #update} 의 다시 암호화 갈래, 조회 경로의 풀 열기({@link #openPoolForQuery}, P1-12b), 키 교체의
 * 다시 암호화({@link #reencryptStoredPasswords}, P1-08c).
 *
 * <p>트랜잭션은 저장소 어댑터가 맡는다 (F8). 이 클래스는 트랜잭션을 열지 않고, 저장소 호출 사이에 암호화와 업무 DB 접속을 한다. 그래서 저장소 쓰기 안에서 암호화,
 * 업무 DB 입출력, 풀 닫기가 일어나지 않는다. 고친 뒤와 지운 뒤에는 쓰기가 성공한 다음에만 그 접속 정보의 풀을 닫는다 (F9). 풀을 닫지 못해도 저장은 그대로이고
 * 로그에는 접속 ID 와 예외 클래스 이름만 남는다.
 *
 * <p>던지는 실패는 {@link ConnectionCatalogException} 하나다 ({@link #openPoolForQuery} 만 조회 거부 두 가지를 {@link
 * QueryFailedException} 으로 던지고, 호출한 쪽이 준 검사의 예외를 그대로 내보낸다). 메시지는 분류마다 고정이고 입력 값, 비밀번호, 암호문, 드라이버
 * 문장을 담지 않으며 원인 예외도 없다. 저장소 실패({@link ConnectionStoreException.Kind})와 암호기 실패({@link
 * SecretCipherException.Reason})는 모두 정해진 분류로 바뀐다. 그 밖에는 호출한 쪽의 프로그램 오류(null 인자, 지운 비밀번호)와 실행 환경의
 * 문제(JDK 에 AES-GCM 이 없다, Provider 를 잘못 만들었다)만 그대로 나간다.
 *
 * <p>호출한 쪽이 넘긴 {@link ConnectionPassword} 는 호출한 쪽이 소유한다. 카탈로그는 그것을 지우지 않고 사본을 써서 지운다.
 *
 * <p>여러 스레드에서 함께 써도 된다 (상태가 없다).
 */
public final class ConnectionCatalog {

  private static final System.Logger LOG = System.getLogger(ConnectionCatalog.class.getName());

  private final ConnectionRepository repository;
  private final SecretCipher cipher;
  private final TestConnectionUseCase providers;
  private final ConnectionPools pools;
  private final Supplier<ConnectionId> idGenerator;

  /**
   * @param repository 접속 정보 저장소
   * @param cipher 비밀번호 암호기
   * @param providers Provider 등록부 (설정 검사, TLS 모드 순서, 접속 시험)
   * @param pools 업무 DB 풀. 고치거나 지운 뒤 닫고, 조회 경로를 위해 연다 ({@link #openPoolForQuery}, P1-12b. SQL Server
   *     는 P1-12c 부터)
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
   * <p>SQL 정의가 쓰는 접속 정보의 DB 종류는 바꾸지 못한다 (CONNECTION_IN_USE, P2-06b). 저장소가 쓰기 트랜잭션에서 보므로, 새 비밀번호 없이
   * 종류를 바꾸는 요청은 쓰이는지와 관계없이 PASSWORD_REQUIRED 가 먼저다.
   *
   * @param expectedVersion 호출한 쪽이 읽은 버전
   * @param newPassword 새 비밀번호. null 이면 저장된 비밀번호를 쓴다. 호출한 쪽이 소유한다
   * @return 고친 접속 정보 (버전 + 1)
   * @throws ConnectionCatalogException INVALID_SETTINGS, OPTION_REJECTED,
   *     UNSUPPORTED_DATABASE_TYPE, NOT_FOUND, VERSION_CONFLICT, STORED_CONNECTION_INVALID,
   *     PASSWORD_REQUIRED, PASSWORD_KEY_UNKNOWN, PASSWORD_DAMAGED, INVALID_PASSWORD,
   *     CONNECTION_IN_USE, NAME_TAKEN, STORE_BUSY, STORE_FAILED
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
   * 접속 정보를 지운다. 규칙을 어긴 행도 지운다. 지운 다음 그 풀을 닫는다. SQL 정의가 쓰면 지우지 않고 풀도 닫지 않는다.
   *
   * @throws ConnectionCatalogException NOT_FOUND, CONNECTION_IN_USE, STORE_BUSY, STORE_FAILED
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
   * 조회 경로(P1-12b F3)를 위해 그 접속 정보의 풀이 지금 행 버전으로 열려 있게 한다. 복호화의 세 번째 자리다.
   *
   * <p>순서: 행 읽기(자동 커밋의 문장 하나)와 다시 검사(NOT_FOUND, STORED_CONNECTION_INVALID) → 꺼진 접속 정보 거부
   * (CONNECTION_DISABLED) → 조회할 수 없는 DB 종류 거부 (UNSUPPORTED_DATABASE_TYPE, 조회 유스케이스가 준 목록 밖의 종류) →
   * {@code beforeDecryption}(그 행의 DB 종류. 조회 유스케이스의 SQL 검사, P2-05) → 복호화 → {@link
   * ConnectionPools#ensureOpen}(행 버전) → 지우기 → 행 다시 읽기. 거부는 모두 복호화 전이고 풀을 부르지 않는다. 복호화한 배열과 카탈로그가 만든
   * {@link ConnectionPassword} 는 어느 경우에도 지운다 (풀은 새로 열 때 자기 사본을 둔다). 복호화는 풀이 이미 열려 있어도 조회마다 한다: 키를
   * 잃었거나 손상된 저장 값은 열린 풀이 있어도 조회를 막는다.
   *
   * <p>다시 읽기 (리뷰 B-R2): 처음 읽은 뒤 관리자가 접속 정보를 지우거나 끄고({@link #delete}, {@link #update}) 풀을 닫았으면,
   * ensureOpen 이 지운 행의 비밀번호로 풀을 다시 연다. 그래서 ensureOpen 다음에 행을 다시 읽는다. 행이 없으면 NOT_FOUND, 꺼졌으면
   * CONNECTION_DISABLED 로 거부하고, 그 전에 처음 읽은 버전으로 열린 풀만 닫는다 ({@link ConnectionPools#closeIfVersion}:
   * 살아 있는 새 행으로 다른 조회가 연 풀은 닫지 않는다). 빈틈이 없는 까닭: 관리자 쪽은 「쓰기 확정 → 풀 닫기」, 이 쪽은 「ensureOpen → 다시 읽기」
   * 순서다. 다시 읽기가 지우기나 끄기를 보면 이 쪽이 닫는다. 보지 못하면 그 쓰기는 다시 읽기보다 뒤에 확정되었으므로 관리자의 풀 닫기가 이 ensureOpen 보다 뒤에
   * 와서 이 풀을 닫는다. 다시 읽기가 저장소 실패(STORE_BUSY, STORE_FAILED)로 끝나면 풀을 닫지 않고 그 실패를 던진다 (살아 있는 행의 조회를 끊지
   * 않는다).
   *
   * <p>버전이 바뀐 살아 있는 행 (리뷰 C2-R3, Queen 의 정함): 다시 읽은 행의 버전이 처음 읽은 버전과 다르면 처음 버전으로 열린 풀을 닫고 ({@link
   * ConnectionPools#closeIfVersion}) 다시 읽은 행으로 한 번 더 한다 (다시 검사, 다시 복호화, 그 버전으로 ensureOpen, 지우기, 다시
   * 읽기). 그 다시 읽기에서도 버전이 또 바뀌었으면 그 버전의 풀을 닫고 STORE_BUSY (다시 해 볼 수 있다) 로 거부한다. 그래서 돌려주는 접속 정보(DB 종류와
   * 설정)는 언제나 ensureOpen 에 준 버전의 행이다: 조회 실행기의 Provider 틀과 풀의 설정이 같은 버전이다.
   *
   * <p>복호화 전의 검사 (P2-05): {@code beforeDecryption} 은 행마다 한 번, 위의 행 검사를 통과한 바로 뒤에 그 행의 DB 종류로 부른다.
   * 다시 하는 갈래에서도 다시 읽은 행의 종류로 또 부른다. 던지면 그 행의 비밀번호를 복호화하지 않고 그 행의 풀을 열지 않으며 예외를 그대로 내보낸다 (이미 열려 있던
   * 풀은 닫지 않는다. 다시 하는 갈래에서는 처음 버전의 풀을 먼저 닫았다). 종류의 경쟁이 없는 까닭: 검사에 준 종류, 복호화한 비밀번호, 연 풀의 설정이 모두 메모리의
   * 같은 행 스냅숏에서 나온다. 그사이 저장된 종류가 바뀌면 버전도 바뀌므로 다시 읽기가 알아채고 새 행으로 다시 검사한다. 그래서 돌려주는 접속 정보의 종류는 언제나
   * 마지막으로 검사에 준 종류다. 검사 없이 풀을 여는 형태는 두지 않는다.
   *
   * @param queryableTypes 조회할 수 있는 DB 종류 (조회 유스케이스가 정한다)
   * @param beforeDecryption 복호화 전에 행의 DB 종류로 하는 검사. 거부하려면 던진다
   * @return 다시 검사한 접속 정보 (DB 종류와 버전). 그 버전은 마지막으로 ensureOpen 에 준 버전이다
   * @throws ConnectionCatalogException NOT_FOUND (처음 읽기, 또는 다시 읽기에서 그사이 지워졌으면),
   *     STORED_CONNECTION_INVALID, PASSWORD_KEY_UNKNOWN, PASSWORD_DAMAGED, STORE_BUSY (저장소, 또는 버전이
   *     두 번 바뀌었으면), STORE_FAILED
   * @throws QueryFailedException CONNECTION_DISABLED (복호화 전, 풀 호출 없음. 또는 다시 읽기에서 그사이 꺼졌으면),
   *     UNSUPPORTED_DATABASE_TYPE (복호화 전, 풀 호출 없음. 다시 하는 갈래에서는 처음 버전의 풀을 닫은 뒤)
   * @throws RuntimeException beforeDecryption 이 던진 예외 그대로 (그 행의 복호화 전, 그 행의 풀 호출 없음)
   */
  public StoredConnection openPoolForQuery(
      ConnectionId id, Set<DatabaseType> queryableTypes, Consumer<DatabaseType> beforeDecryption) {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(queryableTypes, "queryableTypes");
    Objects.requireNonNull(beforeDecryption, "beforeDecryption");
    StoredConnectionRow row = find(id);
    StoredConnection connection = queryableConnection(row, queryableTypes);
    beforeDecryption.accept(connection.settings().type());
    ensurePoolAt(id, row, connection.settings());
    StoredConnectionRow current = rereadAfterEnsureOpen(id, row.version());
    if (current.version() == row.version()) {
      return connection;
    }
    // C2-R3: 그사이 고친 살아 있는 행. 처음 버전의 풀을 닫고 다시 읽은 행으로 한 번만 더 한다.
    closePoolAt(id, row.version());
    StoredConnection retried = queryableConnection(current, queryableTypes);
    beforeDecryption.accept(retried.settings().type());
    ensurePoolAt(id, current, retried.settings());
    StoredConnectionRow again = rereadAfterEnsureOpen(id, current.version());
    if (again.version() != current.version()) {
      closePoolAt(id, current.version());
      throw ConnectionCatalogException.of(Kind.STORE_BUSY);
    }
    return retried;
  }

  /**
   * {@link #openPoolForQuery} 의 검사 (복호화 전, 풀 호출 없음): 다시 검사(STORED_CONNECTION_INVALID), 꺼진 접속 정보
   * (CONNECTION_DISABLED), 조회할 수 없는 DB 종류 (UNSUPPORTED_DATABASE_TYPE).
   */
  private StoredConnection queryableConnection(
      StoredConnectionRow row, Set<DatabaseType> queryableTypes) {
    StoredConnection connection = readBack(row);
    if (!connection.enabled()) {
      throw QueryFailedException.of(QueryFailureKind.CONNECTION_DISABLED);
    }
    if (!queryableTypes.contains(connection.settings().type())) {
      throw QueryFailedException.of(QueryFailureKind.UNSUPPORTED_DATABASE_TYPE);
    }
    return connection;
  }

  /**
   * {@link #openPoolForQuery} 의 복호화와 ensureOpen (그 행의 버전으로). 복호화한 배열과 카탈로그가 만든 {@link
   * ConnectionPassword} 는 어느 경우에도 지운다 (풀은 새로 열 때 자기 사본을 둔다).
   */
  private void ensurePoolAt(ConnectionId id, StoredConnectionRow row, ConnectionSettings settings) {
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
        throw ConnectionCatalogException.of(Kind.PASSWORD_DAMAGED);
      }
      try {
        pools.ensureOpen(id, row.version(), settings, password);
      } catch (InvalidConnectionSettingsException refused) {
        // 다시 검사를 통과한 행이라 일어나지 않아야 한다. 일어나면 저장된 행의 문제로 본다 (필드나 옵션 이름만).
        throw ConnectionCatalogException.storedConnectionInvalid(
            refused.rejectedOption() != null ? "options" : refused.field());
      }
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
   * {@link #openPoolForQuery} 의 다시 읽기 (리뷰 B-R2): 행이 그사이 지워졌거나 꺼졌으면 version 의 풀만 닫고 거부한다. 저장소 실패는 풀을
   * 닫지 않고 그대로 던진다.
   *
   * @return 다시 읽은 행 (켜져 있다. 버전은 다를 수 있다)
   */
  private StoredConnectionRow rereadAfterEnsureOpen(ConnectionId id, long version) {
    Optional<StoredConnectionRow> current = inStore(() -> repository.find(id));
    if (current.isEmpty()) {
      closePoolAt(id, version);
      throw ConnectionCatalogException.of(Kind.NOT_FOUND);
    }
    if (!current.get().values().enabled()) {
      closePoolAt(id, version);
      throw QueryFailedException.of(QueryFailureKind.CONNECTION_DISABLED);
    }
    return current.get();
  }

  /**
   * 저장된 비밀번호의 키 보고 (F6, 시작할 때 로그로만 쓴다). 저장 값의 키 ID 만 보고 복호화하지 않는다 ({@link
   * SecretCipher#needsReencryption}, {@link SecretCipher#keyId}). 저장 형식은 암호기만 읽는다 (P108-7). 행의 다른
   * 값은 검사하지 않는다.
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
          otherKeys.merge(cipher.keyId(stored), 1, Integer::sum);
        } else {
          currentKey++;
        }
      } catch (SecretCipherException unreadableValue) {
        unreadable++;
      }
    }
    return new KeyReport(rows.size(), currentKey, otherKeys, unreadable);
  }

  /**
   * 키 교체 (P1-08c F5): 현재 마스터 키가 아닌 키로 암호화한 저장 비밀번호를 현재 키로 다시 암호화한다. 수만 돌려준다.
   *
   * <p>모든 행을 읽고(자동 커밋의 문장 하나) 행마다 이렇게 한다. 한 행의 실패는 그 행만 세고 다음 행으로 간다 (쓰기의 STORE_BUSY 는 아래).
   *
   * <ol>
   *   <li>저장 값이 현재 키면({@link SecretCipher#needsReencryption} 이 false) 건드리지 않는다. 형식이나 버전을 읽지 못하면
   *       손상으로 센다.
   *   <li>행을 다시 검사한다. 규칙을 어긴 행(STORED_CONNECTION_INVALID)은 규칙 위반으로 세고 건드리지 않는다.
   *   <li>저장소 트랜잭션 밖에서 그 행 자신의 문맥({@link ConnectionSecretContexts})으로 복호화해 현재 키로 암호화한다. 평문 배열은 0 으로
   *       덮는다. 키 목록에 없는 키는 모르는 키로, 인증 실패 같은 나머지 암호기 실패는 손상으로 세고 건드리지 않는다.
   *   <li>{@link ConnectionRepository#replaceEncryptedPassword}: 읽은 버전과 저장 값이 그대로일 때만 바꾼다(버전 + 1,
   *       updated_at 과 다른 값은 그대로). 바뀌지 않았으면 그 사이에 다른 쓰기가 있었으므로 동시 변경으로 건너뛴 것으로 센다. 저장소
   *       실패(STORE_BUSY, STORE_FAILED)는 저장소 실패로 센다.
   * </ol>
   *
   * <p>쓰기가 처음으로 STORE_BUSY 로 끝나면(다른 프로세스가 저장소의 쓰기 잠금을 쥐었다) 그 뒤로는 쓰지 않는다 (P1-08c 리뷰 A-R1). 행마다
   * busy_timeout 을 기다리면 포트를 열기 전 기동이 행 수만큼 늘어나기 때문이다. 나머지 행도 1–3 단계의 복호화까지 해서 세되(현재 키, 손상, 규칙 위반,
   * 모르는 키는 그대로), 옮길 수 있었던 행은 현재 키로 암호화하지도 쓰지도 않고 저장소 실패로 센다. 그 행들은 이전 키 그대로이고 다음 실행(다음 기동)에서 다시 한다.
   * 행 하나의 STORE_FAILED 는 보통 기다림 없이 끝나므로 다음 행으로 계속 간다.
   *
   * <p>행마다 따로 커밋하므로 중간에 멈춰도 각 행은 옛 키나 현재 키 중 하나다. 다시 부르면 남은 행만 다시 암호화한다 (두 번째 호출은 0 행). 건드리지 않은 행의
   * 저장 값은 바이트 그대로다. 풀은 닫지 않는다: 비밀번호는 같고, 조회 경로가 바뀐 버전을 보고 풀을 다시 연다. 접속 ID, 저장 값, 평문은 결과와 로그에 없다.
   *
   * @return 수만 담은 결과
   * @throws ConnectionCatalogException 행을 읽지 못하면 STORE_BUSY, STORE_FAILED (아무것도 쓰지 않았다)
   */
  public ReencryptionResult reencryptStoredPasswords() {
    List<StoredConnectionRow> rows = inStore(repository::findAll);
    EnumMap<ReencryptionOutcome, Integer> counts = new EnumMap<>(ReencryptionOutcome.class);
    boolean writesStopped = false;
    for (StoredConnectionRow row : rows) {
      ReencryptionOutcome outcome = reencryptRow(row, writesStopped);
      writesStopped |= outcome == ReencryptionOutcome.STORE_BUSY;
      counts.merge(outcome, 1, Integer::sum);
    }
    return new ReencryptionResult(
        rows.size(),
        counts.getOrDefault(ReencryptionOutcome.CURRENT_KEY, 0),
        counts.getOrDefault(ReencryptionOutcome.REENCRYPTED, 0),
        counts.getOrDefault(ReencryptionOutcome.UNKNOWN_KEY, 0),
        counts.getOrDefault(ReencryptionOutcome.DAMAGED, 0),
        counts.getOrDefault(ReencryptionOutcome.INVALID, 0),
        counts.getOrDefault(ReencryptionOutcome.SKIPPED_CONCURRENT, 0),
        counts.getOrDefault(ReencryptionOutcome.STORE_BUSY, 0)
            + counts.getOrDefault(ReencryptionOutcome.STORE_FAILED, 0)
            + counts.getOrDefault(ReencryptionOutcome.NOT_WRITTEN, 0));
  }

  /**
   * 한 행의 다시 암호화. 던지지 않는다(실행 환경의 문제와 프로그램 오류만 그대로 나간다).
   *
   * @param writesStopped 앞의 쓰기가 STORE_BUSY 로 끝났다. 옮길 수 있는 행이어도 쓰지 않는다
   */
  private ReencryptionOutcome reencryptRow(StoredConnectionRow row, boolean writesStopped) {
    String stored = row.values().encryptedPassword();
    try {
      if (!cipher.needsReencryption(stored)) {
        return ReencryptionOutcome.CURRENT_KEY;
      }
    } catch (SecretCipherException unreadable) {
      return ReencryptionOutcome.DAMAGED;
    }
    ConnectionSettings settings;
    try {
      settings = readBack(row).settings();
    } catch (ConnectionCatalogException invalid) {
      if (invalid.kind() != Kind.STORED_CONNECTION_INVALID) {
        throw invalid;
      }
      return ReencryptionOutcome.INVALID;
    }
    SecretContext context = ConnectionSecretContexts.password(row.connectionId(), settings);
    String replacement;
    char[] chars = null;
    try {
      chars = cipher.decryptChars(stored, context);
      if (writesStopped) {
        return ReencryptionOutcome.NOT_WRITTEN;
      }
      replacement = cipher.encrypt(chars, context);
    } catch (SecretCipherException failure) {
      return failure.reason() == SecretCipherException.Reason.UNKNOWN_KEY
          ? ReencryptionOutcome.UNKNOWN_KEY
          : ReencryptionOutcome.DAMAGED;
    } finally {
      if (chars != null) {
        Arrays.fill(chars, '\0');
      }
    }
    try {
      return repository.replaceEncryptedPassword(
              row.connectionId(), row.version(), stored, replacement)
          ? ReencryptionOutcome.REENCRYPTED
          : ReencryptionOutcome.SKIPPED_CONCURRENT;
    } catch (ConnectionStoreException failure) {
      return failure.kind() == ConnectionStoreException.Kind.BUSY
          ? ReencryptionOutcome.STORE_BUSY
          : ReencryptionOutcome.STORE_FAILED;
    }
  }

  /** 행 하나의 결과. STORE_BUSY, STORE_FAILED, NOT_WRITTEN 은 결과의 저장소 실패 하나로 센다. */
  private enum ReencryptionOutcome {
    CURRENT_KEY,
    REENCRYPTED,
    UNKNOWN_KEY,
    DAMAGED,
    INVALID,
    SKIPPED_CONCURRENT,
    /** 쓰기가 STORE_BUSY 로 끝났다. 그 뒤 행은 쓰지 않는다. */
    STORE_BUSY,
    /** 쓰기가 STORE_BUSY 가 아닌 저장소 실패로 끝났다. 다음 행으로 계속 간다. */
    STORE_FAILED,
    /** 옮길 수 있는 행이지만 앞의 STORE_BUSY 때문에 쓰지 않았다. */
    NOT_WRITTEN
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
          case IN_USE -> Kind.CONNECTION_IN_USE;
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

  /**
   * 조회 경로가 그 버전으로 연 풀만 닫는다: 다시 읽기가 지워지거나 꺼진 행 또는 조회할 수 없는 종류를 보고 거부할 때와, 행 버전이 바뀐 살아 있는 행으로 다시 할 때
   * (C2-R3). 닫지 못해도 거부나 다시 하기는 그대로이고, 로그에는 접속 ID, 닫으려던 버전, 예외 클래스 이름만 남긴다 (C3A-R2: 어느 경우인지 단정하지 않는
   * 글).
   */
  private void closePoolAt(ConnectionId id, long version) {
    try {
      pools.closeIfVersion(id, version);
    } catch (RuntimeException failure) {
      LOG.log(
          Level.WARNING,
          "조회 경로가 연 그 버전의 업무 DB 풀을 닫지 못했다: id="
              + id.value()
              + ", version="
              + version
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
   * @param otherKeys 다른 키로 암호화한 행 수, 키 ID 별 (키 ID 순, {@link SecretCipher#keyId})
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

  /**
   * 저장된 비밀번호 다시 암호화의 결과 (P1-08c F5, F7). 수만 담는다 (접속 ID, 저장 값, 키 없음). 모든 행은 아래 일곱 가지 중 하나로 한 번 센다.
   *
   * @param total 행 수
   * @param currentKey 이미 현재 마스터 키였던 행 수 (건드리지 않았다)
   * @param reencrypted 현재 키로 다시 암호화해 저장한 행 수
   * @param unknownKey 키 목록(현재 키와 복호화 전용 이전 키)에 없는 키의 행 수 (그대로 두었다)
   * @param damaged 형식, 버전을 읽지 못했거나 인증에 실패한 행 수 (그대로 두었다)
   * @param invalid 규칙을 어긴 행(STORED_CONNECTION_INVALID) 수 (그대로 두었다)
   * @param skippedConcurrent 읽은 뒤 다른 쓰기가 바꿔서 건너뛴 행 수
   * @param storeFailed 쓰기가 저장소 실패(STORE_BUSY, STORE_FAILED)로 끝났거나, 앞의 STORE_BUSY 때문에 쓰지 않은 행 수 (그대로
   *     남았다)
   */
  public record ReencryptionResult(
      int total,
      int currentKey,
      int reencrypted,
      int unknownKey,
      int damaged,
      int invalid,
      int skippedConcurrent,
      int storeFailed) {

    public ReencryptionResult {
      int[] counts = {
        total, currentKey, reencrypted, unknownKey, damaged, invalid, skippedConcurrent, storeFailed
      };
      for (int count : counts) {
        if (count < 0) {
          throw new IllegalArgumentException("수는 0 이상이다");
        }
      }
      if (currentKey
              + reencrypted
              + unknownKey
              + damaged
              + invalid
              + skippedConcurrent
              + storeFailed
          != total) {
        throw new IllegalArgumentException("모든 행을 한 번씩 세야 한다");
      }
    }

    /** 다시 암호화할 대상: 현재 키가 아니었던 행 수 (손상된 값 포함). */
    public int candidates() {
      return total - currentKey;
    }

    /** 이 실행 뒤에도 현재 키가 아닌 채 남은 행 수. 0 이면 모든 행이 현재 키다. */
    public int remaining() {
      return candidates() - reencrypted;
    }
  }
}
