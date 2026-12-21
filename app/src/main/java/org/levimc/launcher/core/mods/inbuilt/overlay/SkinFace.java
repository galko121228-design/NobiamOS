package org.levimc.launcher.core.mods.inbuilt.overlay;

/**
 * Extracts the 8x8 head face from a decoded Minecraft skin texture.
 *
 * Classic skins store the front of the head at (8, 8) and the optional hat/overlay layer at
 * (40, 8), both 8x8 pixels. The hat layer is alpha-blended over the base face. Pure logic with
 * plain ARGB ints and no Android types, so it is unit-tested on the JVM.
 */
final class SkinFace {
    static final int SIZE = 8;
    static final int MIN_DIMENSION = 16;
    static final int MAX_DIMENSION = 512;

    private static final int BASE_X = 8;
    private static final int BASE_Y = 8;
    private static final int HAT_X = 40;
    private static final int HAT_Y = 8;
    private static final int OPAQUE_FALLBACK = 0xFF8B8B8B;

    private SkinFace() {
    }

    /**
     * Returns the 8x8 row-major ARGB face pixels, or {@code null} when the image is too small
     * or the pixel array does not match the given dimensions.
     */
    static int[] extract(int[] pixels, int width, int height) {
        if (pixels == null || width < MIN_DIMENSION || height < MIN_DIMENSION
                || width > MAX_DIMENSION || height > MAX_DIMENSION
                || pixels.length < width * height) {
            return null;
        }
        if (width < BASE_X + SIZE || height < BASE_Y + SIZE) return null;
        final boolean hasHat = width >= HAT_X + SIZE && height >= HAT_Y + SIZE;
        final int[] out = new int[SIZE * SIZE];
        for (int y = 0; y < SIZE; ++y) {
            for (int x = 0; x < SIZE; ++x) {
                int color = pixels[(BASE_Y + y) * width + BASE_X + x];
                if (hasHat) {
                    color = blendOver(pixels[(HAT_Y + y) * width + HAT_X + x], color);
                }
                // The card always draws an opaque head; never let the panel show through.
                if ((color >>> 24) == 0) {
                    color = OPAQUE_FALLBACK;
                } else if ((color >>> 24) != 0xFF) {
                    color = 0xFF000000 | (color & 0x00FFFFFF);
                }
                out[y * SIZE + x] = color;
            }
        }
        return out;
    }

    /** Standard straight-alpha "source over destination" composite. */
    private static int blendOver(int src, int dst) {
        final int srcA = (src >>> 24) & 0xFF;
        if (srcA == 0) return dst;
        if (srcA == 255) return src;
        final int dstA = (dst >>> 24) & 0xFF;
        final int srcWeight = srcA * 255;
        final int dstWeight = dstA * (255 - srcA);
        final int totalWeight = srcWeight + dstWeight;
        if (totalWeight == 0) return 0;
        final int outA = totalWeight / 255;
        final int r = (((src >> 16) & 0xFF) * srcWeight
                + ((dst >> 16) & 0xFF) * dstWeight) / totalWeight;
        final int g = (((src >> 8) & 0xFF) * srcWeight
                + ((dst >> 8) & 0xFF) * dstWeight) / totalWeight;
        final int b = ((src & 0xFF) * srcWeight
                + (dst & 0xFF) * dstWeight) / totalWeight;
        return (outA << 24) | (r << 16) | (g << 8) | b;
    }
}
