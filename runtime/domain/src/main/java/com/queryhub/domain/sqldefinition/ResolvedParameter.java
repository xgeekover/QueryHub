package com.queryhub.domain.sqldefinition;

import java.util.List;
import java.util.Objects;

/**
 * 검사를 마친 파라미터 하나의 값 (P2-07a AC09, ADR-040). 바인딩(P2-07b)이 형식마다의 setter 를 고를 수 있게 NULL 도 데이터 형식을 가진다.
 *
 * <p>값은 {@link ParameterDataType#valueType()} 의 객체다. toString 은 데이터 형식과 원소의 수만 보인다. {@link
 * Single#value()} 와 {@link Many#values()} 가 돌려주는 JDK 의 객체는 toString 에 내용을 보이므로 로그에 남기지 않는다.
 */
public sealed interface ResolvedParameter {

  /** 값(목록이면 원소)의 데이터 형식. */
  ParameterDataType dataType();

  /** 값 하나. */
  record Single(ParameterDataType dataType, Object value) implements ResolvedParameter {
    /**
     * @throws IllegalArgumentException 값이 데이터 형식의 Java 값이 아니면 (null 도. 메시지는 고정)
     */
    public Single {
      requireValue(dataType, value);
    }

    @Override
    public String toString() {
      return "ResolvedParameter.Single[dataType=" + dataType + "]";
    }
  }

  /** NULL. */
  record Null(ParameterDataType dataType) implements ResolvedParameter {
    public Null {
      Objects.requireNonNull(dataType, "dataType");
    }

    @Override
    public String toString() {
      return "ResolvedParameter.Null[dataType=" + dataType + "]";
    }
  }

  /** 목록. 비어 있지 않고 NULL 인 원소가 없다. */
  record Many(ParameterDataType dataType, List<Object> values) implements ResolvedParameter {
    /**
     * @throws IllegalArgumentException 비어 있거나, 원소가 데이터 형식의 Java 값이 아니면 (메시지는 고정)
     */
    public Many {
      values = List.copyOf(values);
      if (values.isEmpty()) {
        throw new IllegalArgumentException(EMPTY);
      }
      for (Object value : values) {
        requireValue(dataType, value);
      }
    }

    @Override
    public String toString() {
      return "ResolvedParameter.Many[dataType=" + dataType + ", count=" + values.size() + "]";
    }
  }

  /** 목록이 비어 있을 때의 고정 메시지. */
  String EMPTY = "목록 파라미터의 값은 비어 있지 않아야 한다.";

  /** 값의 Java 형식이 데이터 형식과 다를 때의 고정 메시지. */
  String WRONG_VALUE_TYPE = "값이 데이터 형식의 Java 값이 아니다.";

  private static void requireValue(ParameterDataType dataType, Object value) {
    if (!dataType.valueType().isInstance(value)) {
      throw new IllegalArgumentException(WRONG_VALUE_TYPE);
    }
  }
}
