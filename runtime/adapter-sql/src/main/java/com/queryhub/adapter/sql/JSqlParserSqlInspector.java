package com.queryhub.adapter.sql;

import com.queryhub.application.sql.SqlInspection;
import com.queryhub.application.sql.SqlInspector;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sql.NamedParameterSql;
import com.queryhub.domain.sql.SqlLexFinding;
import com.queryhub.domain.sql.SqlParserView;
import com.queryhub.domain.sql.SqlRejectionReason;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Function;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;

/**
 * {@link SqlInspector} 를 JSqlParser 5.4 로 구현한다 (P2-04 F7-F9, ADR-036). 규칙의 순서는 {@link SqlInspector}
 * 에 있다.
 *
 * <p>읽기: 렉서({@link NamedParameterSql}, ADR-037)가 먼저 문장 수, 매개변수, 따옴표를 보고, 주석을 공백으로 바꾼 글을 다시 읽는다
 * (P2-07a, 사람의 결정 Q11). JSqlParser 는 원문이 아니라 렉서가 그 글로 만든 파서용 글({@link SqlParserView}: 코드의 줄 바꿈과 탭은
 * 공백, 문자열은 자리표)을 읽는다 (cycle 2, 사람의 결정 Q3). JSqlParser 의 주석·인용 경계는 DB 와 달라서 원문을 주면 DB 가 실행하는 코드가
 * 파서에게 숨기 때문이다. 파서용 글을 만들 수 없거나 ({@link SqlParserView#problem()}), 그 글의 코드에 JSqlParser 만 주석이나 인용으로
 * 읽는 글자가 있거나, 파서가 읽은 토큰의 경계가 렉서와 어긋나거나, 파서가 이름으로 읽은 토큰에 그 DB 가 따옴표 없는 이름에 받지 않는 글자가 있거나, 숫자에 낱말이나
 * 이름이 붙어 있으면 ({@code 1.5EDELETE}, {@link ParserViewGuard}) {@link SqlRejectionReason#LEXICAL_ERROR}
 * 다. 파서가 {@code SELECT} 로 읽은 낱말의 글이 {@code SELECT} 가 아니면({@code SEL}) {@link
 * SqlRejectionReason#NOT_SELECT} 다. 그다음 {@link SelectShapeRules} 가 구조를 보고, 받을 문장이면 마지막으로 토큰을 본다
 * ({@link #tokenReason}): 파서가 문장 객체에서 빠뜨리거나 다르게 읽은 금지 함수의 호출(괄호가 있는 것과 없는 것), 시퀀스의 다음 값, 잠금 절. SQL
 * Server 에서는 그 뒤에 T-SQL 이 다르게 읽는 낱말과 모양을 본다 ({@link SqlServerSelectRules}). 끝으로 렉서가 찾은 매개변수와 파서가
 * 매개변수로 읽은 것이 하나씩 짝이 맞지 않으면 {@code LEXICAL_ERROR} 다 ({@link ParserViewGuard#parametersMatch},
 * P2-07a). 받으면 실행할 글로 주석을 공백으로 바꾼 글({@link NamedParameterSql#sqlWithoutComments()})을 돌려준다: 위의 규칙이
 * 모두 본 바로 그 글이다. 파서용 글도, 파서가 다시 찍어 낸 글도 실행에 쓰지 않는다.
 *
 * <p>파서 설정 (F8): SQL Server 는 {@code [이름]}, MariaDB 는 문자열 안의 역슬래시 이스케이프를 켠다. 지원하지 않는 문장은 받지 않고
 * (allowUnsupportedStatements=false), 오류 복구는 끈다. 진입점은 {@link CCJSqlParserUtil#newParser(String)} 와
 * {@link CCJSqlParserUtil#parseStatements(CCJSqlParser, ExecutorService)} 다. {@code
 * CCJSqlParserUtil.parse(String, ...)} 는 쓰지 않는다 (SQL 을 예외 메시지에 넣고, java.util.logging 으로 INFO 를 남기며,
 * 두 번 읽을 수 있다).
 *
 * <p>스레드: 부를 때마다 데몬 스레드 하나({@value #THREAD_NAME_PREFIX}번호)짜리 실행기를 만들고 끝나면 {@code shutdownNow} 한다.
 * 제한 시간({@value #DEFAULT_PARSE_TIME_LIMIT_MILLIS} ms)을 넘기면 JSqlParser 가 파서에 중단 표시를 하고 작업을 취소한다. 중단은
 * 협조적이어서 파서 스레드는 다음 확인 지점까지 조금 더 돌 수 있다. 그래서 동시에 도는 파서 스레드의 수를 JVM 전체에서 {@value
 * #MAX_CONCURRENT_PARSES} 개로 묶는다 (스레드가 끝날 때 자리를 돌려준다). 자리를 제한 시간 안에 얻지 못하면 {@link
 * SqlRejectionReason#PARSE_TIMEOUT} 이다.
 *
 * <p>SQL 은 어디에도 남지 않는다: 파서의 예외(메시지에 SQL 조각이 있다)는 이유 코드로 바꾸고 다시 던지거나 로그에 쓰지 않는다. 상태가 없고 여러 스레드에서 함께
 * 써도 된다.
 */
