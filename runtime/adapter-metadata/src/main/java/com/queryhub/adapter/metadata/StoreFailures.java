package com.queryhub.adapter.metadata;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

/**
 * Metadata 저장소의 실패를 가르는 곳 (P2-06b). 저장소 구현이 함께 쓴다: 잠금을 얻지 못한 것(BUSY)과 나머지(FAILED).
 *
 * <p>Spring 의 예외와 그 원인은 메시지에 SQL 과 값을 담을 수 있으므로 여기서 끝난다. 던지는 예외에 붙이지 않고, 로그에는 예외 클래스의 이름과 SQLite 결과
 * 코드만 남긴다.
 */
public final class StoreFailures {

  /** SQLite 의 기본 결과 코드 SQLITE_BUSY. 확장 코드(SQLITE_BUSY_SNAPSHOT 같은 것)는 아래 8 비트가 이 값이다. */
  private static final int SQLITE_BUSY = 5;

  private StoreFailures() {}

  /**
   * 저장소 작업을 돌리고 Spring 의 예외를 저장소 포트의 예외로 바꾼다. 다른 예외(포트의 예외)는 그대로 나간다.
   *
   * @param work SQL 문이나 트랜잭션
   * @param log 저장소 구현의 로거. BUSY 는 남기지 않는다
   * @param subject 로그에 쓰는 대상의 이름 (고정된 글)
   * @param busy 원인 사슬 어디에든 SQLITE_BUSY 가 있을 때 던질 예외
   * @param failed 그 밖의 실패에 던질 예외
   */
  public static <T> T translate(
      Supplier<T> work,
      System.Logger log,
      String subject,
      Supplier<? extends RuntimeException> busy,
      Supplier<? extends RuntimeException> failed) {
    try {
      return work.get();
    } catch (DataAccessException | TransactionException failure) {
      if (isBusy(failure)) {
        throw busy.get();
      }
      log.log(
          System.Logger.Level.WARNING,
          "Metadata 저장소의 " + subject + " 작업이 실패했다: exceptions={0}, sqliteCode={1}",
          exceptionClasses(failure),
          sqliteCode(failure));
      throw failed.get();
    }
  }

  /** 원인 사슬 어디에든 SQLITE_BUSY 가 있으면 true. */
  static boolean isBusy(Throwable failure) {
    for (Throwable cause : causeChain(failure)) {
      if (cause instanceof SQLException sql && (sql.getErrorCode() & 0xff) == SQLITE_BUSY) {
        return true;
      }
    }
    return false;
  }

  private static List<Throwable> causeChain(Throwable failure) {
    List<Throwable> chain = new ArrayList<>();
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
      chain.add(cause);
    }
    return chain;
  }

  private static String exceptionClasses(Throwable failure) {
    List<String> names = new ArrayList<>();
    for (Throwable cause : causeChain(failure)) {
      names.add(cause.getClass().getName());
    }
    return String.join(" <- ", names);
  }

  private static String sqliteCode(Throwable failure) {
    for (Throwable cause : causeChain(failure)) {
      if (cause instanceof SQLException sql) {
        return String.valueOf(sql.getErrorCode());
      }
    }
    return "-";
  }
}
