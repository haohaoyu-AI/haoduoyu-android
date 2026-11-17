package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Synthetic only. All fixtures are invented records; no production content is embedded. */
public final class ReadOnlyWebsiteImportTest {
    static final String SCOPE = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    static final String OTHER = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    static final String ID = "20000000-0000-4000-8000-000000000001", KEY = "note-entry:" + ID;
    static final String DAY = "2026-10-26";
    static class Memory implements LocalRepository.Store {
        JSONObject durable;
        boolean throwAfterImport, unreadable, makeCommitUnreadable;
        int importWrites;
        @Override public JSONObject read() throws Exception { if(unreadable)throw new IOException("synthetic read unavailable");return durable==null?null:JsonUtil.copy(durable); }
        @Override public void write(JSONObject state) throws Exception {
            durable=JsonUtil.copy(state);
            if("success".equals(state.optJSONObject("website_read_v1")==null?"":state.getJSONObject("website_read_v1").optString("code"))) {
                importWrites++;
                if(throwAfterImport){throwAfterImport=false;unreadable=makeCommitUnreadable;throw new IOException("synthetic uncertain commit");}
            }
        }
    }
    interface Hook { void run(String path) throws Exception; }
    static final class Fixture implements ApiClient.Transport {
        final SyncEngineTest.Server server = new SyncEngineTest.Server();
        final List<String> calls = new ArrayList<>();
        boolean v2 = true, compact, window, upgradeRequired;
        int identities, days, indexes;
        Hook before = path -> { };
        Hook after = path -> { };
        @Override public ApiClient.Response send(String method,String path,JSONObject body)throws Exception {
            calls.add(method+" "+path);assertEquals("GET",method);assertNull(body);before.run(path);
            JSONObject value;
            if(path.endsWith("/auth/me")) { identities++;value=new JSONObject().put("id",server.currentAccount).put("publicBusiness",server.publicBusiness); }
            else if(path.endsWith(SnapshotDownload.SCOPE_PATH)) {
                if (!compact && !window && !upgradeRequired) return new ApiClient.Response(404,new JSONObject().put("error",new JSONObject().put("code","NOT_FOUND")));
                value=new JSONObject().put("projection","current").put("complete",true).put("scope_only",true).put("scope_id",server.scope);
            }
            else if(path.contains("/workbench-snapshot?window=")) {
                if (upgradeRequired) return new ApiClient.Response(426, new JSONObject().put("error", new JSONObject().put("code", "SNAPSHOT_UPGRADE_REQUIRED")));
                if (!window) return new ApiClient.Response(400, new JSONObject().put("error", new JSONObject().put("code", "VALIDATION_ERROR")));
                java.time.Instant now = java.time.Instant.now();
                LocalDate today = now.atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate();
                String to = path.contains("window=recent") ? today.toString() : path.split("date=")[1].split("&")[0];
                String from = path.contains("window=recent") ? today.minusDays(59).toString() : to;
                JSONObject index = server.index().put("generated_at", now.toString());
                JSONObject day = server.day(to);
                upgrade(index, false); upgrade(day, true);
                value = new JSONObject().put("batch_format", "haoduoyu-workbench-window-v1")
                        .put("coverage", new JSONObject().put("from", from).put("to", to))
                        .put("index", index).put("data", day.getJSONObject("data"));
            }
            else if(path.contains("/workbench-snapshot/index")) {
                indexes++;
                if(!v2&&path.endsWith("?version=2"))return new ApiClient.Response(404,new JSONObject().put("error",new JSONObject().put("code","NOT_FOUND")));
                value=server.index();if(v2)upgrade(value,false);
            } else if(path.startsWith("/api/v1/workbench-snapshot?date=")) {
                days++;String date=path.substring(path.indexOf("date=")+5).split("&")[0];value=server.day(date);if(v2)upgrade(value,true);
                if (compact) {
                    assertTrue(path.endsWith("&manifest_hash="+value.getString("manifest_hash")));
                    value.remove("entities");
                }
            } else throw new AssertionError("Unexpected non-read path: "+path);
            after.run(path);return new ApiClient.Response(200,new JSONObject().put("data",value));
        }
        private static void upgrade(JSONObject envelope,boolean day)throws Exception {
            envelope.put("snapshot_format",SyncEngine.FORMAT_V2);
            String manifest=SyncEngine.hash(new JSONObject().put("snapshot_format",SyncEngine.FORMAT_V2)
                    .put("scope_id",envelope.getString("scope_id")).put("entities",envelope.getJSONArray("entities")));
            envelope.put("manifest_hash",manifest);
            if(day){JSONObject data=envelope.getJSONObject("data");data.put("unscheduled_todos",new JSONArray()).put("note_labels",new JSONArray());
                envelope.put("content_hash",SyncEngine.hash(new JSONObject().put("snapshot_format",SyncEngine.FORMAT_V2)
                        .put("scope_id",envelope.getString("scope_id")).put("date",envelope.getString("date"))
                        .put("timezone","Asia/Shanghai").put("data",data)));
            }else envelope.put("index_hash",manifest);
        }
    }
    static JSONObject note(String id,String date,String text,int version)throws Exception {
        JSONObject row=new JSONObject().put("entity_id","note-entry:"+id).put("entity_type","life_note").put("source","note_entry")
                .put("source_id",id).put("category","life").put("date",date).put("text",text).put("version",version)
                .put("created_at","2026-10-26T10:00:00.000Z").put("updated_at","2026-10-26T10:00:00.000Z").put("deleted_at",JSONObject.NULL);
        return row.put("content_hash",SyncEngine.hash(row));
    }
    static Fixture fixture()throws Exception {Fixture f=new Fixture();f.server.rows.put(KEY,note(ID,DAY,"synthetic website note",1));return f;}
    static ReadOnlyWebsiteImport.Result read(LocalRepository r,Fixture f)throws Exception {
        return new ReadOnlyWebsiteImport(r,new ApiClient(f),new ReadOnlyWebsiteImport.Cancellation(),null).run();
    }
    static void untouchedCore(JSONObject before,JSONObject after)throws Exception {
        for(String key:new String[]{"account_id","scope_id","workspace","entities","operations","conflicts","drafts","status","manifest"})
            assertEquals(key,SyncEngine.canonical(before.get(key)),SyncEngine.canonical(after.get(key)));
    }

