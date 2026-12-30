package com.audiopile.cli;

import com.audiopile.core.interfaces.SqlDatabase;
import com.audiopile.core.interfaces.StoreDatabases;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Keeps each named playlist database as a SQLite file in one directory. */
final class JdbcStoreDatabases implements StoreDatabases {
    private final Path directory;

    JdbcStoreDatabases(Path directory) {
        this.directory = directory;
    }

    @Override public SqlDatabase open(String name) throws IOException {
        Files.createDirectories(directory);
        try {
            return new JdbcSqlDatabase(DriverManager.getConnection("jdbc:sqlite:" + directory.resolve(name)));
        } catch (SQLException exception) {
            throw new IOException("The playlist database could not be opened.", exception);
        }
    }
}
