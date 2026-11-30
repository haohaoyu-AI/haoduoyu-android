package xyz.haoduoyu.personal.offline;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

import static org.junit.Assert.*;

/** Every connection and cookie is synthetic. These tests never open a socket or CookieManager. */
public final class AndroidApiTransportCsvTest {
    private static final String PUBLIC = "{\"data\":{\"id\":\"public-business\",\"publicBusiness\":true}}";
    private static final String ADMIN = "{\"data\":{\"id\":\"synthetic-admin\",\"username\":\"synthetic\",\"csrfToken\":\"synthetic-csrf\"}}";
    private static final byte[] CSV = ("\ufeff\"id\",\"account_name\",\"platform\",\"title\",\"url\",\"published_at\",\"started_at\",\"duration_seconds\",\"production_mode\",\"summary\",\"notes\"\r\n"
            + "\"1\",\"测试🐟\",\"知乎\",\"'=1+1,\"\"quote\"\"\",\"\",\"\",\"\",\"\",\"\",\"line\r\nnext\",\"\"").getBytes(StandardCharsets.UTF_8);

    @Test public void readPreservesHtmlRateLimitAndRetryAfter() throws Exception {
        Harness h = new Harness();
        ApiClient client = new ApiClient(h.transport);
        byte[] html = "<!doctype html><title>Too many requests</title>".getBytes(StandardCharsets.UTF_8);
        h.add(429, html).header("Retry-After", "12");
        ApiClient.ApiException limited = assertThrows(ApiClient.ApiException.class, client::me);
        assertEquals(429, limited.status);
        assertEquals("HTTP_429", limited.code);
        assertEquals(12000, limited.retryAfterMillis);
    }

    @Test public void readRetainsStructuredErrorsAndRejectsNonJsonSuccess() throws Exception {
        Harness h = new Harness();
        ApiClient client = new ApiClient(h.transport);
        h.add(403, "{\"error\":{\"code\":\"DENIED_BY_WORKSPACE\"}}".getBytes(StandardCharsets.UTF_8));
        ApiClient.ApiException denied = assertThrows(ApiClient.ApiException.class, client::me);
        assertEquals("DENIED_BY_WORKSPACE", denied.code);

        h.add(200, "<html>Unexpected page</html>".getBytes(StandardCharsets.UTF_8));
        assertThrows(ApiClient.TransportException.class, client::me);
    }

    @Test public void refusesUnverifiedIdentityBeforeOpeningAnyConnection() throws Exception {
        Harness h = new Harness();
        expectIo(() -> h.transport.readPublicationCsv(1024));
        assertTrue(h.opened.isEmpty());
        assertEquals(0, h.cookies.reads);
    }

    @Test public void usesOnlyFixedRouteAndPinnedCookieAndReturnsExactOriginalBytes() throws Exception {
        Harness h = new Harness();
        h.cookies.value = "synthetic-session=first";
        h.authenticate(PUBLIC);
        h.cookies.value = "synthetic-session=changed";
        Reply reply = h.add(200, CSV).header("Content-Type", "text/csv; charset=utf-8")
                .header("Content-Length", Integer.toString(CSV.length)).header("Set-Cookie", "synthetic-session=must-not-save");
        byte[] result = h.transport.readPublicationCsv(CSV.length);
        assertArrayEquals(CSV, result);
        assertNotSame(CSV, result);
        FakeHttpsConnection connection = h.opened.get(1);
        assertEquals("https://haoduoyu.xyz/api/v1/export", connection.getURL().toString());
        assertEquals("GET", connection.getRequestMethod());
        assertEquals("text/csv", connection.getRequestProperty("Accept"));
        assertEquals("identity", connection.getRequestProperty("Accept-Encoding"));
        assertEquals("no-cache", connection.getRequestProperty("Cache-Control"));
        assertEquals("synthetic-session=first", connection.getRequestProperty("Cookie"));
        assertNull(connection.getRequestProperty("Authorization"));
        assertNull(connection.getRequestProperty("Origin"));
        assertNull(connection.getRequestProperty("X-CSRF-Token"));
        assertNull(connection.getRequestProperty("X-Public-Business"));
        assertFalse(connection.getInstanceFollowRedirects());
        assertFalse(connection.getDoOutput());
        assertFalse(connection.getUseCaches());
        assertEquals(10000, connection.getConnectTimeout());
        assertEquals(15000, connection.getReadTimeout());
        assertEquals(1, h.cookies.reads);
        assertEquals(0, h.cookies.writes);
        assertEquals(0, h.cookies.flushes);
        assertEquals(0, connection.written.size());
        assertTrue(connection.disconnected);
        assertTrue(reply.closed);
    }

