package com.audiopile.cli;

import com.audiopile.core.interfaces.ISqlDatabase;
import com.audiopile.core.interfaces.IStoreDatabases;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Command-line implementation of {@link IStoreDatabases}: one SQLite file per database name in a single directory.
 *
 * <p>Responsible only for opening files (creating the directory and an empty database when missing); each
 * call returns a new connection that the caller closes.
 */
final class JdbcStoreDatabases implements IStoreDatabases {
    private final Path directory;

    /** Remembers the directory; it is created lazily on the first {@link #open}. */
    JdbcStoreDatabases(Path directory) {
        this.directory = directory;
    }

    /** Ensures the directory exists, then connects to {@code <directory>/<name>}, which SQLite creates empty if absent; driver errors become {@link IOException}. */
    @Override public ISqlDatabase open(String name) throws IOException {
        Files.createDirectories(directory);
        try {
            return new JdbcSqlDatabase(DriverManager.getConnection("jdbc:sqlite:" + directory.resolve(name)));
        } catch (SQLException exception) {
            throw new IOException("The playlist database could not be opened.", exception);
        }
    }
}
