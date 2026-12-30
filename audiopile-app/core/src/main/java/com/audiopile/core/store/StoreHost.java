package com.audiopile.core.store;

import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IStateStore;
import com.audiopile.core.interfaces.IStoreDatabases;

/**
 * Everything the host supplies to work with one library's playlist store.
 *
 * @param root the library folder whose CSV files and playlists are managed
 * @param databases opens the device-local SQLite database for that library
 * @param exportState host-persisted record of what this device last wrote to the drive files (see
 *     {@link PortableStoreExport}); must survive restarts and commit atomically
 */
public record StoreHost(ILibraryRoot root, IStoreDatabases databases, IStateStore exportState) {}
