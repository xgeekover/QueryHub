package com.queryhub.application.sqldefinition;

import java.util.Map;
import java.util.Optional;

/** 메모리 구현도 포트의 계약을 지킨다. 진짜 구현의 같은 시험은 adapter-metadata 의 SqliteSqlDefinitionRepositoryTest 다. */
class InMemorySqlDefinitionRepositoryTest extends SqlDefinitionRepositoryContract {

  private final Map<String, String> connections = Map.of("pg", "POSTGRESQL", "maria", "MARIADB");
  private final InMemorySqlDefinitionRepository repository =
      new InMemorySqlDefinitionRepository(
          id -> Optional.ofNullable(connections.get(id.value())), event -> {});

  @Override
  protected SqlDefinitionRepository repository() {
    return repository;
  }

  @Override
  protected Object everything() {
    return repository.everything();
  }

  @Override
  protected void damageCreatedAtOfD1() {
    repository.damageCreatedAt(D1);
  }

  @Override
  protected void loseCurrentVersionOfD1() {
    repository.damage(D1, row -> null);
  }
}
