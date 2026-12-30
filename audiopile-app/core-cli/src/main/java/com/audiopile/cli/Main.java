package com.audiopile.cli;

import com.audiopile.core.DeveloperOptions;
import com.audiopile.core.MultiPlaylistImportJob;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.importing.MultiPlaylistWorkflow;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.stats.JobStatus;
import com.audiopile.core.store.PlaylistStores;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Command line host for the Audiopile core.
 *
 * <p>{@code import <playlist-url> --root <folder>} downloads a playlist into the folder's Music,
 * Playlists and data sub-folders; {@code import-many <playlist-url>... --root <folder>} imports several
 * playlists as one job. See {@link #USAGE} for the options.
 *
 * <p>Responsible for parsing arguments, wiring the directory-backed host objects into a
 * {@link PlaylistImportJob} or {@link MultiPlaylistImportJob}, printing progress, mapping failures to exit
 * codes (0 success, 1 failure or failed tracks, 2 bad arguments, 130 cancelled) and turning Ctrl+C into a
 * cancellation.
 */
public final class Main {
    static final String USAGE = """
            Usage: core-cli import <playlist-url> --root <folder> [options]
                   core-cli import-many <playlist-url>... [--file <links.txt>] --root <folder> [options]

            Options:
              --backend sqlite|csv   where playlists are recorded (default sqlite)
              --format m4a|webm      preferred audio container (default m4a)
              --bitrate <kbps>       preferred bitrate: 96, 128, 160, 192, 256 or 320 (default 192)
              --parallel <count>     simultaneous downloads (default 3)
              --cover-art            embed cover art in downloaded audio
              --retry-only           only retry tracks that failed earlier (import only)
              --verbose              print the full stack trace when an import fails
              --state-dir <folder>   where databases and app state live (default ~/.audiopile-cli)

            Options for import-many:
              --file <links.txt>     read playlist links from a text file, one per line ('#' starts a comment)
              --database-staging     keep the parsed playlists in the import-staging database instead of memory
              --record-performance   record job and download timings in the performance-stats database
                                     (kept for 7 days)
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
            return arguments.many() ? runImportMany(arguments, out) : runImport(arguments, out);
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

    /** The work of one command once the host is built: runs on the calling thread and returns the exit code. */
    @FunctionalInterface
    private interface ICommand {
        int run(PlaylistImportJob.Host host, PlaylistImportJob.Options options, ICancellation cancellation)
                throws Exception;
    }

    /** Runs a single-playlist import and prints its one-line summary; returns 1 when any track failed. */
    private static int runImport(Arguments arguments, PrintStream out) throws Exception {
        return runWithHost(arguments, (host, options, cancellation) -> {
            ImportWorkflow.Report report = new PlaylistImportJob(host, options).run(
                    arguments.url(), cancellation, new ProgressPrinter(out), event -> {});
            out.printf("%n%s: %d tracks, %d downloaded, %d already present, %d failed (%.1f s)%n",
                    report.playlistName(), report.total(), report.downloaded(), report.reused(),
                    report.failed(), report.wallMillis() / 1000.0);
            return report.failed() > 0 ? 1 : 0;
        });
    }

    /**
     * Runs a multi-playlist job over the links from the command line and the optional links file, with the
     * developer switches from the options, and prints its report. Returns 1 when any playlist or track failed.
     */
    private static int runImportMany(Arguments arguments, PrintStream out) throws Exception {
        List<String> urls = new ArrayList<>(arguments.urls());
        if (arguments.linksFile() != null) urls.addAll(readLinks(arguments.linksFile()));
        if (urls.isEmpty()) throw new IllegalArgumentException("The links file contains no playlist links.");
        DeveloperOptions developer = new DeveloperOptions(arguments.databaseStaging(), arguments.recordPerformance());
        return runWithHost(arguments, (host, options, cancellation) -> {
            MultiPlaylistImportJob.Report report = new MultiPlaylistImportJob(host, options, developer).run(
                    urls, cancellation, new ProgressPrinter(out), event -> {});
            printReport(report, out);
            return report.status() == JobStatus.COMPLETED ? 0 : 1;
        });
    }

    /** Reads playlist links from a text file: one per line, trimmed, ignoring blank lines and lines starting with {@code #}. */
    static List<String> readLinks(Path file) throws IOException {
        List<String> links = new ArrayList<>();
        for (String line : Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
            String link = line.strip();
            if (!link.isEmpty() && !link.startsWith("#")) links.add(link);
        }
        return links;
    }

    /** Prints the job status, one line per playlist (with its failure code when it failed) and the totals. */
    static void printReport(MultiPlaylistImportJob.Report report, PrintStream out) {
        out.printf("%nJob %s: %s%n", report.jobId(), report.status());
        for (MultiPlaylistWorkflow.PlaylistOutcome playlist : report.playlists()) {
            String name = playlist.name().isEmpty() ? playlist.url() : playlist.name();
            if (playlist.failed()) {
                out.printf("  %s: FAILED (%s)%n", name, playlist.failureCode());
            } else {
                out.printf("  %s: %d tracks%s%n", name, playlist.tracks(),
                        playlist.tracksFailed() ? ", some tracks failed" : "");
            }
        }
        out.printf("%d playlists (%d failed), %d distinct tracks, %d occurrences: %d downloaded, %d already present, "
                        + "%d failed (%.1f s, parsing %.1f s, downloading %.1f s)%n",
                report.playlists().size(), report.playlistsFailed(), report.tracksTotal(), report.occurrences(),
                report.downloaded(), report.reused(), report.failed(), report.totalMillis() / 1000.0,
                report.parseMillisTotal() / 1000.0, report.downloadMillis() / 1000.0);
    }

    /**
     * Builds the host for one library root and runs the command on the calling thread. State is kept in a
     * properties file named from a SHA-256 prefix of the root id so each library has separate state; downloads
     * use a temporary work folder that is always deleted. A shutdown hook is registered for the run so Ctrl+C
     * cancels cleanly, and removed again afterwards.
     */
    private static int runWithHost(Arguments arguments, ICommand command) throws Exception {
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
            return command.run(host, options, cancellation);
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

    /**
     * The parsed and validated command line; defaults are listed in {@link #USAGE}. {@code command} is
     * {@code import} (one link in {@code urls}) or {@code import-many} (links in {@code urls} and/or the lines of
     * {@code linksFile}, which is read when the command runs).
     */
    record Arguments(String command, List<String> urls, Path linksFile, Path root, PlaylistStores.Backend backend,
                     AudioFormat format, int bitrate, int parallel, boolean coverArt, boolean retryOnly,
                     boolean verbose, Path stateDir, boolean databaseStaging, boolean recordPerformance) {
        /** Whether this is the multi-playlist command. */
        boolean many() { return command.equals("import-many"); }

        /** The playlist link of the single {@code import} command. */
        String url() { return urls.get(0); }

        /**
         * Reads {@code import <url>} or {@code import-many <url>...} followed by options in any order. Links of
         * {@code import-many} are the leading arguments that do not start with {@code --}. Fails with
         * {@link IllegalArgumentException} (printed with the usage text) for an unknown option, an option that
         * does not belong to the command, a missing value or {@code --root}, no playlist link at all, a
         * non-numeric number or a bitrate not in {@link AudioSettings#BITRATES}.
         */
        static Arguments parse(String[] args) {
            if (args.length < 2 || !(args[0].equals("import") || args[0].equals("import-many"))) {
                throw new IllegalArgumentException(
                        "Expected: import <playlist-url> --root <folder> or import-many <playlist-url>... --root <folder>");
            }
            String command = args[0];
            boolean many = command.equals("import-many");
            List<String> urls = new ArrayList<>();
            int index = 1;
            if (many) {
                while (index < args.length && !args[index].startsWith("--")) urls.add(args[index++]);
            } else {
                urls.add(args[index++]);
            }
            Path root = null;
            Path linksFile = null;
            Path stateDir = Paths.get(System.getProperty("user.home"), ".audiopile-cli");
            PlaylistStores.Backend backend = PlaylistStores.Backend.SQLITE;
            AudioFormat format = AudioFormat.M4A;
            int bitrate = AudioSettings.DEFAULT_BITRATE;
            int parallel = 3;
            boolean coverArt = false;
            boolean retryOnly = false;
            boolean verbose = false;
            boolean databaseStaging = false;
            boolean recordPerformance = false;
            for (; index < args.length; index++) {
                switch (args[index]) {
                    case "--root" -> root = Paths.get(value(args, ++index));
                    case "--state-dir" -> stateDir = Paths.get(value(args, ++index));
                    case "--backend" -> backend = PlaylistStores.Backend.parse(value(args, ++index));
                    case "--format" -> format = AudioFormat.restore(value(args, ++index).toLowerCase(Locale.ROOT));
                    case "--bitrate" -> bitrate = number(value(args, ++index));
                    case "--parallel" -> parallel = number(value(args, ++index));
                    case "--cover-art" -> coverArt = true;
                    case "--retry-only" -> retryOnly = onlyFor(!many, args[index], "import");
                    case "--verbose" -> verbose = true;
                    case "--file" -> linksFile = Paths.get(onlyFor(many, args[index], "import-many", value(args, ++index)));
                    case "--database-staging" -> databaseStaging = onlyFor(many, args[index], "import-many");
                    case "--record-performance" -> recordPerformance = onlyFor(many, args[index], "import-many");
                    default -> throw new IllegalArgumentException("Unknown option: " + args[index]);
                }
            }
            if (root == null) throw new IllegalArgumentException("--root is required.");
            if (many && urls.isEmpty() && linksFile == null) {
                throw new IllegalArgumentException("import-many needs at least one playlist link or --file.");
            }
            if (!AudioSettings.BITRATES.contains(bitrate)) {
                throw new IllegalArgumentException("--bitrate must be one of " + AudioSettings.BITRATES);
            }
            return new Arguments(command, urls, linksFile, root, backend, format, bitrate, parallel, coverArt,
                    retryOnly, verbose, stateDir, databaseStaging, recordPerformance);
        }

        /** Returns true when {@code allowed}, otherwise fails saying that {@code option} only belongs to {@code command}. */
        private static boolean onlyFor(boolean allowed, String option, String command) {
            return Boolean.parseBoolean(onlyFor(allowed, option, command, "true"));
        }

        /** Returns {@code value} when {@code allowed}, otherwise fails saying that {@code option} only belongs to {@code command}. */
        private static String onlyFor(boolean allowed, String option, String command, String value) {
            if (!allowed) throw new IllegalArgumentException(option + " is only valid for " + command + ".");
            return value;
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
