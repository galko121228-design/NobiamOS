package org.levimc.launcher.core.mods.inbuilt.overlay;

/**
 * Fallback procedural 8x8 pixel head for a tab list card.
 *
 * Used while the player's real skin PNG is loading, when the server sent no usable skin, or
 * when the skin image could not be decoded. The head is derived from the name instead: the same
 * name always gives the same face. Pure logic with no Android types (colours are plain ARGB ints),
 * so it is unit-tested on the JVM.
 */
final class PlayerFace {
    static final int SIZE = 8;

    private static final int[] SKIN = {
            0xFFF1D1B5, 0xFFE3B994, 0xFFC68B63, 0xFFA66A45, 0xFF7A4A2E, 0xFF5B3A26};
    private static final int[] HAIR = {
            0xFF2B1B12, 0xFF121212, 0xFF6B3A1E, 0xFFB2561C, 0xFFE8C860,
            0xFFE6E6E6, 0xFF3F8B3F, 0xFF3A6FD8, 0xFFD04F9B};
    private static final int[] IRIS = {0xFF2D4FD6, 0xFF2E8B3E, 0xFF5A3A1E, 0xFF7A3FC4};
    private static final int EYE_WHITE = 0xFFF4F4F4;

    private PlayerFace() {
    }

    /** Row-major ARGB pixels, {@code SIZE * SIZE} entries, always fully opaque. */
    static int[] pixels(String name) {
        long seed = mix(name == null ? 0 : name.hashCode());
        int skin = SKIN[pick(seed, 0, SKIN.length)];
        int hair = HAIR[pick(seed, 1, HAIR.length)];
        int iris = IRIS[pick(seed, 2, IRIS.length)];
        int fringe = pick(seed, 3, 3);
        boolean sideHair = pick(seed, 4, 4) != 0;
        boolean longHair = pick(seed, 5, 5) == 0;
        boolean beard = pick(seed, 6, 6) == 0;
        int shade = darken(skin, 0.86f);
        int deep = darken(skin, 0.68f);

        int[] p = new int[SIZE * SIZE];
        fill(p, 0, 2, hair);
        if (fringe == 1) {
            for (int x = 2; x <= 5; x++) p[SIZE + x] = skin;
        } else if (fringe == 2) {
            p[SIZE + 3] = skin;
            p[SIZE + 4] = skin;
        }
        for (int y = 2; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) p[y * SIZE + x] = skin;
        }
        if (sideHair) {
            p[2 * SIZE] = hair;
            p[2 * SIZE + 7] = hair;
        }
        if (longHair) {
            for (int y = 2; y <= 5; y++) {
                p[y * SIZE] = hair;
                p[y * SIZE + 7] = hair;
            }
        }
        // Eyes on row 4: white outside, iris inside.
        p[4 * SIZE + 1] = EYE_WHITE;
        p[4 * SIZE + 2] = iris;
        p[4 * SIZE + 5] = iris;
        p[4 * SIZE + 6] = EYE_WHITE;
        // Nose and mouth.
        p[5 * SIZE + 3] = shade;
        p[5 * SIZE + 4] = shade;
        for (int x = 2; x <= 5; x++) p[6 * SIZE + x] = deep;
        if (beard) {
            for (int x = 1; x <= 6; x++) p[7 * SIZE + x] = hair;
            p[6 * SIZE + 1] = hair;
            p[6 * SIZE + 6] = hair;
        }
        return p;
    }

    private static void fill(int[] p, int fromRow, int toRowExclusive, int color) {
        for (int y = fromRow; y < toRowExclusive; y++) {
            for (int x = 0; x < SIZE; x++) p[y * SIZE + x] = color;
        }
    }

    /** Scrambles the string hash so neighbouring names do not get neighbouring faces. */
    private static long mix(long value) {
        long z = value + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static int pick(long seed, int slot, int bound) {
        long v = mix(seed + slot * 0x632BE59BD9B4E019L) >>> 1;
        return (int) (v % bound);
    }

    private static int darken(int argb, float factor) {
        int r = Math.round(((argb >> 16) & 0xFF) * factor);
        int g = Math.round(((argb >> 8) & 0xFF) * factor);
        int b = Math.round((argb & 0xFF) * factor);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
