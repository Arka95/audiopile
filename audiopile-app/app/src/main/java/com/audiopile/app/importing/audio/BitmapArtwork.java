package com.audiopile.app.importing.audio;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Normalizes downloaded raster artwork with sampled decoding and a fixed mobile-sized output. */
final class BitmapArtwork {
    static final int SIZE = 256;
    static final int MAX_BYTES = 128 * 1024;
    private BitmapArtwork() {}

    /** Decode bounded raster dimensions, center-crop, then encode exactly 256x256 JPEG pixels.
     * Sampling limits temporary bitmap memory even when a provider returns a large playlist collage.
     */
    static byte[] normalize(byte[] image) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0
                || options.outWidth > 16_384 || options.outHeight > 16_384
                || (long) options.outWidth * options.outHeight > 64_000_000) {
            throw new IOException("The artwork dimensions are invalid.");
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1024) {
            options.inSampleSize *= 2;
        }
        Bitmap decoded = BitmapFactory.decodeByteArray(image, 0, image.length, options);
        if (decoded == null) throw new IOException("The artwork image is invalid.");
        Bitmap square = null;
        try {
            square = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(square);
            canvas.drawColor(Color.BLACK);
            int side = Math.min(decoded.getWidth(), decoded.getHeight());
            int left = (decoded.getWidth() - side) / 2;
            int top = (decoded.getHeight() - side) / 2;
            canvas.drawBitmap(decoded, new Rect(left, top, left + side, top + side),
                    new Rect(0, 0, SIZE, SIZE), new Paint(Paint.FILTER_BITMAP_FLAG));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!square.compress(Bitmap.CompressFormat.JPEG, 85, output) || output.size() > MAX_BYTES) {
                throw new IOException("The normalized artwork is too large.");
            }
            return output.toByteArray();
        } finally {
            decoded.recycle();
            if (square != null) square.recycle();
        }
    }
}
