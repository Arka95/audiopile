package com.audiopile.core.image;

/** The 8x8 discrete cosine transform used by JPEG, in its direct separable form. */
final class DiscreteCosineTransform {
    private static final int SIZE = 8;
    private static final double[][] BASIS = basis();

    private DiscreteCosineTransform() {}

    /** Turn 64 spatial samples (row-major) into 64 frequency coefficients (row-major). */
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

    /** Turn 64 frequency coefficients (row-major) back into 64 spatial samples (row-major). */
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
