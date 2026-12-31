package com.audiopile.app.data.storage;

import com.audiopile.core.importing.ImportMetrics;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/** Timing reports round-trip, bound completed history and retain unfinished or unrelated files. */
public class ImportMetricReportsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void reportsRetainFailedStageCountersWithoutExceptionDetails() throws Exception {
        ImportMetrics metrics = new ImportMetrics("job");
        assertThrows(IllegalArgumentException.class, () -> metrics.measure("search", () -> {
            throw new IllegalArgumentException("private query");
        }));
        File directory = temp.newFolder();
        ImportMetricReports.save(directory, metrics.snapshot());
        File[] reports = directory.listFiles();
        assertNotNull(reports);
        assertEquals(1, reports.length);
        String text = new String(Files.readAllBytes(reports[0].toPath()), StandardCharsets.UTF_8);
        JSONObject report = new JSONObject(text);
        assertEquals("job", report.getString("run_id"));
        assertEquals(1, report.getJSONObject("stages").getJSONObject("search").getInt("failures"));
        assertFalse(text.contains("private query"));
    }

    @Test public void retentionLeavesActiveWritesAndUnrelatedFilesUntouched() throws Exception {
        File directory = temp.newFolder();
        File active = new File(directory, "import-report-active.part");
        File unrelated = new File(directory, "other.json");
        Files.write(active.toPath(), "active".getBytes(StandardCharsets.UTF_8));
        Files.write(unrelated.toPath(), "keep".getBytes(StandardCharsets.UTF_8));
        for (int index = 0; index < 12; index++) {
            ImportMetricReports.save(directory, new ImportMetrics("job-" + index).snapshot());
        }
        File[] reports = directory.listFiles(file -> file.getName().matches("import-[0-9a-f]{64}\\.json"));
        assertNotNull(reports);
        assertEquals(10, reports.length);
        assertEquals("active", new String(Files.readAllBytes(active.toPath()), StandardCharsets.UTF_8));
        assertEquals("keep", new String(Files.readAllBytes(unrelated.toPath()), StandardCharsets.UTF_8));
    }
}
