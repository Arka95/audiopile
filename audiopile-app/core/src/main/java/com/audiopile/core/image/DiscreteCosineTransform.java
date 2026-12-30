package com.audiopile.core.image;

/** The 8x8 type-II discrete cosine transform used by JPEG, computed directly as two 1-D passes
 * (rows, then columns) over a precomputed cosine basis. It is responsible only for the math; level shift,
 * quantization and entropy coding belong to the encoder and decoder.
 */
final class DiscreteCosineTransform {
    private static final int SIZE = 8;
    private static final double[][] BASIS = basis();

    private DiscreteCosineTransform() {}

    /** Forward 2-D DCT: first transforms each row (x to u) into an intermediate block, then each column
     * (y to v). Input and output are row-major 64-element arrays; the input is not modified.
     */
    static double[] forward(double[] samples) {
        double[] columns = new double[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) {
            for (int u = 0; u < SIZE; u++) {
                double sum = 0;
                for (int x = 0; x < SIZE; x++) sum += BASIS[x][u] * samples[y * SIZE + x];
                columns[y * SIZE + u] = sum;
            }
        }
        double[] coefficients = new double[SIZE * SIZE];
        for (int v = 0; v < SIZE; v++) {
            for (int u = 0; u < SIZE; u++) {
                double sum = 0;
                for (int y = 0; y < SIZE; y++) sum += BASIS[y][v] * columns[y * SIZE + u];
                coefficients[v * SIZE + u] = sum;
            }
        }
        return coefficients;
    }

    /** Inverse 2-D DCT: applies the transposed basis along u (per row) and then along v (per column), which
     * exactly undoes {@link #forward} up to floating-point error. Row-major 64-element arrays in and out.
     */
    static double[] inverse(double[] coefficients) {
        double[] rows = new double[SIZE * SIZE];
        for (int v = 0; v < SIZE; v++) {
            for (int x = 0; x < SIZE; x++) {
                double sum = 0;
                for (int u = 0; u < SIZE; u++) sum += BASIS[x][u] * coefficients[v * SIZE + u];
                rows[v * SIZE + x] = sum;
            }
        }
        double[] samples = new double[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                double sum = 0;
                for (int v = 0; v < SIZE; v++) sum += BASIS[y][v] * rows[v * SIZE + x];
                samples[y * SIZE + x] = sum;
            }
        }
        return samples;
    }

    /** Builds table[position][frequency] = c(f)/2 * cos((2p+1) f pi / 16), where c(0) = 1/sqrt(2) and c(f) = 1.
     * With the 1/2 factor the two passes together give the standard orthonormal 8x8 DCT scaling.
     */
    private static double[][] basis() {
        double[][] table = new double[SIZE][SIZE];
        for (int position = 0; position < SIZE; position++) {
            for (int frequency = 0; frequency < SIZE; frequency++) {
                double scale = frequency == 0 ? Math.sqrt(0.5) : 1.0;
                table[position][frequency] = scale / 2 * Math.cos((2 * position + 1) * frequency * Math.PI / 16);
            }
        }
        return table;
    }
}