public final class JSqlParserSqlInspector implements SqlInspector {

  /** 검사 한 번의 파싱 제한 시간 (ms). ADR-036 의 값과 같다. */
  public static final long DEFAULT_PARSE_TIME_LIMIT_MILLIS = 5_000;

  /** 파서 스레드 이름의 앞부분. */
  static final String THREAD_NAME_PREFIX = "qh-sql-inspector-";

  /** JVM 전체에서 동시에 도는 파서 스레드의 최대 수. */
  static final int MAX_CONCURRENT_PARSES = 8;

  static final String TYPE_REQUIRED = "DB 종류는 null 이 아니어야 한다.";
  static final String SQL_REQUIRED = "SQL 은 null 이 아니어야 한다.";

  private static final Semaphore PARSE_SLOTS = new Semaphore(MAX_CONCURRENT_PARSES);
  private static final AtomicLong THREAD_NUMBER = new AtomicLong();

  private final long parseTimeLimitMillis;
  private final BiFunction<DatabaseType, String, NamedParameterSql> lexer;
  private final Function<String, CCJSqlParser> parserFactory;
  private final Runnable onParseThread;
  private final Function<Runnable, Thread> newThread;

  /** 기본 설정 ({@value #DEFAULT_PARSE_TIME_LIMIT_MILLIS} ms). */
  public JSqlParserSqlInspector() {
    this(
        DEFAULT_PARSE_TIME_LIMIT_MILLIS,
        NamedParameterSql::parse,
        CCJSqlParserUtil::newParser,
        () -> {});
  }

  /**
   * 시험용: 제한 시간, 렉서, 파서 생성, 파서 스레드에서 맨 먼저 도는 작업을 바꾼다.
   *
   * @param parseTimeLimitMillis 파싱 제한 시간 (ms, 1 이상)
   */
  JSqlParserSqlInspector(
      long parseTimeLimitMillis,
      BiFunction<DatabaseType, String, NamedParameterSql> lexer,
      Function<String, CCJSqlParser> parserFactory,
      Runnable onParseThread) {
    this(parseTimeLimitMillis, lexer, parserFactory, onParseThread, Thread::new);
  }

  /**
   * 시험용: 위에 더해 파서 스레드를 만드는 방법도 바꾼다 (시작에 실패하는 스레드, review A R11).
   *
   * @param newThread 할 일을 받아 아직 시작하지 않은 스레드를 만든다
   */
  JSqlParserSqlInspector(
      long parseTimeLimitMillis,
      BiFunction<DatabaseType, String, NamedParameterSql> lexer,
      Function<String, CCJSqlParser> parserFactory,
      Runnable onParseThread,
      Function<Runnable, Thread> newThread) {
    if (parseTimeLimitMillis < 1) {
      throw new IllegalArgumentException("parse time limit must be at least 1 ms");
    }
    this.parseTimeLimitMillis = parseTimeLimitMillis;
    this.lexer = Objects.requireNonNull(lexer, "lexer");
    this.parserFactory = Objects.requireNonNull(parserFactory, "parserFactory");
    this.onParseThread = Objects.requireNonNull(onParseThread, "onParseThread");
    this.newThread = Objects.requireNonNull(newThread, "newThread");
  }

