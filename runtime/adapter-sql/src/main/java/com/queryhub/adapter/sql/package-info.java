/**
 * SQL 검사기 어댑터 (P2-04, ADR-036): application 의 {@code SqlInspector} 포트를 JSqlParser 5.4 로 구현한다.
 *
 * <p>JSqlParser({@code net.sf.jsqlparser..})는 이 패키지에서만 쓴다 (ArchUnit R12). Spring 은 없고, 빈 등록은 app 이
 * 맡는다 (P2-05).
 */
package com.queryhub.adapter.sql;
