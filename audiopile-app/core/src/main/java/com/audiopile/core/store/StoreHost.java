package com.audiopile.core.store;

import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IStateStore;
import com.audiopile.core.interfaces.IStoreDatabases;

/** Everything the host supplies to work with one library's playlist store. */
public record StoreHost(ILibraryRoot root, IStoreDatabases databases, IStateStore exportState) {}
