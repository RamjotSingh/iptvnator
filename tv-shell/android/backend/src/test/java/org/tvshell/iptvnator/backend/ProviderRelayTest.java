package org.tvshell.iptvnator.backend;

import static org.tvshell.iptvnator.backend.TestMain.assertEquals;
import static org.tvshell.iptvnator.backend.TestMain.assertTrue;
import static org.tvshell.iptvnator.backend.WebBackendTest.body;
import static org.tvshell.iptvnator.backend.WebBackendTest.query;
import static org.tvshell.iptvnator.backend.WebBackendTest.register;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/** The TV app's catalog relay; mirrors apps/tv-webos-service json-relay and server specs. Synthetic data only. */
public class ProviderRelayTest {

    /** Answers every request with one canned provider response. */
    static final class CannedFetcher extends HttpFetcher {
        final List<String> urls = new ArrayList<String>();
        byte[] body = new byte[0];
        /** -2: the body's own length; -1: not declared. */
        long declared = -2;
        String encoding;
        /** Fails the read where the body ends, instead of ending it. */
        boolean resetAtEnd;
        int closed;

        void answer(String text) {
            body = text.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        protected ProviderResponse openResponse(URL url, Map<String, String> headers, int timeoutMs, Cancellation cancellation) {
            urls.add(url.toString());
            final byte[] bytes = body;
            return new ProviderResponse() {
                @Override public int status() { return 200; }
                @Override public String message() { return "OK"; }
                @Override public String header(String name) {
                    if (name.equalsIgnoreCase("Content-Encoding")) return encoding;
                    return name.equalsIgnoreCase("Content-Type") ? "application/json" : null;
                }
                @Override public long contentLength() { return declared == -2 ? bytes.length : declared; }
                @Override public InputStream body() {
                    return new InputStream() {
                        private int at;

                        @Override public int read() throws IOException {
                            if (at < bytes.length) return bytes[at++] & 0xff;
                            if (resetAtEnd) throw new IOException("Connection reset");
                            return -1;
                        }

                        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                            if (length == 0) return 0;
                            if (at == bytes.length) return read();
                            // Arrives in small pieces, as from a network.
                            int count = Math.min(Math.min(length, 7), bytes.length - at);
                            System.arraycopy(bytes, at, buffer, offset, count);
                            at += count;
                            return count;
                        }
                    };
                }
                @Override public void close() { closed++; }
            };
        }
    }

    private static WebBackend tvBackend(CannedFetcher fetcher, long limit) {
        return new WebBackend(fetcher, "/api", limit);
    }

    private static WebBackend.Response movies(WebBackend backend) {
        String target = register(backend, "http://xtream.example/");
        return backend.handle("GET", "/xtream", query("targetId", target, "action", "get_vod_streams", "username", "synthetic-user",
            "password", "synthetic-pass"), null);
    }

