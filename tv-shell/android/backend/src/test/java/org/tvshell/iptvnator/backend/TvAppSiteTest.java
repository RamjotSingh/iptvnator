package org.tvshell.iptvnator.backend;

import static org.tvshell.iptvnator.backend.TestMain.assertEquals;
import static org.tvshell.iptvnator.backend.TestMain.assertTrue;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

public class TvAppSiteTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String INDEX = "<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"UTF-8\" />\n"
        + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\" />\n<title>IPTVnator TV</title>\n"
        + "<script defer src=\"./assets/index-Lj4KtSDm.js\"></script>\n</head>\n<body><div id=\"app\"></div></body>\n</html>";

    static TvAppSite site() {
        final Map<String, byte[]> files = new HashMap<String, byte[]>();
        files.put("tv/index.html", INDEX.getBytes(UTF8));
        files.put("tv/assets/index-Lj4KtSDm.js", "console.log(1)".getBytes(UTF8));
        files.put("tv/tmdb-logo.svg", "<svg/>".getBytes(UTF8));
        files.put("www/index.html", "pwa".getBytes(UTF8));
        return new TvAppSite(new ShellSite.AssetSource() {
            @Override
            public byte[] read(String relativePath) {
                return files.get(relativePath);
            }
        });
    }

    public void testIndexPinsTheTvCanvasToTheScreen() throws IOException {
        TvAppSite site = site();
        site.setScreenWidth(960);
        ShellSite.Resource index = site.serve("/");
        String html = new String(index.body, UTF8);
        assertEquals("status", Integer.valueOf(200), Integer.valueOf(index.status));
        assertEquals("type", "text/html; charset=utf-8", index.contentType);
        assertTrue("1920 px canvas at half scale", html.contains(
            "<meta name=\"viewport\" content=\"width=1920, initial-scale=0.5, minimum-scale=0.5, maximum-scale=0.5\">"));
        assertTrue("no tv.js", !html.contains("tvshell/tv.js"));
        assertTrue("bundle kept", html.contains("./assets/index-Lj4KtSDm.js"));
        assertEquals("index not cached", "no-store", index.cacheControl);
        site.setLayoutWidth(1280);
        assertTrue("the canvas ignores the PWA layout width",
            new String(site.serve("/index.html?x=1").body, UTF8).contains("content=\"width=1920, initial-scale=0.5"));
    }

    public void testUnknownScreenKeepsTheCanvasWidthOnly() throws IOException {
        String html = new String(site().serve("/").body, UTF8);
        assertTrue("width only", html.contains("<meta name=\"viewport\" content=\"width=1920\">"));
    }

    public void testFilesComeFromTheTvDirectoryOnly() throws IOException {
        ShellSite.Resource bundle = site().serve("/assets/index-Lj4KtSDm.js");
        assertEquals("bundle", Integer.valueOf(200), Integer.valueOf(bundle.status));
        assertEquals("bundle type", "application/javascript; charset=utf-8", bundle.contentType);
        assertEquals("hashed bundle is immutable", "public, max-age=31536000, immutable", bundle.cacheControl);
        ShellSite.Resource logo = site().serve("/tmdb-logo.svg");
        assertEquals("logo", Integer.valueOf(200), Integer.valueOf(logo.status));
        assertEquals("unhashed file is not cached", "no-store", logo.cacheControl);
        assertEquals("no SPA fallback", Integer.valueOf(404), Integer.valueOf(site().serve("/movies").status));
        assertEquals("directory", Integer.valueOf(404), Integer.valueOf(site().serve("/assets/").status));
        assertEquals("traversal", Integer.valueOf(403), Integer.valueOf(site().serve("/../www/index.html").status));
    }

    public void testMissingBundleExplainsItself() throws IOException {
        TvAppSite empty = new TvAppSite(new ShellSite.AssetSource() {
            @Override
            public byte[] read(String relativePath) {
                return null;
            }
        });
        ShellSite.Resource index = empty.serve("/");
        assertEquals("status", Integer.valueOf(503), Integer.valueOf(index.status));
        assertTrue("message", new String(index.body, UTF8).contains("tv/index.html"));
    }
}
