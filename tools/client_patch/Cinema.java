package com.tgc.sky.ui;

import android.app.Activity;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

// Cinema video overlay: polls GET /cinema/state on the private server.
// When a show is playing, streams its HTTPS MP4 into a letterbox overlay
// above the game, seeked to the shared startedAt position (with sound).
// Stopping the show on the server closes the overlay; ✕ leaves locally.
// This is an overlay above the game, NOT the in-world cinema screen mesh.
public final class Cinema {
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService CONTROL = Executors.newSingleThreadExecutor();
    private static Activity foreground;
    private static Cinema active;
    private static String dismissed = ""; // url+startedAt the user closed locally

    private final Activity activity;
    private String showKey = "", title = "";
    private boolean polling, surfaceReady, prepared, playing;
    private MediaPlayer player;
    private FrameLayout overlay;
    private SurfaceView surface;
    private TextView caption;
    private long seekMs; // shared position to start from once prepared
    private final Runnable poll = this::poll;

    public static void login(String ticket) { restart(); }
    public static void resume(Activity activity) { foreground = activity; restart(); }
    public static void pause(Activity activity) {
        if (foreground != activity) return;
        foreground = null; restart();
    }
    private static void restart() {
        if (active != null) { active.close(); active = null; }
        if (foreground != null) {
            active = new Cinema(foreground);
            UI.post(active.poll);
        }
    }
    private Cinema(Activity activity) { this.activity = activity; }

    private void poll() {
        if (active != this || polling) return;
        polling = true;
        CONTROL.execute(() -> {
            try {
                JSONObject reply = CinemaIO.state();
                UI.post(() -> receive(reply));
            } catch (Exception error) {
                UI.post(() -> {
                    if (active != this) return;
                    polling = false;
                    UI.postDelayed(poll, 3000);
                });
            }
        });
    }
    private void receive(JSONObject reply) {
        if (active != this) return;
        polling = false;
        boolean on = reply.optBoolean("playing");
        String url = reply.optString("url");
        long startedAt = reply.optLong("startedAt"), now = reply.optLong("now");
        String key = url + "@" + startedAt;
        if (!on || url.isEmpty()) {
            if (!showKey.isEmpty()) finish();
            showKey = "";
        } else if (!key.equals(showKey) && !key.equals(dismissed)) {
            finish();
            showKey = key;
            title = reply.optString("title");
            seekMs = Math.max(0, now - startedAt);
            prepare(url);
        } else if (playing && player != null) {
            // Drift correction: stay within ~3s of the shared position.
            try {
                long target = Math.max(0, now - startedAt);
                if (Math.abs(player.getCurrentPosition() - target) > 3000)
                    player.seekTo((int) Math.min(target, Integer.MAX_VALUE));
            } catch (RuntimeException ignored) {}
        }
        UI.postDelayed(poll, 3000);
    }

    private void prepare(String url) {
        try {
            Uri uri = Uri.parse(url);
            if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null)
                throw new IllegalArgumentException("https only");
            showOverlay();
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            player.setOnPreparedListener(p -> {
                if (p != player) return;
                prepared = true;
                fitSurface(p.getVideoWidth(), p.getVideoHeight());
                int duration = p.getDuration();
                if (duration <= 0 || duration > 3 * 3600000) { finish(); return; }
                if (surfaceReady) startPlayback();
            });
            player.setOnCompletionListener(p -> { if (p == player) finish(); });
            player.setOnErrorListener((p, what, extra) -> {
                if (p == player) finish();
                return true;
            });
            player.setOnInfoListener((p, what, extra) -> {
                if (caption != null && what == MediaPlayer.MEDIA_INFO_BUFFERING_START)
                    caption.setText("缓冲中… " + title);
                if (caption != null && what == MediaPlayer.MEDIA_INFO_BUFFERING_END)
                    caption.setText(title);
                return true;
            });
            // Progressive HTTPS streaming; the video host must support range
            // requests for seeking to the shared position.
            player.setDataSource(activity, uri);
            if (surfaceReady) player.setSurface(surface.getHolder().getSurface());
            player.prepareAsync();
        } catch (Exception error) {
            if (active == this) finish();
        }
    }
    private void startPlayback() {
        if (player == null || playing) return;
        try {
            if (seekMs > 300 && seekMs < player.getDuration())
                player.seekTo((int) seekMs);
            duckGame(1f);
            player.start();
            playing = true;
            if (caption != null) caption.setText(title);
        } catch (RuntimeException error) { finish(); }
    }

    private void showOverlay() {
        ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
        overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(activity);
        overlay.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        caption = new TextView(activity);
        caption.setTextColor(Color.WHITE);
        caption.setTextSize(15);
        caption.setPadding(24, 16, 24, 16);
        caption.setText("🎬 " + title + "  （点右上角 ✕ 关闭）");
        overlay.addView(caption, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        TextView close = new TextView(activity);
        close.setText("✕");
        close.setTextColor(Color.WHITE);
        close.setTextSize(26);
        close.setPadding(28, 14, 28, 14);
        close.setOnClickListener(v -> { dismissed = showKey; finish(); });
        overlay.addView(close, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
        surface.setOnClickListener(v -> { // tap video: local pause/resume (will desync)
            if (player == null || !playing) return;
            try {
                if (player.isPlaying()) { player.pause(); caption.setText("已暂停（本地） " + title); }
                else { player.start(); caption.setText(title); }
            } catch (IllegalStateException ignored) {}
        });
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                if (player != null) {
                    player.setSurface(holder.getSurface());
                    if (prepared) startPlayback();
                }
            }
            public void surfaceChanged(SurfaceHolder holder, int f, int w, int h) {}
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                if (player != null) player.setSurface(null);
            }
        });
        decor.addView(overlay, new ViewGroup.LayoutParams(-1, -1));
    }
    private void fitSurface(int vw, int vh) {
        if (overlay == null || surface == null || vw <= 0 || vh <= 0) return;
        int ow = overlay.getWidth(), oh = overlay.getHeight();
        if (ow <= 0 || oh <= 0) return;
        float scale = Math.min((float) ow / vw, (float) oh / vh);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.round(vw * scale), Math.round(vh * scale), Gravity.CENTER);
        surface.setLayoutParams(lp);
    }

    // Reuse Radio's native FMOD duck hook. Requires Radio.duck to be
    // package-private instead of private (one-word fork change).
    private void duckGame(float amount) {
        try {
            System.loadLibrary("radio_gain");
            Radio.duck(amount);
        } catch (LinkageError ignored) {}
    }
    private void finish() {
        if (playing) duckGame(0f);
        playing = false; prepared = false;
        if (player != null) player.release();
        player = null;
        if (overlay != null && overlay.getParent() instanceof ViewGroup)
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        overlay = null; surface = null; caption = null;
    }
    private void close() {
        UI.removeCallbacks(poll);
        finish();
        showKey = "";
    }
}
