package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import org.levimc.launcher.R;

/**
 * Localised names, colours and hand-drawn vector glyphs for the 36 Bedrock mob effects.
 *
 * Everything here is static presentation data: the HUD never asks the game for strings or
 * textures. The colour read from the game's effect definition is preferred; the palette below is
 * only used when that value is missing or corrupt.
 */
final class PotionEffectStyle {
    private PotionEffectStyle() {
    }

    static int nameRes(int id) {
        switch (id) {
            case 1: return R.string.effect_speed;
            case 2: return R.string.effect_slowness;
            case 3: return R.string.effect_haste;
            case 4: return R.string.effect_mining_fatigue;
            case 5: return R.string.effect_strength;
            case 6: return R.string.effect_instant_health;
            case 7: return R.string.effect_instant_damage;
            case 8: return R.string.effect_jump_boost;
            case 9: return R.string.effect_nausea;
            case 10: return R.string.effect_regeneration;
            case 11: return R.string.effect_resistance;
            case 12: return R.string.effect_fire_resistance;
            case 13: return R.string.effect_water_breathing;
            case 14: return R.string.effect_invisibility;
            case 15: return R.string.effect_blindness;
            case 16: return R.string.effect_night_vision;
            case 17: return R.string.effect_hunger;
            case 18: return R.string.effect_weakness;
            case 19: return R.string.effect_poison;
            case 20: return R.string.effect_wither;
            case 21: return R.string.effect_health_boost;
            case 22: return R.string.effect_absorption;
            case 23: return R.string.effect_saturation;
            case 24: return R.string.effect_levitation;
            case 25: return R.string.effect_fatal_poison;
            case 26: return R.string.effect_conduit_power;
            case 27: return R.string.effect_slow_falling;
            case 28: return R.string.effect_bad_omen;
            case 29: return R.string.effect_hero_of_the_village;
            case 30: return R.string.effect_darkness;
            case 31: return R.string.effect_trial_omen;
            case 32: return R.string.effect_wind_charged;
            case 33: return R.string.effect_weaving;
            case 34: return R.string.effect_oozing;
            case 35: return R.string.effect_infested;
            case 36: return R.string.effect_raid_omen;
            default: return R.string.effect_unknown;
        }
    }

    static int fallbackColor(int id) {
        switch (id) {
            case 1: return 0xFF7CAFC6;
            case 2: return 0xFF5A6C81;
            case 3: return 0xFFD9C043;
            case 4: return 0xFF7E6E3A;
            case 5: return 0xFFB5453F;
            case 6: return 0xFFF0544D;
            case 7: return 0xFF9C4C48;
            case 8: return 0xFF4DD96A;
            case 9: return 0xFF8B5684;
            case 10: return 0xFFCD5CAB;
            case 11: return 0xFF9A6E5E;
            case 12: return 0xFFE49A3A;
            case 13: return 0xFF4C7AD1;
            case 14: return 0xFF8C91A3;
            case 15: return 0xFF6E7480;
            case 16: return 0xFFC2FF66;
            case 17: return 0xFF8A6B4A;
            case 18: return 0xFF6C746C;
            case 19: return 0xFF5DA544;
            case 20: return 0xFF665750;
            case 21: return 0xFFF87D23;
            case 22: return 0xFF5B8BE0;
            case 23: return 0xFFF06A55;
            case 24: return 0xFF9FE0E8;
            case 25: return 0xFF47903A;
            case 26: return 0xFF2FC4D6;
            case 27: return 0xFFD7D7C3;
            case 28: return 0xFF3E9B62;
            case 29: return 0xFF6DDB6D;
            case 30: return 0xFF5C5A63;
            case 31: return 0xFF28B6B6;
            case 32: return 0xFF8FAEFF;
            case 33: return 0xFFB09884;
            case 34: return 0xFF7EDB7E;
            case 35: return 0xFFA6B3A6;
            case 36: return 0xFFE0586C;
            default: return 0xFF8FA3BF;
        }
    }

