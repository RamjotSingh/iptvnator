package org.tvshell.iptvnator.backend;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.regex.Pattern;

/**
 * Serves the IPTVnator TV app (the {@code tv/} directory: the {@code dist/apps/tv} build) on
 * Android TV and Fire TV. The app is laid out on a 1920 x 1080 canvas, so {@code index.html}
 * gets a layout viewport of {@link #LAYOUT_WIDTH} CSS px with the page scale pinned to the
 * screen, as the PWA's TV layout does. Nothing else is injected: the app has its own remote
 * navigation and finds the backend through the service description the shell publishes.
 */
public final class TvAppSite implements StaticSite {

    public static final int LAYOUT_WIDTH = 1920;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    /** Vite names its bundles {@code assets/<name>-<8 character hash>.<ext>}. */
    private static final Pattern HASHED_ASSET = Pattern.compile("^/assets/[A-Za-z0-9_.-]+-[A-Za-z0-9_-]{8}\\.(?:js|css)$");

    private final ShellSite.AssetSource assets;
    private volatile int screenWidth;

    public TvAppSite(ShellSite.AssetSource assets) {
        this.assets = assets;
    }

    /** The TV app always uses its own canvas width. */
    @Override
    public void setLayoutWidth(int layoutWidth) {
    }

    @Override
    public void setScreenWidth(int screenWidth) {
        this.screenWidth = screenWidth;
    }

    @Override
    public ShellSite.Resource serve(String path) throws IOException {
        if (path == null || path.isEmpty()) path = "/";
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        if (path.contains("..")) return text(403, "forbidden");
        if (path.equals("/") || path.equals("/index.html")) {
            byte[] index = assets.read("tv/index.html");
            if (index == null) return text(503, "The IPTVnator TV app is missing from the APK (tv/index.html)");
            String html = new String(index, UTF8).replaceFirst("<meta name=\"viewport\"[^>]*>",
                "<meta name=\"viewport\" content=\"" + ShellSite.viewport(LAYOUT_WIDTH, screenWidth) + "\">");
            return new ShellSite.Resource(200, ShellSite.mimeFor("index.html"), html.getBytes(UTF8), "no-store");
        }
        byte[] data = path.endsWith("/") ? null : assets.read("tv/" + path.substring(1));
        if (data == null) return text(404, "not found");
        String cache = HASHED_ASSET.matcher(path).matches() ? "public, max-age=31536000, immutable" : "no-store";
        return new ShellSite.Resource(200, ShellSite.mimeFor(path), data, cache);
    }

    private static ShellSite.Resource text(int status, String message) {
        return new ShellSite.Resource(status, "text/plain; charset=utf-8", message.getBytes(UTF8), "no-store");
    }
}
