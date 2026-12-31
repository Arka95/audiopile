package com.audiopile.app.ui.common;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.widget.ImageView;

import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.MutableLiveData;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.jobs.ImportJobs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Shares bounded, single-flight embedded thumbnails across local track screens. */
public final class LocalCoverArtLoader {
    private record Key(String root, String path, int pixels, long revision, String fileVersion) {}
    private record Cover(Bitmap bitmap, long retryAfter) {}
    private static final int MEMORY_KIB = 8 * 1024;
    private static final long DISK_BYTES = 32L * 1024 * 1024;
    private static final int DISK_FILES = 512;
    private static final int MAX_EMBEDDED_BYTES = 4 * 1024 * 1024;
    private static final long TRANSIENT_RETRY_MILLIS = 30_000;
    private static final long UNKNOWN_GENERATION = -1;
    private final Context context;
    private final PlaylistRepository repository;
    private final LibraryPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Rows cancel their request when they leave the screen, so the queue only ever holds visible covers.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 0,
            TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
    private final Map<Key, Request> pending = new HashMap<>();
    private final LruCache<Key, Cover> cache = new LruCache<>(MEMORY_KIB) {
        @Override protected int sizeOf(Key key, Cover coverArt) {
            return coverArt.bitmap == null ? 1 : Math.max(1, (coverArt.bitmap.getAllocationByteCount() + 1023) / 1024);
        }
    };
    private long revision;
    private final MutableLiveData<Long> revisions = new MutableLiveData<>(0L);
    private final AtomicLong libraryGeneration = new AtomicLong(UNKNOWN_GENERATION);
    private Long finishedJobs;

    private static final class Request {
        final ArrayList<WeakReference<ImageView>> targets = new ArrayList<>();
        Future<?> future;
    }