    @Test public void freshCompleteReadPreservesLocalDraftsAndNeverUploads()throws Exception {
        Memory m=new Memory();LocalRepository r=new LocalRepository(m);Fixture f=fixture();
        String own=r.create("todo",null,DAY,new JSONObject().put("text","device only"));r.setDraft("keep","unfinished");
        JSONObject before=r.snapshot();assertEquals("success",read(r,f).code);
        assertTrue(r.hasVerifiedWebsiteRead());assertFalse(r.publicUploadAllowed(ApiClient.ORIGIN,SCOPE));
        assertTrue(r.workspace().getBoolean("read_only_import"));assertEquals("unfinished",r.draft("keep"));
        assertEquals("device only",r.snapshot().getJSONObject("entities").getJSONObject(own).getJSONObject("local").getString("text"));
        assertTrue(JsonUtil.equal(before.getJSONArray("operations"),r.snapshot().getJSONArray("operations")));
        assertTrue(JsonUtil.equal(before.getJSONObject("status"),r.snapshot().getJSONObject("status")));
        assertEquals(1,r.websiteReadState().getJSONObject("last_success").getInt("record_count"));
        assertEquals(SyncEngine.FORMAT_V2,r.websiteReadState().getJSONObject("last_success").getString("snapshot_format"));
        assertEquals(2,f.identities);assertEquals(1,f.days);
    }
    @Test public void repeatedReadAndProcessRestartDoNotDuplicateOrDownloadUnchangedBodies()throws Exception {
        Memory m=new Memory();LocalRepository r=new LocalRepository(m);Fixture f=fixture();assertEquals("success",read(r,f).code);
        int days=f.days;JSONObject rows=r.snapshot().getJSONObject("entities");r=new LocalRepository(m);assertEquals("success",read(r,f).code);
        assertEquals(days,f.days);assertTrue(JsonUtil.equal(rows,r.snapshot().getJSONObject("entities")));assertEquals(0,r.snapshot().getJSONArray("operations").length());
    }

