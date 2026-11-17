package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.AndroidApiTransport;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.WorkbenchScope;

/** Separate read-only module pipeline; it never writes the core repository or a server resource. */
public final class ModuleRuntime {
    public interface Fetcher { ModuleData fetch(ModuleApi api) throws Exception; }
    public interface Factory { Session open(boolean authenticated) throws Exception; }
    public static final class Session {
        public final ModuleApi api;
        public final String scope;
        public Session(ModuleApi api, String scope) {
            if (api == null || scope == null || scope.isEmpty()) throw new IllegalArgumentException("Verified read scope required");
            this.api = api; this.scope = scope;
        }
    }
    public interface Callback {
        void cached(ModuleCache.Entry entry);
        /** Offer an unverified previous identity only for an explicit user choice; never render it here. */
        default void offlineAvailable(ModuleCache.Entry entry, Exception failure) { }
        void scopeChanged();
        void loaded(ModuleData data, long fetchedAt, boolean saved);
        /** Only a complete fresh network result carries the currently verified identity.
         * Cached/offline/local delivery continues through its existing explicit callback. */
        default void scopedLoaded(ModuleData data, String verifiedScope, long fetchedAt, boolean saved) {
            loaded(data, fetchedAt, saved);
        }
        void failed(Exception failure, boolean hasCachedCopy);
    }
    private static ModuleRuntime instance;
    static Factory factory = ModuleRuntime::openProduction;
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ModuleCache cache;
    private final Exception cacheProblem;

    private ModuleRuntime(Context context) {
        ModuleCache ready = null; Exception problem = null;
        try { ready = new ModuleCache(context.getApplicationContext()); }
        catch (Exception failure) { problem = failure; }
        cache = ready; cacheProblem = problem;
    }
    public static synchronized ModuleRuntime get(Context context) {
        if (instance == null) instance = new ModuleRuntime(context);
        return instance;
    }
    static synchronized void resetForTests() {
        if (instance != null) { instance.worker.shutdownNow(); instance.main.removeCallbacksAndMessages(null); }
        instance = null; factory = ModuleRuntime::openProduction;
    }

    private static final class LoadHandle implements Future<Object> {
        final AtomicBoolean cancelled = new AtomicBoolean();
        Future<?> future;
        public boolean cancel(boolean interrupt) { cancelled.set(true); return future.cancel(interrupt); }
        public boolean isCancelled() { return cancelled.get() || future.isCancelled(); }
        public boolean isDone() { return future.isDone(); }
        public Object get() throws InterruptedException,ExecutionException { return future.get(); }
        public Object get(long timeout,TimeUnit unit) throws InterruptedException,ExecutionException,TimeoutException { return future.get(timeout,unit); }
    }
    public Future<?> load(String key, boolean authenticated, Fetcher fetcher, Callback callback) {
        LoadHandle handle = new LoadHandle();
        handle.future = worker.submit(() -> {
            ModuleCache.Entry previous = null;
            boolean verifiedScope = false;
            try {
                interrupted();
                Session session = factory.open(authenticated);
                if (session == null) throw new IllegalStateException("Verified module session required");
                verifiedScope = true;
                // No cached content is delivered until the current identity has been verified.
                // A previous scope is retained on disk but cannot become this session's fallback.
                if (cache != null) try {
                    ModuleCache.Entry last = cache.readLast(key);
                    if (last != null && !session.scope.equals(last.scope)) post(handle, callback::scopeChanged);
                } catch (Exception ignored) { /* An unrelated damaged copy cannot block this scope's read. */ }
                if (cache != null) try {
                    ModuleCache.Entry scoped = cache.read(session.scope, key);
                    if (scoped != null) { previous = scoped; post(handle, () -> callback.cached(scoped)); }
                } catch (Exception ignored) { /* A corrupt copy must not prevent a fresh verified fetch. */ }
                interrupted();
                ModuleData data = fetcher.fetch(session.api);
                interrupted();
                if (data == null) throw new IOException("接口没有返回可验证的数据");
                if (!data.complete && previous != null) {
                    post(handle, () -> callback.failed(new IOException(data.note.isEmpty() ? "本次读取未完成，保留上次完整副本" : data.note), true));
                    return;
                }
                long fetchedAt = System.currentTimeMillis(); boolean stored = false;
                if (data.complete && cache != null) try {
                    cache.write(session.scope, key, data, fetchedAt); stored = true;
                } catch (Exception ignored) { /* Fresh data is usable; the UI must say that offline saving failed. */ }
                final boolean saved = stored;
                post(handle, () -> {
                    if (data.complete) callback.scopedLoaded(data, session.scope, fetchedAt, saved);
                    else callback.loaded(data, fetchedAt, saved);
                });
            } catch (Exception failure) {
                if (Thread.currentThread().isInterrupted() || failure instanceof InterruptedException) return;
                boolean denied = failure instanceof ApiClient.ApiException &&
                        (((ApiClient.ApiException)failure).status == 401 || ((ApiClient.ApiException)failure).status == 403);
                if (denied || !verifiedScope) { previous = null; post(handle, callback::scopeChanged); }
                if (!verifiedScope && !denied && failure instanceof IOException
                        && !(failure instanceof ApiClient.ApiException) && cache != null) try {
                    ModuleCache.Entry last = cache.readLast(key);
                    if (last != null) post(handle, () -> callback.offlineAvailable(last, failure));
                } catch (Exception ignored) { /* A damaged offline option is neither shown nor invented. */ }
                boolean old = previous != null;
                Exception reason = failure;
                if (!old && cache == null && failure instanceof IOException && cacheProblem != null)
                    reason = new IOException("当前无法连接，且离线副本不可读取；原有核心资料不受影响", failure);
                final Exception display = reason;
                post(handle, () -> callback.failed(display, old));
            }
        });
        return handle;
    }

