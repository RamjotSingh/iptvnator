package org.tvshell.iptvnator.backend;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * The TV app's provider routes. A provider's JSON object or array is relayed into the reply's
 * {@code payload} as it arrives, so the shell never holds a catalog list: a 200,000-title movie
 * list is about 80 MB. Any other body, and every body of a whole-body request (Stalker endpoint
 * discovery), is parsed as {@link WebBackend#payloadOf} parses it, up to {@link #MAX_TEXT_BYTES}.
 * A playlist is converted while it arrives ({@link PlaylistStream}). Mirrors
 * apps/tv-webos-service (json-relay.ts, playlist-relay.ts, routes.ts, server.ts).
 *
 * A relay can only end early once it has started: its reply names itself in {@link #REPLY_HEADER},
 * and {@link #cutForSize} then tells the app whether the size limit cut it.
 */
final class ProviderRelay {
    static final String REPLY_HEADER = "X-Iptvnator-Reply";
    /** Bounds what the TV app must parse, as on webOS; the shell holds none of it. */
    static final long MAX_RESPONSE_BYTES = 128L * 1024 * 1024;
    /** Provider pages and messages that are not JSON lists stay small: one is parsed whole. */
    static final int MAX_TEXT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CUT_REPLIES = 32;
    private static final int CHUNK = 16 * 1024;
    private static final String JSON_TYPE = "application/json; charset=utf-8";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final byte[] BYTE_ORDER_MARK = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
    private static final byte[] SUFFIX = { '}' };

    private final HttpFetcher fetcher;
    private final long maxBytes;
    private final ServiceLog log;
    private final SecureRandom random = new SecureRandom();
    /** Ids of replies the size limit cut, oldest first. */
    private final Set<String> cut = new LinkedHashSet<String>();

    ProviderRelay(HttpFetcher fetcher, long maxBytes, ServiceLog log) {
        this.fetcher = fetcher;
        this.maxBytes = maxBytes;
        this.log = log;
    }

    /**
     * {@code {action, payload}} with the provider's answer, or its failure body
     * ({@code {message, status, code?}}); HTTP 200 either way, as the web backend answers.
     * With {@code whole}, the body is parsed, never relayed.
     */
    WebBackend.Response request(String name, String action, String url, Map<String, String> headers, int timeoutMs,
                                boolean whole) {
        ServiceLog.Request record = log.request(name);
        ProviderStream body;
        try {
            body = fetcher.open(url, headers, timeoutMs, maxBytes);
        } catch (ProviderException e) {
            return answer(record, "ERR_RESPONSE_TOO_LARGE".equals(e.code) ? tooLarge() : e.toErrorBody());
        }
        boolean relayed = false;
        try {
            Head head = new Head();
            boolean more;
            int first;
            do {
                more = head.fill(body);
                if (head.size > MAX_TEXT_BYTES) return answer(record, pageTooLarge());
                first = head.significant(!more);
            } while (first < 0 && more);
            if (!whole && (first == '{' || first == '[')) {
                WebBackend.Response reply = relay(record, action, head, body);
                relayed = true;
                return reply;
            }
            while (more) {
                more = head.fill(body);
                if (head.size > MAX_TEXT_BYTES) return answer(record, pageTooLarge());
            }
            String text = new String(head.bytes, 0, head.size, HttpFetcher.charsetOf(body.contentType()));
            return answer(record, reply(action, WebBackend.payloadOf(text)));
        } catch (HttpFetcher.TooLargeException e) {
            return answer(record, tooLarge());
        } catch (IOException e) {
            return answer(record, HttpFetcher.mapNetworkError(e).toErrorBody());
        } finally {
            if (!relayed) body.close();
        }
    }

    /** Whether the size limit cut this reply ({@code GET /replies/<id>}). */
    synchronized boolean cutForSize(String id) {
        return cut.contains(id);
    }

    /**
     * The playlist document, converted while the playlist arrives ({@link PlaylistStream}). A
     * failure before the reply starts is thrown, for the web backend's playlist answers.
     *
     * @throws M3uParser.InvalidPlaylistException when the body is no playlist
     */
    WebBackend.Response playlist(String url, Map<String, String> headers, int timeoutMs, String title, String userAgent)
            throws ProviderException {
        ServiceLog.Request record = log.request("parse playlist");
        ProviderStream body = fetcher.open(url, headers, timeoutMs, Math.min(maxBytes, PlaylistStream.MAX_PLAYLIST_BYTES));
        final String id = replyId();
        PlaylistStream stream = null;
        boolean handed = false;
        try {
            stream = new PlaylistStream(body, title, url, userAgent, maxBytes, record, () -> markCut(id));
            stream.readHeader();
            WebBackend.Response reply = WebBackend.Response.streamed(200, JSON_TYPE, stream);
            reply.headers.put(REPLY_HEADER, id);
            handed = true;
            return reply;
        } catch (HttpFetcher.TooLargeException e) {
            throw HttpFetcher.tooLarge();
        } catch (IOException e) {
            throw HttpFetcher.mapNetworkError(e);
        } finally {
            if (!handed && stream != null) stream.discard();
            else if (!handed) body.close();
        }
    }

    private String replyId() {
        byte[] id = new byte[8];
        random.nextBytes(id);
        StringBuilder hex = new StringBuilder(16);
        for (byte b : id) hex.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        return hex.toString();
    }

    private synchronized void markCut(String id) {
        cut.add(id);
        if (cut.size() > MAX_CUT_REPLIES) {
            Iterator<String> oldest = cut.iterator();
            oldest.next();
            oldest.remove();
        }
    }

    static Map<String, Object> tooLarge() {
        return failure(413, "Provider response exceeds the configured size limit", "PROVIDER_RESPONSE_TOO_LARGE");
    }

    /** Its own code: this page is no list, so no list size setting applies. */
    private static Map<String, Object> pageTooLarge() {
        return failure(413, "Provider page exceeds the size this service parses", "PROVIDER_PAGE_TOO_LARGE");
    }

    private static Map<String, Object> failure(int status, String message, String code) {
        Map<String, Object> body = Json.object();
        body.put("message", message);
        body.put("status", Integer.valueOf(status));
        body.put("code", code);
        return body;
    }

    private static Map<String, Object> reply(String action, Object payload) {
        Map<String, Object> out = Json.object();
        if (action != null) out.put("action", action);
        out.put("payload", payload);
        return out;
    }

    private static WebBackend.Response answer(ServiceLog.Request record, Map<String, Object> body) {
        record.answered(200, body);
        return WebBackend.json(200, body);
    }

    private WebBackend.Response relay(ServiceLog.Request record, String action, Head head, ProviderStream body) {
        String id = replyId();
        // `payload` is the reply's last key: the provider JSON takes the place of its value.
        StringBuilder prefix = new StringBuilder("{");
        if (action != null) prefix.append("\"action\":").append(Json.write(action)).append(',');
        prefix.append("\"payload\":");
        InputStream json = new SequenceInputStream(new ByteArrayInputStream(head.bytes, head.mark, head.size - head.mark), body);
        WebBackend.Response reply = WebBackend.Response.streamed(200, JSON_TYPE,
            new Relay(prefix.toString().getBytes(UTF8), json, body, id, record));
        reply.headers.put(REPLY_HEADER, id);
        return reply;
    }

    /** The body read up to its first significant byte, which decides whether it is relayed. */
    private static final class Head {
        byte[] bytes = new byte[8 * 1024];
        int size;
        /** The length of a leading byte order mark; -1 until known. */
        int mark = -1;
        private int at;

        /** Reads more of the body, at most one byte past the text limit; false at its end. */
        boolean fill(InputStream in) throws IOException {
            if (size == bytes.length) bytes = Arrays.copyOf(bytes, Math.min(bytes.length * 2, MAX_TEXT_BYTES + 1));
            int read = in.read(bytes, size, bytes.length - size);
            if (read == -1) return false;
            size += read;
            return true;
        }

        /** The first byte after a leading byte order mark and JSON whitespace; -1 while none has arrived. */
        int significant(boolean ended) {
            if (mark < 0) {
                int matched = 0;
                while (matched < BYTE_ORDER_MARK.length && matched < size && bytes[matched] == BYTE_ORDER_MARK[matched]) matched++;
                if (matched == size && matched < BYTE_ORDER_MARK.length && !ended) return -1;
                mark = matched == BYTE_ORDER_MARK.length ? matched : 0;
                at = mark;
            }
            while (at < size && (bytes[at] == ' ' || bytes[at] == '\t' || bytes[at] == '\n' || bytes[at] == '\r')) at++;
            return at < size ? bytes[at] & 0xff : -1;
        }
    }

    /**
     * The reply: its prefix, the provider JSON as it arrives, then the closing brace. A provider
     * failure fails the read, so the reply breaks off instead of ending.
     */
    private final class Relay extends InputStream {
        private final InputStream json;
        private final ProviderStream provider;
        private final String id;
        private final ServiceLog.Request record;
        private final JsonStrings strings = new JsonStrings();
        private final byte[] raw = new byte[CHUNK];
        private final byte[] escaped = new byte[CHUNK * JsonStrings.EXPANSION];
        private final byte[] single = new byte[1];
        private byte[] out;
        private int pos;
        private int end;
        private boolean jsonEnded;
        private boolean done;
        /** The outcome is logged once: relayed, cut or stopped, else the app left. */
        private boolean recorded;
        private boolean closed;

        Relay(byte[] prefix, InputStream json, ProviderStream provider, String id, ServiceLog.Request record) {
            this.json = json;
            this.provider = provider;
            this.id = id;
            this.record = record;
            out = prefix;
            end = prefix.length;
        }

        @Override
        public int read() throws IOException {
            return read(single, 0, 1) == -1 ? -1 : single[0] & 0xff;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            while (pos == end) {
                if (!advance()) return -1;
            }
            int count = Math.min(length, end - pos);
            System.arraycopy(out, pos, buffer, offset, count);
            pos += count;
            return count;
        }

        private boolean advance() throws IOException {
            if (done) return false;
            if (jsonEnded) {
                out = SUFFIX;
                pos = 0;
                end = SUFFIX.length;
                done = true;
                return true;
            }
            int read;
            try {
                read = json.read(raw, 0, raw.length);
            } catch (HttpFetcher.TooLargeException e) {
                // Kept before the reply breaks off, so the app can ask as soon as its reading fails.
                markCut(id);
                recorded = true;
                record.cutForSize(provider.count());
                throw e;
            } catch (IOException e) {
                recorded = true;
                record.stopped(provider.count(), HttpFetcher.codeOf(e));
                throw e;
            }
            if (read == -1) {
                jsonEnded = true;
                recorded = true;
                record.relayed(provider.count());
                pos = end = 0;
                return true;
            }
            out = escaped;
            pos = 0;
            end = strings.escape(raw, read, escaped);
            return true;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (!recorded) record.left(provider.count());
            try {
                json.close();
            } catch (IOException ignored) {
                // the provider stream is closed below
            }
            provider.close();
        }
    }

    /**
     * Escapes raw control characters inside JSON strings, which JSON.parse rejects and some
     * hand-made panel answers hold (a tab in a title). Valid JSON passes unchanged. UTF-8
     * multi-byte sequences never contain bytes below 0x20 or the quote and backslash bytes.
     */
    static final class JsonStrings {
        /** One input byte becomes at most six: {@code \u001f}. */
        static final int EXPANSION = 6;
        private static final byte[] HEX = "0123456789abcdef".getBytes(UTF8);
        private boolean inString;
        private boolean escaping;

        /** Writes the first {@code length} bytes of {@code in} to {@code out}; returns the bytes written. */
        int escape(byte[] in, int length, byte[] out) {
            int n = 0;
            for (int i = 0; i < length; i++) {
                byte b = in[i];
                if (!inString) {
                    if (b == '"') inString = true;
                } else if (escaping) {
                    escaping = false;
                } else if (b == '\\') {
                    escaping = true;
                } else if (b == '"') {
                    inString = false;
                } else if ((b & 0xff) < 0x20) {
                    n = control(b, out, n);
                    continue;
                }
                out[n++] = b;
            }
            return n;
        }

        private static int control(byte b, byte[] out, int n) {
            out[n++] = '\\';
            switch (b) {
                case '\b': out[n++] = 'b'; return n;
                case '\t': out[n++] = 't'; return n;
                case '\n': out[n++] = 'n'; return n;
                case '\f': out[n++] = 'f'; return n;
                case '\r': out[n++] = 'r'; return n;
                default:
                    out[n++] = 'u';
                    out[n++] = '0';
                    out[n++] = '0';
                    out[n++] = HEX[(b >> 4) & 0xf];
                    out[n++] = HEX[b & 0xf];
                    return n;
            }
        }
    }
}
