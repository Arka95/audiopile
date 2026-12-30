package com.audiopile.core.interfaces;

import java.io.IOException;

/** Opens the named SQLite database that holds one library's playlist store. */
public interface StoreDatabases {
    /** Opens the database, creating an empty file when it does not exist. */
    SqlDatabase open(String name) throws IOException;
}
