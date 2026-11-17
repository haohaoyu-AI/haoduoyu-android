package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import java.io.IOException;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.modules.DiagnosisReaderTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class LocalDiagnosisStoreTest {
    private Context context;
    private LocalDiagnosisStore store;
    @Before public void open() {
        context = RuntimeEnvironment.getApplication(); context.deleteDatabase(LocalDiagnosisStore.DATABASE); store = new LocalDiagnosisStore(context);
    }
    @After public void close() {
        store.close(); assertFalse("Diagnosis cannot open or clear the core/outbox", context.getDatabasePath("haoduoyu-offline.db").exists());
    }
    @Test public void freshDeviceAndImportedEmptyListAreDifferentStates() throws Exception {
        assertFalse(store.readSelected().payload.getBoolean("has_source"));
        store.importVerified(SCOPE_A, data(), 10);
        JSONObject copy = store.readSelected().payload;
        assertTrue(copy.getBoolean("has_source")); assertEquals(0, copy.getJSONArray("items").length()); assertEquals(0, copy.getInt("imported_count"));
    }
    @Test public void offlineReopenPreservesOriginalStringsAndIsolatesScopes() throws Exception {
        String original = "# 原样\r\n尾部空格  \n🌊\n<script>not executed</script>";
        store.importVerified(SCOPE_A, data(row(1, original)), 10);
        store.importVerified(SCOPE_B, data(row(1, "same ID, another owner")), 20);
        assertEquals("same ID, another owner", store.readSelected().payload.getJSONArray("items").getJSONObject(0).getString("report_markdown"));
        store.selectSource(SCOPE_A); store.close(); store = new LocalDiagnosisStore(context);
        JSONObject selected = store.readSelected().payload;
        assertEquals(SCOPE_A, selected.getString("scope")); assertEquals(original, selected.getJSONArray("items").getJSONObject(0).getString("report_markdown"));
        assertEquals(2, selected.getJSONArray("sources").length()); assertTrue(selected.getBoolean("local_only"));
    }
    @Test public void malformedSecondRowAndPartialResponseCannotMutateSourceOrSelection() throws Exception {
        store.importVerified(SCOPE_A, data(row(1, "previous")), 10);
        JSONObject malformed = row(3, "bad"); malformed.remove("provider_calls");
        try { store.importVerified(SCOPE_B, data(row(2, "valid first"), malformed), 20); fail(); } catch (IOException expected) { }
        try { store.importVerified(SCOPE_B, new ModuleData(data(row(2, "partial")).payload, false, "partial"), 20); fail(); } catch (IOException expected) { }
        assertEquals(SCOPE_A, store.readSelected().payload.getString("scope")); assertEquals(1, store.readSelected().payload.getJSONArray("sources").length());
        assertEquals("previous", store.readSelected().payload.getJSONArray("items").getJSONObject(0).getString("report_markdown"));
    }
    @Test public void sqliteFailureRollsBackEveryRowAndProvenanceTogether() throws Exception {
        store.importVerified(SCOPE_A, data(row(1, "previous")), 10);
        store.getWritableDatabase().execSQL("CREATE TRIGGER synthetic_failure BEFORE INSERT ON diagnosis_runs WHEN NEW.run_id='" + id(3) + "' BEGIN SELECT RAISE(ABORT,'synthetic full disk'); END");
        try { store.importVerified(SCOPE_B, data(row(2, "first"), row(3, "second")), 20); fail(); } catch (android.database.sqlite.SQLiteException expected) { }
        JSONObject current = store.readSelected().payload;
        assertEquals(SCOPE_A, current.getString("scope")); assertEquals(1, current.getJSONArray("sources").length()); assertEquals(1, current.getJSONArray("items").length());
        assertEquals(1, count("diagnosis_revisions"));
    }
    @Test public void missingRemoteRowsNeverDeleteSavedReportsAndRevisionsRetainExactOldContent() throws Exception {
        store.importVerified(SCOPE_A, data(row(1, "original"), row(2, "never delete")), 10);
        store.importVerified(SCOPE_A, data(row(1, "updated")), 20);
        JSONObject current = store.readSelected().payload;
        assertEquals(2, current.getJSONArray("items").length()); assertEquals(1, current.getInt("imported_count")); assertEquals(3, count("diagnosis_revisions"));
        try (Cursor cursor = store.getReadableDatabase().rawQuery("SELECT payload FROM diagnosis_revisions WHERE scope=? AND run_id=? ORDER BY imported_at", new String[]{SCOPE_A, id(1)})) {
            assertTrue(cursor.moveToFirst()); assertEquals("original", new JSONObject(cursor.getString(0)).getString("report_markdown"));
            assertTrue(cursor.moveToNext()); assertEquals("updated", new JSONObject(cursor.getString(0)).getString("report_markdown"));
        }
    }
    @Test public void capacityFailurePreservesPreviousDataAndDoesNotSilentlyEvict() throws Exception {
        store.importVerified(SCOPE_A, data(row(1, "previous")), 10); store.close(); store = new LocalDiagnosisStore(context, 1);
        try { store.importVerified(SCOPE_B, data(row(2, "new source")), 20); fail(); } catch (IOException expected) { }
        assertEquals(SCOPE_A, store.readSelected().payload.getString("scope")); assertEquals(1, count("diagnosis_revisions"));
    }
    @Test public void checksumFailureDoesNotExposePartialSetOrPickAnotherScope() throws Exception {
        store.importVerified(SCOPE_A, data(row(1, "A")), 10); store.importVerified(SCOPE_B, data(row(2, "B")), 20);
        store.getWritableDatabase().execSQL("UPDATE diagnosis_runs SET sha256='bad' WHERE scope=?", new Object[]{SCOPE_A});
        try { store.selectSource(SCOPE_A); fail(); } catch (IOException expected) { }
        assertEquals(SCOPE_B, store.readSelected().payload.getString("scope"));
        store.getWritableDatabase().execSQL("DELETE FROM diagnosis_selection");
        try { store.readSelected(); fail(); } catch (IOException expected) { }
    }
    @Test public void invalidScopeAndInterruptedImportNeverChangeLocalData() throws Exception {
        try { store.importVerified("owner-name", data(row(1, "bad")), 10); fail(); } catch (IOException expected) { }
        Thread.currentThread().interrupt();
        try { store.importVerified(SCOPE_A, data(row(1, "cancelled")), 10); fail(); } catch (InterruptedException expected) { }
        finally { Thread.interrupted(); }
        assertFalse(store.readSelected().payload.getBoolean("has_source"));
    }
    @Test public void physicalHeaderCorruptionWithoutSidecarsPreservesEveryByteAndNeverRecreates() throws Exception {
        assertPhysicalCorruptionPreserved(false);
    }
    @Test public void physicalHeaderCorruptionWithCommittedWalFailsWithoutRecreatingOrLosingReports() throws Exception {
        assertPhysicalCorruptionPreserved(true);
    }
    private void assertPhysicalCorruptionPreserved(boolean withSidecars) throws Exception {
        store.importVerified(SCOPE_A, data(row(1, "physical corruption must preserve this report")), 10);
        File file = context.getDatabasePath(LocalDiagnosisStore.DATABASE);
        Map<String, byte[]> crashSnapshot = new LinkedHashMap<>();
        if (withSidecars) {
            store.setWriteAheadLoggingEnabled(true);
            store.importVerified(SCOPE_A, data(row(1, "uncheckpointed report revision")), 20);
            // Capture genuine native SQLite WAL/SHM, then restore this crash-like image
            // after closing the fixture. No mock corruption callback or JSON damage.
            for (String suffix : new String[]{"", "-wal", "-shm"}) {
                File part = new File(file.getPath() + suffix);
                assertTrue("Native SQLite must have created " + suffix, part.isFile());
                assertTrue(part.length() > 0);
                crashSnapshot.put(suffix, Files.readAllBytes(part.toPath()));
            }
        }
        store.close();
        for (Map.Entry<String, byte[]> part : crashSnapshot.entrySet())
            Files.write(new File(file.getPath() + part.getKey()).toPath(), part.getValue());
        try (RandomAccessFile damaged = new RandomAccessFile(file, "rw")) {
            damaged.write("not a sqlite db!".getBytes(StandardCharsets.US_ASCII));
        }
        Map<String, byte[]> damagedBytes = new LinkedHashMap<>();
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            File part = new File(file.getPath() + suffix);
            assertEquals("Fixture sidecar presence " + suffix, suffix.isEmpty() || withSidecars, part.exists());
            if (part.exists()) damagedBytes.put(suffix, Files.readAllBytes(part.toPath()));
        }
        Object databaseIdentity = Files.readAttributes(file.toPath(), BasicFileAttributes.class).fileKey();
        // Both read-only user entry and import/write entry must fail, across fresh
        // helpers and repeated attempts, without silently falling back to an empty DB.
        for (int attempt = 0; attempt < 2; attempt++) {
            store = new LocalDiagnosisStore(context);
            SQLiteDatabaseCorruptException readFailure = assertThrows(SQLiteDatabaseCorruptException.class, () -> store.readSelected());
            assertTrue(readFailure.getMessage().contains("未清空或重新初始化"));
            assertStoredFiles(file, damagedBytes, databaseIdentity, withSidecars);
            SQLiteDatabaseCorruptException writeFailure = assertThrows(SQLiteDatabaseCorruptException.class,
                    () -> store.importVerified(SCOPE_B, data(row(2, "must not replace damaged data")), 30));
            assertTrue(writeFailure.getMessage().contains("未清空或重新初始化"));
            assertStoredFiles(file, damagedBytes, databaseIdentity, withSidecars);
            store.close();
            assertStoredFiles(file, damagedBytes, databaseIdentity, withSidecars);
        }
        if (withSidecars) {
            // SQLite may replay committed WAL frames before it notices corruption.
            // Repair only this test's 16-byte injected damage and verify both revisions
            // survived. The production handler never repairs or exports user data.
            try (RandomAccessFile repaired = new RandomAccessFile(file, "rw")) {
                repaired.write("SQLite format 3\0".getBytes(StandardCharsets.US_ASCII));
            }
            store = new LocalDiagnosisStore(context);
            assertEquals(SCOPE_A, store.readSelected().payload.getString("scope"));
            assertEquals("uncheckpointed report revision", store.readSelected().payload.getJSONArray("items").getJSONObject(0).getString("report_markdown"));
            assertEquals(2, count("diagnosis_revisions"));
        }
    }
    private static void assertStoredFiles(File file, Map<String, byte[]> expected, Object identity, boolean withSidecars) throws Exception {
        if (identity != null)
            assertEquals("DB was not deleted and replaced", identity, Files.readAttributes(file.toPath(), BasicFileAttributes.class).fileKey());
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            File part = new File(file.getPath() + suffix);
            // A native WAL checkpoint may remove sidecars after applying committed
            // pages. Their byte identity/presence is not a no-reset guarantee.
            if (withSidecars && !suffix.isEmpty()) continue;
            assertEquals("No deleted or newly-created SQLite file " + suffix, expected.containsKey(suffix), part.exists());
            if (!part.exists()) continue;
            if (!withSidecars) assertArrayEquals("Entire file retained: " + suffix, expected.get(suffix), Files.readAllBytes(part.toPath()));
            else if (suffix.isEmpty()) {
                // Recovery is allowed to checkpoint valid committed WAL pages, but
                // must retain the original DB and its physical corruption evidence.
                assertEquals(expected.get(suffix).length, part.length());
                assertArrayEquals(Arrays.copyOf(expected.get(suffix), 16), Arrays.copyOf(Files.readAllBytes(part.toPath()), 16));
            }
        }
    }
    private int count(String table) {
        try (Cursor cursor = store.getReadableDatabase().rawQuery("SELECT count(*) FROM " + table, null)) { assertTrue(cursor.moveToFirst()); return cursor.getInt(0); }
    }
}
