package com.audiopile.app.jobs;

import com.audiopile.core.importing.ImportFailure;

import org.junit.Test;

import java.util.Optional;

import static org.junit.Assert.*;

/** Stored job error codes keep their meaning across the rename of the drive Store code. */
public class ImportErrorCodesTest {
    @Test public void currentAndLegacyDriveStoreNamesMapToTheSameCode() {
        assertEquals(Optional.of(ImportFailure.Code.DRIVE_STORE_INVALID), ImportErrorCodes.parse("drive_store_invalid"));
        assertEquals(Optional.of(ImportFailure.Code.DRIVE_STORE_INVALID), ImportErrorCodes.parse("drive_catalog_invalid"));
    }

    @Test public void legacyCodesOfTheRemovedSqliteStoreReadAsUnknown() {
        assertEquals(Optional.empty(), ImportErrorCodes.parse("drive_catalog_changed"));
        assertEquals(Optional.empty(), ImportErrorCodes.parse("drive_catalog_conflict"));
    }

    @Test public void everyCoreCodeRoundTripsThroughItsStoredValue() {
        for (ImportFailure.Code code : ImportFailure.Code.values()) {
            assertEquals(Optional.of(code), ImportErrorCodes.parse(code.value()));
        }
    }

    @Test public void missingOrUnknownValuesHaveNoCode() {
        assertEquals(Optional.empty(), ImportErrorCodes.parse(null));
        assertEquals(Optional.empty(), ImportErrorCodes.parse(""));
        assertEquals(Optional.empty(), ImportErrorCodes.parse("exploded"));
    }

    @Test public void onlySourceFailuresAreReportedAsSourceFailures() {
        assertTrue(ImportErrorCodes.isSourceFailure("source_format_changed"));
        assertTrue(ImportErrorCodes.isSourceFailure("source_incomplete"));
        assertFalse(ImportErrorCodes.isSourceFailure("drive_catalog_invalid"));
        assertFalse(ImportErrorCodes.isSourceFailure(null));
    }
}