    public interface LocalFetcher { ModuleData fetch() throws Exception; }
    /** No session, HTTP, remote identity or module cache is consulted for an explicit device projection. */
    public Future<?> loadLocal(LocalFetcher fetcher,Callback callback){
        LoadHandle handle=new LoadHandle();
        handle.future=worker.submit(()->{
            try{
                interrupted();ModuleData data=fetcher.fetch();interrupted();
                if(data==null||!data.complete)throw new IOException("本机记录未完整读取，原资料保留");
                long at=System.currentTimeMillis();post(handle,()->callback.loaded(data,at,false));
            }catch(Exception failure){
                if(Thread.currentThread().isInterrupted()||failure instanceof InterruptedException)return;
                post(handle,()->callback.failed(failure,false));
            }
        });return handle;
    }

    private void post(LoadHandle handle,Runnable work) {
        if (!Thread.currentThread().isInterrupted() && !handle.cancelled.get())
            main.post(() -> { if (!handle.cancelled.get()) work.run(); });
    }
    private static void interrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Module read cancelled");
    }

    private static Session openProduction(boolean authenticated) throws Exception {
        return openProduction(new ApiClient(new AndroidApiTransport(16 * 1024 * 1024)), authenticated);
    }

    static Session openProduction(ApiClient client, boolean authenticated) throws Exception {
        JSONObject me = null;
        try { me = client.me(); }
        catch (ApiClient.ApiException failure) {
            // work-reminders is explicitly readable without an actor. Protected modules never fall back.
            if (authenticated || failure.status != 401 && failure.status != 403) throw failure;
        }
        String identity;
        if (!authenticated) identity = "public-readable-work-reminders";
        else {
            if (me == null || me.optString("id").isEmpty())
                throw new ApiClient.ApiException(502, "INVALID_IDENTITY", "尚未核实当前工作台身份");
            String id = me.getString("id");
            identity = ApiClient.isPublicBusiness(me) ? "public:" + id + ":" + WorkbenchScope.readId(client)
                    : "owner:" + id + ":owner:" + id;
        }
        String namespace = JsonUtil.sha256(new JSONObject().put("origin", ApiClient.ORIGIN).put("identity", identity));
        ModuleApi reader = new ModuleApi() {
            @Override public JSONObject object(String path) throws Exception { return client.object("GET", path, null); }
            @Override public JSONObject object(String path, JSONObject headers) throws Exception { return client.object("GET", path, null, headers); }
            @Override public JSONArray array(String path) throws Exception { return client.array(path); }
        };
        return new Session(reader, namespace);
    }
}
