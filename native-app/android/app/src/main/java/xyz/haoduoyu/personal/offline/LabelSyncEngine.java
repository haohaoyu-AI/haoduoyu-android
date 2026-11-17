package xyz.haoduoyu.personal.offline;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Full v3 label reads are independent of the incomplete v2 label projection. */
public final class LabelSyncEngine {
    public static final class Result {
        public final int hydrated, committed;
        public final boolean more;
        Result(int hydrated,int committed,boolean more){this.hydrated=hydrated;this.committed=committed;this.more=more;}
    }
    private final LocalRepository core;
    private final LabelRepository labels;
    private final ApiClient api;
    private long started;
    private String scope;
    private ReadCancellation readCancellation;
    /** Cancellation and the final cache commit are serialized; never cancels or replays an outbox. */
    public static final class ReadCancellation {
        private boolean cancelled;
        public synchronized void cancel() { cancelled = true; }
        public synchronized boolean isCancelled() { return cancelled; }
        private synchronized void commit(CacheCommit action) throws Exception { check(); action.run(); }
        private void check() throws InterruptedIOException {
            if (isCancelled() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("标签读取已取消，原草稿保留");
        }
    }
    private interface CacheCommit { void run() throws Exception; }

    private static final String PREFIX=ApiClient.PREFIX;
    public LabelSyncEngine(LocalRepository core,ApiClient api){this.core=core;this.labels=new LabelRepository(core);this.api=api;}

