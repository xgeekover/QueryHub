package com.queryhub.archfixture.adapter.web;

import com.queryhub.adapter.metadata.sqldefinition.JdbcSqlDefinitionRepository;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.queryhub.application.sqldefinition.SqlDefinitionRepository.Saved;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;

/** R14 위반: 저장 유스케이스 밖에서 SQL 검사 없이 정의를 저장한다 (포트, 구현 클래스, 메서드 참조). 읽기와 삭제는 위반이 아니다. */
public class UninspectedSaveFixture {

  /** {@link SqlDefinitionRepository#create} 와 같은 모양. */
  @FunctionalInterface
  public interface Save {
    Saved save(SqlDefinitionId id, DatabaseType type, SqlDefinitionContent content);
  }

  public Saved createThroughPort(
      SqlDefinitionRepository repository, SqlDefinitionId id, SqlDefinitionContent content) {
    return repository.create(id, DatabaseType.MARIADB, content);
  }

  public Saved updateThroughPort(
      SqlDefinitionRepository repository, SqlDefinitionId id, SqlDefinitionContent content) {
    return repository.update(id, 1, DatabaseType.MARIADB, content);
  }

  public Saved updateThroughImplementation(
      JdbcSqlDefinitionRepository repository, SqlDefinitionId id, SqlDefinitionContent content) {
    return repository.update(id, 1, DatabaseType.MARIADB, content);
  }

  public Save reference(SqlDefinitionRepository repository) {
    return repository::create;
  }

  public void allowed(SqlDefinitionRepository repository, SqlDefinitionId id) {
    repository.find(id);
    repository.delete(id, 1);
  }
}