    /**
     * Pixel-art icon (18x18 PNG in drawable-nodpi) for an effect, or 0 when the effect has none
     * and the vector glyph from {@link #drawGlyph} is used instead.
     */
    static int iconRes(int id) {
        switch (id) {
            case 1: return R.drawable.potion_icon_speed;
            case 2: return R.drawable.potion_icon_slowness;
            case 3: return R.drawable.potion_icon_haste;
            case 4: return R.drawable.potion_icon_mining_fatigue;
            case 5: return R.drawable.potion_icon_strength;
            case 6: return R.drawable.potion_icon_instant_health;
            case 7: return R.drawable.potion_icon_instant_damage;
            case 8: return R.drawable.potion_icon_jump_boost;
            case 9: return R.drawable.potion_icon_nausea;
            case 10: return R.drawable.potion_icon_regeneration;
            case 11: return R.drawable.potion_icon_resistance;
            case 12: return R.drawable.potion_icon_fire_resistance;
            case 13: return R.drawable.potion_icon_water_breathing;
            case 14: return R.drawable.potion_icon_invisibility;
            case 15: return R.drawable.potion_icon_blindness;
            case 16: return R.drawable.potion_icon_night_vision;
            case 17: return R.drawable.potion_icon_hunger;
            case 18: return R.drawable.potion_icon_weakness;
            case 19: // Poison
            case 25: // Fatal Poison shares the Poison icon in the game
                return R.drawable.potion_icon_poison;
            case 20: return R.drawable.potion_icon_wither;
            case 22: return R.drawable.potion_icon_absorption;
            case 24: return R.drawable.potion_icon_levitation;
            case 26: return R.drawable.potion_icon_conduit_power;
            case 27: return R.drawable.potion_icon_slow_falling;
            case 28: return R.drawable.potion_icon_bad_omen;
            case 29: return R.drawable.potion_icon_hero_of_the_village;
            case 30: return R.drawable.potion_icon_darkness;
            case 31: return R.drawable.potion_icon_trial_omen;
            case 32: return R.drawable.potion_icon_wind_charged;
            case 33: return R.drawable.potion_icon_weaving;
            case 34: return R.drawable.potion_icon_oozing;
            case 35: return R.drawable.potion_icon_infested;
            case 36: return R.drawable.potion_icon_raid_omen;
            default: return 0; // 21 Health Boost, 23 Saturation: vector glyph
        }
    }

    /** Blends {@code base} towards {@code tint}; {@code amount} 0 keeps base, 1 returns tint. */
    static int mix(int base, int tint, float amount) {
        float keep = 1f - amount;
        int a = Math.round(((base >>> 24) & 0xFF) * keep + ((tint >>> 24) & 0xFF) * amount);
        int r = Math.round(((base >> 16) & 0xFF) * keep + ((tint >> 16) & 0xFF) * amount);
        int g = Math.round(((base >> 8) & 0xFF) * keep + ((tint >> 8) & 0xFF) * amount);
        int b = Math.round((base & 0xFF) * keep + (tint & 0xFF) * amount);
        return (clampByte(a) << 24) | (clampByte(r) << 16) | (clampByte(g) << 8) | clampByte(b);
    }

    private static int clampByte(int value) {
        return Math.max(0, Math.min(255, value));
    }

    /** Accent used for the tile border and progress fill; lifted so dark effect colours stay legible. */
    static int accent(int base) {
        int opaque = base | 0xFF000000;
        int lifted = mix(opaque, 0xFFFFFFFF, 0.16f);
        int r = (lifted >> 16) & 0xFF;
        int g = (lifted >> 8) & 0xFF;
        int b = lifted & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        if (max < 150) {
            lifted = mix(lifted, 0xFFFFFFFF, (150 - max) / 255f);
        }
        return lifted | 0xFF000000;
    }

    /** Background of the icon tile: mostly the effect colour, kept dark enough for a white glyph. */
    static int badge(int base) {
        return mix(base | 0xFF000000, 0xFF0B0F17, 0.42f) | 0xFF000000;
    }

    // ------------------------------------------------------------------ glyphs

