package com.audiopile.app.importing.audio;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.Assert.*;

/** In-memory Android image tests validate actual sampling/cropping without network or file deletion. */
@RunWith(AndroidJUnit4.class)
public class BitmapArtworkTest {
    @Test public void samplesLargeArtworkAndProducesAnExact256PixelCenterCroppedJpeg() throws Exception {
        Bitmap original = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888);
        Bitmap normalized = null;
        try {
            Canvas canvas = new Canvas(original);
            canvas.drawColor(Color.GREEN);
            Paint paint = new Paint();
            paint.setColor(Color.RED);
            canvas.drawRect(0, 0, 512, 1024, paint);
            paint.setColor(Color.BLUE);
            canvas.drawRect(1536, 0, 2048, 1024, paint);
            ByteArrayOutputStream source = new ByteArrayOutputStream();
            assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, source));
            byte[] jpeg = BitmapArtwork.normalize(source.toByteArray());
            assertTrue(jpeg.length <= BitmapArtwork.MAX_BYTES);
            assertEquals(0xff, jpeg[0] & 0xff);
            assertEquals(0xd8, jpeg[1] & 0xff);
            normalized = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            assertNotNull(normalized);
            assertEquals(256, normalized.getWidth());
            assertEquals(256, normalized.getHeight());
            for (int x : new int[]{8, 128, 247}) {
                int pixel = normalized.getPixel(x, 128);
                assertTrue(Color.green(pixel) > 200);
                assertTrue(Color.red(pixel) < 40);
                assertTrue(Color.blue(pixel) < 40);
            }
        } finally {
            original.recycle();
            if (normalized != null) normalized.recycle();
        }
    }

    @Test public void rejectsInvalidImageDataWithoutCreatingFiles() {
        assertThrows(IOException.class, () -> BitmapArtwork.normalize(new byte[]{1, 2, 3}));
    }
}