    public Result run() throws Exception {
        try { return runOnce(); }
        catch(Exception failure) { respectRetry(failure); throw failure; }
    }
    /** Explicit single-note GET-only hydration. Never enables sync, discovers a target, or visits an outbox. */
    public Result readOnly(String key, String expectedAccount, String expectedScope, ReadCancellation cancellation) throws Exception {
        if (cancellation == null) throw new IllegalArgumentException("标签读取需要取消标识");
        started = System.currentTimeMillis(); readCancellation = cancellation;
        try {
            checkTime();
            long retry = 0; try { retry = Long.parseLong(core.uiState("server_retry_until", "0")); } catch (NumberFormatException ignored) { }
            if (retry > started) throw new IOException("服务端要求稍后重试；正文和标签草稿保留");
            JSONObject initial = core.snapshot();
            requireReadBinding(initial, expectedAccount, expectedScope);
            JSONObject entry = initial.getJSONObject("entities").optJSONObject(key);
            JSONObject canonical = entry == null ? null : entry.optJSONObject("server");
            if (key == null || canonical == null || !"note_entry".equals(canonical.optString("source"))
                    || !key.equals(canonical.optString("entity_id")) || !canonical.has("deleted_at") || !canonical.isNull("deleted_at"))
                throw new IOException("尚无可核对的网页记录；请先在设置中读取网页资料，原保存和草稿保留");
            String sourceId = canonical.optString("source_id");
            if (!sourceId.matches("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}")
                    || !("note-entry:" + sourceId).equals(key))
                throw new IOException("记录标识无法核实；请先在设置中重新读取网页资料，原记录保留");
            if (!ApiClient.isPublicBusiness(api.me())) throw new IOException("网站身份尚未核实，未读取或上传标签");
            checkTime();
            WorkbenchScope begin = readScope(); scope = begin.id;
            if (!expectedScope.equals(scope)) throw new IOException("网站范围与本机绑定不同，原标签和草稿保留");
            final JSONObject validated;
            try { validated = readEntry(canonical); }
            catch (IllegalArgumentException invalid) { throw new IOException("记录或标签版本已变化；请先在设置中重新读取网页资料，再读取完整标签", invalid); }
            verifyHydration(begin, java.util.Collections.singletonList(canonical), java.util.Collections.singletonList(validated));
            checkTime();
            if (!ApiClient.isPublicBusiness(api.me())) throw new IOException("读取期间网站身份已变化，未替换原标签缓存；请重新核对网站身份");
            checkTime();
            cancellation.commit(() -> {
                checkTime();
                synchronized (core) {
                    requireReadBinding(core.snapshot(), expectedAccount, expectedScope);
                    labels.cacheEntry(expectedScope, key, canonical, validated);
                }
            });
            return new Result(1, 0, false);
        } catch (Exception failure) { respectRetry(failure); throw failure; }
        finally { readCancellation = null; }
    }
    private static void requireReadBinding(JSONObject state, String account, String scope) throws IOException {
        JSONObject target = state.optJSONObject("workspace");
        if (scope == null || !scope.matches("[a-f0-9]{64}") || account == null || target == null
                || !"public".equals(target.optString("mode")) || !ApiClient.ORIGIN.equals(target.optString("origin"))
                || !scope.equals(target.optString("scope_id")) || !scope.equals(state.optString("scope_id"))
                || !account.equals(target.optString("account_id")) || !account.equals(state.optString("account_id"))
                || !account.equals(LocalRepository.publicAccountId(ApiClient.ORIGIN, scope)))
            throw new IOException("本机尚未绑定可核实的网站身份；请先在设置中读取网页资料，原授权和草稿保留");
    }
    private Result runOnce() throws Exception {
        started=System.currentTimeMillis();checkTime();
        long retry=0;try{retry=Long.parseLong(core.uiState("server_retry_until","0"));}catch(NumberFormatException ignored){}
        if(retry>started)throw new IOException("服务端要求稍后重试，标签原稿与操作保留");
        if(!ApiClient.isPublicBusiness(api.me()))throw new IOException("标签工作台身份尚未核实，未切换身份或上传");
        WorkbenchScope begin=readScope();scope=begin.id;
        JSONObject workspace=core.workspace();
        if(!"public".equals(workspace.optString("mode"))||!ApiClient.ORIGIN.equals(workspace.optString("origin"))
                ||!scope.equals(workspace.optString("scope_id"))||!scope.equals(core.snapshot().optString("scope_id")))
            throw new IOException("标签目标与本机工作台范围不同，旧缓存和操作保留");
        refreshRegistry();

        // A single registry GET is consistent on its own. Archive changes are not in v2 hashes.
        // Verify note hydration separately from the registry.
        JSONObject state=core.snapshot();JSONObject entries=state.getJSONObject("entities");
        JSONObject auxiliary=core.noteLabelsState();
        String day=auxiliary.optString("wanted_date",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
        String wanted=auxiliary.optString("wanted_note","");
        Set<String> candidates=new LinkedHashSet<>();if(!wanted.isEmpty())candidates.add(wanted);
        for(String key:JsonUtil.keys(entries)){
            JSONObject entry=entries.optJSONObject(key),row=entry==null?null:entry.optJSONObject("server");
            if(row!=null&&"note_entry".equals(row.optString("source"))&&day.equals(row.optString("date"))
                    &&row.isNull("deleted_at"))candidates.add(key);
        }
        List<String> keys=new ArrayList<>();List<JSONObject> canonical=new ArrayList<>(),raw=new ArrayList<>();
        int eligible=0;
        for(String key:candidates){
            JSONObject entry=entries.optJSONObject(key),row=entry==null?null:entry.optJSONObject("server");
            if(row==null||!"note_entry".equals(row.optString("source"))||!row.isNull("deleted_at"))continue;
            if(labels.labelsForNote(key).optBoolean("known"))continue;
            eligible++;if(keys.size()>=8)continue;
            JSONObject validated=readEntry(row);
            keys.add(key);canonical.add(row);raw.add(validated);
        }
        if(!keys.isEmpty()){
            verifyHydration(begin,canonical,raw);
            for(int i=0;i<keys.size();i++)labels.cacheEntry(scope,keys.get(i),canonical.get(i),raw.get(i));
        }

        int committed=0;
        for(int attempt=0;attempt<2;attempt++){
            checkTime();JSONObject op=labels.nextOperation(System.currentTimeMillis());if(op==null)break;
            if(!core.publicUploadAllowed(ApiClient.ORIGIN,scope))break;
            if(!scope.equals(readScope().id))throw new IOException("标签目标范围已变化，原操作未发送");
            String id=op.getString("id");
            JSONObject wire;
            synchronized(core){
                // Authorization may change while the scope is being checked.
                if(!core.publicUploadAllowed(ApiClient.ORIGIN,scope))break;
                wire=labels.freeze(id,ApiClient.ORIGIN,scope,System.currentTimeMillis());
                // Persist admission before transport so an uncertain permanent action is never auto-replayed.
                labels.markAttempted(id);
            }
            try{
                JSONObject response=api.object(wire.getString("method"),wire.getString("path"),wire.getJSONObject("body"),wire.getJSONObject("headers"));
                validateAcknowledgement(op,response);labels.acknowledge(id,response);committed++;
            }catch(Exception failure){
                labels.markUncertain(id,safe(failure));respectRetry(failure);throw failure;
            }
        }
        if(committed>0)refreshRegistry();
        final int hydrated=keys.size(),written=committed;
        final boolean more=eligible>hydrated;
        core.mutateLabelState(s->s.put("status",new JSONObject().put("code",more?"partial":"ready")
                .put("message",more?"标签已分批读取，其他记录按需继续核对":"标签已核对；离线副本可用")
                .put("updated_at",System.currentTimeMillis()).put("hydrated",hydrated).put("committed",written)));
        return new Result(hydrated,committed,more);
    }
    private void refreshRegistry()throws Exception{
        checkTime();JSONObject value=api.object("GET",PREFIX+"/note-entries/labels",null,NoteLabelsProtocol.headers());
        if(!scope.equals(readScope().id))throw new IOException("标签读取期间工作台范围已变化，未替换原副本");
        labels.cacheRegistry(scope,NoteLabelsProtocol.validateRegistry(value),System.currentTimeMillis());
    }
    private WorkbenchScope readScope() throws Exception {
        return WorkbenchScope.read(path -> {
            checkTime();
            return api.object("GET", PREFIX + path, null);
        });
    }
    private JSONObject readEntry(JSONObject canonical) throws Exception {
        checkTime();
        JSONObject raw = api.object("GET", PREFIX + "/note-entries/" + canonical.getString("source_id"),
                null, NoteLabelsProtocol.headers());
        checkTime();
        return NoteLabelsProtocol.validateEntry(raw, canonical);
    }
    private void verifyHydration(WorkbenchScope begin, List<JSONObject> canonical, List<JSONObject> first) throws Exception {
        if (begin.legacyIndexHash == null) {
            // The scope endpoint proves identity. Re-read each relevant versioned
            // entry to check full v3 labels without building another history window.
            for (int i = 0; i < canonical.size(); i++) {
                if (!JsonUtil.equal(first.get(i), readEntry(canonical.get(i)))) {
                    throw new IOException("标签读取期间网页已变化；保留原副本，请重新核对");
                }
            }
        }
        if (!begin.sameProof(readScope())) {
            throw new IOException("标签读取期间网站范围或记录已变化；保留原副本，请重新核对");
        }
    }
    private static void validateAcknowledgement(JSONObject op,JSONObject response)throws Exception{
        String action=op.getString("action");
        if(response.optInt("labels_version")!=3||!op.getString("name").equals(response.optString("name")))throw new IOException("标签回执与原操作不一致");
        if("create".equals(action))Instant.parse(response.getString("created_at"));
        else if("delete".equals(action)){
            String expected="生活".equals(op.getString("name"))||"工作".equals(op.getString("name"))?"builtin-hidden":"deleted";
            if(!Boolean.TRUE.equals(response.opt("deleted"))||!expected.equals(response.optString("mode")))throw new IOException("标签删除回执不完整");
        }else if("archive".equals(action))Instant.parse(response.getString("archived_at"));
        else if("restore".equals(action)){if(!response.has("archived_at")||!response.isNull("archived_at"))throw new IOException("标签恢复回执不完整");}
        else throw new IOException("未知标签操作，原请求已保留");
    }
    private void checkTime()throws InterruptedIOException{
        if (readCancellation != null) readCancellation.check();
        if(Thread.currentThread().isInterrupted()||System.currentTimeMillis()-started>45000)throw new InterruptedIOException("标签读取已暂停，保留原操作");
    }
    private void respectRetry(Exception failure)throws Exception{
        if(failure instanceof ApiClient.ApiException&&((ApiClient.ApiException)failure).retryAfterMillis>0)
            core.setUiState("server_retry_until",Long.toString(System.currentTimeMillis()+Math.min(86400000,((ApiClient.ApiException)failure).retryAfterMillis)));
    }
    public static String safe(Exception failure){if(failure instanceof ApiClient.TransportException)return "当前无法连接，原操作结果待核实";String message=failure.getMessage();return message==null?"标签操作未完成":message.substring(0,Math.min(180,message.length()));}
}