    static void drawGlyph(Canvas canvas, int id, float cx, float cy, float size, Paint paint,
                          Path path, int cutoutColor) {
        final float u = size / 12f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        switch (glyphFor(id)) {
            case GLYPH_BOLT:
                path.reset();
                path.moveTo(cx + 0.9f * u, cy - 5.8f * u);
                path.lineTo(cx - 3.2f * u, cy + 0.6f * u);
                path.lineTo(cx - 0.4f * u, cy + 0.6f * u);
                path.lineTo(cx - 1.8f * u, cy + 5.8f * u);
                path.lineTo(cx + 3.4f * u, cy - 1.2f * u);
                path.lineTo(cx + 0.4f * u, cy - 1.2f * u);
                path.close();
                fillPath(canvas, path, paint);
                break;
            case GLYPH_DOWN:
                strokePath(canvas, paint, 1.7f * u, path,
                        cx - 4.2f * u, cy - 3.4f * u,
                        cx, cy + 0.2f * u,
                        cx + 4.2f * u, cy - 3.4f * u);
                strokePath(canvas, paint, 1.7f * u, path,
                        cx - 4.2f * u, cy + 1.2f * u,
                        cx, cy + 4.8f * u,
                        cx + 4.2f * u, cy + 1.2f * u);
                break;
            case GLYPH_SWORD:
                strokeLine(canvas, paint, 2.1f * u, cx - 4.2f * u, cy + 4.2f * u,
                        cx + 3.8f * u, cy - 3.8f * u);
                strokeLine(canvas, paint, 1.4f * u, cx - 3.2f * u, cy - 1.0f * u,
                        cx + 1.0f * u, cy + 3.2f * u);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx - 4.6f * u, cy + 4.6f * u, 1.15f * u, paint);
                break;
            case GLYPH_HEART:
                path.reset();
                path.moveTo(cx, cy + 5.4f * u);
                path.cubicTo(cx - 7.2f * u, cy - 0.4f * u, cx - 4.8f * u, cy - 6.4f * u,
                        cx, cy - 2.6f * u);
                path.cubicTo(cx + 4.8f * u, cy - 6.4f * u, cx + 7.2f * u, cy - 0.4f * u,
                        cx, cy + 5.4f * u);
                path.close();
                fillPath(canvas, path, paint);
                break;
            case GLYPH_DROPLET:
                path.reset();
                path.moveTo(cx, cy - 6.0f * u);
                path.cubicTo(cx + 1.8f * u, cy - 3.4f * u, cx + 4.6f * u, cy - 0.4f * u,
                        cx + 4.6f * u, cy + 2.2f * u);
                path.cubicTo(cx + 4.6f * u, cy + 4.6f * u, cx + 2.6f * u, cy + 5.8f * u,
                        cx, cy + 5.8f * u);
                path.cubicTo(cx - 2.6f * u, cy + 5.8f * u, cx - 4.6f * u, cy + 4.6f * u,
                        cx - 4.6f * u, cy + 2.2f * u);
                path.cubicTo(cx - 4.6f * u, cy - 0.4f * u, cx - 1.8f * u, cy - 3.4f * u,
                        cx, cy - 6.0f * u);
                path.close();
                fillPath(canvas, path, paint);
                break;
            case GLYPH_CROSS:
                strokeLine(canvas, paint, 2.1f * u, cx - 4.0f * u, cy - 4.0f * u,
                        cx + 4.0f * u, cy + 4.0f * u);
                strokeLine(canvas, paint, 2.1f * u, cx - 4.0f * u, cy + 4.0f * u,
                        cx + 4.0f * u, cy - 4.0f * u);
                break;
            case GLYPH_SKULL:
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx, cy - 1.0f * u, 4.4f * u, paint);
                canvas.drawRoundRect(cx - 2.5f * u, cy + 2.0f * u, cx + 2.5f * u, cy + 5.4f * u,
                        1.0f * u, 1.0f * u, paint);
                paint.setColor(cutoutColor);
                canvas.drawCircle(cx - 1.7f * u, cy - 1.2f * u, 1.15f * u, paint);
                canvas.drawCircle(cx + 1.7f * u, cy - 1.2f * u, 1.15f * u, paint);
                strokeLine(canvas, paint, 0.8f * u, cx, cy + 2.6f * u, cx, cy + 5.0f * u);
                break;
            case GLYPH_UP:
                path.reset();
                path.moveTo(cx, cy - 5.8f * u);
                path.lineTo(cx + 4.6f * u, cy - 0.4f * u);
                path.lineTo(cx + 1.8f * u, cy - 0.4f * u);
                path.lineTo(cx + 1.8f * u, cy + 5.4f * u);
                path.lineTo(cx - 1.8f * u, cy + 5.4f * u);
                path.lineTo(cx - 1.8f * u, cy - 0.4f * u);
                path.lineTo(cx - 4.6f * u, cy - 0.4f * u);
                path.close();
                fillPath(canvas, path, paint);
                break;
            case GLYPH_FEATHER:
                path.reset();
                path.moveTo(cx - 4.6f * u, cy + 4.6f * u);
                path.cubicTo(cx - 5.0f * u, cy - 1.8f * u, cx - 1.0f * u, cy - 5.4f * u,
                        cx + 4.8f * u, cy - 5.0f * u);
                path.cubicTo(cx + 4.8f * u, cy + 0.2f * u, cx + 1.0f * u, cy + 4.8f * u,
                        cx - 4.6f * u, cy + 4.6f * u);
                path.close();
                fillPath(canvas, path, paint);
                paint.setColor(cutoutColor);
                strokeLine(canvas, paint, 0.9f * u, cx - 4.0f * u, cy + 4.0f * u,
                        cx + 3.0f * u, cy - 3.0f * u);
                break;
            case GLYPH_SWIRL:
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0xFFFFFFFF);
                paint.setStrokeWidth(1.6f * u);
                canvas.drawArc(cx - 4.4f * u, cy - 4.4f * u, cx + 4.4f * u, cy + 4.4f * u,
                        -50f, 260f, false, paint);
                canvas.drawArc(cx - 2.0f * u, cy - 2.0f * u, cx + 2.0f * u, cy + 2.0f * u,
                        130f, 230f, false, paint);
                break;
            case GLYPH_SHIELD:
                path.reset();
                path.moveTo(cx, cy - 5.8f * u);
                path.lineTo(cx + 4.7f * u, cy - 3.9f * u);
                path.lineTo(cx + 4.7f * u, cy + 0.3f * u);
                path.cubicTo(cx + 4.7f * u, cy + 3.4f * u, cx + 2.3f * u, cy + 5.3f * u,
                        cx, cy + 6.0f * u);
                path.cubicTo(cx - 2.3f * u, cy + 5.3f * u, cx - 4.7f * u, cy + 3.4f * u,
                        cx - 4.7f * u, cy + 0.3f * u);
                path.lineTo(cx - 4.7f * u, cy - 3.9f * u);
                path.close();
                fillPath(canvas, path, paint);
                break;
            case GLYPH_FLAME:
                path.reset();
                path.moveTo(cx + 0.6f * u, cy - 6.0f * u);
                path.cubicTo(cx + 4.2f * u, cy - 1.8f * u, cx + 4.8f * u, cy + 2.4f * u,
                        cx + 2.4f * u, cy + 4.6f * u);
                path.cubicTo(cx + 0.8f * u, cy + 6.0f * u, cx - 0.8f * u, cy + 6.0f * u,
                        cx - 2.4f * u, cy + 4.6f * u);
                path.cubicTo(cx - 4.8f * u, cy + 2.4f * u, cx - 3.8f * u, cy - 1.0f * u,
                        cx - 1.8f * u, cy - 3.2f * u);
                path.cubicTo(cx - 1.4f * u, cy - 2.0f * u, cx - 0.8f * u, cy - 1.4f * u,
                        cx - 0.2f * u, cy - 1.2f * u);
                path.cubicTo(cx + 0.4f * u, cy - 2.8f * u, cx + 0.8f * u, cy - 4.4f * u,
                        cx + 0.6f * u, cy - 6.0f * u);
                path.close();
                fillPath(canvas, path, paint);
                paint.setColor(cutoutColor);
                path.reset();
                path.moveTo(cx + 0.2f * u, cy + 0.4f * u);
                path.cubicTo(cx + 1.8f * u, cy + 2.0f * u, cx + 1.6f * u, cy + 4.2f * u,
                        cx, cy + 4.8f * u);
                path.cubicTo(cx - 1.6f * u, cy + 4.2f * u, cx - 1.4f * u, cy + 1.8f * u,
                        cx - 0.4f * u, cy + 0.6f * u);
                path.close();
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(path, paint);
                break;
            case GLYPH_EYE:
            case GLYPH_EYE_SLASH:
                path.reset();
                path.moveTo(cx - 5.8f * u, cy);
                path.cubicTo(cx - 2.8f * u, cy - 4.4f * u, cx + 2.8f * u, cy - 4.4f * u,
                        cx + 5.8f * u, cy);
                path.cubicTo(cx + 2.8f * u, cy + 4.4f * u, cx - 2.8f * u, cy + 4.4f * u,
                        cx - 5.8f * u, cy);
                path.close();
                fillPath(canvas, path, paint);
                paint.setColor(cutoutColor);
                canvas.drawCircle(cx, cy, 2.0f * u, paint);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx, cy, 0.9f * u, paint);
                if (glyphFor(id) == GLYPH_EYE_SLASH) {
                    paint.setColor(cutoutColor);
                    strokeLine(canvas, paint, 2.6f * u, cx - 5.0f * u, cy + 5.0f * u,
                            cx + 5.0f * u, cy - 5.0f * u);
                    paint.setColor(0xFFFFFFFF);
                    strokeLine(canvas, paint, 1.4f * u, cx - 5.0f * u, cy + 5.0f * u,
                            cx + 5.0f * u, cy - 5.0f * u);
                }
                break;
            case GLYPH_CRESCENT:
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx - 0.4f * u, cy, 4.8f * u, paint);
                paint.setColor(cutoutColor);
                canvas.drawCircle(cx + 2.0f * u, cy - 1.5f * u, 4.2f * u, paint);
                break;
            case GLYPH_MEAT:
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx - 1.6f * u, cy - 1.4f * u, 3.3f * u, paint);
                strokeLine(canvas, paint, 2.1f * u, cx + 0.4f * u, cy + 0.6f * u,
                        cx + 4.2f * u, cy + 4.2f * u);
                canvas.drawCircle(cx + 4.8f * u, cy + 3.2f * u, 1.0f * u, paint);
                canvas.drawCircle(cx + 3.2f * u, cy + 4.8f * u, 1.0f * u, paint);
                break;
            case GLYPH_BANNER:
                path.reset();
                path.moveTo(cx - 3.4f * u, cy - 5.8f * u);
                path.lineTo(cx + 3.4f * u, cy - 5.8f * u);
                path.lineTo(cx + 3.4f * u, cy + 4.8f * u);
                path.lineTo(cx, cy + 2.4f * u);
                path.lineTo(cx - 3.4f * u, cy + 4.8f * u);
                path.close();
                fillPath(canvas, path, paint);
                paint.setStyle(Paint.Style.FILL);
                break;
            case GLYPH_STAR:
                path.reset();
                for (int i = 0; i < 10; ++i) {
                    double angle = Math.toRadians(-90 + i * 36);
                    float radius = (i % 2 == 0 ? 5.9f : 2.6f) * u;
                    float px = cx + (float) Math.cos(angle) * radius;
                    float py = cy + (float) Math.sin(angle) * radius;
                    if (i == 0) path.moveTo(px, py); else path.lineTo(px, py);
                }
                path.close();
                fillPath(canvas, path, paint);
                break;
            case GLYPH_WIND:
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0xFFFFFFFF);
                paint.setStrokeWidth(1.5f * u);
                path.reset();
                path.moveTo(cx - 5.2f * u, cy - 2.8f * u);
                path.lineTo(cx + 1.6f * u, cy - 2.8f * u);
                path.cubicTo(cx + 4.4f * u, cy - 2.8f * u, cx + 4.4f * u, cy + 0.2f * u,
                        cx + 1.6f * u, cy + 0.2f * u);
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx - 5.2f * u, cy + 0.6f * u);
                path.lineTo(cx + 3.2f * u, cy + 0.6f * u);
                path.cubicTo(cx + 5.8f * u, cy + 0.6f * u, cx + 5.4f * u, cy + 3.6f * u,
                        cx + 2.6f * u, cy + 3.4f * u);
                canvas.drawPath(path, paint);
                path.reset();
                path.moveTo(cx - 5.2f * u, cy + 3.6f * u);
                path.lineTo(cx - 1.4f * u, cy + 3.6f * u);
                path.cubicTo(cx + 0.6f * u, cy + 3.6f * u, cx + 0.4f * u, cy + 5.8f * u,
                        cx - 1.2f * u, cy + 5.4f * u);
                canvas.drawPath(path, paint);
                break;
            case GLYPH_WEB:
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0xFFFFFFFF);
                paint.setStrokeWidth(1.0f * u);
                for (int i = 0; i < 4; ++i) {
                    double angle = Math.toRadians(i * 45);
                    float dx = (float) Math.cos(angle) * 5.7f * u;
                    float dy = (float) Math.sin(angle) * 5.7f * u;
                    canvas.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, paint);
                }
                canvas.drawCircle(cx, cy, 2.6f * u, paint);
                canvas.drawCircle(cx, cy, 4.7f * u, paint);
                break;
            case GLYPH_BUG:
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFFFFF);
                canvas.drawOval(cx - 2.9f * u, cy - 1.4f * u, cx + 2.9f * u, cy + 5.2f * u, paint);
                canvas.drawCircle(cx, cy - 2.9f * u, 1.9f * u, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.0f * u);
                canvas.drawLine(cx - 2.8f * u, cy + 0.2f * u, cx - 5.2f * u, cy - 1.2f * u, paint);
                canvas.drawLine(cx - 3.0f * u, cy + 1.8f * u, cx - 5.4f * u, cy + 1.8f * u, paint);
                canvas.drawLine(cx - 2.8f * u, cy + 3.4f * u, cx - 5.0f * u, cy + 4.8f * u, paint);
                canvas.drawLine(cx + 2.8f * u, cy + 0.2f * u, cx + 5.2f * u, cy - 1.2f * u, paint);
                canvas.drawLine(cx + 3.0f * u, cy + 1.8f * u, cx + 5.4f * u, cy + 1.8f * u, paint);
                canvas.drawLine(cx + 2.8f * u, cy + 3.4f * u, cx + 5.0f * u, cy + 4.8f * u, paint);
                canvas.drawLine(cx - 1.0f * u, cy - 4.4f * u, cx - 2.2f * u, cy - 5.8f * u, paint);
                canvas.drawLine(cx + 1.0f * u, cy - 4.4f * u, cx + 2.2f * u, cy - 5.8f * u, paint);
                break;
            case GLYPH_POTION:
            default:
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFFFFF);
                canvas.drawRoundRect(cx - 4.0f * u, cy - 0.6f * u, cx + 4.0f * u, cy + 5.4f * u,
                        2.0f * u, 2.0f * u, paint);
                canvas.drawRect(cx - 1.4f * u, cy - 5.4f * u, cx + 1.4f * u, cy + 0.4f * u, paint);
                canvas.drawRoundRect(cx - 2.2f * u, cy - 6.2f * u, cx + 2.2f * u, cy - 4.6f * u,
                        0.8f * u, 0.8f * u, paint);
                break;
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStrokeJoin(Paint.Join.MITER);
    }

    private static final int GLYPH_POTION = 0;
    private static final int GLYPH_BOLT = 1;
    private static final int GLYPH_DOWN = 2;
    private static final int GLYPH_SWORD = 3;
    private static final int GLYPH_HEART = 4;
    private static final int GLYPH_DROPLET = 5;
    private static final int GLYPH_CROSS = 6;
    private static final int GLYPH_SKULL = 7;
    private static final int GLYPH_UP = 8;
    private static final int GLYPH_FEATHER = 9;
    private static final int GLYPH_SWIRL = 10;
    private static final int GLYPH_SHIELD = 11;
    private static final int GLYPH_FLAME = 12;
    private static final int GLYPH_EYE = 13;
    private static final int GLYPH_EYE_SLASH = 14;
    private static final int GLYPH_CRESCENT = 15;
    private static final int GLYPH_MEAT = 16;
    private static final int GLYPH_BANNER = 17;
    private static final int GLYPH_STAR = 18;
    private static final int GLYPH_WIND = 19;
    private static final int GLYPH_WEB = 20;
    private static final int GLYPH_BUG = 21;

    private static int glyphFor(int id) {
        switch (id) {
            case 1: case 3: return GLYPH_BOLT;
            case 2: case 4: case 18: return GLYPH_DOWN;
            case 5: return GLYPH_SWORD;
            case 6: case 10: case 21: case 22: case 23: return GLYPH_HEART;
            case 7: return GLYPH_CROSS;
            case 8: case 24: return GLYPH_UP;
            case 9: return GLYPH_SWIRL;
            case 11: return GLYPH_SHIELD;
            case 12: return GLYPH_FLAME;
            case 13: case 26: case 34: return GLYPH_DROPLET;
            case 14: case 15: return GLYPH_EYE_SLASH;
            case 16: return GLYPH_EYE;
            case 17: return GLYPH_MEAT;
            case 19: case 25: return GLYPH_DROPLET;
            case 20: return GLYPH_SKULL;
            case 27: return GLYPH_FEATHER;
            case 28: case 31: case 36: return GLYPH_BANNER;
            case 29: return GLYPH_STAR;
            case 30: return GLYPH_CRESCENT;
            case 32: return GLYPH_WIND;
            case 33: return GLYPH_WEB;
            case 35: return GLYPH_BUG;
            default: return GLYPH_POTION;
        }
    }

    private static void fillPath(Canvas canvas, Path path, Paint paint) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
        canvas.drawPath(path, paint);
    }

    private static void strokeLine(Canvas canvas, Paint paint, float width, float x1, float y1,
                                    float x2, float y2) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        canvas.drawLine(x1, y1, x2, y2, paint);
    }

    private static void strokePath(Canvas canvas, Paint paint, float width, Path path,
                                   float x1, float y1, float x2, float y2, float x3, float y3) {
        path.reset();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        path.lineTo(x3, y3);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeWidth(width);
        canvas.drawPath(path, paint);
    }
}
