package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import java.io.IOException;
/** Per-track, persisted three-attempt policy shared by all download workflow adapters. */
public final class DownloadRetryHandler {
    public static final int MAX_ATTEMPTS = 3;
    public enum Strategy { AUDIO_SEARCH, FRESH_DOWNLOAD, BACKOFF, STOP }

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

    /** Resume the same job budget and checkpoint before each external attempt.
     * Recovery never restarts the budget, and cancellation is never treated as a retry.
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

    public static Strategy strategy(ImportFailure.Code code) {
        return switch (code) {
            case NO_MATCH, AUTH_REQUIRED -> Strategy.AUDIO_SEARCH;
            case INVALID_SOURCE -> Strategy.FRESH_DOWNLOAD;
            case TRANSIENT, FILE_LOCKED -> Strategy.BACKOFF;
            default -> Strategy.STOP;
        };
    }
}
