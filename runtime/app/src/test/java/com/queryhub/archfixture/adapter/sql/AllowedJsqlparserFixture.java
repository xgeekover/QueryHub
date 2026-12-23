package com.queryhub.archfixture.adapter.sql;

import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;

/** R12 허용: SQL 어댑터 패키지 안에서는 net.sf.jsqlparser 를 써도 된다(자기 검사가 이 클래스를 위반으로 보고하지 않아야 한다). */
public class AllowedJsqlparserFixture {

  public CCJSqlParser parser() {
    return CCJSqlParserUtil.newParser("SELECT 1");
  }
}
