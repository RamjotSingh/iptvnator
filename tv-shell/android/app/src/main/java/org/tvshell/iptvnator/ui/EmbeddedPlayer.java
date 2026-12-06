package org.tvshell.iptvnator.ui;

import android.app.Activity;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.WebView;
import android.widget.FrameLayout;

import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.tvshell.iptvnator.backend.HttpFetcher;
import org.tvshell.iptvnator.backend.TvAppSite;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import okhttp3.HttpUrl;

/**
 * The TV app's player on Android TV and Fire TV: Media3 drawing on a SurfaceView behind the
 * WebView, which turns transparent while the picture shows. The page keeps its own controls. It
 * sends {@code ["media", ...]} commands for the session it loaded (load, play, pause, seek, stop
 * and the video's box in CSS px) and receives snapshots of this player as
 * {@code iptvnator:android-media} events (libs/tv/data-access/src/android-video.ts).
 */
@OptIn(markerClass = UnstableApi.class)
final class EmbeddedPlayer {
    /** The TV app's page background ({@code --tv-bg}); the window shows it around the picture. */
    static final int PAGE_BACKGROUND = Color.rgb(0x0b, 0x0f, 0x0e);
    private static final long TICK_MS = 250;

    private final Activity activity;
    private final WebView webView;
    private final PlayerView view;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExoPlayer player;
    private double session = Double.NaN;
    private HttpUrl stream;
    private boolean hls;
    private boolean seeking;
    private double seekId;
    private JSONObject error;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            publish();
            if (player != null && player.isPlaying()) handler.postDelayed(this, TICK_MS);
        }
    };
    private final Player.Listener listener = new Player.Listener() {
        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            handler.removeCallbacks(tick);
            if (isPlaying) handler.postDelayed(tick, TICK_MS);
            publish();
        }

        @Override
        public void onPlaybackStateChanged(int state) {
            if (state != Player.STATE_BUFFERING) seeking = false;
            // A browser's video element pauses at its end, so seeking back does not resume it.
            if (state == Player.STATE_ENDED) player.setPlayWhenReady(false);
            publish();
        }

        @Override
        public void onPositionDiscontinuity(Player.PositionInfo from, Player.PositionInfo to, int reason) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK && player.getPlaybackState() != Player.STATE_BUFFERING) {
                seeking = false;
            }
            publish();
        }

        @Override
        public void onTracksChanged(Tracks tracks) {
            if (unsupported(tracks, C.TRACK_TYPE_VIDEO) || unsupported(tracks, C.TRACK_TYPE_AUDIO)) {
                fail(4, "UNSUPPORTED_TRACKS");
            }
        }

        @Override
        public void onPlayerError(PlaybackException failure) {
            if (!hls && failure.getCause() instanceof UnrecognizedInputFormatException) {
                // A manifest may be served behind an extensionless URL or a redirect. The retry
                // keeps the page's play request: a pause in between would reach the page.
                hls = true;
                prepare(player.getPlayWhenReady());
                return;
            }
            fail(mediaErrorCode(failure.errorCode), failure.getErrorCodeName());
        }
    };

    EmbeddedPlayer(Activity activity, FrameLayout root, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        view = new PlayerView(activity);
        view.setUseController(false);
        view.setFocusable(false);
        view.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        view.setShutterBackgroundColor(Color.BLACK);
        view.setBackgroundColor(Color.BLACK);
        view.setVisibility(View.GONE);
        root.setBackgroundColor(PAGE_BACKGROUND);
        webView.setBackgroundColor(PAGE_BACKGROUND);
        // Behind the WebView: the SurfaceView punches a hole that the page leaves transparent.
        root.addView(view, 0, new FrameLayout.LayoutParams(0, 0));
    }

    /** A {@code ["media", command, ...]} message from the page's trusted main frame. */
    void handle(List<?> args) {
        String command = args.size() > 1 && args.get(1) instanceof String ? (String) args.get(1) : "";
        switch (command) {
            case "load":
                if (args.size() == 3 && args.get(2) instanceof Map<?, ?>) load((Map<?, ?>) args.get(2));
                break;
            case "stop":
                if (args.size() == 3 && !Double.isNaN(number(args.get(2)))) stop(number(args.get(2)));
                break;
            case "play":
                if (current(args, 3) && player != null) {
                    int state = player.getPlaybackState();
                    if (state == Player.STATE_IDLE && error == null) player.prepare();
                    // A browser's video element plays an ended stream again from its start.
                    if (state == Player.STATE_ENDED) player.seekToDefaultPosition();
                    player.setPlayWhenReady(true);
                    publish();
                }
                break;
            case "pause":
                if (current(args, 3) && player != null) {
                    player.setPlayWhenReady(false);
                    publish();
                }
                break;
            case "seek":
                double seconds = args.size() == 5 ? number(args.get(3)) : Double.NaN;
                if (current(args, 5) && player != null && seconds >= 0) {
                    seekId = number(args.get(4));
                    seeking = true;
                    player.seekTo(Math.round(seconds * 1000));
                    publish();
                }
                break;
            case "rect":
                if (args.size() == 6) rect(number(args.get(2)), number(args.get(3)), number(args.get(4)), number(args.get(5)));
                break;
            default:
                break;
        }
    }

    private void load(Map<?, ?> request) {
        HttpUrl url = request.get("url") instanceof String ? HttpUrl.parse((String) request.get("url")) : null;
        double next = number(request.get("session"));
        if (Double.isNaN(next)) return;
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty()) {
            // Another scheme, or credentials in the address, which a browser's video element
            // refuses too: the page shows its playback error instead of waiting for media.
            clear(next);
            fail(4, "UNSUPPORTED_ADDRESS");
            return;
        }
        session = next;
        stream = url;
        error = null;
        seeking = false;
        seekId = 0;
        hls = url.encodedPath().toLowerCase(Locale.ROOT).endsWith(".m3u8");
        if (player == null) {
            // Media3's exception logging can include signed media URLs.
            Log.setLogLevel(Log.LOG_LEVEL_OFF);
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(activity)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
            player = new ExoPlayer.Builder(activity, renderers)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setUsePlatformDiagnostics(false)
                .build();
            player.addListener(listener);
            view.setPlayer(player);
        }
        prepare(false);
    }

    /** Opens {@link #stream}; the page's play command starts it, unless a retry keeps playing. */
    private void prepare(boolean playWhenReady) {
        MediaItem.Builder item = new MediaItem.Builder().setUri(stream.toString());
        if (hls) item.setMimeType(MimeTypes.APPLICATION_M3U8);
        // Some panels refuse generic clients; the backend's provider requests use the same agent.
        OkHttpDataSource.Factory data = new OkHttpDataSource.Factory(NativePlaybackRequest.client(stream, null))
            .setUserAgent(HttpFetcher.DEFAULT_USER_AGENT);
        player.setMediaSource(new DefaultMediaSourceFactory(data).createMediaSource(item.build()));
        player.setPlayWhenReady(playWhenReady);
        player.prepare();
        publish();
    }

    /** Forgets the stream: the page's session {@code next} starts without one. */
    private void clear(double next) {
        session = next;
        stream = null;
        error = null;
        seeking = false;
        seekId = 0;
        handler.removeCallbacks(tick);
        if (player != null) {
            player.stop();
            player.clearMediaItems();
        }
        hide();
    }

    private void stop(double next) {
        clear(next);
        publish();
    }

    private void fail(int code, String name) {
        try {
            error = new JSONObject().put("code", code).put("name", name);
        } catch (JSONException ignored) {
            return;
        }
        if (player != null) player.stop();
        publish();
    }

    /** The video's box in CSS px of the TV app's 1920 px layout; an empty box hides the picture. */
    private void rect(double x, double y, double width, double height) {
        if (stream == null || !(width > 0 && height > 0) || Double.isNaN(x) || Double.isNaN(y)) {
            hide();
            return;
        }
        double scale = webView.getWidth() / (double) TvAppSite.LAYOUT_WIDTH;
        FrameLayout.LayoutParams box = new FrameLayout.LayoutParams(
            (int) Math.round(width * scale), (int) Math.round(height * scale));
        box.leftMargin = webView.getLeft() + (int) Math.round(x * scale);
        box.topMargin = webView.getTop() + (int) Math.round(y * scale);
        view.setLayoutParams(box);
        if (view.getVisibility() != View.VISIBLE) {
            view.setVisibility(View.VISIBLE);
            webView.setBackgroundColor(Color.TRANSPARENT);
        }
    }

    private void hide() {
        if (view.getVisibility() == View.GONE) return;
        view.setVisibility(View.GONE);
        webView.setBackgroundColor(PAGE_BACKGROUND);
    }

    /** The app left the screen; the page sees the pause in the next snapshot. */
    void onPause() {
        if (player == null) return;
        player.setPlayWhenReady(false);
        publish();
    }

    /** A new document starts without media: forget the old page's session. */
    void reset() {
        stop(Double.NaN);
    }

    void release() {
        handler.removeCallbacks(tick);
        if (player == null) return;
        view.setPlayer(null);
        player.release();
        player = null;
    }

    private void publish() {
        if (Double.isNaN(session) || activity.isDestroyed()) return;
        JSONObject state = new JSONObject();
        try {
            state.put("session", session).put("seekId", seekId).put("seeking", seeking).put("error", error == null ? JSONObject.NULL : error);
            int playback = player == null || stream == null ? Player.STATE_IDLE : player.getPlaybackState();
            state.put("state", playback == Player.STATE_BUFFERING ? "buffering" : playback == Player.STATE_READY ? "ready"
                : playback == Player.STATE_ENDED ? "ended" : "idle");
            boolean active = playback != Player.STATE_IDLE;
            long duration = active ? player.getDuration() : C.TIME_UNSET;
            state.put("playWhenReady", active && player.getPlayWhenReady())
                .put("playing", active && player.isPlaying())
                .put("position", active ? player.getCurrentPosition() / 1000.0 : 0)
                .put("duration", duration == C.TIME_UNSET ? -1 : duration / 1000.0)
                .put("live", active && player.isCurrentMediaItemLive())
                .put("seekable", active && player.isCurrentMediaItemSeekable() && duration != C.TIME_UNSET
                    ? new JSONArray().put(0).put(duration / 1000.0) : JSONObject.NULL);
        } catch (JSONException e) {
            return;
        }
        webView.evaluateJavascript("window.dispatchEvent(new CustomEvent('iptvnator:android-media',{detail:" + state + "}))", null);
    }

    private boolean current(List<?> args, int size) {
        return args.size() == size && number(args.get(2)) == session;
    }

    private static boolean unsupported(Tracks tracks, int type) {
        return tracks.containsType(type) && !tracks.isTypeSupported(type, true);
    }

    /** The HTML MediaError code the page's player expects: network, decode or unsupported source. */
    private static int mediaErrorCode(int code) {
        if (code >= 2000 && code < 3000) return 2;
        if (code >= 4000 && code < 6000) return 3;
        return 4;
    }

    private static double number(Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
    }
}
