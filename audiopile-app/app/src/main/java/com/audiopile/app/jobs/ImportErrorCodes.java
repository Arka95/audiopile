package com.audiopile.app.jobs;

import com.audiopile.core.importing.ImportFailure;

import java.util.Map;
import java.util.Optional;

/**
 * Reads the {@code error_code} string a finished import job left in WorkManager's stored output.
 *
 * <p>Responsible for turning that string back into core's {@link ImportFailure.Code}. Jobs finished by earlier app
 * versions stored the legacy {@code drive_catalog_invalid} name, which core now calls {@code drive_store_invalid};
 * both spellings map to the same code. The legacy {@code drive_catalog_changed} and {@code drive_catalog_conflict}
 * names belonged to the removed SQLite Store backend and read as unknown, so old job rows show the generic message.
 * Pure Java with no Android types, so the mapping is unit-tested on the JVM.
 */
public final class ImportErrorCodes {
    private static final Map<String, ImportFailure.Code> LEGACY_NAMES = Map.of(
            "drive_catalog_invalid", ImportFailure.Code.DRIVE_STORE_INVALID);

    private ImportErrorCodes() {}

    /**
     * Returns the code a stored value names, or empty for null, blank or unknown text. A current
     * {@link ImportFailure.Code#value()} is matched first, then the legacy {@code drive_catalog_invalid} name.
     */
    public static Optional<ImportFailure.Code> parse(String stored) {
        if (stored == null) return Optional.empty();
        for (ImportFailure.Code code : ImportFailure.Code.values()) {
            if (code.value().equals(stored)) return Optional.of(code);
        }
        return Optional.ofNullable(LEGACY_NAMES.get(stored));
    }

    /**
     * Tells whether the stored code means the provider page itself failed (changed format or incomplete
     * playlist), so a retry must read the provider again instead of reusing already imported Tracks.
     */
    public static boolean isSourceFailure(String stored) {
        return parse(stored).filter(code -> code == ImportFailure.Code.SOURCE_FORMAT_CHANGED
                || code == ImportFailure.Code.SOURCE_INCOMPLETE).isPresent();
    }
}
