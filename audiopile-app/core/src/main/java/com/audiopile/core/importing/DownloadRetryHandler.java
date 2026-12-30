package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import java.io.IOException;
/**
 * Runs an external operation (audio search and download) under a persisted three-attempt budget and
 * chooses a recovery strategy per classified failure. It is shared by all download adapters and is
 * responsible for the attempt/backoff policy, never for performing the work itself.
 */
public final class DownloadRetryHandler {
    public static final int MAX_ATTEMPTS = 3;
    public enum Strategy { AUDIO_SEARCH, NEW_STREAM_LINK, FRESH_DOWNLOAD, BACKOFF, STOP }

    public interface IOperation<T> { T run() throws Exception; }
    public interface ICheckpoint { void beforeAttempt(int attempt) throws IOException; }
    public interface IRecovery { boolean apply(Strategy strategy, ImportFailure failure) throws Exception; }
    public interface ISleeper { void sleep(long milliseconds) throws InterruptedException; }
    public record Outcome<T>(T value, int attempts, ImportFailure failure) {}

    private final ISleeper sleeper;

    public DownloadRetryHandler() {
        this(Thread::sleep);
    }

    public DownloadRetryHandler(ISleeper sleeper) {
        this.sleeper = sleeper;
    }

    /**
     * Runs the operation until it succeeds, the budget of {@code MAX_ATTEMPTS} is spent, or recovery
     * gives up. Attempts already used in this run count against the budget, and the checkpoint is
     * invoked before each attempt so the count is persisted first. After a failure, classification
     * selects a strategy, {@code recovery} prepares the retry, and BACKOFF sleeps 500ms, then 1s.
     * Interruption and cancellation propagate and are never retried.
     */
    public <T> Outcome<T> run(
            int alreadyUsed, IOperation<T> operation, ICheckpoint checkpoint,
            IRecovery recovery, ICancellation cancellation) throws IOException, InterruptedException {
        if (alreadyUsed < 0 || alreadyUsed > MAX_ATTEMPTS) {
            throw new IllegalArgumentException("Invalid persisted attempt count.");
        }
        ImportFailure failure = new ImportFailure(ImportFailure.Code.UNKNOWN, -1, "Attempt budget exhausted.");
        for (int attempt = alreadyUsed + 1; attempt <= MAX_ATTEMPTS; attempt++) {
            cancellation.check();
            checkpoint.beforeAttempt(attempt);
            try {
                return new Outcome<>(operation.run(), attempt, null);
            } catch (InterruptedException exception) {
                throw exception;
            } catch (Exception exception) {
                failure = ImportFailure.classify(exception);
            }
            Strategy strategy = strategy(failure.code());
            if (attempt == MAX_ATTEMPTS || strategy == Strategy.STOP) {
                return new Outcome<>(null, attempt, failure);
            }
            try {
                if (!recovery.apply(strategy, failure)) {
                    return new Outcome<>(null, attempt, failure);
                }
            } catch (InterruptedException exception) {
                throw exception;
            } catch (Exception exception) {
                return new Outcome<>(null, attempt, ImportFailure.classify(exception));
            }
            if (strategy == Strategy.BACKOFF) {
                sleeper.sleep(500L << (attempt - 1));
            }
        }
        return new Outcome<>(null, alreadyUsed, failure);
    }

    /**
     * Maps a failure code to the recovery strategy: no match and auth problems retry with a different search,
     * access denied (HTTP 403, usually an expired or unusable stream link) retries with a new stream link
     * and then a different search, invalid audio retries with a fresh download, transient or locked-file
     * errors back off, and everything else is terminal.
     */
    public static Strategy strategy(ImportFailure.Code code) {
        return switch (code) {
            case NO_MATCH, AUTH_REQUIRED -> Strategy.AUDIO_SEARCH;
            case ACCESS_DENIED -> Strategy.NEW_STREAM_LINK;
            case INVALID_SOURCE -> Strategy.FRESH_DOWNLOAD;
            case TRANSIENT, FILE_LOCKED -> Strategy.BACKOFF;
            default -> Strategy.STOP;
        };
    }
}
