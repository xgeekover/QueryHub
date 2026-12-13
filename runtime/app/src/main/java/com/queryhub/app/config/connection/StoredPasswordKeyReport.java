package com.queryhub.app.config.connection;

import com.queryhub.app.config.secret.MasterKeyRing;
import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.KeyReport;
import com.queryhub.application.connection.ConnectionCatalog.ReencryptionResult;
import com.queryhub.domain.connection.ConnectionCatalogException;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * 기동할 때 저장된 접속 비밀번호에 하는 일 (P1-08b F6, P1-08c F6, F7, F10, ADR-024): 이전 키가 있으면 다시 암호화하고, 그다음 키 보고를
 * 한다. 둘 다 로그 한 줄씩만 남기고 기동을 멈추지 않는다 (사람의 결정 K4 「기동은 막지 않음 (권장)」).
 *
 * <p>모든 싱글톤을 만든 뒤에 돈다({@link SmartInitializingSingleton}, 빈은 {@code @Lazy(false)}). 그래서 Metadata
 * 저장소 기동 검사와 Flyway 마이그레이션(지연 초기화에서도 기동 검사가 강제한다) 뒤이고, 웹 서버가 포트를 여는 단계보다 앞이다. 그래서 관리 API 의 쓰기와 겹치지
 * 않는다.
 *
 * <ol>
 *   <li>다시 암호화 (사람의 결정 K1 「기동 때 자동 (권장)」): 복호화 전용 이전 키(QUERYHUB_MASTER_KEY_PREVIOUS 또는 _FILE)가 있을
 *       때만 {@link ConnectionCatalog#reencryptStoredPasswords()} 를 부른다. 관리 엔드포인트는 없다. 줄에는 수와 현재·이전 키
 *       ID 만 있다. 현재 키가 아닌 채 남은 행이 없으면 INFO(이전 키 설정을 지워도 된다는 안내), 있으면 WARN(그 비밀번호를 다시 입력하라는 안내)이다.
 *       이전 키로 암호화한 행이 하나도 없어도 INFO 다.
 *   <li>키 보고: 줄에는 수와 키 ID 만 있다: 전체, 현재 마스터 키, 다른 키(키 ID 별 수), 읽지 못한 값. 보고는 저장 값의 머리글만 보고 복호화하지 않는다
 *       ({@link ConnectionCatalog#keyReport()}). 다른 키나 읽지 못한 값이 있으면 WARN, 없으면 INFO 다. 키 목록에 없는 키의
 *       비밀번호는 다시 입력해 저장해야 한다 (PASSWORD_KEY_UNKNOWN). WARN 끝의 안내는 이전 키에 따라 다르다: 이전 키가 없으면 이전 키를 설정하고
 *       다시 시작하면 그 키의 행이 현재 키로 옮겨진다고 하고, 이전 키가 있으면(다시 암호화가 이미 돌았다) 바로 앞 재암호화 줄의 수를 보라고 한다.
 * </ol>
 *
 * <p>어느 단계든 결과를 만들지 못하면(STORE_BUSY, STORE_FAILED) 분류만 WARN 으로 남긴다. 그 밖의 실행 예외도 예외 클래스 이름만 남긴다. 어느
 * 쪽도 기동을 멈추지 않고, 다시 암호화가 실패해도 키 보고는 한다. 접속 ID, 저장 값(암호문), 키 값은 어느 줄에도 없다.
 */
public final class StoredPasswordKeyReport implements SmartInitializingSingleton {

  private static final Logger LOG = LoggerFactory.getLogger(StoredPasswordKeyReport.class);

  /** 이전 키가 없는 기동의 키 보고 WARN 끝 안내: 이전 키를 주면 그 키의 행은 옮겨진다. */
  static final String WITHOUT_PREVIOUS_KEY_HINT = " (이전 키의 행은 이전 키를 설정하고 다시 시작하면 현재 키로 옮겨진다)";

  /**
   * 이전 키가 있는 기동의 키 보고 WARN 끝 안내 (P1-08c 리뷰 A-R2): 다시 암호화는 이미 돌았으므로 다시 시작하라고 하지 않고 바로 앞 재암호화 줄의 수를
   * 가리킨다. 손상, 규칙 위반, 모르는 키의 행은 다시 시작해도 그대로다.
   */
  static final String WITH_PREVIOUS_KEY_HINT =
      " (이전 키를 둔 이번 기동은 재암호화를 이미 시도했다. 이전 키의 행이 남은 까닭은 바로 앞 재암호화 줄의 수를 본다)";

  private final @Nullable Reencryption reencryption;
  private final Supplier<KeyReport> reports;

  /**
   * @param catalog 접속 정보 유스케이스
   * @param ring 마스터 키 목록. 이전 키가 없으면 다시 암호화하지 않는다
   */
  public StoredPasswordKeyReport(ConnectionCatalog catalog, MasterKeyRing ring) {
    this(reencryptionFor(Objects.requireNonNull(catalog, "catalog"), ring), catalog::keyReport);
  }

  /** 키 보고만 한다 (이전 키가 없을 때와 같다). */
  StoredPasswordKeyReport(Supplier<KeyReport> reports) {
    this(null, reports);
  }

  StoredPasswordKeyReport(@Nullable Reencryption reencryption, Supplier<KeyReport> reports) {
    this.reencryption = reencryption;
    this.reports = Objects.requireNonNull(reports, "reports");
  }

  private static @Nullable Reencryption reencryptionFor(
      ConnectionCatalog catalog, MasterKeyRing ring) {
    Objects.requireNonNull(ring, "ring");
    return ring.previousKid()
        .map(
            previousKid ->
                new Reencryption(catalog::reencryptStoredPasswords, ring.currentKid(), previousKid))
        .orElse(null);
  }

  @Override
  public void afterSingletonsInstantiated() {
    if (reencryption != null) {
      reencrypt(reencryption);
    }
    report();
  }

  /** 다시 암호화하고 결과를 한 줄 남긴다. 예외를 던지지 않는다. */
  void reencrypt(Reencryption job) {
    ReencryptionResult result;
    try {
      result = job.run().get();
    } catch (ConnectionCatalogException failure) {
      LOG.warn("{}를 하지 못했다 (기동은 계속한다): {}", reencryptionHeader(job), failure.kind());
      return;
    } catch (RuntimeException failure) {
      LOG.warn("{}를 하지 못했다 (기동은 계속한다): {}", reencryptionHeader(job), failure.getClass().getName());
      return;
    }
    if (result.remaining() == 0) {
      LOG.info("{} - 모든 행이 현재 키다. 이전 키 설정을 지우고 다시 시작해도 된다", reencryptionLine(job, result));
    } else {
      LOG.warn(
          "{} - 현재 키로 옮기지 못한 {} 행의 비밀번호는 다시 입력해 저장해야 한다"
              + " (저장소 실패나 동시 변경으로 건너뛴 행은 이전 키를 둔 채 다시 시작하면 다시 시도한다)",
          reencryptionLine(job, result),
          result.remaining());
    }
  }

  /** 보고를 한 줄 남긴다. 예외를 던지지 않는다. */
  void report() {
    KeyReport report;
    try {
      report = reports.get();
    } catch (ConnectionCatalogException failure) {
      LOG.warn("저장된 접속 비밀번호의 키 보고를 만들지 못했다 (기동은 계속한다): {}", failure.kind());
      return;
    } catch (RuntimeException failure) {
      LOG.warn("저장된 접속 비밀번호의 키 보고를 만들지 못했다 (기동은 계속한다): {}", failure.getClass().getName());
      return;
    }
    if (report.otherKeyCount() == 0 && report.unreadable() == 0) {
      LOG.info("{}", line(report));
    } else {
      LOG.warn(
          "{} - 키 목록에 없는 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다{}",
          line(report),
          reencryption == null ? WITHOUT_PREVIOUS_KEY_HINT : WITH_PREVIOUS_KEY_HINT);
    }
  }

  private static String reencryptionHeader(Reencryption job) {
    return "저장된 접속 비밀번호 재암호화 (현재 키 ID " + job.currentKid() + ", 이전 키 ID " + job.previousKid() + ")";
  }

  private static String reencryptionLine(Reencryption job, ReencryptionResult result) {
    return reencryptionHeader(job)
        + ": 전체 "
        + result.total()
        + ", 대상 "
        + result.candidates()
        + ", 다시 암호화 "
        + result.reencrypted()
        + ", 모르는 키 "
        + result.unknownKey()
        + ", 손상 "
        + result.damaged()
        + ", 규칙 위반 "
        + result.invalid()
        + ", 동시 변경으로 건너뜀 "
        + result.skippedConcurrent()
        + ", 저장소 실패 "
        + result.storeFailed();
  }

  /**
   * 기동 때의 다시 암호화 한 가지: 부를 일과 줄에 적을 키 ID 둘. 키 ID 는 비밀이 아니다 (ADR-024 결정 3).
   *
   * @param run {@link ConnectionCatalog#reencryptStoredPasswords()}
   * @param currentKid 현재 키의 ID
   * @param previousKid 복호화 전용 이전 키의 ID
   */
  record Reencryption(Supplier<ReencryptionResult> run, String currentKid, String previousKid) {

    Reencryption {
      Objects.requireNonNull(run, "run");
      Objects.requireNonNull(currentKid, "currentKid");
      Objects.requireNonNull(previousKid, "previousKid");
    }
  }

  private static String line(KeyReport report) {
    return "저장된 접속 비밀번호의 키 보고: 전체 "
        + report.total()
        + ", 현재 마스터 키 "
        + report.currentKey()
        + ", 다른 키 "
        + report.otherKeyCount()
        + " "
        + report.otherKeys()
        + ", 읽지 못함 "
        + report.unreadable();
  }
}
