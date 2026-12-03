package com.audiopile.app.data.catalog;

import static com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

/** Refresh direction between a USB-C drive's portable CSV and the phone's SQLite catalog. */
public class DriveCatalogRefreshTest {
    @Test public void emptyDriveReceivesPhoneCatalogOnlyWhenPhoneHasOne() {
        assertEquals(EXPORTED_PHONE_CATALOG, DriveCatalogRefresh.decide(true, false, "d", "p", false));
        assertEquals(UNCHANGED, DriveCatalogRefresh.decide(true, true, "d", null, false));
    }

    @Test public void matchingCatalogsNeedNoWork() {
        assertEquals(UNCHANGED, DriveCatalogRefresh.decide(false, false, "same", "same", false));
    }

    @Test public void driveWrittenOnlyByThisPhoneIncludingInterruptedExportKeepsPhoneData() {
        assertEquals(EXPORTED_PHONE_CATALOG, DriveCatalogRefresh.decide(false, false, "mixed", "phone", true));
    }

    @Test public void driveEditedElsewhereOrFirstPairingLoadsDrive() {
        assertEquals(LOADED_DRIVE_CATALOG, DriveCatalogRefresh.decide(false, false, "edited", "phone", false));
        assertEquals(LOADED_DRIVE_CATALOG, DriveCatalogRefresh.decide(false, true, "drive", null, true));
    }

    @Test public void invalidDriveRowsAreClassifiedBeforeCatalogReplacement() {
        try {
            DriveCatalogRefresh.parseSnapshot(
                    "playlist_name,playlist_url\nRemote,https://example.com/list\n",
                    "song_title,playlist_url\nTrack,\n");
            fail("Expected malformed drive catalog to be rejected.");
        } catch (DriveCatalogRefresh.InvalidDriveCatalogException expected) {
            assertEquals("The USB playlist catalog contains invalid CSV data.", expected.getMessage());
        }
    }
}