    /** The relayed reply read to its end; an IOException when it breaks off. */
    private static String read(WebBackend.Response reply) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = reply.openBody()) {
            byte[] buffer = new byte[5];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String logText(WebBackend backend) {
        return Json.write(backend.log().toJson());
    }

    public void testJsonListsAreRelayedAsTheyArrive() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer("\uFEFF \n[{\"name\":\"Synthetic Movie\",\"stream_id\":1}]");
        WebBackend backend = tvBackend(fetcher, 1 << 20);
        WebBackend.Response reply = movies(backend);
        assertEquals("size unknown: relayed", Long.valueOf(-1), Long.valueOf(reply.bodyLength()));
        assertTrue("reply id", reply.headers.get(ProviderRelay.REPLY_HEADER).matches("[0-9a-f]{16}"));
        assertEquals("byte order mark dropped, provider bytes kept",
            "{\"action\":\"get_vod_streams\",\"payload\": \n[{\"name\":\"Synthetic Movie\",\"stream_id\":1}]}", read(reply));
        assertEquals("provider connection closed", 1, Integer.valueOf(fetcher.closed));
        assertTrue("credentials reach the provider only", fetcher.urls.get(0).contains("username=synthetic-user"));
        String log = logText(backend);
        assertTrue("relay logged: " + log, log.contains("xtream get_vod_streams: relayed 0.0 MB"));
        assertTrue("no credential in the log", !log.contains("synthetic-user") && !log.contains("synthetic-pass"));
    }

    public void testRawControlCharactersInStringsAreEscaped() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer("[{\"plot\":\"q\\\"\tr\\\\\ns\"},\n{\"n\":\"\u0001\u00e9\"}]");
        String text = read(movies(tvBackend(fetcher, 1 << 20)));
        assertEquals("escaped inside strings only",
            "{\"action\":\"get_vod_streams\",\"payload\":[{\"plot\":\"q\\\"\\tr\\\\\\ns\"},\n{\"n\":\"\\u0001\u00e9\"}]}", text);
        assertTrue("valid JSON", Json.validate(text));

        // Valid JSON passes unchanged, whatever the chunking.
        String valid = "{\"a\":\"x\\\\\",\"b\":[\"\\\"\",\"\u00e9\\u0007\"],\"c\":null}";
        byte[] in = valid.getBytes(StandardCharsets.UTF_8);
        ProviderRelay.JsonStrings strings = new ProviderRelay.JsonStrings();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] escaped = new byte[ProviderRelay.JsonStrings.EXPANSION];
        for (byte b : in) out.write(escaped, 0, strings.escape(new byte[] { b }, 1, escaped));
        assertEquals("unchanged", valid, new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    public void testOtherAnswersAreParsedWhole() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        WebBackend backend = tvBackend(fetcher, 1 << 20);
        String[][] cases = {
            { "Synthetic refusal.", "\"Synthetic refusal.\"" },
            { "\uFEFF\"synthetic\"", "\"synthetic\"" },
            { " null ", "null" },
            { "", "\"\"" },
        };
        for (String[] item : cases) {
            fetcher.answer(item[0]);
            WebBackend.Response reply = movies(backend);
            assertTrue("not relayed: " + item[0], reply.bodyLength() >= 0 && !reply.headers.containsKey(ProviderRelay.REPLY_HEADER));
            assertEquals("payload of " + item[0], "{\"action\":\"get_vod_streams\",\"payload\":" + item[1] + "}", reply.bodyText());
        }
        assertEquals("every provider connection closed", Integer.valueOf(cases.length), Integer.valueOf(fetcher.closed));
        assertTrue("logged", logText(backend).contains("with a reply that is not a JSON list"));
    }

    public void testLargeTextPagesAreRefused() {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.body = new byte[ProviderRelay.MAX_TEXT_BYTES + 1];
        Arrays.fill(fetcher.body, (byte) 'x');
        fetcher.declared = -1;
        WebBackend backend = tvBackend(fetcher, ProviderRelay.MAX_RESPONSE_BYTES);
        Map<String, Object> failure = body(movies(backend));
        assertEquals("code", "PROVIDER_PAGE_TOO_LARGE", failure.get("code"));
        assertEquals("status", 413, ((Number) failure.get("status")).intValue());
        assertEquals("closed", 1, Integer.valueOf(fetcher.closed));
    }

    public void testADeclaredSizeOverTheLimitIsRefusedBeforeReading() {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer("[1]");
        fetcher.declared = 2048;
        WebBackend backend = tvBackend(fetcher, 1024);
        WebBackend.Response reply = movies(backend);
        assertTrue("answered, not relayed", reply.bodyLength() >= 0);
        Map<String, Object> failure = body(reply);
        assertEquals("code", "PROVIDER_RESPONSE_TOO_LARGE", failure.get("code"));
        assertEquals("status", 413, ((Number) failure.get("status")).intValue());
        assertEquals("message", "Provider response exceeds the configured size limit", failure.get("message"));
        assertTrue("logged: " + logText(backend), logText(backend).contains("failed after"));
    }

    private static String list(int items) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < items; i++) json.append(i == 0 ? "" : ",").append("{\"stream_id\":").append(i).append('}');
        return json.append(']').toString();
    }

    public void testAListCutAtTheLimitBreaksOffAndIsRemembered() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer(list(200));
        fetcher.declared = -1;
        WebBackend backend = tvBackend(fetcher, 1024);
        WebBackend.Response reply = movies(backend);
        String id = reply.headers.get(ProviderRelay.REPLY_HEADER);
        try {
            read(reply);
            throw new TestMain.AssertionFailed("a cut relay must break off");
        } catch (HttpFetcher.TooLargeException expected) {
            // the reply never ends cleanly
        }
        assertEquals("cut for size", Boolean.TRUE, body(backend.handle("GET", "/replies/" + id, null, null)).get("cutForSize"));
        assertEquals("unknown reply", Boolean.FALSE, body(backend.handle("GET", "/replies/0000000000000000", null, null)).get("cutForSize"));
        assertTrue("logged", logText(backend).contains("cut short at this service\u2019s size limit"));
        assertEquals("closed once", 1, Integer.valueOf(fetcher.closed));

        List<String> ids = new ArrayList<String>();
        for (int i = 0; i < 33; i++) {
            WebBackend.Response next = movies(backend);
            ids.add(next.headers.get(ProviderRelay.REPLY_HEADER));
            try {
                read(next);
            } catch (HttpFetcher.TooLargeException expected) {
                // cut
            }
        }
        assertEquals("the oldest is forgotten", Boolean.FALSE, body(backend.handle("GET", "/replies/" + ids.get(0), null, null)).get("cutForSize"));
        assertEquals("the latest is kept", Boolean.TRUE, body(backend.handle("GET", "/replies/" + ids.get(32), null, null)).get("cutForSize"));
    }

    public void testAListThatBreaksOffIsNotTakenForCut() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer(list(20));
        fetcher.declared = fetcher.body.length + 10;
        WebBackend backend = tvBackend(fetcher, 1 << 20);
        for (int round = 0; round < 2; round++) {
            WebBackend.Response reply = movies(backend);
            try {
                read(reply);
                throw new TestMain.AssertionFailed("a short body must not end the reply");
            } catch (IOException expected) {
                assertTrue("not the size limit", !(expected instanceof HttpFetcher.TooLargeException));
            }
            assertEquals("not cut for size", Boolean.FALSE,
                body(backend.handle("GET", "/replies/" + reply.headers.get(ProviderRelay.REPLY_HEADER), null, null)).get("cutForSize"));
            fetcher.declared = -1;
            fetcher.resetAtEnd = true;
        }
        String log = logText(backend);
        assertTrue("short body logged: " + log, log.contains("the provider stopped after") && log.contains("(EIO)"));
        assertTrue("reset logged: " + log, log.contains("(ECONNRESET)"));
    }

    public void testCompressedListsAreRelayedDecoded() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        String json = list(50);
        ByteArrayOutputStream gzip = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gzip)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        fetcher.body = gzip.toByteArray();
        fetcher.encoding = "gzip";
        assertEquals("decoded", "{\"action\":\"get_vod_streams\",\"payload\":" + json + "}", read(movies(tvBackend(fetcher, 1 << 20))));

        // Without its end, a compressed list breaks off.
        fetcher.body = Arrays.copyOf(gzip.toByteArray(), gzip.size() - 8);
        try {
            read(movies(tvBackend(fetcher, 1 << 20)));
            throw new TestMain.AssertionFailed("a truncated gzip list must break off");
        } catch (IOException expected) {
            // broken off
        }
    }

    public void testStalkerListsAreRelayedAndDiscoveryProbesParsed() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer("{\"js\":{\"data\":[{\"id\":\"1\",\"name\":\"Synthetic Channel\"}]}}");
        WebBackend backend = tvBackend(fetcher, 1 << 20);
        String target = register(backend, "http://stalker.example/stalker_portal/c/");
        WebBackend.Response list = backend.handle("GET", "/stalker", query("targetId", target, "action", "get_all_channels", "type", "itv",
            "macAddress", "00:1A:79:00:00:01", "token", "synthetic-token"), null);
        assertTrue("relayed", list.bodyLength() < 0);
        assertEquals("payload", "{\"action\":\"get_all_channels\",\"payload\":{\"js\":{\"data\":[{\"id\":\"1\",\"name\":\"Synthetic Channel\"}]}}}",
            read(list));
        WebBackend.Response probe = backend.handle("GET", "/stalker", query("targetId", target, "action", "get_genres", "type", "itv",
            "macAddress", "00:1A:79:00:00:01", "skipConnectionGuard", "true"), null);
        assertTrue("probe parsed whole", probe.bodyLength() >= 0);
        assertTrue("probe payload", probe.bodyText().contains("\"payload\":{\"js\":{\"data\":"));
        String log = logText(backend);
        assertTrue("names only: " + log, log.contains("stalker itv/get_all_channels: relayed") && !log.contains("00:1A:79")
            && !log.contains("synthetic-token"));
    }

    public void testTheAppLeavingMidRelayIsLogged() throws Exception {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer(list(20));
        WebBackend backend = tvBackend(fetcher, 1 << 20);
        InputStream reply = movies(backend).openBody();
        assertTrue("reads", reply.read(new byte[40]) > 0);
        reply.close();
        reply.close();
        assertEquals("closed once", 1, Integer.valueOf(fetcher.closed));
        assertTrue("logged", logText(backend).contains("the app left after"));
    }

    public void testThePwaBackendNeverRelays() {
        CannedFetcher fetcher = new CannedFetcher();
        fetcher.answer(list(3));
        WebBackend backend = new WebBackend(fetcher, "/api");
        WebBackend.Response reply = movies(backend);
        assertTrue("buffered", reply.bodyLength() >= 0 && !reply.headers.containsKey(ProviderRelay.REPLY_HEADER));
        assertEquals("payload", "{\"action\":\"get_vod_streams\",\"payload\":" + list(3) + "}", reply.bodyText());
        assertEquals("no log", 404, Integer.valueOf(backend.handle("GET", "/log", null, null).status));
        assertEquals("no replies", 404, Integer.valueOf(backend.handle("GET", "/replies/0000000000000000", null, null).status));
        assertTrue("no service log", backend.log() == null);
    }

    public void testTheServiceLogNamesRequestsAndKeepsTheLatest() {
        Map<String, String> query = WebBackend.firstValues(query("action", "get_vod_streams", "username", "synthetic-user"));
        assertEquals("xtream", "xtream get_vod_streams", ServiceLog.requestName("xtream", query));
        assertEquals("account", "xtream account", ServiceLog.requestName("xtream", WebBackend.firstValues(query("action", "a b"))));
        assertEquals("stalker", "stalker vod/get_ordered_list",
            ServiceLog.requestName("stalker", WebBackend.firstValues(query("type", "vod", "action", "get_ordered_list"))));
        assertEquals("parse", "parse playlist", ServiceLog.requestName("parse", query));
        ServiceLog log = new ServiceLog();
        for (int i = 0; i < ServiceLog.LIMIT + 5; i++) log.info("synthetic event " + i);
        @SuppressWarnings("unchecked")
        List<Object> entries = (List<Object>) log.toJson().get("entries");
        assertEquals("bounded", Integer.valueOf(ServiceLog.LIMIT), Integer.valueOf(entries.size()));
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) entries.get(0);
        assertEquals("oldest dropped", "synthetic event 5", first.get("text"));
        assertEquals("level", "info", first.get("level"));
        assertTrue("time", first.get("at") instanceof Long);
    }
}
