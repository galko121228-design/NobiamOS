package org.levimc.launcher.ui.views;
import android.content.Context;
import android.graphics.*;
import android.util.AttributeSet;
import android.view.View;
import android.widget.LinearLayout;
import java.util.*;
/** Sky, pixel clouds and voxel island behind every hub screen. */
public class HubScene extends View {
    private static Bitmap blur; private static final int K = 24;
    public HubScene(Context c, AttributeSet a) { super(c, a); }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        Object tag = getTag();
        boolean sceneTag = tag == null || "bare".equals(tag) || "home".equals(tag);
        if (w < K || h < K || !sceneTag) return;
        Bitmap b = Bitmap.createBitmap(w / 8, h / 8, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.scale(1 / 8f, 1 / 8f);
        drawScene(c, w, h, tag == null ? null : tag.toString());
        blur = Bitmap.createScaledBitmap(b, w / K, h / K, true);
    }
    @Override protected void onDraw(Canvas c) {
        Object tag = getTag();
        if (tag == null || "bare".equals(tag) || "home".equals(tag)) {
            drawScene(c, getWidth(), getHeight(), tag == null ? null : tag.toString());
        } else {
            art(c, tag.toString(), getWidth(), getHeight());
        }
    }
    private static void drawScene(Canvas c, int w, int h, String tag) {
        if ("home".equals(tag)) paintHome(c, w, h);
        else paint(c, w, h, tag == null);
    }
    /** "island", a single block ("g", "y", "r", "l") or a block cluster ("cy" = flat resource-pack trio, "cr"). */
    private static void art(Canvas c, String tag, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (tag.equals("island")) {
            float s = Math.min(w / 17f, h / 15f);
            island(c, p, w / 2f - s / 2, (h - 15 * s) / 2 + 3.5f * s, s);
        } else if (tag.length() == 1) {
            float s = Math.min(w, h) / 2f;
            cube(c, p, w / 2f, h / 2f - s / 2, s, tag.charAt(0));
        } else if (tag.equals("cy")) {
            // Resource-pack empty state (mockup): three flat blocks, red at the back, blue left, green right.
            // The art is 4s wide and 2.5s tall, so it is drawn into a bitmap of exactly that size.
            float s = w / 4f, x = w / 2f, top = s / 2f;
            cube(c, p, x, top, s, 0xC84034, .66f, .82f);
            cube(c, p, x - s, top + s / 2, s, 0x3484C8, .66f, .82f);
            cube(c, p, x + s, top + s / 2, s, 0x64AA40, .66f, .82f);
        } else {
            boolean y = tag.charAt(1) == 'y'; float s = Math.min(w, h) / 4f, x = w / 2f, top = h / 2f - s / 2;
            cube(c, p, x, top, s, tag.charAt(1));
            cube(c, p, x - s, top + s / 2, s, y ? 'w' : 'k');
            cube(c, p, x + s, top + s / 2, s, y ? 'g' : 'd');
            cube(c, p, x, top - s, s, y ? 'r' : 'y');
        }
    }
    public static android.graphics.drawable.Drawable drawable(android.content.res.Resources res, String tag, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.setDensity(res.getDisplayMetrics().densityDpi);
        art(new Canvas(b), tag, w, h);
        return new android.graphics.drawable.BitmapDrawable(res, b);
    }
    private static void cube(Canvas c, Paint p, float x, float y, float s, char k) {
        int col = color(k);
        face(c, p, col, 1f, x, y - s / 2, x + s, y, x, y + s / 2, x - s, y);
        face(c, p, col, .77f, x - s, y, x, y + s / 2, x, y + s * 1.5f, x - s, y + s);
        face(c, p, col, .62f, x, y + s / 2, x + s, y, x + s, y + s, x, y + s * 1.5f);
    }
    /** A block with explicit colour and left/right face shading. */
    private static void cube(Canvas c, Paint p, float x, float y, float s, int rgb, float left, float right) {
        face(c, p, rgb, 1f, x, y - s / 2, x + s, y, x, y + s / 2, x - s, y);
        face(c, p, rgb, left, x - s, y, x, y + s / 2, x, y + s * 1.5f, x - s, y + s);
        face(c, p, rgb, right, x, y + s / 2, x + s, y, x + s, y + s, x, y + s * 1.5f);
    }
    /** Home-only sky and voxel island, matching the current launcher Home reference. */
    private static void paintHome(Canvas c, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float sx = w / 1610f;
        float sy = h / 720f;
        float u = Math.min(sx, sy);

        p.setShader(new LinearGradient(0, 0, w, 0,
                new int[]{0xFF304B66, 0xFF5B89B2}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0x00FFFFFF, 0x1A081421}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // Low-contrast pixel clouds remain behind the interface.
        drawCloud(c, p, 0.18f * w, 0.058f * h, u, 0x22E8F2FA);
        drawCloud(c, p, 0.43f * w, 0.058f * h, u, 0x1CE8F2FA);
        drawCloud(c, p, 0.70f * w, 0.13f * h, u, 0x22E8F2FA);
        drawCloud(c, p, 0.90f * w, 0.22f * h, u, 0x1CE8F2FA);

        // Main island sits in the open centre of the Home screen.
        homeIsland(c, p, 1000f * sx, 207f * sy, 24.8f * u);

        // Small floating gold voxel accents from the reference.
        cube(c, p, 1480f * sx, 305f * sy, 15f * u, 'y');
        cube(c, p, 1128f * sx, 596f * sy, 9f * u, 'y');
    }

    private static void drawCloud(Canvas c, Paint p, float x, float y, float u, int color) {
        p.setColor(color);
        c.drawRect(x, y, x + 112f * u, y + 26f * u, p);
        c.drawRect(x + 48f * u, y - 22f * u, x + 126f * u, y, p);
    }

    private static void homeIsland(Canvas c, Paint p, float cx, float cy, float s) {
        Map<List<Integer>, Character> blocks = new HashMap<>();

        // Eight-by-eight grass platform with a shallow blue pond and a three-block dirt edge.
        for (int x = 0; x < 8; x++) {
            for (int y = 0; y < 8; y++) {
                boolean water = (x >= 3 && x <= 5 && y >= 2 && y <= 3)
                        || (x == 4 && y == 4) || (x == 5 && y == 4);
                put(blocks, x, y, 0, water ? 'w' : 'g');
                for (int z = -1; z >= -2; z--) put(blocks, x, y, z, 'd');
            }
        }

        // Two blocky trees: dark trunks with layered leaf crowns.
        addHomeTree(blocks, 2, 3);
        addHomeTree(blocks, 5, 1);

        // The red cap and warm yellow stem are a small accent on the left side of the island.
        put(blocks, 2, 4, 1, 'y');
        put(blocks, 2, 4, 2, 'y');
        put(blocks, 2, 4, 3, 'r');

        List<List<Integer>> keys = new ArrayList<>(blocks.keySet());
        keys.sort(Comparator.<List<Integer>>comparingInt(k -> k.get(0) + k.get(1) + k.get(2))
                .thenComparingInt(k -> k.get(2)));
        for (List<Integer> key : keys) {
            int gx = key.get(0);
            int gy = key.get(1);
            int gz = key.get(2);
            float x = cx + (gx - gy) * s;
            float y = cy + (gx + gy) * s / 2f - gz * s;
            int color = color(blocks.get(key));
            face(c, p, color, 1f,
                    x, y - s / 2f, x + s, y, x, y + s / 2f, x - s, y);
            face(c, p, color, 0.77f,
                    x - s, y, x, y + s / 2f, x, y + s * 1.5f, x - s, y + s);
            face(c, p, color, 0.62f,
                    x, y + s / 2f, x + s, y, x + s, y + s, x, y + s * 1.5f);
        }
    }

    private static void addHomeTree(Map<List<Integer>, Character> blocks, int x, int y) {
        for (int z = 1; z <= 3; z++) put(blocks, x, y, z, 'k');
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                put(blocks, x + dx, y + dy, 4, 'l');
                if (dx == 0 || dy == 0) {
                    put(blocks, x + dx, y + dy, 5, 'l');
                    put(blocks, x + dx, y + dy, 6, 'l');
                }
            }
        }
        put(blocks, x, y, 7, 'l');
    }

    private static void paint(Canvas c, int w, int h, boolean land) {
        Paint p = new Paint();
        c.drawColor(0xFF93B9D2);
        float u = h / 780f;
        p.setColor(0xFFD3D9DD);
        for (float[] k : new float[][]{{.467f, 48}, {.894f, 173}, {.379f, 694}}) {
            float x = k[0] * w, y = k[1] * u;
            c.drawRect(x, y, x + 203 * u, y + 35 * u, p); c.drawRect(x + 48 * u, y - 29 * u, x + 160 * u, y, p);
        }
        if (land) island(c, p, w * .70f, 250 * u, 38 * u);
    }
    private static void island(Canvas c, Paint p, float cx, float cy, float s) {
        Map<List<Integer>, Character> v = new HashMap<>();
        for (int x = 0; x < 8; x++) for (int y = 0; y < 8; y++) {
            boolean water = x >= 4 && y >= 1 && y <= 4;
            boolean path = (x == 1 && y >= 6) || (x == 2 && y >= 4 && y <= 6);
            boolean sand = (x == 3 && y >= 1 && y <= 4) || (y == 5 && x >= 4 && x <= 5) || (y == 0 && x >= 4 && x <= 5);
            put(v, x, y, 0, water ? 'w' : path ? 'o' : sand ? 's' : 'g');
            put(v, x, y, -1, 'd');
            // ragged underside: every other edge block is missing
            boolean edge = x == 0 || x == 7 || y == 0 || y == 7;
            if (!edge || (x + y) % 2 == 0) put(v, x, y, -2, 'd');
            if (x > 0 && x < 7 && y > 0 && y < 7) put(v, x, y, -3, 'd');
        }
        // house: striped walls, door, red roof with a ridge
        for (int x = 1; x < 4; x++) for (int y = 1; y < 4; y++) {
            for (int z = 1; z < 3; z++) put(v, x, y, z, (x + y) % 2 == 0 ? 'y' : 'p');
            put(v, x, y, 3, 'r');
        }
        put(v, 2, 3, 1, 'k');
        for (int y = 1; y < 4; y++) put(v, 2, y, 4, 'r');
        // lamp post by the path
        put(v, 3, 6, 1, 'k'); put(v, 3, 6, 2, 'y');
        for (int[] t : new int[][]{{0, 6, 1}, {6, 0, 2}}) { // x, y, trunk height
            for (int z = 1; z <= t[2]; z++) put(v, t[0], t[1], z, 'k');
            for (int a = -1; a < 2; a++) for (int b = -1; b < 2; b++) { put(v, t[0] + a, t[1] + b, t[2] + 1, 'l'); if (a == 0 || b == 0) put(v, t[0] + a, t[1] + b, t[2] + 2, 'l'); }
        }
        for (int z = -1; z > -5; z--) put(v, 8, 3, z, 'w');
        put(v, 7, 3, -1, 'w');
        List<List<Integer>> keys = new ArrayList<>(v.keySet());
        keys.sort(Comparator.<List<Integer>>comparingInt(k -> k.get(0) + k.get(1) + k.get(2)).thenComparingInt(k -> k.get(2)));
        for (List<Integer> k : keys) {
            float x = cx + (k.get(0) - k.get(1)) * s, y = cy + (k.get(0) + k.get(1)) * s / 2 - k.get(2) * s;
            int col = color(v.get(k));
            face(c, p, col, 1f, x, y - s / 2, x + s, y, x, y + s / 2, x - s, y);
            face(c, p, col, .77f, x - s, y, x, y + s / 2, x, y + s * 1.5f, x - s, y + s);
            face(c, p, col, .62f, x, y + s / 2, x + s, y, x + s, y + s, x, y + s * 1.5f);
        }
    }
    private static void put(Map<List<Integer>, Character> v, int x, int y, int z, char c) { v.put(Arrays.asList(x, y, z), c); }
    private static int color(char c) {
        switch (c) { case 'g': return 0x68A843; case 'w': return 0x3B8CC9; case 'o': return 0xB88F5A; case 's': return 0xC8BA8E; case 'p': return 0xA6875A; case 'd': return 0x70482F;
            case 'y': return 0xD9B34A; case 'r': return 0xBB4A37; case 'k': return 0x5D402C; case 'l': return 0x247A34; default: return 0x37853C; }
    }
    private static void face(Canvas c, Paint p, int rgb, float f, float... q) {
        p.setColor(Color.rgb((int) (Color.red(rgb) * f), (int) (Color.green(rgb) * f), (int) (Color.blue(rgb) * f)));
        Path path = new Path(); path.moveTo(q[0], q[1]);
        for (int i = 2; i < q.length; i += 2) path.lineTo(q[i], q[i + 1]);
        c.drawPath(path, p);
    }
    /** Liquid glass panel: blurred scene, blue tint and a light rim. */
    public static class Glass extends LinearLayout {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final int tint;
        private final boolean wallpaper;
        /** Corner radius cap in view pixels; screens drawn without HubStage set it in dp. */
        public float radius = 58f;
        /** Dialogs float over the live screen, so they skip the baked blur and only tint what is behind. */
        public boolean sceneBlur = true;
        public Glass(Context c, AttributeSet a) { super(c, a); setWillNotDraw(false);
            boolean light = c.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE).getInt("theme_mode", 0) == 1;
            tint = light ? 0xC44F7EA6 : 0xD6365672;
            // With the user's own photo or video, the blurred island must not show through.
            wallpaper = new org.levimc.launcher.util.PersonalizationManager(c).hasBackgroundImage(); }
        @Override protected void onDraw(Canvas c) {
            float d = 1.5f, r = Math.min(radius, getHeight() / 2f);
            RectF box = new RectF(d, d, getWidth() - d, getHeight() - d);
            Path clip = new Path(); clip.addRoundRect(box, r, r, Path.Direction.CW);
            c.save(); c.clipPath(clip);
            if (blur != null && !wallpaper && sceneBlur) { int[] at = new int[2];
                for (View v = this; v.getId() != org.levimc.launcher.R.id.hub_root && v.getParent() instanceof View; v = (View) v.getParent()) { at[0] += v.getLeft(); at[1] += v.getTop(); }
                c.drawBitmap(blur, null, new RectF(-at[0], -at[1], blur.getWidth() * K - at[0], blur.getHeight() * K - at[1]), p); }
            c.drawColor(tint); c.restore();
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * d);
            p.setShader(new LinearGradient(0, 0, getWidth(), getHeight(), new int[]{0x99FFFFFF, 0x22FFFFFF, 0x55FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRoundRect(box, r, r, p); p.setShader(null); p.setStyle(Paint.Style.FILL);
        }
    }
}