    @Test public void verifiedPublicModeWorksWithoutCookieAndAdminNeedsItsPinnedCookie() throws Exception {
        Harness publicRead = new Harness();
        publicRead.cookies.value = null;
        publicRead.authenticate(PUBLIC);
        publicRead.csv();
        assertArrayEquals(CSV, publicRead.transport.readPublicationCsv(CSV.length));
        assertNull(publicRead.opened.get(1).getRequestProperty("Cookie"));
        Harness admin = new Harness();
        admin.authenticate(ADMIN);
        admin.csv();
        assertArrayEquals(CSV, admin.transport.readPublicationCsv(CSV.length));
        Harness absentCookie = new Harness();
        absentCookie.cookies.value = null;
        absentCookie.authenticate(ADMIN);
        expectIo(() -> absentCookie.transport.readPublicationCsv(CSV.length));
        assertEquals(1, absentCookie.opened.size());
    }

    @Test public void malformedOrIncompleteIdentityNeverAuthorizesExport() throws Exception {
        for (String response : new String[]{"{}", "{\"data\":{}}", "{\"data\":{\"id\":\"public-business\",\"publicBusiness\":\"true\"}}",
                "{\"data\":{\"id\":\"wrong\",\"publicBusiness\":true}}", "{\"data\":{\"id\":\"synthetic-admin\"}}",
                ADMIN.replace("synthetic-csrf", ""), ADMIN.replace("\"synthetic-admin\"", "23"),
                "{\"data\":{\"id\":\"public-business\",\"username\":\"x\",\"csrfToken\":\"x\"}}"}) {
            Harness h = new Harness();
            try { h.authenticate(response); } catch (IOException expected) { }
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(1, h.opened.size());
        }
    }

    @Test public void unsuccessfulAuthStatusesAndHeadAreNotVerified() throws Exception {
        for (int status : new int[]{201, 204, 206, 301, 302, 307, 401, 403, 429, 500}) {
            Harness h = new Harness();
            h.add(status, PUBLIC.getBytes(StandardCharsets.UTF_8));
            h.transport.send("GET", "/api/v1/auth/me", null);
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(1, h.opened.size());
        }
        Harness head = new Harness();
        head.add(200, PUBLIC.getBytes(StandardCharsets.UTF_8));
        head.transport.send("HEAD", "/api/v1/auth/me", null);
        expectIo(() -> head.transport.readPublicationCsv(CSV.length));
    }

    @Test public void failedReverificationClearsEarlierIdentityAndDoesNotRereadCookie() throws Exception {
        for (String body : new String[]{"not JSON", "{}"}) {
            Harness h = new Harness();
            h.authenticate(PUBLIC);
            h.add(200, body.getBytes(StandardCharsets.UTF_8));
            try { h.transport.send("GET", "/api/v1/auth/me", null); } catch (IOException expected) { }
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(2, h.opened.size());
            assertEquals(1, h.cookies.reads);
        }
        Harness networkFailure = new Harness();
        networkFailure.authenticate(PUBLIC);
        networkFailure.add(200, new byte[0]).readFailure = true;
        expectIo(() -> networkFailure.transport.send("GET", "/api/v1/auth/me", null));
        expectIo(() -> networkFailure.transport.readPublicationCsv(CSV.length));
        assertEquals(2, networkFailure.opened.size());
    }

