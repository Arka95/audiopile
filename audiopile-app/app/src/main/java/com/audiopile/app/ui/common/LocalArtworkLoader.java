package com.audiopile.app.ui.common;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import androidx.lifecycle.LifecycleOwner;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.jobs.ImportJobs;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Shares bounded, single-flight embedded thumbnails across local song screens. */
public final class LocalArtworkLoader {
    private record Key(String root, String path, int pixels, long revision) {}
    private record Cover(Bitmap bitmap) {}
    private static final int MEMORY_KIB = 8 * 1024;
    private static final int MAX_EMBEDDED_BYTES = 4 * 1024 * 1024;
    private final Context context;
    private final PlaylistRepository repository;
    private final LibraryPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 0,
            TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(32));
    private final Map<Key, Request> pending = new HashMap<>();
    private final LruCache<Key, Cover> cache = new LruCache<>(MEMORY_KIB) {
        @Override protected int sizeOf(Key key, Cover cover) {
            return cover.bitmap == null ? 1 : Math.max(1, (cover.bitmap.getAllocationByteCount() + 1023) / 1024);
        }
    };
    private long revision;
    private long workFingerprint = Long.MIN_VALUE;

    private static final class Request {
        final ArrayList<WeakReference<ImageView>> targets = new ArrayList<>();
        Future<?> future;
    }

    public LocalArtworkLoader(Context context, PlaylistRepository repository, LibraryPreferences preferences) {
        this.context = context.getApplicationContext();
        this.repository = repository;
        this.preferences = preferences;
    }

    /** Bind only visible local rows, resetting recycled artwork before asynchronous lookup.
     * Concurrent requests for the same library/path share one decode, including cached misses.
     */
    public void load(ImageView view, String path) {
        var root = preferences.getLibraryRoot();
        int pixels = Math.max(1, Math.round(48 * view.getResources().getDisplayMetrics().density));
        Key key = root == null ? null : new Key(root.toString(), path, pixels, revision);
        if (key != null && key.equals(view.getTag())) return;
        cancel(view);
        view.setImageResource(R.mipmap.ic_launcher);
        if (key == null) return;
        view.setTag(key);
        Cover hit = cache.get(key);
        if (hit != null) {
            show(view, hit.bitmap);
            return;
        }
        Request request = pending.get(key);
        if (request != null) {
            request.targets.add(new WeakReference<>(view));
            return;
        }
        request = new Request();
        request.targets.add(new WeakReference<>(view));
        pending.put(key, request);
        Request owned = request;
        try {
            request.future = executor.submit(() -> {
                Bitmap bitmap = null;
                try {
                    if (key.root.equals(String.valueOf(preferences.getLibraryRoot()))) bitmap = decode(key);
                } catch (IOException | RuntimeException ignored) {
                    // Unsupported, absent or inaccessible artwork keeps the application icon.
                }
                Bitmap result = bitmap;
                main.post(() -> complete(key, owned, result));
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            pending.remove(key);
            view.setTag(null);
        }
    }

    /** Stop obsolete queued work when a holder detaches or is rebound.
     * A shared decode remains alive while another visible row still needs it.
     */
    public void cancel(ImageView view) {
        Object tag = view.getTag();
        view.setTag(null);
        if (!(tag instanceof Key key)) return;
        Request request = pending.get(key);
        if (request == null) return;
        request.targets.removeIf(target -> target.get() == null || target.get() == view);
        if (!request.targets.isEmpty()) return;
        pending.remove(key);
        if (request.future != null) {
            request.future.cancel(true);
            if (request.future instanceof Runnable queued) executor.remove(queued);
        }
    }

    private Bitmap decode(Key key) throws IOException {
        var location = repository.resolveAudio(key.path);
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        byte[] bytes;
        try {
            reader.setDataSource(context, location.audioUri());
            bytes = reader.getEmbeddedPicture();
        } finally {
            reader.release();
        }
        if (Thread.currentThread().isInterrupted() || bytes == null || bytes.length > MAX_EMBEDDED_BYTES) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > key.pixels * 2) {
            options.inSampleSize *= 2;
        }
        options.inJustDecodeBounds = false;
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        return decoded == null ? null : ThumbnailUtils.extractThumbnail(decoded, key.pixels, key.pixels,
                ThumbnailUtils.OPTIONS_RECYCLE_INPUT);
    }

    private void complete(Key key, Request request, Bitmap bitmap) {
        if (pending.get(key) != request) return;
        pending.remove(key);
        if (key.revision != revision || !key.root.equals(String.valueOf(preferences.getLibraryRoot()))) return;
        cache.put(key, new Cover(bitmap));
        for (WeakReference<ImageView> target : request.targets) {
            ImageView view = target.get();
            if (view != null && key.equals(view.getTag())) show(view, bitmap);
        }
    }

    private static void show(ImageView view, Bitmap bitmap) {
        if (bitmap == null) view.setImageResource(R.mipmap.ic_launcher);
        else view.setImageBitmap(bitmap);
    }

    /** Invalidate covers after local deletion or import state changes.
     * Cache eviction never recycles bitmaps that may still be displayed by another row.
     */
    public void invalidate() {
        ++revision;
        cache.evictAll();
        for (Request request : pending.values()) if (request.future != null) request.future.cancel(true);
        pending.clear();
        executor.purge();
    }

    public void observe(LifecycleOwner owner, RecyclerView.Adapter<?> adapter) {
        WorkManager.getInstance(context).getWorkInfosByTagLiveData(ImportJobs.TAG).observe(owner, work -> {
            long fingerprint = 0;
            for (WorkInfo job : work) fingerprint += 31L * job.getId().hashCode() + job.getState().ordinal();
            if (workFingerprint != fingerprint) {
                workFingerprint = fingerprint;
                invalidate();
                adapter.notifyDataSetChanged();
            }
        });
    }

    public void trimMemory() { cache.evictAll(); }
}
