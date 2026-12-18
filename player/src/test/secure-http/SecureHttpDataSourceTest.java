package cn.olfact.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Standalone JVM regression for SecureHttpDataSource's 206 handling.
 *
 * <p>Runs with real Media3 datasource/common jars and a tiny raw HTTP server on loopback. The
 * runner is {@code player/src/test/secure-http/run-secure-http-tests.ps1}; Android/Media3
 * dependencies not exercised here are limited to the small stubs in {@code stubs/}.
 */
public class SecureHttpDataSourceTest {
    private static final long UNSET = C.LENGTH_UNSET;
    private static final long TOTAL = 100L;
    private static final byte[] FULL = fullBytes();

    @Test
    public void acceptsCorrect206AtPositionZero() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-9/100", "10", slice(FULL, 0, 9)))) {
            HttpDataSource dataSource = newDataSource();
            try {
                assertEquals(10L, dataSource.open(spec(server.url(), 0, 10)));
                assertEquals(206, dataSource.getResponseCode());
                assertArrayEquals(slice(FULL, 0, 9), readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
            assertEquals("bytes=0-9", server.lastRange());
        }
    }

    @Test
    public void acceptsCorrect206ForSeek() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 40-59/100", "20", slice(FULL, 40, 59)))) {
            HttpDataSource dataSource = newDataSource();
            try {
                assertEquals(20L, dataSource.open(spec(server.url(), 40, 20)));
                assertArrayEquals(slice(FULL, 40, 59), readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
            assertEquals("bytes=40-59", server.lastRange());
        }
    }

    @Test
    public void accepts206ClippedAtKnownEnd() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 90-99/100", "10", slice(FULL, 90, 99)))) {
            HttpDataSource dataSource = newDataSource();
            try {
                // Requested 90..109 but the resource ends at 99; HTTP returns the clipped range.
                assertEquals(10L, dataSource.open(spec(server.url(), 90, 20)));
                assertArrayEquals(slice(FULL, 90, 99), readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
            assertEquals("bytes=90-109", server.lastRange());
        }
    }

