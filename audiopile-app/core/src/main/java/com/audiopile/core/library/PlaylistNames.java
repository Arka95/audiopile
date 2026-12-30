package com.audiopile.core.library;
/**
 * Validates user-entered local playlist names so they are safe to use as M3U file names on any storage
 * the library may live on.
 *
 * <p>Static and stateless. The limits (length, forbidden characters, leading dot) are chosen to work on the
 * most restrictive supported file system, not just the current one.
 */
public final class PlaylistNames {
    /** Name of the built-in playlist created for the user's favourite tracks. */
    public static final String FAVOURITES = "Favourites";
    static final int MAX_LENGTH = 100;
    private static final String FORBIDDEN = "/\\:*?\"<>|";

    private PlaylistNames() {}

    /**
     * Trims the requested name and checks it, in order: not blank, at most {@value #MAX_LENGTH} characters, no
     * leading dot (it would be hidden), and no file-system reserved or control characters.
     *
     * @return the trimmed, valid name
     * @throws LibraryException with a user-readable message for the first rule that fails
     */
    public static String validate(String requested) throws LibraryException {
        String name = requested == null ? "" : requested.strip();
        if (name.isEmpty()) throw new LibraryException("Enter a playlist name.");
        if (name.length() > MAX_LENGTH) throw new LibraryException("Playlist names can be at most 100 characters.");
        if (name.startsWith(".")) throw new LibraryException("Playlist names cannot start with a dot.");
        for (char character : name.toCharArray()) {
            if (FORBIDDEN.indexOf(character) >= 0 || Character.isISOControl(character)) {
                throw new LibraryException("Playlist names cannot contain " + FORBIDDEN.replace("", " ").strip() + ".");
            }
        }
        return name;
    }
}
