package com.queryhub.app.config.connection;

import com.queryhub.application.connection.ConnectionCatalog;
import com.queryhub.application.connection.ConnectionCatalog.KeyReport;
import com.queryhub.domain.connection.ConnectionCatalogException;
import java.util.Objects;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * 기동할 때의 저장된 접속 비밀번호 키 보고 (P1-08b F6, ADR-024). 로그 한 줄만 남기고 기동을 멈추지 않는다.
 *
 * <p>모든 싱글톤을 만든 뒤에 돈다({@link SmartInitializingSingleton}). 그래서 Metadata 저장소 기동 검사와 Flyway 마이그레이션(지연
 * 초기화에서도 기동 검사가 강제한다) 뒤이고, 웹 서버가 포트를 여는 단계보다 앞이다.
 *
 * <ul>
 *   <li>줄에는 수와 키 ID 만 있다: 전체, 현재 마스터 키, 다른 키(키 ID 별 수), 읽지 못한 값. 암호문, 접속 ID, 접속 정보는 없다. 보고는 저장 값의
 *       머리글만 보고 복호화하지 않는다 ({@link ConnectionCatalog#keyReport()}).
 *   <li>다른 키나 읽지 못한 값이 있으면 WARN, 없으면 INFO 다. 다른 키의 비밀번호는 이전 키 입력(BACKLOG P104-4)이 생길 때까지 다시 입력해
 *       저장해야 한다 (PASSWORD_KEY_UNKNOWN).
 *   <li>보고를 만들지 못하면(STORE_BUSY, STORE_FAILED) 분류만 WARN 으로 남긴다. 그 밖의 실행 예외도 예외 클래스 이름만 남긴다. 어느 쪽도
 *       기동을 멈추지 않는다.
 * </ul>
 */
public final class StoredPasswordKeyReport implements SmartInitializingSingleton {

  private static final Logger LOG = LoggerFactory.getLogger(StoredPasswordKeyReport.class);

  private final Supplier<KeyReport> reports;

  public StoredPasswordKeyReport(ConnectionCatalog catalog) {
    this(Objects.requireNonNull(catalog, "catalog")::keyReport);
  }

  StoredPasswordKeyReport(Supplier<KeyReport> reports) {
    this.reports = Objects.requireNonNull(reports, "reports");
  }

  @Override
  public void afterSingletonsInstantiated() {
    report();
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
      LOG.warn("{} - 다른 키나 읽지 못한 값의 비밀번호는 다시 입력해 저장해야 한다", line(report));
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
