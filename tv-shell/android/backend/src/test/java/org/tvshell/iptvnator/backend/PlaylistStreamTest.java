package org.tvshell.iptvnator.backend;

import static org.tvshell.iptvnator.backend.TestMain.assertEquals;
import static org.tvshell.iptvnator.backend.TestMain.assertTrue;
import static org.tvshell.iptvnator.backend.WebBackendTest.body;
import static org.tvshell.iptvnator.backend.WebBackendTest.query;
import static org.tvshell.iptvnator.backend.WebBackendTest.register;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** The TV app's playlists, converted while they arrive. Synthetic data only. */
public class PlaylistStreamTest {

    private static WebBackend.Response playlist(WebBackend backend, String url) {
        return backend.handle("GET", "/parse", query("targetId", register(backend, url), "keepAlive", "1"), null);
    }

    private static String read(WebBackend.Response reply) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = reply.openBody()) {
            byte[] buffer = new byte[3];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** The record without what differs on every conversion: ids and timestamps. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> stable(String json) {
        Map<String, Object> record = (Map<String, Object>) Json.parse(json);
        assertEquals("one id", record.get("id"), record.get("_id"));
        assertTrue("stamped", String.valueOf(record.get("importDate")).matches("\\d{4}-\\d\\d-\\d\\dT.*Z"));
        assertEquals("used when imported", record.get("importDate"), record.get("lastUsage"));
        for (String key : new String[] { "id", "_id", "importDate", "lastUsage" }) record.remove(key);
        for (Object item : (List<Object>) ((Map<String, Object>) record.get("playlist")).get("items")) {
            assertTrue("item id", ((Map<String, Object>) item).remove("id") instanceof String);
        }
        return record;
    }

    private static String playlistText(int entries) {
        StringBuilder text = new StringBuilder("#EXTM3U\n");
        for (int i = 0; i < entries; i++) {
            text.append("#EXTINF:-1 group-title=\"Synthetic\",Synthetic Channel ").append(i).append('\n')
                .append("http://stream.example/live/").append(i).append(".ts\n");
        }
        return text.toString();
    }

    @SuppressWarnings("unchecked")
    public void testEveryFixtureConvertsAsTheBufferedPlaylistDoes() throws Exception {
        int checked = 0;
        for (String name : M3uParserTest.resource("index.txt").trim().split("\n")) {
            name = name.trim();
            if (name.isEmpty()) continue;
            String content = M3uParserTest.resource(name + ".m3u");
            boolean valid = Boolean.TRUE.equals(((Map<String, Object>) Json.parse(M3uParserTest.resource(name + ".expected.json"))).get("ok"));
            ProviderRelayTest.CannedFetcher fetcher = new ProviderRelayTest.CannedFetcher();
            fetcher.answer(content);
            WebBackend backend = new WebBackend(fetcher, "/api", true);
            String url = "http://playlist.example/fixtures/" + name + ".m3u";
            WebBackend.Response reply = playlist(backend, url);
            if (!valid) {
                assertEquals(name + " refused before the reply", 500, Integer.valueOf(reply.status));
                assertEquals(name + " answer", "{\"message\":\"Error, something went wrong\",\"status\":500}", reply.bodyText());
                assertEquals(name + " closed", 1, Integer.valueOf(fetcher.closed));
                continue;
            }
            assertTrue(name + " streamed", reply.bodyLength() < 0 && reply.headers.containsKey(ProviderRelay.REPLY_HEADER));
            Utf8Sink buffered = new Utf8Sink();
            PlaylistBuilder.write(content, PlaylistBuilder.lastUrlSegment(url), url, null, buffered);
            String difference = M3uParserTest.diff(stable(new String(buffered.toByteArray(), StandardCharsets.UTF_8)),
                stable(read(reply)), name);
            if (difference != null) throw new TestMain.AssertionFailed(difference);
            assertEquals(name + " closed", 1, Integer.valueOf(fetcher.closed));
            checked++;
        }
        assertTrue("fixtures converted: " + checked, checked >= 35);
    }

    public void testLargePlaylistsConvertInBatches() throws Exception {
        ProviderRelayTest.CannedFetcher fetcher = new ProviderRelayTest.CannedFetcher();
        fetcher.answer(playlistText(5000));
        WebBackend backend = new WebBackend(fetcher, "/api", true);
        WebBackend.Response reply = playlist(backend, "http://playlist.example/synthetic.m3u");
        @SuppressWarnings("unchecked")
        Map<String, Object> record = (Map<String, Object>) Json.parse(read(reply));
        assertEquals("count", 5000, ((Number) record.get("count")).intValue());
        assertEquals("title", "synthetic.m3u", record.get("title"));
        String log = Json.write(backend.log().toJson());
        assertTrue("logged: " + log, log.contains("parse playlist: converted 5000 entries into"));
    }

    public void testThePlaylistAndDocumentLimitsCutTheReply() throws Exception {
        // 6 KB of playlist: over a 4 KB limit as it arrives.
        ProviderRelayTest.CannedFetcher fetcher = new ProviderRelayTest.CannedFetcher();
        fetcher.answer(playlistText(100));
        fetcher.declared = -1;
        WebBackend backend = new WebBackend(fetcher, "/api", 4096L);
        assertCut(backend, playlist(backend, "http://playlist.example/synthetic.m3u"));

        // 3 KB of playlist within the limit, whose document is not.
        fetcher.answer(playlistText(45));
        assertTrue("playlist within the limit", fetcher.body.length < 4096);
        assertCut(backend, playlist(backend, "http://playlist.example/synthetic.m3u"));
        assertTrue("logged", Json.write(backend.log().toJson()).contains("cut short at this service\u2019s size limit"));
    }

    private static void assertCut(WebBackend backend, WebBackend.Response reply) throws IOException {
        try {
            read(reply);
            throw new TestMain.AssertionFailed("a cut playlist must break off");
        } catch (HttpFetcher.TooLargeException expected) {
            // broken off
        }
        String id = reply.headers.get(ProviderRelay.REPLY_HEADER);
        assertEquals("cut for size", Boolean.TRUE, body(backend.handle("GET", "/replies/" + id, null, null)).get("cutForSize"));
    }

    public void testADeclaredPlaylistOverTheLimitIsRefusedBeforeTheReply() {
        ProviderRelayTest.CannedFetcher fetcher = new ProviderRelayTest.CannedFetcher();
        fetcher.answer(playlistText(2));
        fetcher.declared = PlaylistStream.MAX_PLAYLIST_BYTES + 1;
        WebBackend backend = new WebBackend(fetcher, "/api", true);
        WebBackend.Response reply = playlist(backend, "http://playlist.example/synthetic.m3u");
        assertEquals("status", 413, Integer.valueOf(reply.status));
        assertEquals("code", "PROVIDER_RESPONSE_TOO_LARGE", body(reply).get("code"));
        assertEquals("closed", 1, Integer.valueOf(fetcher.closed));
    }

    public void testBodiesThatAreNoPlaylistAreRefusedBeforeTheReply() {
        ProviderRelayTest.CannedFetcher fetcher = new ProviderRelayTest.CannedFetcher();
        WebBackend backend = new WebBackend(fetcher, "/api", true);
        StringBuilder longLine = new StringBuilder("#EXTM3U ");
        while (longLine.length() <= PlaylistStream.MAX_LINE_CHARS) longLine.append("synthetic ");
        for (String body : new String[] { "<!doctype html><title>Synthetic</title>", "", longLine.toString() }) {
            fetcher.answer(body);
            WebBackend.Response reply = playlist(backend, "http://playlist.example/synthetic.m3u");
            assertEquals("refused", 500, Integer.valueOf(reply.status));
            assertTrue("answered whole", reply.bodyLength() >= 0);
        }
        assertEquals("every download closed", 3, Integer.valueOf(fetcher.closed));
        assertTrue("failures logged", Json.write(backend.log().toJson()).contains("parse playlist: failed after"));
    }

    public void testAPlaylistThatBreaksOffIsNotTakenForCut() throws Exception {
        ProviderRelayTest.CannedFetcher fetcher = new ProviderRelayTest.CannedFetcher();
        fetcher.answer(playlistText(3000));
        fetcher.declared = -1;
        fetcher.resetAtEnd = true;
        WebBackend backend = new WebBackend(fetcher, "/api", true);
        WebBackend.Response reply = playlist(backend, "http://playlist.example/synthetic.m3u");
        try {
            read(reply);
            throw new TestMain.AssertionFailed("a broken playlist must not end the reply");
        } catch (IOException expected) {
            assertTrue("not the size limit", !(expected instanceof HttpFetcher.TooLargeException));
        }
        assertEquals("not cut for size", Boolean.FALSE,
            body(backend.handle("GET", "/replies/" + reply.headers.get(ProviderRelay.REPLY_HEADER), null, null)).get("cutForSize"));
        assertTrue("logged", Json.write(backend.log().toJson()).contains("parse playlist: the provider stopped after"));
    }

    public void testLinesSplitAsTheBufferedParserSplitsThem() throws Exception {
        String text = "\uFEFFa\r\nb\rc\n\nd\r\n";
        PlaylistStream.Lines lines = new PlaylistStream.Lines(
            new java.io.ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        M3uParser.Lines expected = new M3uParser.Lines(text, 1);
        for (String line = expected.next(); line != null; line = expected.next()) assertEquals("line", line, lines.next());
        assertEquals("then none", null, lines.next());
    }
}
