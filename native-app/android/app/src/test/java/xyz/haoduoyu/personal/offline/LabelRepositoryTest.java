package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic durable-outbox tests. No Android, HTTP, credentials, or real records. */
public final class LabelRepositoryTest {
    private static final String ORIGIN="https://haoduoyu.xyz", SCOPE="synthetic-label-scope", TIME="2026-11-04T08:00:00Z";
    private static final long NOW=1_000_000L;
    private interface Checked { void run() throws Exception; }
    private static void refuses(Checked action) throws Exception {
        try { action.run(); fail("Operation must preserve the original state and refuse"); }
        catch (IllegalArgumentException | IllegalStateException expected) { }
    }
    private static final class Store implements LocalRepository.Store {
        String raw; boolean fail;
        public JSONObject read() throws Exception { return raw==null?null:new JSONObject(raw); }
        public void write(JSONObject value) throws Exception { if(fail){fail=false;throw new java.io.IOException("synthetic disk failure");}raw=value.toString(); }
    }
    private static final class Fixture {
        Store store=new Store(); LocalRepository core; LabelRepository labels;
        Fixture() throws Exception { core=new LocalRepository(store);core.bindAccount("synthetic-owner");core.bindScope(SCOPE);labels=new LabelRepository(core); }
        void reload() throws Exception { core=new LocalRepository(store);labels=new LabelRepository(core); }
        String install(JSONObject raw) throws Exception {
            JSONObject canonical=canonical(raw), state=core.snapshot();String key=canonical.getString("entity_id");
            state.getJSONObject("entities").put(key,new JSONObject().put("local",JsonUtil.copy(canonical)).put("server",canonical).put("dirty",false));
            store.write(state);reload();return key;
        }
    }
    private static JSONObject registry() throws Exception { return new JSONObject().put("labels_version",3)
            .put("labels",new JSONArray().put(new JSONObject().put("name","旅行").put("created_at",TIME)))
            .put("archived_labels",new JSONArray()); }
    private static JSONObject raw() throws Exception {
        JSONObject raw=new JSONObject().put("id","11111111-1111-4111-8111-111111111111").put("category","life").put("date","2026-11-04")
                .put("text","合成正文，标签操作不能删改").put("version",1).put("change_seq",1).put("created_at",TIME).put("updated_at",TIME)
                .put("deleted_at",JSONObject.NULL).put("deleted",false).put("can_edit",true).put("labels_version",3).put("labels",new JSONArray().put("旅行").put("生活"));
        JSONObject hash=new JSONObject();for(String key:new String[]{"id","category","date","text","version","change_seq","created_at","updated_at","deleted_at"})hash.put(key,raw.get(key));
        raw.put("content_hash",JsonUtil.sha256(hash));return raw;
    }
    private static JSONObject canonical(JSONObject raw) throws Exception {
        JSONObject row=new JSONObject().put("entity_id","note-entry:"+raw.getString("id")).put("entity_type",raw.getString("category")+"_note")
                .put("source","note_entry").put("source_id",raw.getString("id"));
        for(String key:new String[]{"category","date","text","version","change_seq","created_at","updated_at","deleted_at"})row.put(key,raw.get(key));
        row.put("content_hash",JsonUtil.sha256(row));return row;
    }
    private static JSONObject createReceipt(String name) throws Exception { return new JSONObject().put("name",name).put("labels_version",3).put("created_at",TIME); }
    private static JSONObject deleteReceipt(String name) throws Exception { return new JSONObject().put("name",name).put("labels_version",3).put("deleted",true).put("mode","deleted"); }
    private static JSONObject withoutSidecar(JSONObject core) { JSONObject copy=JsonUtil.copy(core);copy.remove("note_labels_v3");return copy; }

    @Test public void unknownAndV2FirstLabelNeverBecomeCompleteEmptyOrSingleLabelSets() throws Exception {
        Fixture f=new Fixture();JSONObject raw=raw();String key=f.install(raw);
        assertFalse(f.labels.registry().getBoolean("known"));assertFalse(f.labels.labelsForNote(key).getBoolean("known"));
        JSONObject old=JsonUtil.copy(raw);old.remove("labels");old.put("label","生活").put("labels_version",2);
        refuses(()->f.labels.cacheEntry(SCOPE,key,canonical(raw),old));assertFalse(f.labels.labelsForNote(key).getBoolean("known"));
        assertEquals(0,f.labels.labelsForNote(key).getJSONArray("labels").length());
        assertTrue(f.labels.labelsForNote("missing").isNull("version"));
    }

