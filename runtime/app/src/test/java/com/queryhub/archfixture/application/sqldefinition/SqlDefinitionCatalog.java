package com.queryhub.archfixture.application.sqldefinition;

import com.queryhub.application.sqldefinition.SqlDefinitionRepository;
import com.queryhub.domain.connection.DatabaseType;
import com.queryhub.domain.sqldefinition.SqlDefinitionContent;
import com.queryhub.domain.sqldefinition.SqlDefinitionId;

/** R14 의 허용되는 쪽: 저장 유스케이스와 같은 이름과 자리의 클래스는 정의를 저장할 수 있다. */
public class SqlDefinitionCatalog {

  public void save(
      SqlDefinitionRepository repository, SqlDefinitionId id, SqlDefinitionContent content) {
    repository.create(id, DatabaseType.MARIADB, content);
    repository.update(id, 1, DatabaseType.MARIADB, content);
  }
}
