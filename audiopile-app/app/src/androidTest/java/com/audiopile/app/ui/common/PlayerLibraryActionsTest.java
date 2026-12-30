package com.audiopile.app.ui.common;

import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModelStore;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Player file actions must reject stale libraries before reading or editing user files. */
@RunWith(AndroidJUnit4.class)
public class PlayerLibraryActionsTest {
    @Test public void playlistSelectionAndAdditionRejectAnOldLibrary() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var application = (AudiopileApplication) instrumentation.getTargetContext().getApplicationContext();
        var store = new ViewModelStore();
        var choices = new AtomicReference<UiState<AddToPlaylistViewModel.Selection>>();
        var message = new AtomicReference<String>();
        var selected = new CountDownLatch(1);
        var added = new CountDownLatch(1);
        var model = new AddToPlaylistViewModel(application);
        try {
            instrumentation.runOnMainSync(() -> {
                store.put("model", model);
                model.choices().observeForever(event -> { choices.set(event.consume()); selected.countDown(); });
                model.messages().observeForever(event -> { message.set(event.consume()); added.countDown(); });
                model.choose("stale-root", "../Music/must-not-be-resolved.m4a");
            });
            assertTrue(selected.await(5, TimeUnit.SECONDS));
            assertEquals(UiState.Status.ERROR, choices.get().getStatus());
            assertEquals(application.getString(R.string.playback_library_changed), choices.get().getMessage());
            var target = new PlaylistSummary("Unopened playlist", "unopened.m3u", "unavailable", 0, 0);
            instrumentation.runOnMainSync(() -> model.add(new AddToPlaylistViewModel.Selection(
                    "stale-root", "../Music/must-not-be-resolved.m4a", List.of(target)), target));
            assertTrue(added.await(5, TimeUnit.SECONDS));
            assertEquals(application.getString(R.string.playback_library_changed), message.get());
        } finally {
            instrumentation.runOnMainSync(store::clear);
        }
    }

    @Test public void sharingAndExternalPlaybackRejectAnOldLibraryBeforeResolvingFiles() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var application = (AudiopileApplication) instrumentation.getTargetContext().getApplicationContext();
        for (var action : List.of(LocalAudioMenu.Action.SHARE, LocalAudioMenu.Action.OPEN_PLAYER)) {
            var store = new ViewModelStore();
            var result = new AtomicReference<UiState<LibraryTracksViewModel.FileActionResult>>();
            var completed = new CountDownLatch(1);
            var model = new LibraryTracksViewModel(application, new SavedStateHandle());
            try {
                instrumentation.runOnMainSync(() -> {
                    store.put("model", model);
                    model.getFileActions().observeForever(event -> {
                        result.set(event.consume());
                        completed.countDown();
                    });
                    model.performFileAction("../Music/must-not-be-resolved.m4a", action, "stale-root");
                });
                assertTrue(completed.await(5, TimeUnit.SECONDS));
                assertEquals(UiState.Status.ERROR, result.get().getStatus());
                assertNull(result.get().getData());
                assertEquals(application.getString(R.string.playback_library_changed), result.get().getMessage());
            } finally {
                instrumentation.runOnMainSync(store::clear);
            }
        }
    }
}
