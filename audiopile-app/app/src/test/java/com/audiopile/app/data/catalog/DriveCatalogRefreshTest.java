package com.audiopile.app.data.catalog;

import static com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** Refresh direction between a USB-C drive's portable CSV and the phone's SQLite catalog. */
public class DriveCatalogRefreshTest {
    @Test public void emptyDriveReceivesPhoneCatalogOnlyWhenPhoneHasOne() {
        assertEquals(EXPORTED_PHONE_CATALOG, DriveCatalogRefresh.decide(true, false, "d", "p", false, false));
        assertEquals(UNCHANGED, DriveCatalogRefresh.decide(true, true, "d", null, false, false));
    }

    @Test public void matchingCatalogsNeedNoWork() {
        assertEquals(UNCHANGED, DriveCatalogRefresh.decide(false, false, "same", "same", false, false));
    }

    @Test public void driveWrittenOnlyByThisPhoneIncludingInterruptedExportKeepsPhoneData() {
        assertEquals(EXPORTED_PHONE_CATALOG, DriveCatalogRefresh.decide(false, false, "mixed", "phone", true, false));
    }

    @Test public void driveEditedElsewhereOrFirstPairingLoadsDrive() {
        assertEquals(LOADED_DRIVE_CATALOG, DriveCatalogRefresh.decide(false, false, "edited", "phone", false, false));
        assertEquals(LOADED_DRIVE_CATALOG, DriveCatalogRefresh.decide(false, true, "drive", null, true, false));
    }

    @Test public void concurrentDriveAndPhoneChangesAreNotReplaced() {
        assertEquals(CONFLICTING_CATALOGS,
                DriveCatalogRefresh.decide(false, false, "external", "phone", false, true));
        assertEquals(CONFLICTING_CATALOGS,
                DriveCatalogRefresh.decide(false, true, "external", "empty-phone", false, true));
        assertEquals(EXPORTED_PHONE_CATALOG,
                DriveCatalogRefresh.decide(false, true, "owned", "empty-phone", true, true));
        assertEquals(EXPORTED_PHONE_CATALOG,
                DriveCatalogRefresh.decide(true, true, "empty-drive", "empty-phone", false, true));
    }

    @Test public void aFullyRolledBackPhoneMutationDoesNotCreateAConflict() {
        assertTrue(DriveCatalogRefresh.hasUnexportedChanges(true, false, "changed", "baseline"));
        assertTrue(DriveCatalogRefresh.hasUnexportedChanges(true, false, "changed", null));
        assertTrue(DriveCatalogRefresh.hasUnexportedChanges(false, false, "changed", "baseline"));
        assertTrue(DriveCatalogRefresh.hasUnexportedChanges(false, false, "changed", null));
        assertFalse(DriveCatalogRefresh.hasUnexportedChanges(true, false, "baseline", "baseline"));
        assertFalse(DriveCatalogRefresh.hasUnexportedChanges(false, true, null, null));
    }

    @Test public void restoredEmptyPhoneDatabaseLoadsTheUsbCatalogInsteadOfExportingEmptyData() {
        assertFalse(DriveCatalogRefresh.hasUnexportedChanges(false, true, null, "previous-phone-catalog"));
        assertEquals(LOADED_DRIVE_CATALOG,
                DriveCatalogRefresh.decide(false, true, "phone-owned-usb-catalog", null, true, false));
    }

    @Test public void pendingDeletionOfTheLastPhonePlaylistStillProtectsTheEmptyCatalog() {
        assertTrue(DriveCatalogRefresh.hasUnexportedChanges(true, true, "empty-phone", "previous-phone-catalog"));
        assertEquals(EXPORTED_PHONE_CATALOG,
                DriveCatalogRefresh.decide(false, true, "phone-owned-usb-catalog", "empty-phone", true, true));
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