  @Override
  public SqlInspection inspect(DatabaseType type, String sql) {
    Objects.requireNonNull(type, TYPE_REQUIRED);
    Objects.requireNonNull(sql, SQL_REQUIRED);
    if (sql.length() > MAX_SQL_LENGTH) {
      return SqlInspection.reject(SqlRejectionReason.SQL_TOO_LONG);
    }
    NamedParameterSql lexed;
    try {
      lexed = lexer.apply(type, sql);
    } catch (RuntimeException | StackOverflowError e) {
      return SqlInspection.reject(SqlRejectionReason.LEXICAL_ERROR);
    }
    SqlRejectionReason lexical = lexicalReason(lexed);
    if (lexical != null) {
      return SqlInspection.reject(lexical);
    }
    SqlParserView view;
    try {
      view = lexed.parserView();
    } catch (RuntimeException e) {
      return SqlInspection.reject(SqlRejectionReason.LEXICAL_ERROR);
    }
    if (view.problem().isPresent() || ParserViewGuard.codeHasParserOnlyOpener(type, view)) {
      return SqlInspection.reject(SqlRejectionReason.LEXICAL_ERROR);
    }
    Parsed parsed = parse(type, view);
    if (parsed.reason() != null) {
      return SqlInspection.reject(parsed.reason());
    }
    SqlRejectionReason shape;
    try {
      shape = SelectShapeRules.check(type, parsed.statement());
      if (shape == null) {
        shape = parsed.tokenReason();
      }
      if (shape == null
          && type == DatabaseType.MSSQL
          && (parsed.misplacedWord()
              || SelectShapeRules.hasFormAbsentFromSqlServer(parsed.statement()))) {
        shape = SqlRejectionReason.NOT_SELECT;
      }
      if (shape == null
          && !ParserViewGuard.parametersMatch(
              parsed.first(), view, SelectShapeRules.namedParameters(type, parsed.statement()))) {
        shape = SqlRejectionReason.LEXICAL_ERROR;
      }
    } catch (RuntimeException | StackOverflowError e) {
      shape = SqlRejectionReason.NOT_SELECT;
    }
    if (shape != null) {
      return SqlInspection.reject(shape);
    }
    return SqlInspection.accept(lexed.parameterNames(), lexed.sqlWithoutComments());
  }

  /** 렉서의 발견 사항을 F7 의 순서로 본다. */
  static SqlRejectionReason lexicalReason(NamedParameterSql lexed) {
    if (lexed.hasLexicalErrors()) {
      return SqlRejectionReason.LEXICAL_ERROR;
    }
    if (has(lexed, SqlRejectionReason.EXECUTABLE_COMMENT)) {
      return SqlRejectionReason.EXECUTABLE_COMMENT;
    }
    if (lexed.statementCount() == 0) {
      return SqlRejectionReason.EMPTY_SQL;
    }
    if (lexed.separatorCount() > 0 || lexed.statementCount() > 1) {
      return SqlRejectionReason.MULTIPLE_STATEMENTS;
    }
    if (has(lexed, SqlRejectionReason.POSITIONAL_PARAMETER)) {
      return SqlRejectionReason.POSITIONAL_PARAMETER;
    }
    if (has(lexed, SqlRejectionReason.INVALID_PARAMETER_NAME)) {
      return SqlRejectionReason.INVALID_PARAMETER_NAME;
    }
    return null;
  }

  private static boolean has(NamedParameterSql lexed, SqlRejectionReason reason) {
    for (SqlLexFinding finding : lexed.findings()) {
      if (reasonOf(finding) == reason) {
        return true;
      }
    }
    return false;
  }

