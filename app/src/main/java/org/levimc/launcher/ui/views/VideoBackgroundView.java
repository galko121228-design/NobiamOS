package org.levimc.launcher.ui.views;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

/** Muted, looping, center-cropped video wallpaper. */
public class VideoBackgroundView extends TextureView implements TextureView.SurfaceTextureListener {
    private final String path;
    private MediaPlayer player;
    private Surface surface;
    private boolean prepared;

    public VideoBackgroundView(Context context, String path) {
        super(context);
        this.path = path;
        setSurfaceTextureListener(this);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
        try {
            surface = new Surface(texture);
            player = new MediaPlayer();
            player.setDataSource(path);
            player.setSurface(surface);
            player.setLooping(true);
            player.setVolume(0f, 0f);
            player.setOnVideoSizeChangedListener((mp, vw, vh) -> crop());
            player.setOnPreparedListener(mp -> {
                prepared = true;
                if (getWindowVisibility() == View.VISIBLE) mp.start();
            });
            player.prepareAsync();
        } catch (Exception e) {
            release();
        }
    }

    private void crop() {
        if (player == null || getWidth() == 0 || getHeight() == 0) return;
        float vw = player.getVideoWidth(), vh = player.getVideoHeight();
        if (vw == 0 || vh == 0) return;
        float scale = Math.max(getWidth() / vw, getHeight() / vh);
        Matrix m = new Matrix();
        m.setScale(vw * scale / getWidth(), vh * scale / getHeight(), getWidth() / 2f, getHeight() / 2f);
        setTransform(m);
    }

    private void release() {
        prepared = false;
        if (player != null) { player.release(); player = null; }
        if (surface != null) { surface.release(); surface = null; }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (player == null || !prepared) return;
        if (visibility == View.VISIBLE) player.start(); else player.pause();
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { crop(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { release(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) { }
}
