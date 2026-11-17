package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.os.Looper;
import org.json.JSONArray;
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
import xyz.haoduoyu.personal.offline.ApiClient;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Bounded, synthetic module loads. Factory injection excludes all real transports and user DBs. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
public final class ModuleRuntimeTest {
    private static final String KEY = "reviews:synthetic-account:2026-11";
    private static final String SCOPE_A = "public:synthetic-scope-A", SCOPE_B = "owner:synthetic-scope-B";
    private static final long WAIT_SECONDS = 10;
    private Context context;
    private ModuleCache cache;
    private ModuleRuntime runtime;
    private final List<Future<?>> requests = new ArrayList<>();
    private final List<CountDownLatch> gates = new ArrayList<>();
    private static final ModuleApi NO_NETWORK = new ModuleApi() {
        @Override public JSONObject object(String path) { throw new AssertionError("Unexpected API request: " + path); }
        @Override public JSONArray array(String path) { throw new AssertionError("Unexpected API request: " + path); }
    };

    @Before public void isolate() {
        ModuleRuntime.resetForTests();
        context = RuntimeEnvironment.getApplication();
        cache = new ModuleCache(context);
        ModuleRuntime.factory = authenticated -> new ModuleRuntime.Session(NO_NETWORK, SCOPE_A);
        runtime = ModuleRuntime.get(context);
        assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());
    }
    @After public void stop() throws Exception {
        for (CountDownLatch gate : gates) while (gate.getCount() > 0) gate.countDown();
        for (Future<?> request : requests) request.cancel(true);
        Field field = ModuleRuntime.class.getDeclaredField("worker"); field.setAccessible(true);
        ExecutorService worker = (ExecutorService) field.get(runtime);
        ModuleRuntime.resetForTests();
        assertTrue("Synthetic module workers must stop", worker.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
        idleMain();
        assertFalse("Module loads must not create or open the core DB", context.getDatabasePath("haoduoyu-offline.db").exists());
    }
    private static ModuleData complete(String text) throws Exception {
        return ModuleData.complete(new JSONObject().put("text", text));
    }
    private static ModuleData partial(String text) throws Exception {
        return new ModuleData(new JSONObject().put("text", text), false, "synthetic second-page failure");
    }
    private CountDownLatch gate() {
        CountDownLatch result = new CountDownLatch(1); gates.add(result); return result;
    }
    private static void await(CountDownLatch latch) throws Exception {
        assertTrue("Synthetic request exceeded its bounded wait", latch.await(WAIT_SECONDS, TimeUnit.SECONDS));
    }
    private Future<?> load(ModuleRuntime.Fetcher fetcher, Recording callback) {
        Future<?> result = runtime.load(KEY, true, fetcher, callback); requests.add(result); return result;
    }
    private static void finish(Future<?> result) throws Exception {
        result.get(WAIT_SECONDS, TimeUnit.SECONDS); idleMain();
    }
    private static void idleMain() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }
    private static class Recording implements ModuleRuntime.Callback {
        final List<String> events = new ArrayList<>();
        ModuleData visible;
        ModuleCache.Entry offered;
        Exception offlineFailure;
        Exception failure;
        boolean hasCachedCopy, saved;
        int loaded, failed, cleared;
        long fetchedAt;
        @Override public void cached(ModuleCache.Entry entry) {
            events.add("cached:" + entry.scope); visible = entry.data;
        }
        @Override public void offlineAvailable(ModuleCache.Entry entry, Exception failure) {
            events.add("offline-available"); offered = entry; offlineFailure = failure;
        }
        @Override public void scopeChanged() { events.add("clear"); visible = null; cleared++; }
        @Override public void loaded(ModuleData data, long fetchedAt, boolean saved) {
            events.add("loaded"); visible = data; this.fetchedAt = fetchedAt; this.saved = saved; loaded++;
        }
        @Override public void failed(Exception failure, boolean hasCachedCopy) {
            events.add("failed"); this.failure = failure; this.hasCachedCopy = hasCachedCopy; failed++;
        }
    }

    @Test public void freshCompleteResultAloneCarriesVerifiedScope() throws Exception {
        List<String> scopes = new ArrayList<>();
        Recording callback = new Recording() {
            @Override public void scopedLoaded(ModuleData data, String scope, long at, boolean saved) {
                scopes.add(scope); super.loaded(data, at, saved);
            }
        };
        finish(load(api -> complete("fresh A"), callback));
        assertEquals(Collections.singletonList(SCOPE_A), scopes);
        ModuleRuntime.factory = authenticated -> new ModuleRuntime.Session(NO_NETWORK, SCOPE_B);
        finish(load(api -> complete("fresh B"), callback));
        assertEquals(java.util.Arrays.asList(SCOPE_A, SCOPE_B), scopes);
        assertEquals("fresh B", callback.visible.payload.getString("text"));
        finish(runtime.loadLocal(() -> complete("local"), callback));
        assertEquals(2, scopes.size());
        finish(load(api -> partial("partial"), callback));
        assertEquals(2, scopes.size());
    }
    @Test public void cancelledCompleteResultCannotDeliverVerifiedScope() throws Exception {
        CountDownLatch entered = gate(), release = gate();
        AtomicInteger scoped = new AtomicInteger();
        Recording callback = new Recording() {
            @Override public void scopedLoaded(ModuleData data, String scope, long at, boolean saved) { scoped.incrementAndGet(); }
        };
        Future<?> request = load(api -> { entered.countDown(); await(release); return complete("late"); }, callback);
        await(entered); request.cancel(true); release.countDown(); idleMain();
        assertEquals(0, scoped.get());
        assertTrue(callback.events.isEmpty());
    }

    @Test public void explicitLocalReadNeverOpensRemoteIdentityOrUsesItsCache()throws Exception{
        cache.write(SCOPE_A,KEY,complete("remote private cache"),10L);AtomicInteger opened=new AtomicInteger();
        ModuleRuntime.factory=authenticated->{opened.incrementAndGet();throw new IOException("must not open remote");};
        Recording callback=new Recording();Future<?> request=runtime.loadLocal(()->complete("device only"),callback);requests.add(request);finish(request);
        assertEquals(0,opened.get());assertEquals(1,callback.loaded);assertFalse(callback.saved);assertEquals("device only",callback.visible.payload.getString("text"));assertNull(callback.offered);assertEquals(0,callback.cleared);assertEquals(Collections.singletonList("loaded"),callback.events);
        assertEquals("remote private cache",cache.read(SCOPE_A,KEY).data.payload.getString("text"));
    }
    @Test public void localFailureNeverOffersPreviousRemoteIdentityAsFallback()throws Exception{
        cache.write(SCOPE_A,KEY,complete("do not leak old owner"),10L);Recording callback=new Recording();
        Future<?> request=runtime.loadLocal(()->{throw new IOException("synthetic local read failed");},callback);requests.add(request);finish(request);
        assertEquals(1,callback.failed);assertEquals(0,callback.loaded);assertFalse(callback.hasCachedCopy);assertNull(callback.visible);assertNull(callback.offered);assertEquals("do not leak old owner",cache.read(SCOPE_A,KEY).data.payload.getString("text"));
    }
    @Test public void cancelledLocalReadCannotRenderAfterNavigation()throws Exception{
        CountDownLatch entered=gate(),release=gate();Recording callback=new Recording();
        Future<?> request=runtime.loadLocal(()->{entered.countDown();await(release);return complete("cancelled local payload");},callback);requests.add(request);await(entered);request.cancel(true);release.countDown();idleMain();assertTrue(callback.events.isEmpty());
    }
    @Test public void incompleteLocalReadIsAnErrorAndDoesNotReplaceRemoteCache()throws Exception{
        cache.write(SCOPE_A,KEY,complete("remote still intact"),10L);Recording callback=new Recording();Future<?> request=runtime.loadLocal(()->partial("not complete"),callback);requests.add(request);finish(request);assertEquals(1,callback.failed);assertEquals(0,callback.loaded);assertFalse(callback.hasCachedCopy);assertEquals("remote still intact",cache.read(SCOPE_A,KEY).data.payload.getString("text"));
    }

    @Test public void verifiedScopePrecedesCachedRenderingAndOfflineCopyRequiresUserChoice() throws Exception {
        cache.write(SCOPE_A, KEY, complete("last complete"), 10L);
        CountDownLatch identityEntered = gate(), releaseIdentity = gate();
        CountDownLatch fetchEntered = gate(), releaseFetch = gate();
        ModuleRuntime.factory = authenticated -> {
            assertTrue(authenticated); identityEntered.countDown(); await(releaseIdentity);
            return new ModuleRuntime.Session(NO_NETWORK, SCOPE_A);
        };
        Recording callback = new Recording();
        Future<?> request = load(api -> {
            fetchEntered.countDown(); await(releaseFetch); return complete("fresh complete");
        }, callback);
        await(identityEntered); idleMain();
        assertNull("An unverified identity must not briefly show a previous owner", callback.visible);
        assertTrue(callback.events.isEmpty());
        assertEquals(0, callback.loaded); assertEquals(0, callback.failed);
        releaseIdentity.countDown(); await(fetchEntered); idleMain();
        assertEquals("last complete", callback.visible.payload.getString("text"));
        assertEquals(0, callback.loaded); assertNull(callback.offered);
        releaseFetch.countDown(); finish(request);
        assertEquals(1, callback.loaded); assertTrue(callback.saved); assertEquals(0, callback.cleared);
        assertEquals("fresh complete", callback.visible.payload.getString("text"));
        ModuleCache.Entry saved = cache.read(SCOPE_A, KEY);
        assertNotNull(saved); assertEquals(callback.fetchedAt, saved.fetchedAt);
        assertEquals("fresh complete", saved.data.payload.getString("text"));
        // A later identity-verification outage only offers a deliberate local viewing action.
        ModuleRuntime.factory = authenticated -> { throw new IOException("synthetic identity network outage"); };
        Recording offline = new Recording(); offline.visible = complete("previously visible owner");
        AtomicInteger offlineFetches = new AtomicInteger();
        finish(load(api -> { offlineFetches.incrementAndGet(); return complete("must not fetch"); }, offline));
        assertEquals(0, offlineFetches.get()); assertEquals(0, offline.loaded); assertEquals(1, offline.failed);
        assertFalse(offline.hasCachedCopy); assertNotNull(offline.offered); assertNotNull(offline.offlineFailure);
        assertEquals(SCOPE_A, offline.offered.scope); assertNull(offline.visible);
        assertFalse(offline.events.contains("cached:" + SCOPE_A));
        assertTrue(offline.events.indexOf("offline-available") < offline.events.indexOf("failed"));
    }

    @Test public void changedScopeClearsPreviousIdentityBeforeShowingFreshData() throws Exception {
        cache.write(SCOPE_A, KEY, complete("old identity"), 10L);
        ModuleRuntime.factory = authenticated -> new ModuleRuntime.Session(NO_NETWORK, SCOPE_B);
        CountDownLatch fetchEntered = gate(), releaseFetch = gate();
        Recording callback = new Recording(); callback.visible = complete("previously visible identity");
        Future<?> request = load(api -> {
            fetchEntered.countDown(); await(releaseFetch); return complete("new identity");
        }, callback);
        await(fetchEntered); idleMain();
        assertNull("Old identity must be hidden before the new fetch completes", callback.visible);
        assertEquals(1, callback.cleared); assertEquals(0, callback.loaded);
        assertFalse("A different owner is never rendered, even briefly", callback.events.contains("cached:" + SCOPE_A));
        assertEquals("clear", callback.events.get(0));
        releaseFetch.countDown(); finish(request);
        assertEquals("new identity", callback.visible.payload.getString("text"));
        assertTrue(callback.saved); assertNotNull(cache.read(SCOPE_B, KEY));
        assertEquals("old identity", cache.read(SCOPE_A, KEY).data.payload.getString("text"));
    }

    @Test public void partialResponseKeepsThePreviousCompleteCopyVisibleAndUnchanged() throws Exception {
        cache.write(SCOPE_A, KEY, complete("complete copy"), 15L);
        Recording callback = new Recording(); finish(load(api -> partial("first page only"), callback));
        assertEquals(0, callback.loaded); assertEquals(1, callback.failed); assertTrue(callback.hasCachedCopy);
        assertTrue(callback.failure.getMessage().contains("second-page"));
        assertEquals("complete copy", callback.visible.payload.getString("text"));
        assertEquals(15L, cache.read(SCOPE_A, KEY).fetchedAt);
        assertEquals("complete copy", cache.read(SCOPE_A, KEY).data.payload.getString("text"));
    }

    @Test public void partialResponseWithoutOldCopyIsMarkedPartialAndNeverCached() throws Exception {
        Recording callback = new Recording(); finish(load(api -> partial("only first page"), callback));
        assertEquals(1, callback.loaded); assertEquals(0, callback.failed); assertFalse(callback.saved);
        assertFalse(callback.visible.complete); assertTrue(callback.visible.note.contains("second-page"));
        assertNull(cache.read(SCOPE_A, KEY)); assertNull(cache.readLast(KEY));
    }

    @Test public void forbiddenIdentityDoesNotFallBackToAnOldScope() throws Exception {
        cache.write(SCOPE_A, KEY, complete("old identity must be hidden"), 10L);
        ModuleRuntime.factory = authenticated -> { throw new ApiClient.ApiException(403, "FORBIDDEN", "synthetic identity denied"); };
        AtomicInteger fetches = new AtomicInteger(); Recording callback = new Recording();
        finish(load(api -> { fetches.incrementAndGet(); return complete("must not fetch"); }, callback));
        assertEquals(0, fetches.get()); assertEquals(0, callback.loaded); assertEquals(1, callback.failed);
        assertFalse("403 cannot offer an earlier identity as fallback", callback.hasCachedCopy);
        assertTrue(callback.failure instanceof ApiClient.ApiException);
        assertEquals(403, ((ApiClient.ApiException) callback.failure).status);
        assertTrue("Identity denial must clear any previously visible view", callback.cleared > 0);
        assertNull("403 must not offer an old identity for offline fallback", callback.offered);
        assertFalse(callback.events.contains("cached:" + SCOPE_A));
        assertNull(callback.visible);
        assertEquals("old identity must be hidden", cache.read(SCOPE_A, KEY).data.payload.getString("text"));
    }

    @Test public void damagedScopedCacheNeverPreventsANewCompleteNetworkRead() throws Exception {
        cache.write(SCOPE_A, KEY, complete("damaged cache"), 10L);
        File file = new File(new File(new File(context.getNoBackupFilesDir(), "module-cache-v1"), hash(KEY)), hash(SCOPE_A) + ".json");
        Files.write(file.toPath(), new byte[]{(byte) 0xc3, (byte) 0x28});
        AtomicInteger fetches = new AtomicInteger(); Recording callback = new Recording();
        finish(load(api -> { fetches.incrementAndGet(); return complete("fresh after damaged cache"); }, callback));
        assertEquals(1, fetches.get()); assertEquals(1, callback.loaded); assertEquals(0, callback.failed);
        assertTrue(callback.saved); assertEquals("fresh after damaged cache", callback.visible.payload.getString("text"));
        assertEquals("fresh after damaged cache", cache.read(SCOPE_A, KEY).data.payload.getString("text"));
    }

    @Test public void cancellingARequestSuppressesAlreadyQueuedCallbacksFromThatRequest() throws Exception {
        cache.write(SCOPE_A, KEY, complete("queued old callback"), 10L);
        CountDownLatch fetchEntered = gate(), releaseFetch = gate(), fetchExited = gate();
        Recording callback = new Recording();
        Future<?> request = load(api -> {
            fetchEntered.countDown();
            try { await(releaseFetch); return complete("cancelled fresh result"); }
            finally { fetchExited.countDown(); }
        }, callback);
        await(fetchEntered);
        assertTrue("Worker was blocked after posting cache callbacks", request.cancel(true));
        releaseFetch.countDown(); await(fetchExited); idleMain();
        assertTrue("No queued callback may reach an abandoned screen", callback.events.isEmpty());
        assertEquals(10L, cache.read(SCOPE_A, KEY).fetchedAt);
    }

    private static String hash(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte value : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }
}