  /** 발견 사항의 종류마다 이유 하나. 렉서 오류는 {@link #lexicalReason} 이 먼저 본다. */
  private static SqlRejectionReason reasonOf(SqlLexFinding finding) {
    return switch (finding.kind()) {
      case POSITIONAL_QUESTION_MARK, NUMBERED_COLON_PLACEHOLDER, POSITIONAL_DOLLAR ->
          SqlRejectionReason.POSITIONAL_PARAMETER;
      case EXECUTABLE_COMMENT -> SqlRejectionReason.EXECUTABLE_COMMENT;
      case INVALID_PARAMETER_NAME -> SqlRejectionReason.INVALID_PARAMETER_NAME;
      case UNTERMINATED_STRING,
          UNTERMINATED_QUOTED_IDENTIFIER,
          UNTERMINATED_COMMENT,
          UNTERMINATED_DOLLAR_QUOTE,
          INVALID_QUOTE_DELIMITER,
          AMBIGUOUS_QUOTE,
          UNPAIRED_SURROGATE,
          AMBIGUOUS_COMMENT_END,
          COMMENT_NOT_REMOVABLE ->
          SqlRejectionReason.LEXICAL_ERROR;
    };
  }

  /**
   * 파싱의 결과. reason 이 null 이면 문장 하나와, 파서가 읽은 토큰의 줄({@link ParserViewGuard#parametersMatch} 가 본다)과,
   * 구조 규칙이 받을 때 볼 토큰의 이유({@link #tokenReason}), SQL Server 에서 SELECT 하나에 있을 수 없는 예약어나 T-SQL 이 16 진
   * 글로 읽지 않는 {@code X'...'} 가 토큰에 있는가다 ({@link SqlServerSelectRules#hasMisplacedReservedWord},
   * {@link SqlServerSelectRules#hasQuotedHexLiteral}).
   */
  private record Parsed(
      Statement statement,
      Token first,
      SqlRejectionReason tokenReason,
      boolean misplacedWord,
      SqlRejectionReason reason) {
    static Parsed rejected(SqlRejectionReason reason) {
      return new Parsed(null, null, null, false, reason);
    }
  }

  /**
   * 구조 규칙이 받은 문장을 토큰만 보고 거부할 이유, 없으면 null: MariaDB 의 공유 잠금 절, 목록에 있는 함수의 호출, 괄호 없는 호출과 시퀀스의 다음 값.
   */
  private static SqlRejectionReason tokenReason(DatabaseType type, Token first) {
    if (type == DatabaseType.MARIADB && ParserViewGuard.hasShareLock(first)) {
      return SqlRejectionReason.LOCKING_CLAUSE;
    }
    if (ParserViewGuard.hasListedCall(type, first)
        || ParserViewGuard.hasCallWithoutParentheses(type, first)) {
      return SqlRejectionReason.FORBIDDEN_FUNCTION;
    }
    return null;
  }

