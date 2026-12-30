package com.audiopile.core.interfaces;

import java.io.IOException;

/** Opens the named SQLite database that holds one library's playlist store. */
public interface IStoreDatabases {
    /** Opens the database, creating an empty file when it does not exist. */
    ISqlDatabase open(String name) throws IOException;
}
