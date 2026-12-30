package com.audiopile.cli;

import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.store.PlaylistStores;
import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Command line host for the Audiopile core.
 *
 * <p>{@code import <playlist-url> --root <folder>} downloads a playlist into the folder's Music,
 * Playlists and data sub-folders. See {@link #USAGE} for the options.
 *
 * <p>Responsible for parsing arguments, wiring the directory-backed host objects into a
 * {@link PlaylistImportJob}, printing progress, mapping failures to exit codes (0 success, 1 failure or
 * failed tracks, 2 bad arguments, 130 cancelled) and turning Ctrl+C into a cancellation.
 */
public final class Main {
    static final String USAGE = """
            Usage: core-cli import <playlist-url> --root <folder> [options]

            Options:
              --backend sqlite|csv   where playlists are recorded (default sqlite)
              --format m4a|webm      preferred audio container (default m4a)
              --bitrate <kbps>       preferred bitrate: 96, 128, 160, 192, 256 or 320 (default 192)
              --parallel <count>     simultaneous downloads (default 3)
              --cover-art            embed cover art in downloaded audio
              --retry-only           only retry tracks that failed earlier
              --verbose              print the full stack trace when an import fails
              --state-dir <folder>   where databases and app state live (default ~/.audiopile-cli)
            """;

    private static final long SHUTDOWN_WAIT_MILLIS = 5_000;

    private Main() {}

    /** Process entry point: runs the command on the real console streams and exits with its code. */
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /**
     * Parses arguments, runs the import and returns the exit code; kept separate from {@code main} so tests
     * can supply their own streams. The interrupt flag is restored after cancellation, and other failures
     * are classified into a short code (with the stack trace only under {@code --verbose}).
     */
    static int run(String[] args, PrintStream out, PrintStream err) {
        Arguments arguments;
        try {
            arguments = Arguments.parse(args);
        } catch (IllegalArgumentException invalid) {
            err.println(invalid.getMessage());
            err.println(USAGE);
            return 2;
        }
        try {
            return runImport(arguments, out);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            err.println("Cancelled.");
            return 130;
        } catch (Exception failure) {
            ImportFailure classified = ImportFailure.classify(failure);
            err.println("Import failed (" + classified.code().value() + "): " + classified.getMessage());
            if (arguments.verbose()) failure.printStackTrace(err);
            return 1;
        }
    }

    /**
     * Builds the host for one library root and runs the import on the calling thread. State is kept in a
     * properties file named from a SHA-256 prefix of the root id so each library has separate state; downloads
     * use a temporary work folder that is always deleted. A shutdown hook is registered for the run so Ctrl+C
     * cancels cleanly, and removed again afterwards. Returns 1 when any track failed.
     */
    private static int runImport(Arguments arguments, PrintStream out) throws Exception {
        Path root = arguments.root();
        Files.createDirectories(arguments.stateDir());
        DirectoryLibraryRoot library = new DirectoryLibraryRoot(root);
        FileStateStore state = new FileStateStore(arguments.stateDir().resolve(
                "state-" + HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest(library.id().getBytes(java.nio.charset.StandardCharsets.UTF_8)), 0, 6) + ".properties"));
        Path work = Files.createTempDirectory("audiopile-import");
        PlaylistImportJob.Host host = new PlaylistImportJob.Host(
                library, new JdbcStoreDatabases(arguments.stateDir()), state,
                PlaylistImportJob.Host.NO_BROWSER, work.toFile());
        PlaylistImportJob.Options options = new PlaylistImportJob.Options(arguments.backend(),
                new AudioSettings(arguments.format(), arguments.bitrate(), arguments.coverArt()),
                arguments.parallel(), arguments.retryOnly());
        AtomicBoolean stopRequested = new AtomicBoolean();
        Thread importer = Thread.currentThread();
        Thread stopOnExit = new Thread(() -> stop(stopRequested, importer), "core-cli-shutdown");
        Runtime.getRuntime().addShutdownHook(stopOnExit);
        try {
            ICancellation cancellation = () -> {
                if (stopRequested.get() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            };
            ImportWorkflow.Report report = new PlaylistImportJob(host, options).run(
                    arguments.url(), cancellation, new ProgressPrinter(out), event -> {});
            out.printf("%n%s: %d tracks, %d downloaded, %d already present, %d failed (%.1f s)%n",
                    report.playlistName(), report.total(), report.downloaded(), report.reused(),
                    report.failed(), report.wallMillis() / 1000.0);
            return report.failed() > 0 ? 1 : 0;
        } finally {
            deleteTree(work.toFile());
            try {
                Runtime.getRuntime().removeShutdownHook(stopOnExit);
            } catch (IllegalStateException alreadyShuttingDown) {
                // The hook is running; it only waits for this thread to finish.
            }
        }
    }

    /** Asks the running import to stop on Ctrl+C and waits briefly so its temp files are removed. The shutdown hook runs this: it sets the stop flag, interrupts the importer thread, then joins it for up to 5 seconds. */
    private static void stop(AtomicBoolean stopRequested, Thread importer) {
        stopRequested.set(true);
        importer.interrupt();
        try {
            importer.join(SHUTDOWN_WAIT_MILLIS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** Deletes a file or folder bottom-up (children first), ignoring failures; used only for the temporary work folder. */
    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    /** Prints a line whenever the workflow moves to a new stage or finishes a track; synchronized because parallel downloads report concurrently. */
    private static final class ProgressPrinter implements IProgressListener {
        private final PrintStream out;
        private String lastStage = "";
        private int lastCompleted = -1;

        ProgressPrinter(PrintStream out) {
            this.out = out;
        }

        /** Prints one line per change of stage or completed count, dropping repeated snapshots. */
        @Override public synchronized void update(ImportProgress progress) {
            if (progress.stage().equals(lastStage) && progress.completed() == lastCompleted) return;
            lastStage = progress.stage();
            lastCompleted = progress.completed();
            out.printf("[%s] %d/%d %s%n", progress.stage(), progress.completed(), progress.total(),
                    progress.title());
        }
    }

    /** The parsed and validated command line; defaults are listed in {@link #USAGE}. */
    record Arguments(String url, Path root, PlaylistStores.Backend backend, AudioFormat format, int bitrate,
                     int parallel, boolean coverArt, boolean retryOnly, boolean verbose,
                     Path stateDir) {
        /**
         * Reads {@code import <url>} followed by options in any order. Fails with
         * {@link IllegalArgumentException} (printed with the usage text) for an unknown option, a missing
         * value or {@code --root}, a non-numeric number or a bitrate not in {@link AudioSettings#BITRATES}.
         */
        static Arguments parse(String[] args) {
            if (args.length < 2 || !args[0].equals("import")) {
                throw new IllegalArgumentException("Expected: import <playlist-url> --root <folder>");
            }
            String url = args[1];
            Path root = null;
            Path stateDir = Paths.get(System.getProperty("user.home"), ".audiopile-cli");
            PlaylistStores.Backend backend = PlaylistStores.Backend.SQLITE;
            AudioFormat format = AudioFormat.M4A;
            int bitrate = AudioSettings.DEFAULT_BITRATE;
            int parallel = 3;
            boolean coverArt = false;
            boolean retryOnly = false;
            boolean verbose = false;
            for (int index = 2; index < args.length; index++) {
                switch (args[index]) {
                    case "--root" -> root = Paths.get(value(args, ++index));
                    case "--state-dir" -> stateDir = Paths.get(value(args, ++index));
                    case "--backend" -> backend = PlaylistStores.Backend.parse(value(args, ++index));
                    case "--format" -> format = AudioFormat.restore(value(args, ++index).toLowerCase(Locale.ROOT));
                    case "--bitrate" -> bitrate = number(value(args, ++index));
                    case "--parallel" -> parallel = number(value(args, ++index));
                    case "--cover-art" -> coverArt = true;
                    case "--retry-only" -> retryOnly = true;
                    case "--verbose" -> verbose = true;
                    default -> throw new IllegalArgumentException("Unknown option: " + args[index]);
                }
            }
            if (root == null) throw new IllegalArgumentException("--root is required.");
            if (!AudioSettings.BITRATES.contains(bitrate)) {
                throw new IllegalArgumentException("--bitrate must be one of " + AudioSettings.BITRATES);
            }
            return new Arguments(url, root, backend, format, bitrate, parallel, coverArt, retryOnly, verbose,
                    stateDir);
        }

        /** Returns the argument at {@code index} (the one after an option name), or fails naming the option that lacks a value. */
        private static String value(String[] args, int index) {
            if (index >= args.length) throw new IllegalArgumentException("Missing value for " + args[index - 1]);
            return args[index];
        }

        /** Parses a whole number, converting the parse failure into the argument error shown to the user. */
        private static int number(String text) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("Not a number: " + text);
            }
        }
    }
}
