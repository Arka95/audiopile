package com.audiopile.app.data.storage;

import com.audiopile.app.importing.ImportIds;
import com.audiopile.core.importing.ImportMetrics;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;

/** Stores bounded completed-job timings in app-private cache, separate from portable library data. */
public final class ImportMetricReports {
    private static final int MAX_REPORTS = 10;

    private ImportMetricReports() {}

    /** Serialize only the workflow ID, wall time and aggregate stage counters.
     * Parallel and nested durations are totals, not a breakdown that can be summed into wall time.
     */
    public static String render(ImportMetrics.Snapshot snapshot) throws IOException {
        try {
            JSONObject stages = new JSONObject();
            for (var entry : snapshot.stages().entrySet()) {
                ImportMetrics.Stage stage = entry.getValue();
                stages.put(entry.getKey(), new JSONObject().put("calls", stage.calls())
                        .put("failures", stage.failures()).put("total_ms", stage.totalMillis()));
            }
            return new JSONObject().put("run_id", snapshot.runId()).put("wall_ms", snapshot.wallMillis())
                    .put("stages", stages).toString();
        } catch (JSONException failure) {
            throw new IOException("Unable to serialize import timings.", failure);
        }
    }

    /** Publish one complete report and retain at most ten owned reports.
     * Unfinished temporary writes and unrelated files are never removed by retention cleanup.
     */
    public static void save(File directory, ImportMetrics.Snapshot snapshot) throws IOException {
        Files.createDirectories(directory.toPath());
        File report = new File(directory, "import-" + ImportIds.hash(snapshot.runId()) + ".json");
        File pending = File.createTempFile("import-report-", ".part", directory);
        try {
            Files.write(pending.toPath(), render(snapshot).getBytes(StandardCharsets.UTF_8));
            Files.move(pending.toPath(), report.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending.toPath());
        }
        File[] reports = directory.listFiles(file -> file.isFile()
                && file.getName().matches("import-[0-9a-f]{64}\\.json"));
        if (reports == null) return;
        Arrays.sort(reports, Comparator.comparingLong(File::lastModified).reversed().thenComparing(File::getName));
        for (int index = MAX_REPORTS; index < reports.length; index++) Files.deleteIfExists(reports[index].toPath());
    }
}
