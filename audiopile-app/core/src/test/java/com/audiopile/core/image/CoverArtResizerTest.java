package com.audiopile.core.image;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import org.junit.Test;

public class CoverArtResizerTest {
    @Test public void wideJpegBecomesCenteredSquareJpeg() throws Exception {
        byte[] result = CoverArtResizer.normalize(encode(stripes(640, 360), "jpg"));

        BufferedImage image = decode(result);
        assertEquals(CoverArtResizer.SIZE, image.getWidth());
        assertEquals(CoverArtResizer.SIZE, image.getHeight());
        assertTrue(result.length <= CoverArtResizer.MAX_BYTES);
    }

    /** Both files hold the same coefficients, so a correct progressive decode gives exactly the baseline result. */
    @Test public void progressiveJpegGivesTheSameCoverAsBaseline() throws Exception {
        BufferedImage picture = noisyGradient(501, 333);

        assertArrayEquals(CoverArtResizer.normalize(encodeJpeg(picture, false)),
                CoverArtResizer.normalize(encodeJpeg(picture, true)));
    }

    @Test public void truncatedProgressiveJpegIsRejected() throws Exception {
        byte[] whole = encodeJpeg(noisyGradient(200, 200), true);

        assertRejected(Arrays.copyOf(whole, whole.length / 2));
    }

    @Test public void pngIsConvertedToJpeg() throws Exception {
        byte[] result = CoverArtResizer.normalize(encode(stripes(300, 500), "png"));

        BufferedImage image = decode(result);
        assertEquals(CoverArtResizer.SIZE, image.getWidth());
        assertEquals(CoverArtResizer.SIZE, image.getHeight());
        assertEquals(0xFF, result[0] & 0xFF);
        assertEquals(0xD8, result[1] & 0xFF);
    }

    @Test public void coloursSurviveTheRoundTrip() throws Exception {
        BufferedImage source = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) source.setRGB(x, y, x < 128 ? 0xE02020 : 0x2040E0);
        }

        BufferedImage image = decode(CoverArtResizer.normalize(encode(source, "png")));

        assertNear(0xE02020, image.getRGB(40, 128));
        assertNear(0x2040E0, image.getRGB(220, 128));
    }

    @Test public void bytesThatAreNotAnImageAreRejected() {
        try {
            CoverArtResizer.normalize(new byte[]{1, 2, 3, 4, 5});
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Expected an IOException");
    }

    @Test public void singlePixelImageIsEnlargedToTheSquareSize() throws Exception {
        BufferedImage source = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, 0xE02020);

        BufferedImage image = decode(CoverArtResizer.normalize(encode(source, "png")));

        assertEquals(CoverArtResizer.SIZE, image.getWidth());
        assertEquals(CoverArtResizer.SIZE, image.getHeight());
        assertNear(0xE02020, image.getRGB(128, 128));
    }

    @Test public void truncatedJpegAndPngAreRejected() throws Exception {
        for (String format : new String[]{"jpg", "png"}) {
            byte[] whole = encode(stripes(200, 200), format);
            assertRejected(java.util.Arrays.copyOf(whole, whole.length / 2));
        }
    }

    @Test public void unsupportedWebpImageIsRejected() {
        byte[] webpHeader = {'R', 'I', 'F', 'F', 0x20, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' ', 0, 0, 0, 0};

        assertRejected(webpHeader);
    }

    @Test public void emptyInputIsRejected() {
        assertRejected(new byte[0]);
    }

    private static void assertRejected(byte[] image) {
        try {
            CoverArtResizer.normalize(image);
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Expected an IOException");
    }

    private static void assertNear(int expected, int actual) {
        for (int shift = 0; shift <= 16; shift += 8) {
            int difference = Math.abs(((expected >> shift) & 0xFF) - ((actual >> shift) & 0xFF));
            assertTrue("channel off by " + difference, difference <= 24);
        }
    }

    private static BufferedImage stripes(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) image.setRGB(x, y, ((x / 20 + y / 20) % 2 == 0) ? 0xFFFFFF : 0x336699);
        }
        return image;
    }

    /** Smooth colors with noise on top, so blocks hold both large and small coefficients. */
    private static BufferedImage noisyGradient(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(7);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int noise = random.nextInt(40);
                image.setRGB(x, y, x * 200 / width + noise << 16 | y * 200 / height + noise << 8 | (x + y) % 200 + noise);
            }
        }
        return image;
    }

    /** Writes a high-quality JPEG in either baseline or progressive form. */
    private static byte[] encodeJpeg(BufferedImage image, boolean progressive) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            ImageWriteParam options = writer.getDefaultWriteParam();
            options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            options.setCompressionQuality(0.9f);
            options.setProgressiveMode(progressive ? ImageWriteParam.MODE_DEFAULT : ImageWriteParam.MODE_DISABLED);
            writer.setOutput(stream);
            writer.write(null, new IIOImage(image, null, null), options);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static byte[] encode(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    private static BufferedImage decode(byte[] bytes) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        assertTrue("ImageIO could not decode the cover art", image != null);
        return image;
    }
}
