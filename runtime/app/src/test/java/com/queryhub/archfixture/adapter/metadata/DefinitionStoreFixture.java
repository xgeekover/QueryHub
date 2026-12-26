package com.queryhub.archfixture.adapter.metadata;

import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;

/** R14 의 허용되는 쪽: 저장소를 구현하는 adapter.metadata 의 클래스. */
public class DefinitionStoreFixture {

  public void save(
      SqlDefinitionRepository repository, SqlDefinitionId id, SqlDefinitionContent content) {
    repository.create(id, DatabaseType.MARIADB, content);
  }
}
