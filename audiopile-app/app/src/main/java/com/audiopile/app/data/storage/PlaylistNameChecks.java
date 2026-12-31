package com.audiopile.app.data.storage;

import com.audiopile.core.library.LibraryException;
import com.audiopile.core.library.PlaylistNames;

/**
 * Adapts core's playlist-name validation to the app's {@link StorageException}, which the playlist screens report.
 *
 * <p>Static and stateless. The rules themselves live in core's {@link PlaylistNames}; this class only converts the
 * failure type, keeping the user-readable message unchanged.
 */
final class PlaylistNameChecks {
    private PlaylistNameChecks() {}

    /**
     * Returns the trimmed valid name, or throws a {@link StorageException} carrying the same user-readable message
     * as core's {@link LibraryException} (and that exception as its cause) when the name breaks a rule.
     */
    static String validate(String requestedName) throws StorageException {
        try {
            return PlaylistNames.validate(requestedName);
        } catch (LibraryException invalid) {
            throw new StorageException(invalid.getMessage(), invalid);
        }
    }
}
