package com.queryhub.archfixture.adapter.web;

import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;

/** R12 위반: adapter-sql 밖(웹 어댑터)에서 net.sf.jsqlparser 를 쓴다. */
public class JsqlparserOutsideAdapterFixture {

  public CCJSqlParser parser() {
    return CCJSqlParserUtil.newParser("SELECT 1");
  }
}
