package xyz.haoduoyu.personal.offline;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.SQLiteMode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import static org.junit.Assert.*;

/** Recovery must never become another native database writer or sync executor. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class LegacyRecoveryOwnerTest {
    private static final String SCOPE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private Context context;
    private SqliteStateStore store;
    private LegacyRecoveryRuntime recovery;
    private Object oldLegacyTransport, oldNativeTransport;
    private final AtomicInteger networkFactories = new AtomicInteger();
    private final AtomicReference<byte[]> checkpoint = new AtomicReference<>();

    private static Field field(Class<?> type, String name) throws Exception {
        Field result = type.getDeclaredField(name); result.setAccessible(true); return result;
    }
    @Before public void isolate() throws Exception {
        context = RuntimeEnvironment.getApplication();
        assertNull(field(LegacyRecoveryRuntime.class, "instance").get(null));
        assertFalse(OfflineRuntime.isInitialized());
        oldLegacyTransport = field(LegacyRecoveryRuntime.class, "transportFactory").get(null);
        oldNativeTransport = field(OfflineRuntime.class, "transportFactory").get(null);
        Supplier<ApiClient.Transport> forbidden = () -> {
            networkFactories.incrementAndGet();
            return (method, path, body) -> { throw new IOException("Owner regression blocks all network"); };
        };
        field(LegacyRecoveryRuntime.class, "transportFactory").set(null, forbidden);
        field(OfflineRuntime.class, "transportFactory").set(null, forbidden);
    }
    private LegacyRecoveryRuntime viewer() throws Exception {
        if (recovery == null) {
            recovery = LegacyRecoveryRuntime.get(context);
            field(LegacyRecoveryRuntime.class, "checkpoint").set(recovery,
                    (LegacyMigrationCoordinator.Backup) raw -> checkpoint.set(raw.clone()));
        }
        return recovery;
    }
    private void request() throws Exception {
        viewer().request();
        ((ExecutorService) field(LegacyRecoveryRuntime.class, "worker").get(recovery)).submit(() -> { }).get(10, TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private LocalRepository seed(boolean consent) throws Exception {
        store = new SqliteStateStore(context); LocalRepository nativeRepository = new LocalRepository(store);
        nativeRepository.discoverPublicTarget(ApiClient.ORIGIN, SCOPE);
        if (consent) nativeRepository.consentPublicUpload(ApiClient.ORIGIN, SCOPE);
        nativeRepository.create("note_entry", "life", "2026-11-04", new JSONObject().put("text", "本机原文"));
        nativeRepository.create("note_entry", "work", "2026-11-04", new JSONObject().put("text", "冲突原文"));
        nativeRepository.setDraft("empty", "");
        return nativeRepository;
    }
    @After public void close() throws Exception {
        if (recovery != null) {
            ((Handler) field(LegacyRecoveryRuntime.class, "main").get(recovery)).removeCallbacksAndMessages(null);
            ExecutorService worker = (ExecutorService) field(LegacyRecoveryRuntime.class, "worker").get(recovery);
            worker.shutdownNow(); worker.awaitTermination(10, TimeUnit.SECONDS);
            SqliteStateStore source = (SqliteStateStore) field(LegacyRecoveryRuntime.class, "source").get(recovery);
            if (source != null) source.close();
        }
        field(LegacyRecoveryRuntime.class, "instance").set(null, null);
        Object nativeRuntime = field(OfflineRuntime.class, "instance").get(null);
        if (nativeRuntime != null) {
            ((Handler) field(OfflineRuntime.class, "main").get(nativeRuntime)).removeCallbacksAndMessages(null);
            for (String name : new String[]{"local", "network"}) {
                ExecutorService executor = (ExecutorService) field(OfflineRuntime.class, name).get(nativeRuntime);
                executor.shutdownNow(); executor.awaitTermination(10, TimeUnit.SECONDS);
            }
        }
        field(OfflineRuntime.class, "instance").set(null, null);
        field(LegacyRecoveryRuntime.class, "transportFactory").set(null, oldLegacyTransport);
        field(OfflineRuntime.class, "transportFactory").set(null, oldNativeTransport);
        if (store != null) store.close();
    }

    @Test public void consentedFrozenQueueAndConflictAreCountedWithoutNetworkOrSharedDatabaseWrites() throws Exception {
        LocalRepository nativeRepository = seed(true);
        JSONObject state = nativeRepository.snapshot();
        String first = state.getJSONArray("operations").getJSONObject(0).getString("op_id");
        String second = state.getJSONArray("operations").getJSONObject(1).getString("op_id");
        JSONObject target = nativeRepository.workspace();
        nativeRepository.freezeOperation(first, new JSONObject().put("identity_mode", "public").put("origin", ApiClient.ORIGIN)
                .put("scope_id", SCOPE).put("account_id", target.getString("account_id")));
        nativeRepository.markConflict(second, null, "synthetic conflict");
        byte[] original = store.readRawPayload(); request();
        LegacyMigrationCoordinator.Result result = recovery.result();
        assertEquals("retained", result.code); assertFalse(result.needsConsent);
        assertEquals(1, result.pending); assertEquals(1, result.conflicts); assertEquals(1, result.drafts);
        assertTrue(result.message.contains("原生工作台")); assertFalse(result.message.contains("已同步"));
        assertEquals(0, networkFactories.get()); assertFalse(OfflineRuntime.isInitialized());
        assertArrayEquals(original, checkpoint.get()); assertArrayEquals(original, store.readRawPayload());
        request(); assertArrayEquals(original, store.readRawPayload()); assertEquals(0, networkFactories.get());
    }

    @Test public void unconsentedStateRemainsUnchangedAndNativeEditsCannotBeOverwrittenByTheViewer() throws Exception {
        LocalRepository nativeRepository = seed(false); byte[] original = store.readRawPayload(); request();
        assertEquals("needs-consent", recovery.result().code); assertTrue(recovery.result().needsConsent);
        assertEquals(2, recovery.result().pending); assertArrayEquals(original, store.readRawPayload());
        nativeRepository.setDraft("next", "原生工作台继续输入"); request();
        nativeRepository.setDraft("another", "另一条输入"); request();
        assertTrue(JsonUtil.equal(nativeRepository.snapshot(), store.read()));
        assertEquals(3, recovery.result().drafts); assertEquals(2, recovery.result().pending);
        assertEquals(0, networkFactories.get());
        assertTrue(JsonUtil.equal(nativeRepository.snapshot(), LegacyArchive.decode(recovery.currentArchive()).state()));
    }

    @Test public void backupFailurePreservesAccurateCountsAndDoesNotDrainTheQueue() throws Exception {
        seed(true); byte[] original = store.readRawPayload(); viewer();
        field(LegacyRecoveryRuntime.class, "checkpoint").set(recovery,
                (LegacyMigrationCoordinator.Backup) raw -> { throw new IOException("synthetic checkpoint failure"); });
        request(); assertEquals("paused", recovery.result().code); assertFalse(recovery.result().needsConsent);
        assertEquals(2, recovery.result().pending); assertEquals(1, recovery.result().drafts);
        assertArrayEquals(original, store.readRawPayload()); assertEquals(0, networkFactories.get());
    }

    @Test public void recoveryDoesNotCancelNativeJobsOrCreateAnAbsentDatabase() throws Exception {
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        scheduler.schedule(new JobInfo.Builder(27260, new ComponentName(context, SyncJobService.class)).setMinimumLatency(1000).build());
        request(); assertNotNull(scheduler.getPendingJob(27260));
        assertEquals("empty", recovery.result().code); assertEquals(0, recovery.result().pending);
        assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());
        assertEquals(0, networkFactories.get());
    }

    @Test public void initializedNativeOwnerBlocksPhysicalCopyBeforeWritingAnyBytes() throws Exception {
        seed(false); viewer(); OfflineRuntime.get(context);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        IOException failure = assertThrows(IOException.class, () -> recovery.exportOriginalFiles(output));
        assertTrue(failure.getMessage().contains("JSON")); assertEquals(0, output.size());
        assertNotNull(recovery.currentArchive());
    }
}