    public LocalCoverArtLoader(Context context, PlaylistRepository repository, LibraryPreferences preferences) {
        this.context = context.getApplicationContext();
        this.repository = repository;
        this.preferences = preferences;
        this.diskDirectory = new File(this.context.getCacheDir(), "song-artwork-v2");
        // v1 could hold "no cover art" markers written by cancelled decodes; drop it once in the background.
        File legacy = new File(this.context.getCacheDir(), "song-artwork");
        if (legacy.exists()) executor.execute(() -> deleteTree(legacy));
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private final File diskDirectory;

    /** Bind only visible local rows, resetting recycled cover art before asynchronous lookup.
     * Concurrent requests for the same library/path share one decode, including cached misses.
     */
    public void load(ImageView view, String path) {
        load(view, path, "");
    }

    public void load(ImageView view, String path, String fileVersion) {
        load(view, path, fileVersion, 48);
    }

    public void loadLarge(ImageView view, String path) {
        load(view, path, "", 256);
    }

    private void load(ImageView view, String path, String fileVersion, int sizeDp) {
        var root = preferences.getLibraryRoot();
        int pixels = Math.max(1, Math.min(768, Math.round(sizeDp * view.getResources().getDisplayMetrics().density)));
        Key key = root == null || path == null || path.isBlank()
                ? null : new Key(root.toString(), path, pixels, revision, fileVersion);
        if (key != null && key.equals(view.getTag())) {
            if (pending.containsKey(key)) return;
            Cover previous = cache.get(key);
            if (previous != null && (previous.retryAfter == 0
                    || SystemClock.uptimeMillis() < previous.retryAfter)) return;
            if (previous != null) cache.remove(key);
            view.setTag(null);
        }
        cancel(view);
        view.setImageResource(R.drawable.ic_album_placeholder);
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
        request.future = executor.submit(() -> readCover(key, owned));
    }

    /** Reads one cover on a loader thread and posts the outcome: a cover or "no cover" to keep, a failure to retry later,
     * or nothing to keep when the request was cancelled or the library folder changed.
     */
    private void readCover(Key key, Request request) {
        Bitmap bitmap = null;
        boolean definitive = false;
        boolean transientFailure = false;
        try {
            if (key.root.equals(String.valueOf(preferences.getLibraryRoot()))) {
                bitmap = cachedOrDecoded(key);
                definitive = true;
            }
        } catch (java.io.InterruptedIOException cancelled) {
            // A cancelled decode must not create a negative cache entry.
        } catch (IOException | StorageException | SecurityException unavailable) {
            transientFailure = true;
        } catch (RuntimeException invalidMedia) {
            definitive = true;
        }
        boolean stopped = Thread.currentThread().isInterrupted();
        Bitmap result = bitmap;
        boolean cacheable = definitive && !stopped;
        boolean retryable = transientFailure && !stopped;
        main.post(() -> complete(key, request, result, cacheable, retryable));
    }

    /** Returns the thumbnail saved on disk for this version of the song, or decodes it from the audio and saves it. */
    private Bitmap cachedOrDecoded(Key key) throws IOException, StorageException {
        String name = diskKey(key, version(key));
        File disk = new File(diskDirectory, name + ".jpg");
        File missing = new File(diskDirectory, name + ".missing");
        if (disk.exists()) {
            Bitmap saved = BitmapFactory.decodeFile(disk.getPath());
            if (saved != null) {
                disk.setLastModified(System.currentTimeMillis());
                return saved;
            }
            if (!disk.delete()) return null;
        }
        if (missing.exists()) return null;
        Bitmap decoded = decode(key);
        cacheOnDisk(decoded == null ? missing : disk, decoded);
        return decoded;
    }

    /** Names the song's current state: the version the row supplied, else the indexed one, else the index generation.
     * The generation is remembered on the first lookup so a later change is noticed.
     */
    private String version(Key key) throws StorageException {
        if (libraryGeneration.get() == UNKNOWN_GENERATION) {
            libraryGeneration.compareAndSet(UNKNOWN_GENERATION, repository.getLibraryIndexGeneration());
        }
        if (!key.fileVersion.isBlank()) return key.fileVersion;
        String indexed = repository.getCoverArtVersion(key.root, key.path);
        return indexed.isBlank() ? Long.toString(libraryGeneration.get()) : indexed;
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

    private Bitmap decode(Key key) throws IOException, StorageException {
        var location = repository.resolveAudio(key.path);
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        byte[] bytes;
        try {
            reader.setDataSource(context, location.audioUri());
            bytes = reader.getEmbeddedPicture();
        } finally {
            reader.release();
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("Artwork decode was cancelled.");
        }
        if (bytes == null || bytes.length > MAX_EMBEDDED_BYTES) return null;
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
        return decoded == null ? null : fitThumbnail(decoded, key.pixels);
    }

    /** Bound thumbnail dimensions while preserving the complete embedded image.
     * Only the replaced decoded bitmap is recycled; smaller images are left intact.
     */
    static Bitmap fitThumbnail(Bitmap decoded, int pixels) {
        float scale = Math.min(1f, (float) pixels / Math.max(decoded.getWidth(), decoded.getHeight()));
        if (scale == 1f) return decoded;
        Bitmap thumbnail = Bitmap.createScaledBitmap(decoded,
                Math.max(1, Math.round(decoded.getWidth() * scale)),
                Math.max(1, Math.round(decoded.getHeight() * scale)), true);
        if (thumbnail != decoded) decoded.recycle();
        return thumbnail;
    }

    /** Drop covers held in memory when the library index changed since covers were last looked up. */
    public void updateLibraryGeneration(long generation) {
        long previous = libraryGeneration.getAndSet(generation);
        if (previous != generation && previous != UNKNOWN_GENERATION) invalidate();
    }

    /** Derives the cache file name of one cover from the library, song path, size and song version. */
    private static String diskKey(Key key, String version) {
        String identity = "fit-v1\n" + key.root + "\n" + key.path + "\n" + key.pixels + "\n" + version;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable.", impossible);
        }
    }

    /** Saves a thumbnail, or an empty "no cover" marker for null, through a temporary file; failures only cost a later decode. */
    private void cacheOnDisk(File target, Bitmap bitmap) {
        if (!diskDirectory.exists() && !diskDirectory.mkdirs()) return;
        File temporary = new File(diskDirectory, target.getName() + ".tmp");
        try {
            if (bitmap == null) {
                if (!temporary.createNewFile() && !temporary.exists()) return;
            } else {
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 86, output)) {
                        temporary.delete();
                        return;
                    }
                }
            }
            if (!temporary.renameTo(target)) {
                temporary.delete();
                return;
            }
            trimDiskCache();
        } catch (IOException ignored) {
            temporary.delete();
        }
    }

    private void trimDiskCache() {
        File[] files = diskDirectory.listFiles();
        if (files == null) return;
        long bytes = 0;
        for (File file : files) bytes += file.length();
        if (bytes <= DISK_BYTES && files.length <= DISK_FILES) return;
        Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            if (bytes <= DISK_BYTES && files.length <= DISK_FILES) break;
            long fileBytes = file.length();
            if (file.delete()) {
                bytes -= fileBytes;
                files = Arrays.stream(files).filter(candidate -> !candidate.equals(file)).toArray(File[]::new);
            }
        }
    }

    private void complete(Key key, Request request, Bitmap bitmap, boolean cacheable, boolean retryable) {
        if (pending.get(key) != request) return;
        pending.remove(key);
        if (key.revision != revision || !key.root.equals(String.valueOf(preferences.getLibraryRoot()))) return;
        if (cacheable) cache.put(key, new Cover(bitmap, 0));
        else if (retryable) cache.put(key, new Cover(bitmap,
                SystemClock.uptimeMillis() + TRANSIENT_RETRY_MILLIS));
        for (WeakReference<ImageView> target : request.targets) {
            ImageView view = target.get();
            if (view != null && key.equals(view.getTag())) {
                show(view, bitmap);
                if (!cacheable && !retryable) view.setTag(null);
            }
        }
    }

    private static void show(ImageView view, Bitmap bitmap) {
        if (bitmap == null) view.setImageResource(R.drawable.ic_album_placeholder);
        else view.setImageBitmap(bitmap);
    }

    /** Forget covers held in memory after a deletion, a finished job or an index change, and redraw the observing lists.
     * Runs on the main thread. Cache eviction never recycles bitmaps that may still be displayed by another row.
     */
    public void invalidate() {
        ++revision;
        cache.evictAll();
        for (Request request : pending.values()) if (request.future != null) request.future.cancel(true);
        pending.clear();
        executor.purge();
        revisions.setValue(revision);
    }

    /** Keeps a list's covers current while its screen is alive: covers are forgotten when a job finishes, and the list
     * redraws after every invalidation, including one that happened while the screen was in the background.
     */
    public void observe(LifecycleOwner owner, RecyclerView.Adapter<?> adapter) {
        WorkManager.getInstance(context).getWorkInfosByTagLiveData(ImportJobs.TAG).observe(owner, work -> {
            long finished = 0;
            for (WorkInfo job : work) if (job.getState().isFinished()) finished += 31L * job.getId().hashCode() + 1;
            boolean changed = finishedJobs != null && finishedJobs != finished;
            finishedJobs = finished;
            if (changed) invalidate();
        });
        long[] drawn = {revision};
        revisions.observe(owner, current -> {
            if (drawn[0] == current) return;
            drawn[0] = current;
            adapter.notifyDataSetChanged();
        });
    }

    public void trimMemory() { cache.evictAll(); }
}
