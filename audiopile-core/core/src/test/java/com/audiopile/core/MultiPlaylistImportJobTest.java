package com.audiopile.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.IStoreDatabases;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** The multi-playlist scenarios with both developer switches off: staging is in memory and no database exists. */
public class MultiPlaylistImportJobTest extends MultiPlaylistJobScenarios {
    private final AtomicInteger opened = new AtomicInteger();

    @Override protected IStoreDatabases databases() {
        return name -> {
            opened.incrementAndGet();
            throw new AssertionError("No database may be opened with the developer switches off: " + name);
        };
    }

    @Override protected DeveloperOptions developer() { return DeveloperOptions.OFF; }

    @Test public void noDatabaseIsOpenedWhenBothDeveloperSwitchesAreOff() throws Exception {
        provide(ONE, "One", A);

        run(ONE);

        assertEquals(0, opened.get());
    }

    @Test public void aCallerOwnedMetricsObjectReceivesTheTimingsAndNamesTheJob() throws Exception {
        provide(ONE, "One", A);
        ImportMetrics metrics = new ImportMetrics("caller-run");

        MultiPlaylistImportJob.Report report = job(databases(), developer(), Clock.systemUTC(), STALE_AFTER)
                .run(List.of(ONE), () -> {}, progress -> {}, metrics);

        assertEquals("caller-run", report.jobId());
        assertTrue(metrics.snapshot().stages().containsKey("process_playlists"));
        assertTrue(metrics.snapshot().stages().containsKey("download_audio"));
    }
}
