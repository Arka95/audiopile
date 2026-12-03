package com.audiopile.app.ui.settings;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.catalog.DriveCatalogRefresh;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.ui.common.UiState;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;

/** Owns asynchronous catalog migrations independently of the home and playlist screens. */
public final class SettingsViewModel extends AndroidViewModel {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<UiState<Boolean>> settings = new MutableLiveData<>(UiState.idle());
    private final MutableLiveData<com.audiopile.app.ui.common.Event<UiState<DriveCatalogRefresh.Outcome>>>
            driveRefresh = new MutableLiveData<>();
    private volatile boolean changingSettings;

    public SettingsViewModel(@NonNull Application application) { super(application); }

    public LiveData<UiState<Boolean>> getSettings() { return settings; }
    public LiveData<com.audiopile.app.ui.common.Event<UiState<DriveCatalogRefresh.Outcome>>> getDriveRefresh() {
        return driveRefresh;
    }
    public boolean isChangingSettings() { return changingSettings; }

    /** Refresh the phone catalog from a newly selected USB-C root off the UI thread.
     * Non-USB roots resolve immediately as NOT_APPLICABLE and leave the catalog untouched.
     */
    public void refreshDriveCatalog() {
        executor.execute(() -> {
            UiState<DriveCatalogRefresh.Outcome> result;
            try {
                result = UiState.success(((AudiopileApplication) getApplication()).refreshDriveCatalog());
            } catch (Exception exception) {
                result = UiState.error(null, exception.getMessage());
            }
            driveRefresh.postValue(new com.audiopile.app.ui.common.Event<>(result));
        });
    }

    /** Migrate the selected catalog while holding the same configuration lock as import workers.
     * Persist the new backend only after successful migration and retain the prior backend on failure.
     */
    public void changeBackend(CatalogStores.Backend backend) {
        if (changingSettings) return;
        changingSettings = true;
        settings.setValue(UiState.loading(null));
        executor.execute(() -> {
            AudiopileApplication app = getApplication();
            ReentrantLock lock = app.getLibraryConfigurationLock();
            boolean acquired = lock.tryLock();
            UiState<Boolean> result;
            try {
                if (!acquired) throw new java.io.IOException("Downloads are active.");
                LibraryPreferences preferences = new LibraryPreferences(app);
                if (preferences.getLibraryRoot() != null) {
                    CatalogStores.migrate(app, preferences.getLibraryRoot(), preferences.getBackend(), backend);
                }
                preferences.setBackend(backend);
                result = UiState.success(true);
            } catch (Exception exception) {
                result = UiState.error(null, "migration_failed");
            } finally {
                if (acquired) lock.unlock();
                changingSettings = false;
            }
            settings.postValue(result);
        });
    }

    @Override protected void onCleared() {
        executor.shutdown();
    }
}