  private Parsed parse(DatabaseType type, SqlParserView view) {
    boolean slot;
    try {
      slot = PARSE_SLOTS.tryAcquire(parseTimeLimitMillis, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Parsed.rejected(SqlRejectionReason.PARSE_TIMEOUT);
    }
    if (!slot) {
      return Parsed.rejected(SqlRejectionReason.PARSE_TIMEOUT);
    }
    // 자리는 파서 스레드가 실제로 돌기 시작했을 때만 그 스레드가 돌려준다 (R11). 스레드를 만들었지만 시작하지 못했으면
    // (Thread.start 의 OutOfMemoryError 등) 아래 finally 가 돌려준다. 늦게 시작한 스레드와 겹쳐도 slotReturned 의
    // compare-and-set 이 두 번 돌려주지 않게 한다. 늦게 시작한 스레드는 파싱하지 않는다: JSqlParser 는 시간 초과와 중단에서
    // 작업을 취소한다.
    AtomicBoolean wrapperStarted = new AtomicBoolean();
    AtomicBoolean slotReturned = new AtomicBoolean();
    ThreadFactory threads =
        task -> {
          Thread thread =
              newThread.apply(
                  () -> {
                    wrapperStarted.set(true);
                    try {
                      onParseThread.run();
                      task.run();
                    } finally {
                      returnSlot(slotReturned);
                    }
                  });
          thread.setName(THREAD_NAME_PREFIX + THREAD_NUMBER.incrementAndGet());
          thread.setDaemon(true);
          return thread;
        };
    ExecutorService executor = Executors.newSingleThreadExecutor(threads);
    try {
      CCJSqlParser parser = configure(type, parserFactory.apply(view.text()), parseTimeLimitMillis);
      // 첫 토큰 앞의 빈 토큰. 파싱이 끝나면 여기서부터 파서가 읽은 모든 토큰이 이어진다.
      Token first = parser.token;
      Statements statements = CCJSqlParserUtil.parseStatements(parser, executor);
      if (!ParserViewGuard.tokensMatch(first, view)
          || !ParserViewGuard.unquotedNamesFit(type, first, view)
          || ParserViewGuard.hasGluedNumber(type, first)) {
        return Parsed.rejected(SqlRejectionReason.LEXICAL_ERROR);
      }
      // 둘째 겹이다 (P2-06a). 코드의 ; 는 렉서가 먼저 거부하고, 파서용 글에는 파서가 구분자로 읽는 줄 바꿈이 없다. 구분자가 없으면 파서는 첫
      // 문장이 IF 일 때만 둘째 문장을 읽는다 (IF 1 = 1 SELECT 1 SELECT 2. JSqlParser 5.4 의 문법에서 한 번 읽은 것이고 시험이
      // 고정하지 않는다). 그 글도 이 겹이 없으면 구조 규칙이 NOT_SELECT 로 거부한다.
      if (statements == null || statements.size() != 1) {
        return Parsed.rejected(SqlRejectionReason.MULTIPLE_STATEMENTS);
      }
      if (ParserViewGuard.hasOtherWordForSelect(first)) {
        return Parsed.rejected(SqlRejectionReason.NOT_SELECT);
      }
      return new Parsed(
          statements.get(0),
          first,
          tokenReason(type, first),
          type == DatabaseType.MSSQL
              && (SqlServerSelectRules.hasMisplacedReservedWord(first)
                  || SqlServerSelectRules.hasQuotedHexLiteral(first)),
          null);
    } catch (Exception | StackOverflowError e) {
      return Parsed.rejected(failureReason(e));
    } finally {
      executor.shutdownNow();
      if (!wrapperStarted.get()) {
        returnSlot(slotReturned);
      }
    }
  }

  /**
   * 파서 설정 (F8). {@link ParserViewGuard} 가 기대는 토큰 규칙도 이 설정에서 나온다: 해시 줄 주석({@code
   * withHashLineComments})과 태그 있는 달러 인용({@code withDollarQuotedStringTags})은 켜지 않는다. {@code
   * JSqlParserContractTest} 가 이 메서드로 규칙을 고정한다.
   */
  static CCJSqlParser configure(DatabaseType type, CCJSqlParser parser, long parseTimeLimitMillis) {
    CCJSqlParser configured =
        parser
            .withTimeOut(parseTimeLimitMillis)
            .withUnsupportedStatements(false)
            .withErrorRecovery(false);
    return switch (type) {
      case MSSQL -> configured.withSquareBracketQuotation(true);
      case MARIADB -> configured.withBackslashEscapeCharacter(true);
      case POSTGRESQL, ORACLE -> configured;
    };
  }

  /** 시간 초과(또는 기다리던 스레드의 중단)면 PARSE_TIMEOUT, 그 밖은 PARSE_FAILED. 예외의 메시지는 보지 않는다. */
  private static SqlRejectionReason failureReason(Throwable failure) {
    int depth = 0;
    for (Throwable t = failure; t != null && depth < 32; t = t.getCause(), depth++) {
      if (t instanceof TimeoutException || t instanceof InterruptedException) {
        return SqlRejectionReason.PARSE_TIMEOUT;
      }
    }
    return SqlRejectionReason.PARSE_FAILED;
  }

  private static void returnSlot(AtomicBoolean slotReturned) {
    if (slotReturned.compareAndSet(false, true)) {
      PARSE_SLOTS.release();
    }
  }

  /** 지금 비어 있는 파서 자리의 수 (시험용). */
  static int availableParseSlots() {
    return PARSE_SLOTS.availablePermits();
  }
}
