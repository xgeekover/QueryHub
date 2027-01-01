package com.queryhub.domain.sqldefinition;

import java.util.List;
import java.util.Objects;

/**
 * 조회를 부를 때 파라미터 하나에 준 값, 읽기 전의 모양 그대로 (P2-07a AC09, ADR-040). JSON 의 다섯 모양(글, 수, 참과 거짓, null, 배열)과
 * 하나씩 맞는다. 값을 읽고 검사하는 것은 {@code ParameterResolver} (application) 다.
 *
 * <p>수는 쓴 글 그대로 받는다. {@link java.math.BigDecimal} 로 받으면 {@code 1e1000000} 처럼 짧은 글이 읽기도 전에 백만 자리의 수가
 * 되고, {@code 1.0} 과 {@code 1} 이 같은 것이 된다.
 *
 * <p>Java 의 null 은 어디에도 쓰지 않는다. 명시적 null 은 {@link Null} 이고, 빠진 값은 이름이 없는 것이다.
 *
 * <p>toString 은 종류와 원소의 수만 보인다.
 */
public sealed interface ParameterInput {

  /** 글. 아홉 데이터 형식 모두의 값이 될 수 있다. */
  record Text(String text) implements ParameterInput {
    public Text {
      Objects.requireNonNull(text, "text");
    }

    @Override
    public String toString() {
      return "ParameterInput.Text[***]";
    }
  }

  /**
   * 수.
   *
   * @param literal 받은 수의 글 그대로 (예: {@code 1.50}). 수의 모양인지는 여기서 보지 않는다
   */
  record Number(String literal) implements ParameterInput {
    public Number {
      Objects.requireNonNull(literal, "literal");
    }

    @Override
    public String toString() {
      return "ParameterInput.Number[***]";
    }
  }

  /** 참과 거짓. */
  record Bool(boolean value) implements ParameterInput {
    @Override
    public String toString() {
      return "ParameterInput.Bool[***]";
    }
  }

  /** 명시적 null. 값이 빠진 것과 다르다: 기본값을 쓰지 않는다. */
  record Null() implements ParameterInput {
    @Override
    public String toString() {
      return "ParameterInput.Null";
    }
  }

  /**
   * 목록. 받은 목록을 베끼지 않는다: 크기를 아직 보지 않았으므로, 상한만큼만 베끼는 일은 읽는 쪽이 한다.
   *
   * @param elements 원소, 준 순서대로
   */
  record Many(List<ParameterInput> elements) implements ParameterInput {
    public Many {
      Objects.requireNonNull(elements, "elements");
    }

    @Override
    public String toString() {
      return "ParameterInput.Many[count=" + elements.size() + "]";
    }
  }
}
