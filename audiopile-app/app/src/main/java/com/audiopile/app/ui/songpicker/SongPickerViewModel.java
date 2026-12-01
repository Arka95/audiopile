package com.audiopile.app.ui.songpicker;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.ui.common.UiState;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SongPickerViewModel extends AndroidViewModel {
    private final PlaylistRepository repository;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<UiState<List<LibraryTrack>>> tracks =
            new MutableLiveData<>(UiState.idle());

    public SongPickerViewModel(@NonNull Application application) {
        super(application);
        repository = ((AudiopileApplication) application).getPlaylistRepository();
    }

    public LiveData<UiState<List<LibraryTrack>>> getTracks() {
        return tracks;
    }

    public void load() {
        tracks.setValue(UiState.loading(null));
        executor.execute(() -> {
            try {
                tracks.postValue(UiState.success(repository.loadLibraryTracks()));
            } catch (StorageException exception) {
                tracks.postValue(UiState.error(null, exception.getMessage()));
            }
        });
    }

    @Override
    protected void onCleared() {
        executor.shutdownNow();
    }
}
