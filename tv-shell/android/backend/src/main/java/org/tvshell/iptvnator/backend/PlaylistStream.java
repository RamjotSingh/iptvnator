package org.tvshell.iptvnator.backend;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;

/**
 * The TV app's playlist document, converted while the M3U body arrives: the record
 * {@link PlaylistBuilder#write} builds, sent in batches, so neither the playlist nor its document
 * (a 200,000-entry playlist makes a 115 MB one) is held whole. Mirrors
 * apps/tv-webos-service/src/playlist-relay.ts. The header is read first ({@link #readHeader}),
 * while a body that is no playlist can still be answered with an error status; once the reply
 * has started, a failure fails the read, so the reply breaks off instead of ending.
 */
final class PlaylistStream extends InputStream {
    /** The playlist cap: the TV parses the document, about three times the playlist, whole. */
    static final long MAX_PLAYLIST_BYTES = 64L * 1024 * 1024;
    /** A longer line is no playlist line; the line being read is held whole. */
    static final int MAX_LINE_CHARS = 4 * 1024 * 1024;
    /** About this much of the document is converted before it is sent. */
    private static final int BATCH = 64 * 1024;

    private final ProviderStream provider;
    private final Lines lines;
    private final Utf8Sink sink = new Utf8Sink();
    private final PlaylistBuilder.RecordWriter record;
    private final M3uParser.Incremental parser;
    private final String url;
    private final String userAgent;
    private final long maxBytes;
    private final ServiceLog.Request log;
    private final Runnable cutForSize;
    private final byte[] single = new byte[1];
    private byte[] out = new byte[0];
    private int pos;
    private long sent;
    private boolean ended;
    /** The outcome is logged once: converted, cut or stopped, else the app left. */
    private boolean recorded;
    private boolean closed;

    PlaylistStream(ProviderStream provider, String title, String url, String userAgent, long maxBytes, ServiceLog.Request log,
                   Runnable cutForSize) {
        this.provider = provider;
        this.lines = new Lines(provider, HttpFetcher.charsetOf(provider.contentType()));
        this.record = new PlaylistBuilder.RecordWriter(title, sink);
        this.parser = new M3uParser.Incremental(record);
        this.url = url;
        this.userAgent = userAgent;
        this.maxBytes = maxBytes;
        this.log = log;
        this.cutForSize = cutForSize;
    }

    /**
     * Reads up to the playlist header, before the reply starts.
     *
     * @throws M3uParser.InvalidPlaylistException when the body is no playlist
     */
    void readHeader() throws IOException {
        while (!parser.started()) {
            String line;
            try {
                line = lines.next();
            } catch (LineTooLongException e) {
                throw new M3uParser.InvalidPlaylistException("Playlist is not valid");
            }
            if (line == null) parser.end();
            else parser.line(line);
        }
    }

    @Override
    public int read() throws IOException {
        return read(single, 0, 1) == -1 ? -1 : single[0] & 0xff;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        while (pos == out.length) {
            if (ended) return -1;
            convert();
        }
        int count = Math.min(length, out.length - pos);
        System.arraycopy(out, pos, buffer, offset, count);
        pos += count;
        return count;
    }

    /** Converts the next batch of the document, the last one once the playlist has ended. */
    private void convert() throws IOException {
        try {
            while (!ended && sink.length() < BATCH) {
                String line = lines.next();
                if (line == null) {
                    parser.end();
                    record.finish(url, userAgent);
                    ended = true;
                } else {
                    parser.line(line);
                }
            }
        } catch (HttpFetcher.TooLargeException e) {
            throw cut(e);
        } catch (IOException e) {
            throw stopped(e, HttpFetcher.codeOf(e));
        } catch (RuntimeException e) {
            throw stopped(new IOException("The playlist could not be converted", e), e.getClass().getSimpleName());
        }
        out = sink.drain();
        pos = 0;
        sent += out.length;
        // The TV parses the document whole: a longer one fails like the size limit.
        if (sent > maxBytes) throw cut(new HttpFetcher.TooLargeException());
        if (ended) {
            recorded = true;
            log.converted(record.count, sent);
        }
    }

    private IOException cut(HttpFetcher.TooLargeException e) {
        // Kept before the reply breaks off, so the app can ask as soon as its reading fails.
        cutForSize.run();
        recorded = true;
        log.cutForSize(provider.count());
        return e;
    }

    private IOException stopped(IOException e, String reason) {
        recorded = true;
        log.stopped(provider.count(), reason);
        return e;
    }

    /** Closes a conversion that never became a reply: nothing to log. */
    void discard() {
        recorded = true;
        close();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (!recorded) log.left(provider.count());
        provider.close();
    }

    /** The line limit was passed: not a playlist line. */
    static final class LineTooLongException extends IOException {
        private static final long serialVersionUID = 1L;

        LineTooLongException() {
            super("A playlist line is too long");
        }
    }

    /** The lines {@code split("\\r?\\n", -1)} gives, decoded as the body arrives; a leading BOM is dropped. */
    static final class Lines {
        private final Reader in;
        private final char[] buffer = new char[8 * 1024];
        private final StringBuilder line = new StringBuilder();
        private int pos;
        private int end;
        private boolean first = true;
        private boolean done;

        Lines(InputStream in, Charset charset) {
            this.in = new InputStreamReader(in, charset);
        }

        /** The next line without its terminator; null after the last one. */
        String next() throws IOException {
            if (done) return null;
            line.setLength(0);
            while (true) {
                if (pos == end) {
                    int read = in.read(buffer, 0, buffer.length);
                    if (read == -1) {
                        done = true;
                        return line.toString();
                    }
                    pos = 0;
                    end = read;
                    if (first) {
                        first = false;
                        if (buffer[0] == '\uFEFF') pos = 1;
                    }
                    continue;
                }
                int start = pos;
                while (pos < end && buffer[pos] != '\n') pos++;
                if (line.length() + (pos - start) > MAX_LINE_CHARS) throw new LineTooLongException();
                line.append(buffer, start, pos - start);
                if (pos < end) {
                    pos++;
                    int length = line.length();
                    // \r only as part of \r\n, as split("\\r?\\n") treats it.
                    if (length > 0 && line.charAt(length - 1) == '\r') line.setLength(length - 1);
                    return line.toString();
                }
            }
        }
    }
}
