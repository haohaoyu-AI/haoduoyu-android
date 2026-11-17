package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

/** Synthetic cache snapshots only; no API transport, identity files or production database. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public final class ModuleCacheTest {
    private Context context;
    private ModuleCache cache;
    @Before public void isolated() {
        context = RuntimeEnvironment.getApplication();
        assertFalse(new File(context.getNoBackupFilesDir(), "module-cache-v1").exists());
        cache = new ModuleCache(context);
    }
    private static ModuleData data(String body) throws Exception {
        return new ModuleData(new JSONObject().put("rows", new JSONArray().put(new JSONObject()
                .put("id", 1).put("text", body).put("content_hash", "server-value-is-not-recalculated"))), true, "完整合成响应");
    }
    private static String hash(String value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte item : bytes) hex.append(String.format(java.util.Locale.ROOT, "%02x", item & 255));
        return hex.toString();
    }
    private File file(String scope, String key) throws Exception {
        return new File(new File(new File(context.getNoBackupFilesDir(), "module-cache-v1"), hash(key)), hash(scope) + ".json");
    }
    private static long size(File path) {
        if (!path.isDirectory()) return path.length();
        long sum = 0; File[] files = path.listFiles();
        if (files != null) for (File file : files) sum += size(file);
        return sum;
    }

    @Test public void completeSnapshotRoundTripsDetachedAndPreservesServerHashesAndCoreFiles() throws Exception {
        File core = context.getDatabasePath("haoduoyu-offline.db");
        assertTrue(core.getParentFile().isDirectory() || core.getParentFile().mkdirs());
        byte[] original = "synthetic core file: do not touch".getBytes(StandardCharsets.UTF_8);
        Files.write(core.toPath(), original);
        ModuleData source = data("原生缓存🐟");
        cache.write("public:scope-A", "reviews:account-A:2026-11", source, 100L);
        source.payload.put("caller_mutation", true);
        ModuleCache.Entry entry = new ModuleCache(context).read("public:scope-A", "reviews:account-A:2026-11");
        assertEquals("public:scope-A", entry.scope); assertEquals("reviews:account-A:2026-11", entry.key);
        assertEquals(100L, entry.fetchedAt); assertTrue(entry.data.complete);
        assertFalse(entry.data.payload.has("caller_mutation"));
        assertEquals("原生缓存🐟", entry.data.payload.getJSONArray("rows").getJSONObject(0).getString("text"));
        assertEquals("server-value-is-not-recalculated", entry.data.payload.getJSONArray("rows").getJSONObject(0).getString("content_hash"));
        entry.data.payload.put("viewer_mutation", true);
        assertFalse(cache.read(entry.scope, entry.key).data.payload.has("viewer_mutation"));
        assertArrayEquals(original, Files.readAllBytes(core.toPath()));
    }

    @Test public void namespacesAndLastCompleteAreIsolatedByKeyAndScope() throws Exception {
        cache.write("public:A", "reports:account-A", data("A"), 10L);
        cache.write("private:actor-B", "reports:account-A", data("B"), 20L);
        cache.write("public:A", "reports:account-B", data("other account"), 99L);
        assertNull(cache.read("public:missing", "reports:account-A"));
        assertEquals("A", cache.read("public:A", "reports:account-A").data.payload.getJSONArray("rows").getJSONObject(0).getString("text"));
        assertEquals("private:actor-B", cache.readLast("reports:account-A").scope);
        assertEquals("reports:account-B", cache.readLast("reports:account-B").key);
        assertNull(cache.readLast("missing-module"));
        // A bad unrelated module must never block this key's offline fallback.
        Files.write(file("public:A", "reports:account-B").toPath(), new byte[]{0, 1, 2});
        assertEquals("private:actor-B", cache.readLast("reports:account-A").scope);
        assertThrows(IOException.class, () -> cache.readLast("reports:account-B"));
    }

    @Test public void partialOrInvalidResponseCannotReplaceACompleteSnapshot() throws Exception {
        cache.write("scope", "reminders:public", data("complete"), 10L);
        byte[] original = Files.readAllBytes(file("scope", "reminders:public").toPath());
        assertThrows(IOException.class, () -> cache.write("scope", "reminders:public",
                new ModuleData(new JSONObject().put("rows", new JSONArray()), false, "only first page"), 20L));
        assertThrows(IOException.class, () -> cache.write("scope", "reminders:public", data("invalid timestamp"), -1L));
        assertArrayEquals(original, Files.readAllBytes(file("scope", "reminders:public").toPath()));
        assertEquals(10L, cache.readLast("reminders:public").fetchedAt);
    }

    @Test public void changedPayloadOrIdentityIsAnExplicitReadFailureAndNeverDeleted() throws Exception {
        cache.write("public:A", "articles:A:all", data("original"), 30L);
        File path = file("public:A", "articles:A:all");
        JSONObject envelope = new JSONObject(new String(Files.readAllBytes(path.toPath()), StandardCharsets.UTF_8));
        envelope.getJSONObject("payload").put("tampered", true);
        byte[] damaged = envelope.toString().getBytes(StandardCharsets.UTF_8); Files.write(path.toPath(), damaged);
        assertThrows(IOException.class, () -> cache.read("public:A", "articles:A:all"));
        assertThrows(IOException.class, () -> cache.readLast("articles:A:all"));
        assertArrayEquals(damaged, Files.readAllBytes(path.toPath()));
        cache.write("public:B", "articles:B:all", data("B"), 40L);
        File wrongTarget = file("public:C", "articles:B:all");
        Files.copy(file("public:B", "articles:B:all").toPath(), wrongTarget.toPath());
        assertThrows(IOException.class, () -> cache.read("public:C", "articles:B:all"));
        assertNull(cache.read("public:C", "articles:A:all"));
    }

    @Test public void failedAtomicCommitRestoresThePreviousCompleteSnapshot() throws Exception {
        AtomicBoolean fail = new AtomicBoolean();
        ModuleCache faulty = new ModuleCache(context, 4096, 16384, target -> new AtomicFile(target) {
            @Override public void finishWrite(FileOutputStream stream) {
                if (fail.get()) throw new IllegalStateException("synthetic failure before commit");
                super.finishWrite(stream);
            }
        });
        faulty.write("scope", "review:today", data("last complete"), 10L);
        byte[] original = Files.readAllBytes(file("scope", "review:today").toPath());
        fail.set(true);
        assertThrows(IOException.class, () -> faulty.write("scope", "review:today", data("new attempt"), 20L));
        ModuleCache.Entry retained = new ModuleCache(context).read("scope", "review:today");
        assertEquals(10L, retained.fetchedAt);
        assertArrayEquals(original, Files.readAllBytes(file("scope", "review:today").toPath()));
    }

    @Test public void interruptedAtomicReplacementRecoversBackupWithoutTouchingCore() throws Exception {
        cache.write("scope", "ai-reports:all", data("previous complete"), 1L);
        AtomicFile interrupted = new AtomicFile(file("scope", "ai-reports:all"));
        FileOutputStream stream = interrupted.startWrite();
        stream.write("incomplete crash bytes".getBytes(StandardCharsets.UTF_8)); stream.close();
        assertEquals(1L, new ModuleCache(context).read("scope", "ai-reports:all").fetchedAt);
        assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());
    }

    @Test public void silentAtomicCommitFailureIsNotReportedAsASavedSnapshot() throws Exception {
        cache.write("scope", "reports:complete", data("previous complete"), 1L);
        ModuleCache faulty = new ModuleCache(context, 4096, 16384, target -> new AtomicFile(target) {
            @Override public void finishWrite(FileOutputStream stream) {
                // Model AtomicFile's log-only failure path: the old backup remains authoritative.
                try { stream.close(); } catch (IOException error) { throw new IllegalStateException(error); }
            }
        });
        assertThrows(IOException.class, () -> faulty.write("scope", "reports:complete", data("not committed"), 2L));
        assertEquals(1L, new ModuleCache(context).read("scope", "reports:complete").fetchedAt);
    }

    @Test public void entryAndOverallBudgetsFailExplicitlyAndRetainEveryCompleteSnapshot() throws Exception {
        ModuleCache bounded = new ModuleCache(context, 2048, 4096, AtomicFile::new);
        bounded.write("scope", "first", data("last complete"), 1L);
        byte[] first = Files.readAllBytes(file("scope", "first").toPath());
        String large = new String(new char[3000]).replace('\0', 'x');
        assertThrows(IOException.class, () -> bounded.write("scope", "first", data(large), 2L));
        assertArrayEquals(first, Files.readAllBytes(file("scope", "first").toPath()));
        String body = new String(new char[700]).replace('\0', 'y');
        int accepted = 0; boolean refused = false;
        for (int i = 0; i < 10; i++) {
            try { bounded.write("scope", "extra:" + i, data(body), 10L + i); accepted++; }
            catch (IOException expected) { assertTrue(expected.getMessage().contains("budget")); refused = true; break; }
        }
        assertTrue(accepted > 0); assertTrue(refused);
        assertTrue(size(new File(context.getNoBackupFilesDir(), "module-cache-v1")) <= 4096L);
        assertArrayEquals(first, Files.readAllBytes(file("scope", "first").toPath()));
        for (int i = 0; i < accepted; i++) assertNotNull(bounded.read("scope", "extra:" + i));
        assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());
    }

    @Test public void metadataIsBoundedAndCannotBecomePathsOrCollidingReplacementCharacters() throws Exception {
        cache.write("../scope/with:characters", "../../module/account?filter=*", data("hashed paths"), 1L);
        assertNotNull(cache.read("../scope/with:characters", "../../module/account?filter=*"));
        String huge = new String(new char[4097]).replace('\0', 's');
        assertThrows(IOException.class, () -> cache.write(huge, "key", data("too large"), 1L));
        assertThrows(IOException.class, () -> cache.read("\uD800", "key"));
        assertThrows(IOException.class, () -> cache.readLast("bad\0key"));
        assertThrows(IOException.class, () -> cache.read("", "key"));
    }

    @Test public void malformedUtf8AndTrailingJsonAreRejectedWithoutRemovingEvidence() throws Exception {
        cache.write("scope", "reports", data("ok"), 1L);
        File path = file("scope", "reports");
        byte[] valid = Files.readAllBytes(path.toPath());
        Files.write(path.toPath(), new byte[]{(byte) 0xc3, (byte) 0x28});
        assertThrows(IOException.class, () -> cache.read("scope", "reports"));
        assertTrue(path.exists());
        byte[] trailing = (new String(valid, StandardCharsets.UTF_8) + " {}").getBytes(StandardCharsets.UTF_8);
        Files.write(path.toPath(), trailing);
        assertThrows(IOException.class, () -> cache.read("scope", "reports"));
        assertArrayEquals(trailing, Files.readAllBytes(path.toPath()));
    }

    @Test public void largeUnicodeSnapshotAndJsonValuesUseIndependentStorage() throws Exception {
        StringBuilder text = new StringBuilder();
        while (text.length() < 600000) text.append("独立模块缓存🐟\n");
        JSONObject payload = new JSONObject().put("body", text.toString()).put("empty", new JSONArray())
                .put("missing", JSONObject.NULL).put("loneSurrogate", "\uD800").put("number", 1.0);
        cache.write("public:scope", "articles:all", new ModuleData(payload, true, ""), 3L);
        ModuleCache.Entry restored = new ModuleCache(context).read("public:scope", "articles:all");
        assertEquals(text.toString(), restored.data.payload.getString("body"));
        assertEquals("\uD800", restored.data.payload.getString("loneSurrogate"));
        assertTrue(restored.data.payload.isNull("missing"));
        assertEquals(0, restored.data.payload.getJSONArray("empty").length());
        assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());
    }
}
