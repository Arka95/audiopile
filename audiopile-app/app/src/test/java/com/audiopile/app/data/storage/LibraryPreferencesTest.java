package com.audiopile.app.data.storage;

import org.junit.Test;

import static org.junit.Assert.*;

/** Automatic defaults accept only the granted internal Audiopile root, regardless of casing. */
public class LibraryPreferencesTest {
    @Test public void defaultRootAcceptsCaseVariantsButNotOtherFoldersOrVolumes() {
        String provider = "com.android.externalstorage.documents";
        assertTrue(LibraryPreferences.isDefaultDocument(provider, "primary:Audiopile"));
        assertTrue(LibraryPreferences.isDefaultDocument(provider, "primary:audiopile"));
        assertTrue(LibraryPreferences.isDefaultDocument(provider, "PRIMARY:AUDIOPILE"));
        assertFalse(LibraryPreferences.isDefaultDocument(provider, "primary:Audiopile/Music"));
        assertFalse(LibraryPreferences.isDefaultDocument(provider, "primary:Other"));
        assertFalse(LibraryPreferences.isDefaultDocument(provider, "1234-5678:Audiopile"));
        assertFalse(LibraryPreferences.isDefaultDocument("other.provider", "primary:Audiopile"));
    }
}