    @Test
    public void accepts206WithUnknownTotal() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-9/*", "10", slice(FULL, 0, 9)))) {
            HttpDataSource dataSource = newDataSource();
            try {
                assertEquals(10L, dataSource.open(spec(server.url(), 0, 10)));
                assertArrayEquals(slice(FULL, 0, 9), readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
        }
    }

    @Test
    public void accepts206WithoutContentLengthWhenCloseDelimited() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-9/100", null, slice(FULL, 0, 9)))) {
            HttpDataSource dataSource = newDataSource();
            try {
                assertEquals(10L, dataSource.open(spec(server.url(), 0, 10)));
                assertArrayEquals(slice(FULL, 0, 9), readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
        }
    }

    @Test
    public void accepts206WholeResourceWhenLengthIsUnset() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-99/100", "100", FULL))) {
            HttpDataSource dataSource = newDataSource();
            try {
                // position=0 with unknown length sends no Range header; a 206 must still be exact.
                assertEquals(TOTAL, dataSource.open(spec(server.url(), 0, UNSET)));
                assertArrayEquals(FULL, readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
            assertNull(server.lastRange());
        }
    }

    @Test
    public void acceptsFull200() throws Exception {
        try (TestServer server = new TestServer(range -> full200())) {
            HttpDataSource dataSource = newDataSource();
            try {
                assertEquals(TOTAL, dataSource.open(spec(server.url(), 0, UNSET)));
                assertEquals(200, dataSource.getResponseCode());
                assertArrayEquals(FULL, readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
            assertNull(server.lastRange());
        }
    }

    @Test
    public void acceptsFull200WhenServerIgnoresRange() throws Exception {
        try (TestServer server = new TestServer(range -> full200())) {
            HttpDataSource dataSource = newDataSource();
            try {
                // Existing 200 fallback: seek by skipping, without changing that path.
                assertEquals(10L, dataSource.open(spec(server.url(), 30, 10)));
                assertEquals(200, dataSource.getResponseCode());
                assertArrayEquals(slice(FULL, 30, 39), readAll(dataSource));
            } finally {
                closeQuietly(dataSource);
            }
            assertEquals("bytes=30-39", server.lastRange());
        }
    }

    @Test
    public void rejects206WithWrongStartAtPositionZero() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 1-10/100", "10", slice(FULL, 1, 10)))) {
            assertOpenRejected(server, 0, 10);
        }
    }

    @Test
    public void rejects206WithWrongStartWhenSeeking() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 9-18/100", "10", slice(FULL, 9, 18)))) {
            assertOpenRejected(server, 10, 10);
        }
    }

    @Test
    public void rejects206WithShortEnd() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-4/100", "5", slice(FULL, 0, 4)))) {
            assertOpenRejected(server, 0, 10);
        }
    }

    @Test
    public void rejects206WithLongEnd() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-19/100", "20", slice(FULL, 0, 19)))) {
            assertOpenRejected(server, 0, 10);
        }
    }

    @Test
    public void rejects206WithUnknownTotalAndShortEnd() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-4/*", "5", slice(FULL, 0, 4)))) {
            assertOpenRejected(server, 0, 10);
        }
    }

    @Test
    public void rejects206WithShortEndWhenLengthIsUnset() throws Exception {
        try (TestServer server = new TestServer(range ->
                response206("bytes 0-89/100", "90", slice(FULL, 0, 89)))) {
            assertOpenRejected(server, 0, UNSET);
        }
    }

    @Test
    public void rejects206WithoutContentRange() throws Exception {
        try (TestServer server = new TestServer(range ->
                RawResponse.status(206)
                        .header("Content-Length", "10")
                        .body(slice(FULL, 0, 9)))) {
            assertOpenRejected(server, 0, 10);
        }
    }

    @Test
    public void rejects206WithMalformedContentRange() throws Exception {
        String[] badHeaders = {
            "bytes 0-9",
            "bytes 0-9/abc",
            "bytes 0-9/",
            "bytes 0-9/5",
            "bytes 9-0/100",
            "bytes -1-9/100",
            "items 0-9/100",
            "bytes 0-9/100, bytes 0-9/100",
        };
        for (String badHeader : badHeaders) {
            try (TestServer server = new TestServer(range ->
                    response206(badHeader, "10", slice(FULL, 0, 9)))) {
                assertOpenRejected(server, 0, 10, badHeader);
            }
        }
    }

    @Test
    public void rejects206WhenTotalChangesAfterFullResponse() throws Exception {
        try (TestServer server = new TestServer(range -> {
            if (range == null) return full200();
            return response206("bytes 10-19/120", "10", slice(FULL, 10, 19));
        })) {
            HttpDataSource dataSource = newDataSource();
            try {
                // First a complete 200 confirms the resource total (100).
                assertEquals(TOTAL, dataSource.open(spec(server.url(), 0, UNSET)));
                assertArrayEquals(FULL, readAll(dataSource));
                dataSource.close();
                // A later seek claiming total=120 must not be accepted.
                assertOpenRejected(dataSource, server.url(), 10, 10);
            } finally {
                closeQuietly(dataSource);
            }
        }
    }

    @Test
    public void rejects206WhenTotalChangesAfterPartialResponse() throws Exception {
        try (TestServer server = new TestServer(range -> {
            if ("bytes=0-9".equals(range)) {
                return response206("bytes 0-9/100", "10", slice(FULL, 0, 9));
            }
            return response206("bytes 10-19/120", "10", slice(FULL, 10, 19));
        })) {
            HttpDataSource dataSource = newDataSource();
            try {
                // A previous 206 also confirms total=100 for this resource.
                assertEquals(10L, dataSource.open(spec(server.url(), 0, 10)));
                assertArrayEquals(slice(FULL, 0, 9), readAll(dataSource));
                dataSource.close();
                assertOpenRejected(dataSource, server.url(), 10, 10);
            } finally {
                closeQuietly(dataSource);
            }
        }
    }

    @Test
    public void rejects206WhenKnownTotalIsReplacedByUnknownTotal() throws Exception {
        try (TestServer server = new TestServer(range -> {
            if (range == null) return full200();
            return response206("bytes 10-19/*", "10", slice(FULL, 10, 19));
        })) {
            HttpDataSource dataSource = newDataSource();
            try {
                assertEquals(TOTAL, dataSource.open(spec(server.url(), 0, UNSET)));
                assertArrayEquals(FULL, readAll(dataSource));
                dataSource.close();
                assertOpenRejected(dataSource, server.url(), 10, 10);
            } finally {
                closeQuietly(dataSource);
            }
        }
    }

    @Test
    public void rejects206WithContentLengthMismatch() throws Exception {
        for (String contentLength : new String[] {"8", "12", "-1", "ten"}) {
            int bodyLength = "8".equals(contentLength) ? 8 : 10;
            try (TestServer server = new TestServer(range ->
                    response206("bytes 0-9/100", contentLength,
                            slice(FULL, 0, bodyLength - 1)))) {
                assertOpenRejected(server, 0, 10, "Content-Length=" + contentLength);
            }
        }
    }

    @Test
    public void rejects206WhenCloseDelimitedBodyIsShort() throws Exception {
        try (TestServer server = new TestServer(range ->
                // No Content-Length: the only body boundary is connection close, and it is short.
                response206("bytes 0-9/100", null, slice(FULL, 0, 3)))) {
            HttpDataSource dataSource = newDataSource();
            try {
                assertEquals(10L, dataSource.open(spec(server.url(), 0, 10)));
                try {
                    readAll(dataSource);
                    fail("truncated 206 body must fail instead of returning EOF");
                } catch (IOException expected) {
                    assertTrue("expected HttpDataSourceException, got " + expected,
                            expected instanceof HttpDataSource.HttpDataSourceException);
                    assertEquals(HttpDataSource.HttpDataSourceException.TYPE_READ,
                            ((HttpDataSource.HttpDataSourceException) expected).type);
                }
            } finally {
                closeQuietly(dataSource);
            }
        }
    }

    // ---------- helpers ----------

    private static HttpDataSource newDataSource() {
        DataSource dataSource = new SecureHttpDataSource.Factory(
                null, 5_000, 5_000, Collections.emptyMap()).createDataSource();
        return (HttpDataSource) dataSource;
    }

    private static DataSpec spec(String url, long position, long length) {
        return new DataSpec(Uri.parse(url), position, length);
    }

    private static byte[] fullBytes() {
        byte[] bytes = new byte[(int) TOTAL];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i * 31 + 7);
        }
        return bytes;
    }

    /** Inclusive slice; tests only pass valid, non-negative indexes. */
    private static byte[] slice(byte[] source, int start, int endInclusive) {
        byte[] out = new byte[endInclusive - start + 1];
        System.arraycopy(source, start, out, 0, out.length);
        return out;
    }

