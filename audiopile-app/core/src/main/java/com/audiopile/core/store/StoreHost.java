package com.audiopile.core.store;

import com.audiopile.core.interfaces.LibraryRoot;
import com.audiopile.core.interfaces.StateStore;
import com.audiopile.core.interfaces.StoreDatabases;

/** Everything the host supplies to work with one library's playlist store. */
public record StoreHost(LibraryRoot root, StoreDatabases databases, StateStore exportState) {}