    @Test public void offlineCreateAndLostResponseReuseOnePersistedWireAcrossRestart() throws Exception {
        Fixture f=new Fixture();String id=f.labels.enqueueCreate("  cafe\u0301  ");
        JSONObject wire=f.labels.freeze(id,ORIGIN,SCOPE,NOW);f.labels.markAttempted(id,NOW);f.labels.markUncertain(id,"synthetic lost response");f.reload();
        assertEquals(id,f.labels.nextOperation(NOW+1).getString("save_id"));assertEquals("café",wire.getJSONObject("body").getString("name"));
        assertEquals("3",wire.getJSONObject("headers").getString("X-Note-Labels-Version"));assertEquals("1",wire.getJSONObject("headers").getString("X-Note-Labels-Archive"));
        assertFalse(wire.getJSONObject("body").has("action"));assertEquals("/api/v1/note-entries/labels",wire.getString("path"));
        assertTrue(JsonUtil.equal(wire,f.labels.freeze(id,ORIGIN,SCOPE,NOW+100000)));
        JSONObject persisted=f.labels.snapshot();refuses(()->f.labels.freeze(id,"https://other.example",SCOPE,NOW));assertTrue(JsonUtil.equal(persisted,f.labels.snapshot()));
        wire.getJSONObject("body").put("name","mutated return copy");assertEquals("café",f.labels.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire").getJSONObject("body").getString("name"));
    }

    @Test public void destructiveConfirmationExpiresAtSixtySecondsAndNeedsExplicitReconfirm() throws Exception {
        Fixture f=new Fixture();String id=f.labels.enqueueConfirmed("delete","旅行",NOW);
        assertNotNull(f.labels.nextOperation(NOW+59999));assertNull(f.labels.nextOperation(NOW+60000));
        refuses(()->f.labels.freeze(id,ORIGIN,SCOPE,NOW+60000));
        f.labels.reconfirm(id,NOW+70000);assertNotNull(f.labels.nextOperation(NOW+70001));
        f.labels.freeze(id,ORIGIN,SCOPE,NOW+70001);assertEquals("delete",f.labels.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire").getJSONObject("body").getString("action"));
    }

    @Test public void attemptedDeleteNeverAutomaticallyRetriesEvenAfterProcessDeathAndReconfirmIsOneShot() throws Exception {
        Fixture f=new Fixture();String id=f.labels.enqueueConfirmed("delete","旅行",NOW);JSONObject wire=f.labels.freeze(id,ORIGIN,SCOPE,NOW);
        f.labels.markAttempted(id,NOW);f.reload();assertNull(f.labels.nextOperation(NOW+1));
        f.labels.markUncertain(id,"unknown outcome");assertNull(f.labels.nextOperation(NOW+2));
        f.labels.reconfirm(id,NOW+3);assertNotNull(f.labels.nextOperation(NOW+4));assertTrue(JsonUtil.equal(wire,f.labels.freeze(id,ORIGIN,SCOPE,NOW+4)));
        f.labels.markAttempted(id,NOW+4);assertNull(f.labels.nextOperation(NOW+5));
        refuses(()->f.labels.markAttempted(id,NOW+6));assertTrue(JsonUtil.equal(wire,f.labels.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire")));
    }

    @Test public void cancellationRemovesOnlyUnattemptedSidecarOperationsAndDoesNotTouchCoreQueue() throws Exception {
        Fixture f=new Fixture();f.core.create("todo",null,"2026-11-04",new JSONObject().put("text","untouched core queue"));
        JSONObject before=withoutSidecar(f.core.snapshot());String id=f.labels.enqueueConfirmed("archive","旅行",NOW);f.labels.freeze(id,ORIGIN,SCOPE,NOW);f.labels.cancel(id);
        assertEquals(0,f.labels.snapshot().getJSONArray("operations").length());assertTrue(JsonUtil.equal(before,withoutSidecar(f.core.snapshot())));
        String attempted=f.labels.enqueueConfirmed("delete","旅行",NOW);f.labels.freeze(attempted,ORIGIN,SCOPE,NOW);f.labels.markAttempted(attempted,NOW);
        JSONObject preserved=f.labels.snapshot();refuses(()->f.labels.cancel(attempted));assertTrue(JsonUtil.equal(preserved,f.labels.snapshot()));
    }

    @Test public void visibleRejectionKeepsOriginalWireAndCannotBecomeBackgroundRetry() throws Exception {
        Fixture f=new Fixture();String id=f.labels.enqueueCreate("旅行");JSONObject wire=f.labels.freeze(id,ORIGIN,SCOPE,NOW);f.labels.markAttempted(id,NOW);f.labels.reject(id,"标签已达上限");f.reload();
        assertNull(f.labels.nextOperation(NOW+1));JSONObject op=f.labels.snapshot().getJSONArray("operations").getJSONObject(0);
        assertEquals("rejected",op.getString("status"));assertEquals("标签已达上限",op.getString("error"));assertTrue(JsonUtil.equal(wire,op.getJSONObject("wire")));
    }

    @Test public void deleteAcknowledgementInvalidatesLabelsButPreservesAllNoteBodiesAndCoreOperations() throws Exception {
        Fixture f=new Fixture();JSONObject raw=raw();String key=f.install(raw);f.labels.cacheRegistry(SCOPE,registry(),NOW);f.labels.cacheEntry(SCOPE,key,canonical(raw),raw);
        assertTrue(f.labels.labelsForNote(key).getBoolean("known"));JSONObject before=withoutSidecar(f.core.snapshot());
        String id=f.labels.enqueueConfirmed("delete","旅行",NOW);f.labels.freeze(id,ORIGIN,SCOPE,NOW);f.labels.markAttempted(id,NOW);f.labels.acknowledge(id,deleteReceipt("旅行"));
        assertTrue(JsonUtil.equal(before,withoutSidecar(f.core.snapshot())));assertFalse(f.labels.labelsForNote(key).getBoolean("known"));
        assertTrue(f.labels.registry().getBoolean("stale"));assertEquals(0,f.labels.snapshot().getJSONArray("operations").length());assertEquals(1,f.labels.snapshot().getJSONArray("receipts").length());
        f.labels.cacheEntry(SCOPE,key,canonical(raw),raw);assertTrue(f.labels.labelsForNote(key).getBoolean("known"));
    }

    @Test public void wrongMutationReceiptNeverAcknowledgesOrDiscardsOriginalRequest() throws Exception {
        Fixture f=new Fixture();String id=f.labels.enqueueConfirmed("delete","旅行",NOW);f.labels.freeze(id,ORIGIN,SCOPE,NOW);f.labels.markAttempted(id,NOW);JSONObject before=f.labels.snapshot();
        refuses(()->f.labels.acknowledge(id,deleteReceipt("other")));refuses(()->f.labels.acknowledge(id,deleteReceipt("旅行").put("mode","builtin-hidden")));
        refuses(()->f.labels.acknowledge(id,deleteReceipt("旅行").put("labels_version",2)));assertTrue(JsonUtil.equal(before,f.labels.snapshot()));
        refuses(()->f.labels.acknowledge(id,deleteReceipt("旅行").put("labels_version","3")));assertTrue(JsonUtil.equal(before,f.labels.snapshot()));
    }

    @Test public void hydrationRequiresStillMatchingCanonicalBaselineAndCannotOverwriteDirtyLocalSelection() throws Exception {
        Fixture f=new Fixture();JSONObject raw=raw();String key=f.install(raw);JSONObject canonical=canonical(raw);f.labels.cacheEntry(SCOPE,key,canonical,raw);
        JSONObject core=f.core.snapshot(),entry=core.getJSONObject("entities").getJSONObject(key);
        entry.getJSONObject("local").put("labels",new JSONArray()).put("text","dirty local body");entry.put("dirty",true);f.store.write(core);f.reload();
        f.labels.cacheEntry(SCOPE,key,canonical,raw);assertTrue(f.labels.labelsForNote(key).getBoolean("known"));assertEquals(0,f.labels.labelsForNote(key).getJSONArray("labels").length());
        assertEquals("dirty local body",f.core.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").getString("text"));
        core=f.core.snapshot();entry=core.getJSONObject("entities").getJSONObject(key);entry.getJSONObject("server").put("version",2);f.store.write(core);f.reload();
        refuses(()->f.labels.cacheEntry(SCOPE,key,canonical,raw));
    }

    @Test public void acknowledgedLocalHintIsUnknownUntilHydrationButExplicitDirtySelectionRemainsAuthoritative() throws Exception {
        Fixture f=new Fixture();JSONObject raw=raw();String key=f.install(raw),body=raw.getString("text");JSONObject state=f.core.snapshot();
        JSONObject entry=state.getJSONObject("entities").getJSONObject(key);entry.getJSONObject("local").put("labels",new JSONArray().put("ack hint"));entry.put("labels_unknown",true);
        f.store.write(state);f.reload();assertFalse(f.labels.labelsForNote(key).getBoolean("known"));
        assertEquals("ack hint",f.core.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local").getJSONArray("labels").getString(0));
        f.core.edit(key,new JSONObject().put("text",body+" text-only edit"));assertFalse(f.labels.labelsForNote(key).getBoolean("known"));
        f.labels.cacheEntry(SCOPE,key,canonical(raw),raw);assertTrue(f.labels.labelsForNote(key).getBoolean("known"));
        assertEquals(raw.getJSONArray("labels").toString(),f.labels.labelsForNote(key).getJSONArray("labels").toString());
        assertTrue(f.core.snapshot().getJSONObject("entities").getJSONObject(key).getBoolean("labels_unknown"));
        f.core.editNoteWithLabels(key,body+" explicit edit",new JSONArray());
        assertTrue(f.labels.labelsForNote(key).getBoolean("known"));assertEquals(0,f.labels.labelsForNote(key).getJSONArray("labels").length());
        assertFalse(f.core.snapshot().getJSONObject("entities").getJSONObject(key).getBoolean("labels_unknown"));
        assertTrue(f.core.snapshot().getJSONObject("entities").getJSONObject(key).getBoolean("labels_pending_explicit"));
    }

    @Test public void versionMismatchAndScopeChangeDoNotExposeOrMoveOldAuxiliaryLabelsAndOperations() throws Exception {
        Fixture f=new Fixture();JSONObject raw=raw();String key=f.install(raw);f.labels.cacheRegistry(SCOPE,registry(),NOW);f.labels.cacheEntry(SCOPE,key,canonical(raw),raw);String id=f.labels.enqueueCreate("new label");
        JSONObject core=f.core.snapshot();core.getJSONObject("entities").getJSONObject(key).getJSONObject("local").put("version",2);assertFalse(f.labels.labelsForNote(core,key).getBoolean("known"));
        core.put("scope_id","different-scope");f.store.write(core);f.reload();assertFalse(f.labels.registry().getBoolean("known"));assertFalse(f.labels.labelsForNote(key).getBoolean("known"));assertNull(f.labels.nextOperation(NOW));
        refuses(()->f.labels.freeze(id,ORIGIN,"different-scope",NOW));refuses(()->f.labels.cacheRegistry(SCOPE,registry(),NOW));
        f.labels.cacheRegistry("different-scope",registry().put("labels",new JSONArray()),NOW);assertTrue(f.labels.snapshot().getJSONObject("namespaces").has(SCOPE));assertTrue(f.labels.snapshot().getJSONObject("namespaces").has("different-scope"));
    }

    @Test public void failedCommitIsAtomicAndReadCopiesAndRuntimeMetadataArePreserved() throws Exception {
        Fixture f=new Fixture();f.core.mutateLabelState(s->s.put("wanted_date","2026-11-04").put("wanted_note","synthetic-key").put("status",new JSONObject().put("code","reading")));
        JSONObject before=f.labels.snapshot();String persisted=f.store.raw;f.store.fail=true;
        try{f.labels.enqueueCreate("not committed");fail("disk failure");}catch(java.io.IOException expected){}
        assertEquals(persisted,f.store.raw);assertTrue(JsonUtil.equal(before,f.labels.snapshot()));
        f.labels.cacheRegistry(SCOPE,registry(),NOW);JSONObject copy=f.labels.registry();copy.getJSONArray("labels").getJSONObject(0).put("name","mutated");
        assertEquals("旅行",f.labels.registry().getJSONArray("labels").getJSONObject(0).getString("name"));assertEquals("2026-11-04",f.labels.snapshot().getString("wanted_date"));
        assertEquals("synthetic-key",f.labels.snapshot().getString("wanted_note"));assertEquals("reading",f.labels.snapshot().getJSONObject("status").getString("code"));
    }

    @Test public void receiptsAreBoundedAndDuplicatePendingNamesNeverInventAnotherSaveId() throws Exception {
        Fixture f=new Fixture();String first=f.labels.enqueueCreate("pending");refuses(()->f.labels.enqueueCreate(" pending "));assertEquals(first,f.labels.nextOperation(NOW).getString("save_id"));f.labels.cancel(first);
        for(int i=0;i<22;i++){String name="synthetic label "+i,id=f.labels.enqueueCreate(name);f.labels.freeze(id,ORIGIN,SCOPE,NOW);f.labels.markAttempted(id,NOW);f.labels.acknowledge(id,createReceipt(name));}
        f.reload();assertEquals(20,f.labels.snapshot().getJSONArray("receipts").length());assertEquals("synthetic label 2",f.labels.snapshot().getJSONArray("receipts").getJSONObject(0).getJSONObject("response").getString("name"));
        assertEquals(0,f.core.snapshot().getJSONArray("operations").length());assertEquals(0,f.labels.snapshot().getJSONArray("operations").length());
    }
}
