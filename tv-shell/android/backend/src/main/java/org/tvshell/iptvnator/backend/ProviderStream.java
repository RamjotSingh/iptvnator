package org.tvshell.iptvnator.backend;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * A provider answer's decoded body, read as it arrives ({@link HttpFetcher#open}). Reading fails
 * rather than ends when the body passes its limit ({@link HttpFetcher.TooLargeException}), stops
 * before its declared length, or is compressed and lacks its end: a cut body never looks whole.
 */
public final class ProviderStream extends InputStream {
    private final HttpFetcher.ProviderResponse response;
    private final HttpFetcher.EncodedBody wire;
    private final InputStream body;
    /** The declared size of a plain body; -1 when unknown or compressed. */
    private final long declared;
    private final long limit;
    private final byte[] singleByte = new byte[1];
    private long count;
    private boolean ended;
    private boolean closed;

    ProviderStream(HttpFetcher.ProviderResponse response, long limit) throws IOException {
        this.response = response;
        this.limit = limit;
        long size = response.contentLength();
        if (size > limit) throw new HttpFetcher.TooLargeException();
        String encoding = response.header("Content-Encoding");
        encoding = encoding == null ? "" : encoding.toLowerCase(Locale.ROOT);
        boolean gzip = encoding.contains("gzip");
        boolean compressed = gzip || encoding.contains("deflate");
        InputStream raw = response.body();
        wire = compressed ? new HttpFetcher.EncodedBody(raw, size, limit) : null;
        // A gzip header is read here; when it fails, closing the response closes the raw body.
        body = wire == null ? raw : gzip ? new GZIPInputStream(wire) : new InflaterInputStream(wire);
        declared = compressed ? -1 : size;
    }

    /** The provider's Content-Type, or null. */
    public String contentType() {
        return response.header("Content-Type");
    }

    /** Decoded bytes read so far. */
    public long count() {
        return count;
    }

    @Override
    public int read() throws IOException {
        return read(singleByte, 0, 1) == -1 ? -1 : singleByte[0] & 0xff;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (ended) return -1;
        if (length == 0) return 0;
        int read = body.read(buffer, offset, length);
        if (read == -1) {
            if (declared >= 0 && count != declared) throw new IOException("Incomplete provider response");
            if (wire != null) wire.requireComplete();
            ended = true;
            return -1;
        }
        count += read;
        if (count > limit) throw new HttpFetcher.TooLargeException();
        return read;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            body.close();
        } catch (IOException ignored) {
            // closing the response below releases the connection either way
        }
        response.close();
    }
}