    @Test public void compactReadPrioritizesTodayAndResumesAcrossManifestChanges() throws Exception {
        Memory memory = new Memory();
        LocalRepository repository = new LocalRepository(memory);
        Fixture fixture = new Fixture();
        fixture.compact = true;
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        for (int i = 0; i < 8; i++) {
            String id = String.format(java.util.Locale.ROOT, "20000000-0000-4000-8000-%012d", i + 10);
            JSONObject row = note(id, today.minusDays(i).toString(), "synthetic date " + i, 1);
            fixture.server.rows.put(row.getString("entity_id"), row);
        }
        assertEquals("paused", read(repository, fixture).code);
        assertEquals(6, fixture.days);
        String firstLegacyDate = fixture.calls.stream()
                .filter(call -> call.startsWith("GET /api/v1/workbench-snapshot?date="))
                .findFirst().orElseThrow();
        assertTrue(firstLegacyDate.startsWith("GET /api/v1/workbench-snapshot?date=" + today + "&"));
        assertEquals(0, repository.snapshot().getJSONObject("entities").length());
        assertFalse(repository.hasVerifiedWebsiteRead());

        String changed = "20000000-0000-4000-8000-000000000010";
        fixture.server.rows.put("note-entry:" + changed, note(changed, today.toString(), "revised synthetic today", 2));
        repository = new LocalRepository(memory);
        assertEquals("success", read(repository, fixture).code);
        assertEquals(9, fixture.days);
        assertEquals(8, repository.snapshot().getJSONObject("entities").length());
        assertEquals("revised synthetic today", repository.confirmed("note-entry:" + changed).getString("text"));
        assertFalse(repository.publicUploadAllowed(ApiClient.ORIGIN, SCOPE));
    }

    @Test public void windowReadUsesSelectedHistoryAndKeepsProofSeparateFromFullImport() throws Exception {
        LocalRepository repository = new LocalRepository(new Memory());
        Fixture fixture = fixture();
        fixture.window = true;
        String history = "2001-01-01";
        fixture.server.rows.put(KEY, note(ID, history, "synthetic historical note", 1));
        ReadOnlyWebsiteImport read = new ReadOnlyWebsiteImport(repository, new ApiClient(fixture),
                new ReadOnlyWebsiteImport.Cancellation(), null, history);
        assertEquals("success", read.run().code);
        assertTrue(fixture.calls.contains("GET /api/v1/workbench-snapshot?window=date&date="+history+"&version=2"));
        assertEquals(0, fixture.indexes);
        assertFalse(repository.hasVerifiedWebsiteRead());
        assertEquals(history, repository.websiteReadState().getJSONObject("last_window").getString("from"));
        assertNotNull(repository.confirmed(KEY));
        assertFalse(repository.publicUploadAllowed(ApiClient.ORIGIN, SCOPE));
    }

