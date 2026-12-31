package com.audiopile.cli;

import com.audiopile.core.interfaces.IImportStaging;
import com.audiopile.core.staging.ImportStagingContractTest;
import com.audiopile.core.staging.SqlImportStaging;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

/** Runs the staging contract against the SQL-backed implementation over a real SQLite file. */
public class SqlImportStagingTest extends ImportStagingContractTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Override protected IImportStaging create() throws Exception {
        return new SqlImportStaging(new JdbcStoreDatabases(folder.getRoot().toPath()).open(SqlImportStaging.DATABASE_NAME));
    }
}
