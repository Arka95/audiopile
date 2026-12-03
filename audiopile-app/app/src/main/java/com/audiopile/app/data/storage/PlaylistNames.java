package com.audiopile.app.data.storage;

/** Validates user-entered local playlist names so they are safe M3U file names. */
public final class PlaylistNames {
    public static final String FAVOURITES = "Favourites";
    static final int MAX_LENGTH = 100;
    private static final String FORBIDDEN = "/\\:*?\"<>|";

    private PlaylistNames() {}

    /** Trim and check a requested playlist name.
     * Rejects blanks, file-system reserved characters, leading dots and overly long names.
     */
    public static String validate(String requested) throws StorageException {
        String name = requested == null ? "" : requested.strip();
        if (name.isEmpty()) throw new StorageException("Enter a playlist name.");
        if (name.length() > MAX_LENGTH) throw new StorageException("Playlist names can be at most 100 characters.");
        if (name.startsWith(".")) throw new StorageException("Playlist names cannot start with a dot.");
        for (char character : name.toCharArray()) {
            if (FORBIDDEN.indexOf(character) >= 0 || Character.isISOControl(character)) {
                throw new StorageException("Playlist names cannot contain " + FORBIDDEN.replace("", " ").strip() + ".");
            }
        }
        return name;
    }
}
