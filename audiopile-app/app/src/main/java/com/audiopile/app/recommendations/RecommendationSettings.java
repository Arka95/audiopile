package com.audiopile.app.recommendations;

/** Validated user choices shared by Settings, recommendation loading and temporary warming. */
public record RecommendationSettings(boolean enabled, int songCount) {
    public static final int MIN_COUNT = 3;
    public static final int MAX_COUNT = 8;
    public static final int DEFAULT_COUNT = 5;

    public RecommendationSettings {
        if (songCount < MIN_COUNT || songCount > MAX_COUNT) {
            throw new IllegalArgumentException("Recommendation count must be between 3 and 8.");
        }
    }

    /** Recover missing or invalid persisted counts without changing the saved enable choice. */
    public static RecommendationSettings restore(boolean enabled, int count) {
        return new RecommendationSettings(enabled,
                count < MIN_COUNT || count > MAX_COUNT ? DEFAULT_COUNT : count);
    }
}