    @Test public void identityVerificationCannotBeBorrowedFromAnotherTransport() throws Exception {
        Harness verified = new Harness();
        verified.authenticate(PUBLIC);
        Harness other = new Harness();
        expectIo(() -> other.transport.readPublicationCsv(CSV.length));
        assertTrue(other.opened.isEmpty());
    }

    @Test public void rejectsRedirectsPartialAndOtherStatusesWithoutReadingBodyOrFollowing() throws Exception {
        for (int status : new int[]{201, 204, 206, 301, 302, 303, 307, 308, 400, 404, 500}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            Reply reply = h.add(status, CSV).header("Location", "https://example.invalid/never-visit")
                    .header("Content-Type", "text/csv");
            ApiClient.ApiException error = apiFailure(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(status, error.status);
            assertEquals(0, reply.reads);
            assertEquals(2, h.opened.size());
            assertFalse(h.opened.get(1).getInstanceFollowRedirects());
            assertTrue(h.opened.get(1).disconnected);
        }
    }

    @Test public void preservesDenialsAndRetryAfterAndClearsReadIdentityWithoutRetry() throws Exception {
        for (int status : new int[]{401, 403, 429}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            Reply reply = h.add(status, "not JSON".getBytes(StandardCharsets.UTF_8)).header("Retry-After", "12");
            ApiClient.ApiException error = apiFailure(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(status, error.status);
            assertEquals("HTTP_" + status, error.code);
            assertEquals(12000, error.retryAfterMillis);
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(2, h.opened.size());
            assertEquals(0, reply.reads);
        }
    }

    @Test public void existingJsonDenialClearsReadIdentityEvenWithAnInvalidJsonBody() throws Exception {
        for (int status : new int[]{401, 403}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            h.add(status, "not JSON".getBytes(StandardCharsets.UTF_8));
            ApiClient client = new ApiClient(h.transport);
            ApiClient.ApiException denied = assertThrows(ApiClient.ApiException.class,
                    () -> client.request("GET", "/api/v1/accounts", null));
            assertEquals(status, denied.status);
            assertEquals("HTTP_" + status, denied.code);
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(2, h.opened.size());
        }
    }

    @Test public void retryAfterIsBoundedAndSupportsHttpDates() throws Exception {
        String date = ZonedDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(1).format(DateTimeFormatter.RFC_1123_DATE_TIME);
        for (String value : new String[]{"9999999999999999999999999", "9223372036854775807", "-1", "invalid", date}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            h.add(429, new byte[0]).header("Retry-After", value);
            ApiClient.ApiException error = apiFailure(() -> h.transport.readPublicationCsv(CSV.length));
            if (value.equals(date)) assertTrue(error.retryAfterMillis > 0 && error.retryAfterMillis <= 60000);
            else assertEquals(value.startsWith("9") ? 86400000 : 0, error.retryAfterMillis);
        }
    }

    @Test public void acceptsOnlyCsvMimeAndIdentityEncoding() throws Exception {
        for (String mime : new String[]{null, "text/html", "application/json", "application/octet-stream", "text/csvx", "text/csv, text/html"}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            Reply reply = h.add(200, CSV);
            if (mime != null) reply.header("Content-Type", mime);
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(0, reply.reads);
        }
        for (String encoding : new String[]{"gzip", "br", "identity, gzip"}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            Reply reply = h.csv().header("Content-Encoding", encoding);
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(0, reply.reads);
        }
        Harness good = new Harness(); good.authenticate(PUBLIC);
        good.csv().header("Content-Type", "Text/CSV; charset=\"UTF-8\"").header("Content-Encoding", "IDENTITY");
        assertArrayEquals(CSV, good.transport.readPublicationCsv(CSV.length));
    }

    @Test public void rejectsAmbiguousHeadersAndContentRangeOnStatus200() throws Exception {
        for (String name : new String[]{"Content-Type", "Content-Encoding", "Content-Length"}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            Reply reply = h.csv();
            reply.headers.put(name, Arrays.asList(name.equals("Content-Type") ? "text/csv" : "1", "1"));
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(0, reply.reads);
        }
        Harness ranged = new Harness(); ranged.authenticate(PUBLIC);
        ranged.csv().header("Content-Range", "bytes 0-2/1000");
        expectIo(() -> ranged.transport.readPublicationCsv(CSV.length));
    }

    @Test public void validatesDeclaredLengthAndRejectsTruncationOrExcess() throws Exception {
        for (String length : new String[]{"-1", "no", "1, 2", "999999999999999999999999999", Integer.toString(CSV.length + 1)}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            Reply reply = h.csv().header("Content-Length", length);
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
            assertEquals(0, reply.reads);
        }
        for (int length : new int[]{CSV.length - 1, CSV.length + 1}) {
            Harness h = new Harness(); h.authenticate(PUBLIC);
            Reply reply = h.csv().header("Content-Length", Integer.toString(length));
            expectIo(() -> h.transport.readPublicationCsv(CSV.length + 2));
            assertTrue(reply.closed);
        }
    }

    @Test public void capsUnknownLengthReadsAndAcceptsExactBudget() throws Exception {
        Harness limited = new Harness(); limited.authenticate(PUBLIC);
        Reply reply = limited.csv();
        expectIo(() -> limited.transport.readPublicationCsv(8));
        assertEquals(9, reply.bytesRead);
        assertTrue(reply.closed);
        Harness exact = new Harness(); exact.authenticate(PUBLIC); exact.csv();
        assertArrayEquals(CSV, exact.transport.readPublicationCsv(CSV.length));
    }

    @Test public void rejectsInvalidBudgetsBeforeAnyConnection() throws Exception {
        Harness h = new Harness();
        for (int budget : new int[]{-1, 0, 4 * 1024 * 1024 + 1, Integer.MAX_VALUE}) {
            try { h.transport.readPublicationCsv(budget); fail("Expected invalid budget"); }
            catch (IllegalArgumentException expected) { }
        }
        assertTrue(h.opened.isEmpty());
        assertEquals(0, h.cookies.reads);
    }

    @Test public void interruptionOrReadFailureNeverReturnsPartialData() throws Exception {
        Harness h = new Harness(); h.authenticate(PUBLIC);
        try {
            Thread.currentThread().interrupt();
            expectIo(() -> h.transport.readPublicationCsv(CSV.length));
        } finally { Thread.interrupted(); }
        assertEquals(1, h.opened.size());
        Reply reply = h.csv(); reply.readFailure = true;
        expectIo(() -> h.transport.readPublicationCsv(CSV.length));
        assertEquals(2, h.opened.size());
        assertTrue(h.opened.get(1).disconnected);
    }

    @Test public void readDoesNotEnablePrivateWritesOrChangeExistingPublicWriteHeaders() throws Exception {
        Harness admin = new Harness(); admin.authenticate(ADMIN); admin.csv();
        admin.transport.readPublicationCsv(CSV.length);
        expectIo(() -> admin.transport.send("POST", "/api/v1/todos", new JSONObject()));
        assertEquals(2, admin.opened.size());
        Harness publicWrite = new Harness(); publicWrite.authenticate(PUBLIC); publicWrite.csv();
        publicWrite.transport.readPublicationCsv(CSV.length);
        publicWrite.add(200, "{\"data\":{\"version\":1}}".getBytes(StandardCharsets.UTF_8));
        JSONObject body = new JSONObject().put("text", "synthetic public write");
        publicWrite.transport.send("POST", "/api/v1/todos", body);
        FakeHttpsConnection sent = publicWrite.opened.get(2);
        assertEquals("1", sent.getRequestProperty("X-Public-Business"));
        assertEquals(AndroidApiTransport.ORIGIN, sent.getRequestProperty("Origin"));
        assertEquals(body.toString(), new String(sent.written.toByteArray(), StandardCharsets.UTF_8));
        assertEquals(1, publicWrite.cookies.reads);
        assertEquals(0, publicWrite.cookies.writes);
    }

    @Test public void diaryTitleAllowsOnlyAnExactOwnerPutWithItsPinnedCsrf() throws Exception {
        Harness h = new Harness();
        String path = "/api/v1/diary-titles/2026-11-28";
        JSONObject data = new JSONObject().put("title", "合成").put("version", 3).put("save_id", "synthetic");
        h.add(200, ADMIN.getBytes(StandardCharsets.UTF_8));
        assertEquals("owner:synthetic-admin", h.transport.diaryIdentity());
        expectIo(() -> h.transport.send("POST", path, data));
        expectIo(() -> h.transport.send("PUT", path + "/other", data));
        expectIo(() -> h.transport.send("PUT", "/api/v1/note-entries/another", data));
        h.add(200, "{\"data\":{}}".getBytes(StandardCharsets.UTF_8));
        h.transport.send("PUT", path, data);
        FakeHttpsConnection put = h.opened.get(1);
        assertEquals("synthetic-csrf", put.getRequestProperty("X-CSRF-Token"));
        assertNull(put.getRequestProperty("X-Public-Business"));
        assertEquals(AndroidApiTransport.ORIGIN, put.getRequestProperty("Origin"));
        assertEquals("synthetic-session=first", put.getRequestProperty("Cookie"));
        assertFalse(put.getInstanceFollowRedirects());
        h.add(403, "{}".getBytes(StandardCharsets.UTF_8));
        h.transport.send("GET", path, null);
        expectIo(() -> h.transport.send("PUT", path, data));
        assertEquals(3, h.opened.size());
    }

    @Test public void speechUsesFixedEndpointPinnedIdentityAndOnlyAudio() throws Exception {
        for (boolean admin : new boolean[]{false, true}) {
            Harness h = new Harness();
            h.add(200, (admin ? ADMIN : PUBLIC).getBytes(StandardCharsets.UTF_8));
            h.add(200, "{\"data\":{\"text\":\" 合成文字 \"}}".getBytes(StandardCharsets.UTF_8));
            byte[] wav = new byte[48];
            assertEquals("合成文字", h.transport.transcribeSpeech(wav, () -> false));
            FakeHttpsConnection post = h.opened.get(1);
            assertEquals("POST", post.getRequestMethod());
            assertEquals("/api/v1/speech/transcribe", post.getURL().getPath());
            assertEquals("audio/wav", post.getRequestProperty("Content-Type"));
            assertEquals(AndroidApiTransport.ORIGIN, post.getRequestProperty("Origin"));
            assertEquals(admin ? null : "1", post.getRequestProperty("X-Public-Business"));
            assertEquals(admin ? "synthetic-csrf" : null, post.getRequestProperty("X-CSRF-Token"));
            assertFalse(post.getInstanceFollowRedirects());
            assertArrayEquals(wav, post.written.toByteArray());
        }
    }

    @Test public void speechStopsBeforeUploadOnCancelOrUnverifiedIdentity() throws Exception {
        Harness h = new Harness();
        expectIo(() -> h.transport.transcribeSpeech(new byte[48], () -> true));
        assertTrue(h.opened.isEmpty());
        h.add(200, "{\"data\":{}}".getBytes(StandardCharsets.UTF_8));
        expectIo(() -> h.transport.transcribeSpeech(new byte[48], () -> false));
        assertEquals(1, h.opened.size());
        h.add(200, PUBLIC.getBytes(StandardCharsets.UTF_8));
        expectIo(() -> h.transport.transcribeSpeech(new byte[48], () -> h.opened.size() > 1));
        assertEquals(2, h.opened.size());
    }

    @Test public void speechNeverFollowsRedirectsOrRetriesAfterFailedRecognition() throws Exception {
        for (int status : new int[]{302, 403, 429, 503}) {
            Harness h = new Harness();
            h.add(200, PUBLIC.getBytes(StandardCharsets.UTF_8));
            h.add(status, new byte[0]).header("Location", "https://example.invalid/");
            expectIo(() -> h.transport.transcribeSpeech(new byte[48], () -> false));
            assertEquals(2, h.opened.size());
            assertTrue(h.opened.get(1).disconnected);
        }
    }

    private interface CheckedAction { void run() throws Exception; }
    private static void expectIo(CheckedAction action) throws Exception {
        try { action.run(); fail("Expected IOException"); } catch (IOException expected) { }
    }
    private static ApiClient.ApiException apiFailure(CheckedAction action) throws Exception {
        try { action.run(); fail("Expected API status failure"); return null; }
        catch (ApiClient.ApiException expected) { return expected; }
    }
    private static final class Cookies implements AndroidApiTransport.CookieAccess {
        String value = "synthetic-session=first";
        int reads, writes, flushes;
        @Override public String get() { reads++; return value; }
        @Override public void set(String ignored) { writes++; fail("Must never persist cookies"); }
        @Override public void flush() { flushes++; fail("Must never flush cookies"); }
    }
    private static final class Reply {
        final int status; final byte[] body;
        final Map<String, List<String>> headers = new LinkedHashMap<>();
        int reads, bytesRead;
        boolean closed, readFailure;
        Reply(int status, byte[] body) { this.status = status; this.body = body; }
        Reply header(String name, String value) { headers.put(name, Collections.singletonList(value)); return this; }
    }
    private static final class Harness {
        final Cookies cookies = new Cookies();
        final ArrayDeque<Reply> replies = new ArrayDeque<>();
        final List<FakeHttpsConnection> opened = new ArrayList<>();
        final AndroidApiTransport transport = new AndroidApiTransport(url -> {
            assertEquals("https", url.getProtocol()); assertEquals("haoduoyu.xyz", url.getHost());
            assertFalse("No real network is available in this fixture", replies.isEmpty());
            FakeHttpsConnection connection = new FakeHttpsConnection(url, replies.removeFirst());
            opened.add(connection); return connection;
        }, cookies);
        Reply add(int status, byte[] body) { Reply reply = new Reply(status, body); replies.add(reply); return reply; }
        Reply csv() { return add(200, CSV).header("Content-Type", "text/csv; charset=utf-8"); }
        void authenticate(String body) throws Exception {
            add(200, body.getBytes(StandardCharsets.UTF_8)).header("Set-Cookie", "synthetic-session=never-save");
            new ApiClient(transport).me();
        }
    }
    private static final class FakeHttpsConnection extends HttpsURLConnection {
        final Reply reply;
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        boolean disconnected;
        FakeHttpsConnection(URL url, Reply reply) { super(url); this.reply = reply; }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { }
        @Override public int getResponseCode() { return reply.status; }
        @Override public InputStream getInputStream() throws IOException {
            if (reply.readFailure) throw new IOException("Synthetic interrupted response");
            return new ByteArrayInputStream(reply.body) {
                @Override public synchronized int read(byte[] bytes, int offset, int length) {
                    reply.reads++;
                    int count = super.read(bytes, offset, length);
                    if (count > 0) reply.bytesRead += count;
                    return count;
                }
                @Override public void close() throws IOException { reply.closed = true; super.close(); }
            };
        }
        @Override public InputStream getErrorStream() {
            try { return getInputStream(); } catch (IOException failure) { throw new AssertionError(failure); }
        }
        @Override public OutputStream getOutputStream() { return written; }
        @Override public Map<String, List<String>> getHeaderFields() { return reply.headers; }
        @Override public String getHeaderField(String name) {
            for (Map.Entry<String, List<String>> header : reply.headers.entrySet())
                if (name.equalsIgnoreCase(header.getKey())) return header.getValue().get(0);
            return null;
        }
        @Override public String getCipherSuite() { return "SYNTHETIC"; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return new Certificate[0]; }
    }
}