    @Test public void upgradeRequiredNeverFallsBackOrBindsWorkspace() throws Exception {
        LocalRepository repository = new LocalRepository(new Memory());
        Fixture fixture = fixture();
        fixture.upgradeRequired = true;
        assertEquals("upgrade_required", read(repository, fixture).code);
        assertEquals(0, fixture.indexes);
        assertEquals(3, fixture.calls.size());
        assertEquals(0, repository.workspace().length());
    }
    @Test public void interruptedDownloadResumesVerifiedStageWithoutPartialBindingOrMerge()throws Exception {
        Memory m=new Memory();LocalRepository r=new LocalRepository(m);Fixture f=fixture();
        String id="20000000-0000-4000-8000-000000000002";f.server.rows.put("note-entry:"+id,note(id,"2026-10-27","another synthetic note",1));
        JSONObject before=r.snapshot();f.before=path->{if(path.contains("?date=")&&f.days==1)throw new IOException("synthetic disconnect");};
        assertEquals("offline",read(r,f).code);untouchedCore(before,r.snapshot());assertEquals(1,r.websiteReadState().getJSONObject("stage").getJSONObject("rows").length());
        r=new LocalRepository(m);f.before=path->{};assertEquals("success",read(r,f).code);assertEquals(2,f.days);assertEquals(2,r.snapshot().getJSONObject("entities").length());
    }
    @Test public void cancellationBeforeFinalCommitCannotPublishDownloadedRows()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();JSONObject before=r.snapshot();
        ReadOnlyWebsiteImport.Cancellation token=new ReadOnlyWebsiteImport.Cancellation();
        f.after=path->{if(path.endsWith("/auth/me")&&f.identities==2)token.cancel();};
        assertEquals("cancelled",new ReadOnlyWebsiteImport(r,new ApiClient(f),token,null).run().code);untouchedCore(before,r.snapshot());assertFalse(r.hasVerifiedWebsiteRead());
        assertEquals("success",read(r,f).code);
    }
    @Test public void preCancelledReadMakesNoRequest()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();ReadOnlyWebsiteImport.Cancellation token=new ReadOnlyWebsiteImport.Cancellation();token.cancel();
        assertEquals("cancelled",new ReadOnlyWebsiteImport(r,new ApiClient(f),token,null).run().code);assertEquals(0,f.calls.size());
    }
    @Test public void identityChangeAtBookendFailsClosed()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();JSONObject before=r.snapshot();
        f.before=path->{if(path.endsWith("/auth/me")&&f.identities==1)f.server.currentAccount="different-owner";};
        assertEquals("identity_changed",read(r,f).code);untouchedCore(before,r.snapshot());
    }
    @Test public void scopeChangeAndExistingPrivateBindingNeverRedirectOrErase()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());r.discoverPublicTarget(ApiClient.ORIGIN,SCOPE);r.consentPublicUpload(ApiClient.ORIGIN,SCOPE);
        Fixture f=fixture();f.server.scope=OTHER;JSONObject before=r.snapshot();assertEquals("scope_changed",read(r,f).code);untouchedCore(before,r.snapshot());assertEquals(0,f.days);
        LocalRepository privateR=new LocalRepository(new Memory());privateR.bindAccount("private-user");before=privateR.snapshot();f=fixture();assertEquals("needs_attention",read(privateR,f).code);untouchedCore(before,privateR.snapshot());
    }
    @Test public void hashCorruptionAndIncompletePagesAreNeverApplied()throws Exception {
        for(int variant=0;variant<3;variant++) {
            final int kind=variant;LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();JSONObject before=r.snapshot();
            ApiClient.Transport bad=(method,path,body)->{
                ApiClient.Response response=f.send(method,path,body);JSONObject value=response.body.getJSONObject("data");
                if(path.contains("?date=")) {if(kind==0)value.getJSONObject("data").getJSONArray("life_notes").getJSONObject(0).put("text","tampered");
                    else if(kind==1)value.put("has_more",true);else value.put("complete","true");}
                return response;
            };
            assertNotEquals("success",new ReadOnlyWebsiteImport(r,new ApiClient(bad),new ReadOnlyWebsiteImport.Cancellation(),null).run().code);untouchedCore(before,r.snapshot());
        }
    }
    @Test public void changedManifestIsNotAPartialSuccess()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();JSONObject before=r.snapshot();
        f.before=path->{if(path.contains("/index")&&f.indexes==1)f.server.rows.put(KEY,note(ID,DAY,"later web content",2));};
        assertEquals("snapshot_changed",read(r,f).code);untouchedCore(before,r.snapshot());
    }
    @Test public void dirtyFrozenWiresAndDraftsSurviveARealVersionConflict()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();assertEquals("success",read(r,f).code);
        r.consentPublicUpload(ApiClient.ORIGIN,SCOPE);r.edit(KEY,new JSONObject().put("text","my later edit"));r.setDraft("keep","my unsubmitted draft");
        String op=r.nextOperation().getString("op_id");JSONObject wire=new JSONObject().put("identity_mode","public").put("origin",ApiClient.ORIGIN)
                .put("scope_id",SCOPE).put("account_id",r.snapshot().getString("account_id")).put("method","PUT")
                .put("path","/api/v1/note-entries/"+ID).put("body",new JSONObject().put("text","frozen original request"));
        r.freezeOperation(op,wire);JSONObject before=r.snapshot();f.server.rows.put(KEY,note(ID,DAY,"newer synthetic web text",2));assertEquals("success",read(r,f).code);
        assertTrue(r.publicUploadAllowed(ApiClient.ORIGIN,SCOPE));assertTrue(JsonUtil.equal(before.getJSONObject("workspace"),r.workspace()));
        JSONObject after=r.snapshot(),operation=after.getJSONArray("operations").getJSONObject(0);
        assertEquals("conflict",operation.getString("status"));assertTrue(JsonUtil.equal(wire,operation.getJSONObject("wire")));
        assertEquals("my later edit",after.getJSONObject("entities").getJSONObject(KEY).getJSONObject("local").getString("text"));assertEquals("my unsubmitted draft",r.draft("keep"));
        assertEquals(1,after.getJSONArray("conflicts").length());assertEquals(0,f.server.puts+f.server.posts+f.server.patches+f.server.deletes);
    }
    @Test public void localEditsDuringDownloadAreMergedAgainstLatestLocalState()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();
        f.after=path->{if(path.contains("?date=")){r.create("todo",null,DAY,new JSONObject().put("text","saved while reading"));r.setDraft("new","typed while reading");}};
        assertEquals("success",read(r,f).code);assertEquals(2,r.snapshot().getJSONObject("entities").length());assertEquals("typed while reading",r.draft("new"));
    }
    @Test public void changedConsentDuringReadBlocksCommitWithoutRewritingIt()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());r.discoverPublicTarget(ApiClient.ORIGIN,SCOPE);Fixture f=fixture();
        f.before=path->{if(path.endsWith("/auth/me")&&f.identities==1)r.consentPublicUpload(ApiClient.ORIGIN,SCOPE);};
        assertEquals("needs_attention",read(r,f).code);assertTrue(r.publicUploadAllowed(ApiClient.ORIGIN,SCOPE));assertEquals(0,r.snapshot().getJSONObject("entities").length());
    }
    @Test public void uncertainCommittedImportIsReadBackExactlyAndNotReplayed()throws Exception {
        Memory m=new Memory();LocalRepository r=new LocalRepository(m);Fixture f=fixture();m.throwAfterImport=true;
        assertEquals("success",read(r,f).code);assertEquals(1,m.importWrites);assertTrue(r.hasVerifiedWebsiteRead());assertTrue(new LocalRepository(m).hasVerifiedWebsiteRead());
    }
    @Test public void aLargeManifestUsesBoundedPassesAndRetainsAtomicVisibility()throws Exception {
        Memory m=new Memory();LocalRepository r=new LocalRepository(m);Fixture f=new Fixture();
        for(int i=1;i<=38;i++){String id=String.format(java.util.Locale.ROOT,"20000000-0000-4000-8000-%012d",i);f.server.rows.put("note-entry:"+id,note(id,LocalDate.parse(DAY).plusDays(i).toString(),"synthetic day "+i,1));}
        assertTrue(read(r,f).more);assertEquals(0,r.snapshot().getJSONObject("entities").length());assertEquals("",r.snapshot().getString("account_id"));
        r=new LocalRepository(m);assertEquals("success",read(r,f).code);assertEquals(38,r.snapshot().getJSONObject("entities").length());assertEquals(38,f.days);
    }
    @Test public void anEmptyVerifiedSnapshotIsHonestlyZeroAndDoesNotWipeOfflineRecords()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());String key=r.create("todo",null,DAY,new JSONObject().put("text","retained local"));Fixture f=new Fixture();
        assertEquals("success",read(r,f).code);assertEquals(0,r.websiteReadState().getJSONObject("last_success").getInt("record_count"));assertTrue(r.snapshot().getJSONObject("entities").has(key));assertEquals(0,f.days);
    }
    @Test public void fallbackToV1RequiresAnExplicitUnsupportedResponse()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();f.v2=false;assertEquals("success",read(r,f).code);assertEquals(SyncEngine.FORMAT,r.websiteReadState().getJSONObject("last_success").getString("snapshot_format"));
    }
    @Test public void v2SingleLabelCannotEraseV3SidecarPendingSelectionsDraftsOrLocalCatalogs()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();assertEquals("success",read(r,f).code);
        JSONObject server=r.confirmed(KEY);JSONArray full=new JSONArray().put("旅行").put("生活");
        JSONObject cached=new JSONObject().put("labels",full).put("version",1).put("canonical_hash",JsonUtil.sha256(server)).put("stale",false);
        JSONObject namespace=new JSONObject().put("scope_id",SCOPE).put("origin",ApiClient.ORIGIN)
                .put("account_id",r.snapshot().getString("account_id")).put("notes",new JSONObject().put(KEY,cached));
        r.mutateLabelState(state->state.put("schema",1).put("namespaces",new JSONObject().put(SCOPE,namespace))
                .put("operations",new JSONArray()).put("receipts",new JSONArray()));
        LabelRepository labels=new LabelRepository(r);assertTrue(labels.labelsForNote(KEY).getBoolean("known"));
        LocalFeatureRepository catalog=new LocalFeatureRepository(r);catalog.createLabel("本机自定义");catalog.createTemplate("本机常用事项");catalog.setCompletedMode("hide");
        r.setDraft("note:labels","[\"生活\",\"旅行\"]");JSONObject sidecar=r.noteLabelsState(),features=r.nativeFeaturesState();
        assertEquals("success",read(r,f).code);assertEquals(full.toString(),labels.labelsForNote(KEY).getJSONArray("labels").toString());
        JSONObject changed=note(ID,DAY,"new body with only legacy shadow",2);changed.remove("content_hash");changed.put("label","生活");changed.put("content_hash",SyncEngine.hash(changed));f.server.rows.put(KEY,changed);
        assertEquals("success",read(r,f).code);assertFalse(labels.labelsForNote(KEY).getBoolean("known"));
        assertTrue(JsonUtil.equal(sidecar,r.noteLabelsState()));assertTrue(JsonUtil.equal(features,r.nativeFeaturesState()));
        assertEquals("[\"生活\",\"旅行\"]",r.draft("note:labels"));assertFalse(r.snapshot().getJSONObject("entities").getJSONObject(KEY).getJSONObject("local").has("labels"));
        r.editNoteWithLabels(KEY,"local explicit edit",full);assertEquals("success",read(r,f).code);
        assertTrue(labels.labelsForNote(KEY).getBoolean("known"));assertEquals(full.toString(),labels.labelsForNote(KEY).getJSONArray("labels").toString());
    }
    @Test public void unreadableUnknownCommitBlocksSemanticRetryUntilExactDurableRead()throws Exception {
        Memory m=new Memory();LocalRepository r=new LocalRepository(m);Fixture f=fixture();r.setDraft("keep","original draft");m.throwAfterImport=true;m.makeCommitUnreadable=true;
        try{read(r,f);fail("uncertain storage outcome must propagate");}catch(IOException expected){}
        int requests=f.calls.size();try{read(r,f);fail("fence must prevent another network pass");}catch(IOException expected){}
        assertEquals(requests,f.calls.size());assertEquals(1,m.importWrites);
        try{r.setDraft("keep","replacement");fail("unreadable fence must block writes");}catch(IOException expected){}
        m.unreadable=false;r.setDraft("new","after readback");assertEquals("original draft",r.draft("keep"));assertTrue(r.hasVerifiedWebsiteRead());assertEquals(2,m.importWrites);
    }
    @Test public void malformedOrUnknownReadNamespaceIsNotResetByUiMutationOrImport()throws Exception {
        Object[] malformed={"retained raw namespace",JSONObject.NULL,new JSONArray().put("retained"),new JSONObject().put("schema",99).put("future_data","keep"),
                new JSONObject().put("schema",1).put("stage","retained malformed stage"),new JSONObject().put("schema",1).put("last_success",new JSONObject().put("origin",ApiClient.ORIGIN)),
                new JSONObject().put("schema",1).put("message",7),new JSONObject().put("schema",1).put("retry_at",-1)};
        for(Object raw:malformed){Memory m=new Memory();LocalRepository initial=new LocalRepository(m);initial.setDraft("keep","existing input");m.durable.put("website_read_v1",raw);
            LocalRepository r=new LocalRepository(m);JSONObject before=r.snapshot();assertEquals("unavailable",r.websiteReadState().getString("code"));assertFalse(r.hasVerifiedWebsiteRead());
            assertTrue(JsonUtil.equal(before,r.snapshot()));
            try{r.mutateWebsiteReadState(value->value.put("message","replacement"));fail("must preserve malformed namespace");}catch(IllegalStateException expected){}
            Fixture f=fixture();try{read(r,f);fail("import must not repair unknown state");}catch(IllegalStateException expected){}
            assertEquals(0,f.calls.size());assertTrue(JsonUtil.equal(before,r.snapshot()));assertTrue(JsonUtil.equal(before,m.read()));
            try{r.applyWebsiteRead(LocalRepository.identityBinding(before),new JSONArray(),f.server.index(),new JSONObject());fail("atomic apply must refuse too");}catch(IllegalStateException expected){}
            assertTrue(JsonUtil.equal(before,m.read()));
        }
    }
    @Test public void invalidReadMutationRollsBackWithoutDiscardingEarlierProgress()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());r.mutateWebsiteReadState(value->value.put("code","reading").put("message","kept progress"));JSONObject before=r.snapshot();
        try{r.mutateWebsiteReadState(value->value.put("stage",new JSONArray()));fail("invalid writer result must roll back");}catch(IllegalStateException expected){}
        assertTrue(JsonUtil.equal(before,r.snapshot()));assertEquals("kept progress",r.websiteReadState().getString("message"));
    }
    @Test public void restoredUnboundLegacyWithoutWorkspaceStillBecomesReadOnlyOnly()throws Exception {
        Memory m=new Memory();LocalRepository old=new LocalRepository(m);m.durable.remove("workspace");LocalRepository r=new LocalRepository(m);Fixture f=fixture();
        assertEquals("success",read(r,f).code);assertTrue(r.workspace().getBoolean("read_only_import"));assertFalse(r.publicUploadAllowed(ApiClient.ORIGIN,SCOPE));
    }
    @Test public void partialHttpSuccessDoesNotCountAsACompleteRead()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());Fixture f=fixture();JSONObject before=r.snapshot();
        ApiClient.Transport partial=(method,path,body)->new ApiClient.Response(206,f.send(method,path,body).body);
        assertEquals("invalid_response",new ReadOnlyWebsiteImport(r,new ApiClient(partial),new ReadOnlyWebsiteImport.Cancellation(),null).run().code);untouchedCore(before,r.snapshot());
    }
    @Test public void retryAfterDoesNotIssueMoreRequestsUntilItsDeadline()throws Exception {
        LocalRepository r=new LocalRepository(new Memory());final int[] calls={0};ApiClient.Transport server=(method,path,body)->{calls[0]++;return new ApiClient.Response(429,new JSONObject().put("error",new JSONObject().put("code","RATE_LIMITED")),60000);};
        assertEquals("http_error",new ReadOnlyWebsiteImport(r,new ApiClient(server),new ReadOnlyWebsiteImport.Cancellation(),null).run().code);
        assertEquals("retry_wait",new ReadOnlyWebsiteImport(r,new ApiClient(server),new ReadOnlyWebsiteImport.Cancellation(),null).run().code);assertEquals(1,calls[0]);assertFalse(r.hasVerifiedWebsiteRead());
    }
}