    private static RawResponse full200() {
        return RawResponse.status(200)
                .header("Content-Length", String.valueOf(FULL.length))
                .body(FULL);
    }

    private static RawResponse response206(
            String contentRange, String contentLength, byte[] body) {
        RawResponse response = RawResponse.status(206)
                .header("Content-Range", contentRange);
        if (contentLength != null) response.header("Content-Length", contentLength);
        return response.body(body);
    }

    private static byte[] readAll(DataSource dataSource) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[7];
        while (true) {
            int read = dataSource.read(buffer, 0, buffer.length);
            if (read == C.RESULT_END_OF_INPUT) break;
            if (read <= 0) throw new AssertionError("read returned " + read);
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static void assertOpenRejected(TestServer server, long position, long length)
            throws Exception {
        HttpDataSource dataSource = newDataSource();
        try {
            assertOpenRejected(dataSource, server.url(), position, length, server.lastRange());
        } finally {
            closeQuietly(dataSource);
        }
    }

    private static void assertOpenRejected(
            TestServer server, long position, long length, String context) throws Exception {
        HttpDataSource dataSource = newDataSource();
        try {
            assertOpenRejected(dataSource, server.url(), position, length, context);
        } finally {
            closeQuietly(dataSource);
        }
    }

    private static void assertOpenRejected(
            HttpDataSource dataSource, String url, long position, long length) throws Exception {
        assertOpenRejected(dataSource, url, position, length, "");
    }

    private static void assertOpenRejected(
            HttpDataSource dataSource, String url, long position, long length, String context)
            throws Exception {
        try {
            dataSource.open(spec(url, position, length));
            fail("206 should have been rejected: " + context);
        } catch (IOException expected) {
            assertTrue("expected HttpDataSourceException, got " + expected,
                    expected instanceof HttpDataSource.HttpDataSourceException);
            assertEquals("wrong error type for " + context,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    ((HttpDataSource.HttpDataSourceException) expected).type);
        }
    }

    private static void closeQuietly(HttpDataSource dataSource) {
        try {
            dataSource.close();
        } catch (IOException ignored) {
            // best-effort cleanup in tests
        }
    }

    /** One loopback HTTP/1.1 response, written verbatim and then closed. */
    private static final class RawResponse {
        private final int status;
        private final String reason;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private byte[] body = new byte[0];

        private RawResponse(int status, String reason) {
            this.status = status;
            this.reason = reason;
        }

        static RawResponse status(int status) {
            switch (status) {
                case 200:
                    return new RawResponse(status, "OK");
                case 206:
                    return new RawResponse(status, "Partial Content");
                default:
                    return new RawResponse(status, "Test Response");
            }
        }

        RawResponse header(String name, String value) {
            headers.put(name, value);
            return this;
        }

        RawResponse body(byte[] body) {
            this.body = body;
            return this;
        }

        byte[] toBytes() {
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
            for (Map.Entry<String, String> header : headers.entrySet()) {
                head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            byte[] headBytes = head.toString().getBytes(StandardCharsets.ISO_8859_1);
            byte[] out = new byte[headBytes.length + body.length];
            System.arraycopy(headBytes, 0, out, 0, headBytes.length);
            System.arraycopy(body, 0, out, headBytes.length, body.length);
            return out;
        }
    }

    /**
     * Deliberately tiny raw server: JDK HttpServer overwrites Content-Length headers and cannot
     * express the mismatched/close-delimited responses these tests need.
     */
    private static final class TestServer implements AutoCloseable {
        interface Responder {
            RawResponse respond(String rangeHeader);
        }

        private final ServerSocket serverSocket;
        private final Thread thread;
        private final Responder responder;
        private final List<String> rangeHeaders =
                Collections.synchronizedList(new ArrayList<>());
        private volatile boolean closed;

        TestServer(Responder responder) throws IOException {
            this.responder = responder;
            this.serverSocket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            this.thread = new Thread(this::serve, "secure-http-test-server");
            this.thread.setDaemon(true);
            this.thread.start();
        }

        String url() {
            return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/media.bin";
        }

        String lastRange() {
            synchronized (rangeHeaders) {
                return rangeHeaders.isEmpty() ? null : rangeHeaders.get(rangeHeaders.size() - 1);
            }
        }

        private void serve() {
            while (!closed) {
                try (Socket socket = serverSocket.accept()) {
                    socket.setSoTimeout(5_000);
                    InputStream in = socket.getInputStream();
                    String range = rangeHeaderOf(readHeaders(in));
                    rangeHeaders.add(range);
                    RawResponse response = responder.respond(range);
                    OutputStream out = socket.getOutputStream();
                    out.write(response.toBytes());
                    out.flush();
                } catch (SocketException e) {
                    if (closed) return;
                } catch (IOException ignored) {
                    // A client rejecting the response disconnects mid-body; not a test failure.
                } catch (RuntimeException e) {
                    // Make responder bugs visible without hanging the client.
                    if (!closed) e.printStackTrace();
                }
            }
        }

        private static String readHeaders(InputStream in) throws IOException {
            ByteArrayOutputStream header = new ByteArrayOutputStream();
            int state = 0;
            while (state < 4) {
                int b = in.read();
                if (b < 0) throw new EOFException("connection closed before request headers");
                header.write(b);
                if (header.size() > 65_536) throw new IOException("request headers too large");
                if ((state == 0 || state == 2) && b == '\r') {
                    state++;
                } else if ((state == 1 || state == 3) && b == '\n') {
                    state++;
                } else {
                    state = b == '\r' ? 1 : 0;
                }
            }
            return header.toString(StandardCharsets.ISO_8859_1);
        }

        private static String rangeHeaderOf(String headerText) {
            String range = null;
            for (String line : headerText.split("\r\n")) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).equalsIgnoreCase("Range")) {
                    range = line.substring(colon + 1).trim();
                }
            }
            return range;
        }

        @Override
        public void close() {
            closed = true;
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // closing the fixture
            }
            thread.interrupt();
            try {
                thread.join(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
