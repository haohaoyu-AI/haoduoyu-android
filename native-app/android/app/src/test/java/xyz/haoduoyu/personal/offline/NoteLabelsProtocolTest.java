package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import static org.junit.Assert.*;

/** Actual source-handler synthetic Golden plus protocol boundaries; no network or user records. */
public final class NoteLabelsProtocolTest {
    private static final String LIFE="生活",WORK="工作",TIME="2026-11-04T08:00:28.000Z";
    private interface Checked { void run() throws Exception; }
    private static void rejects(Checked work)throws Exception{try{work.run();fail("Incomplete or inconsistent wire data must be rejected");}catch(IllegalArgumentException expected){}}
    private static JSONObject fixture()throws Exception{
        String configured=System.getProperty("preview3.contract");
        Path p=configured==null?Paths.get("native-app/verification/preview3-api.synthetic.json"):Paths.get(configured);
        if(!Files.isRegularFile(p))p=Paths.get("../verification/preview3-api.synthetic.json");
        if(!Files.isRegularFile(p))p=Paths.get("../../verification/preview3-api.synthetic.json");
        JSONObject result=new JSONObject(new String(Files.readAllBytes(p),StandardCharsets.UTF_8));
        assertTrue(result.getBoolean("synthetic"));assertFalse(result.getBoolean("contains_production_data"));return result;
    }
    private static JSONObject sample(String name)throws Exception{JSONArray cases=fixture().getJSONArray("cases");for(int i=0;i<cases.length();i++){JSONObject c=cases.getJSONObject(i);if(name.equals(c.getString("name"))){assertEquals(200,c.getInt("status"));return c.getJSONObject("response").getJSONObject("data");}}throw new AssertionError(name);}
    private static JSONObject first(String name)throws Exception{return sample(name).getJSONArray("entries").getJSONObject(0);}
    private static JSONObject snapshot(String category)throws Exception{return sample("v2-shadow-cannot-represent-v3-labels").getJSONObject("data").getJSONArray(category+"_notes").getJSONObject(0);}
    private static String repeat(String s,int count){return String.join("",Collections.nCopies(count,s));}
    private static JSONObject registry()throws Exception{return new JSONObject().put("labels_version",3).put("labels",new JSONArray()).put("archived_labels",new JSONArray());}
    private static JSONObject label(String name)throws Exception{return new JSONObject().put("name",name).put("created_at",TIME);}
    private static JSONObject archived(String name)throws Exception{return new JSONObject().put("name",name).put("archived_at",TIME);}
    private static void rawHash(JSONObject raw)throws Exception{JSONObject fields=new JSONObject();for(String k:new String[]{"id","category","date","text","version","change_seq","created_at","updated_at","deleted_at"})fields.put(k,raw.get(k));raw.put("content_hash",JsonUtil.sha256(fields));}
    private static JSONObject canonical(JSONObject raw)throws Exception{JSONObject value=new JSONObject().put("entity_id","note-entry:"+raw.getString("id")).put("entity_type",raw.getString("category")+"_note").put("source","note_entry").put("source_id",raw.getString("id"));for(String k:new String[]{"category","date","version","change_seq","created_at","updated_at","deleted_at"})value.put(k,raw.get(k));if(raw.isNull("deleted_at"))value.put("text",raw.get("text"));rehash(value);return value;}
    private static void rehash(JSONObject canonical)throws Exception{canonical.remove("content_hash");canonical.put("content_hash",JsonUtil.sha256(canonical));}

    @Test public void headersAreExplicitAndDetached()throws Exception{
        JSONObject first=NoteLabelsProtocol.headers();assertEquals("3",first.getString("X-Note-Labels-Version"));assertEquals("1",first.getString("X-Note-Labels-Archive"));assertEquals(2,first.length());first.put("X-Note-Labels-Version","0");assertEquals("3",NoteLabelsProtocol.headers().getString("X-Note-Labels-Version"));
    }
    @Test public void customNameUsesJsTrimNfcAndCodepointsRatherThanUtf16Length()throws Exception{
        assertEquals("café",NoteLabelsProtocol.normalizeCustomName("\ufeff\u00a0 cafe\u0301 \u3000"));
        assertEquals("label",NoteLabelsProtocol.normalizeCustomName("\u000b label \u000c"));
        assertEquals("\u0085name\u180e",NoteLabelsProtocol.normalizeCustomName("\u0085name\u180e"));
        String emoji=repeat("😀",32);assertEquals(64,emoji.length());assertEquals(emoji,NoteLabelsProtocol.normalizeCustomName(emoji));rejects(()->NoteLabelsProtocol.normalizeCustomName(emoji+"a"));
    }
    @Test public void customNameRejectsMalformedUtf16ControlsEmptyAndBuiltinNames()throws Exception{
        for(String value:new String[]{null,"", " \u00a0",LIFE,WORK,"x\u0000y","x\u001fy","\u001fname","x\u007fy","\ud83d","\ude00","\ud83dx"})rejects(()->NoteLabelsProtocol.normalizeCustomName(value));
        assertEquals("😀x",NoteLabelsProtocol.normalizeCustomName("😀x"));
    }
    @Test public void selectionDeduplicatesAndSortsUtf16WithoutAddingOrRemovingLabels()throws Exception{
        JSONArray input=new JSONArray().put("\ue000").put("😀").put(LIFE).put(WORK).put(" cafe\u0301 ").put("café");String before=input.toString();
        JSONArray normalized=NoteLabelsProtocol.normalizeLabels(input);assertEquals(new JSONArray().put("café").put(WORK).put(LIFE).put("😀").put("\ue000").toString(),normalized.toString());assertEquals(before,input.toString());normalized.put("extra");assertEquals(6,input.length());assertEquals(0,NoteLabelsProtocol.normalizeLabels(new JSONArray()).length());
        JSONArray max=new JSONArray();for(int i=0;i<202;i++)max.put("label"+i);assertEquals(202,NoteLabelsProtocol.normalizeLabels(max).length());max.put("label0");rejects(()->NoteLabelsProtocol.normalizeLabels(max));rejects(()->NoteLabelsProtocol.normalizeLabels(new JSONArray().put(JSONObject.NULL)));rejects(()->NoteLabelsProtocol.normalizeLabels(new JSONArray().put(3)));
    }
    @Test public void actualRegistryPreservesArchiveShapeAndDoesNotInventBuiltinRows()throws Exception{
        JSONObject raw=sample("registry-with-archives");String before=raw.toString();JSONObject checked=NoteLabelsProtocol.validateRegistry(raw);assertEquals(before,checked.toString());assertEquals(3,checked.getJSONArray("labels").length());assertEquals(2,checked.getJSONArray("archived_labels").length());for(int i=0;i<checked.getJSONArray("labels").length();i++)assertFalse(LIFE.equals(checked.getJSONArray("labels").getJSONObject(i).getString("name"))||WORK.equals(checked.getJSONArray("labels").getJSONObject(i).getString("name")));
        checked.getJSONArray("labels").getJSONObject(0).put("name","changed copy");assertEquals(before,raw.toString());
    }
    @Test public void registryRejectsOldProjectionMissingArchivesDuplicateRowsAndBadTimestamps()throws Exception{
        JSONObject old=registry().put("labels_version",2);rejects(()->NoteLabelsProtocol.validateRegistry(old));JSONObject missing=registry();missing.remove("archived_labels");rejects(()->NoteLabelsProtocol.validateRegistry(missing));
        JSONObject duplicate=registry().put("labels",new JSONArray().put(label("name")).put(label("name")));rejects(()->NoteLabelsProtocol.validateRegistry(duplicate));
        JSONObject duplicateArchive=registry().put("archived_labels",new JSONArray().put(archived(LIFE)).put(archived(LIFE)));rejects(()->NoteLabelsProtocol.validateRegistry(duplicateArchive));
        rejects(()->NoteLabelsProtocol.validateRegistry(registry().put("labels",new JSONArray().put(label(LIFE)))));
        rejects(()->NoteLabelsProtocol.validateRegistry(registry().put("labels",new JSONArray().put(label("cafe\u0301")))));
        rejects(()->NoteLabelsProtocol.validateRegistry(registry().put("labels",new JSONArray().put(label("name").put("created_at","2026-02-30T00:00:00Z")))));
        JSONArray tooMany=new JSONArray();for(int i=0;i<201;i++)tooMany.put(label("name"+i));rejects(()->NoteLabelsProtocol.validateRegistry(registry().put("labels",tooMany)));
    }
    @Test public void availableNamesHideArchivedBuiltinsAndCustomWithoutDeletingNoteAssociations()throws Exception{
        JSONObject registry=sample("registry-with-archives"),raw=sample("archived-label-does-not-delete-association");String originalRegistry=registry.toString(),originalNote=raw.toString();
        JSONArray available=NoteLabelsProtocol.availableNames(registry);assertEquals(new JSONArray().put("café").put("合成标签B").put(LIFE).toString(),available.toString());assertFalse(available.toString().contains(WORK));assertFalse(available.toString().contains("合成标签A"));
        JSONObject checked=NoteLabelsProtocol.validateEntry(raw,snapshot("life"));assertTrue(checked.getJSONArray("labels").toString().contains(WORK));assertTrue(checked.getJSONArray("labels").toString().contains("合成标签A"));assertEquals(originalRegistry,registry.toString());assertEquals(originalNote,raw.toString());
        assertEquals(new JSONArray().put(WORK).put(LIFE).toString(),NoteLabelsProtocol.availableNames(registry()).toString());
    }
    @Test public void actualLifeAndWorkGoldenValidateDistinctRawAndCanonicalHashes()throws Exception{
        for(String category:new String[]{"life","work"}){JSONObject raw=first(category+"-v3-list"),canonical=snapshot(category);String rawBefore=raw.toString(),canonicalBefore=canonical.toString();assertNotEquals(raw.getString("content_hash"),canonical.getString("content_hash"));JSONObject checked=NoteLabelsProtocol.validateEntry(raw,canonical);assertEquals(raw.getJSONArray("labels").toString(),checked.getJSONArray("labels").toString());assertEquals(3,checked.getInt("labels_version"));assertEquals(rawBefore,raw.toString());assertEquals(canonicalBefore,canonical.toString());checked.getJSONArray("labels").put("copy only");assertEquals(rawBefore,raw.toString());}
    }
    @Test public void oldLabelProjectionLegacyCanonicalAndOperationReceiptCannotHydrateV3()throws Exception{
        JSONObject raw=first("work-v3-list"),canonical=snapshot("work");JSONObject old=JsonUtil.copy(raw);old.remove("labels");old.put("label",WORK);rejects(()->NoteLabelsProtocol.validateEntry(old,canonical));rejects(()->NoteLabelsProtocol.validateEntry(JsonUtil.copy(raw).put("labels_version",2),canonical));
        JSONObject legacy=JsonUtil.copy(canonical).put("source","legacy_daily_note");rehash(legacy);rejects(()->NoteLabelsProtocol.validateEntry(raw,legacy));
        JSONObject receipt=sample("label-write-receipt-later-current-labels");rejects(()->NoteLabelsProtocol.validateEntry(receipt,canonical));
        JSONObject wrongLabels=JsonUtil.copy(raw).put("labels",new JSONArray().put(WORK).put(WORK));rejects(()->NoteLabelsProtocol.validateEntry(wrongLabels,canonical));
    }
    @Test public void tamperedSourceHashAndCanonicalHashAreRejectedIndependently()throws Exception{
        JSONObject raw=first("life-v3-list"),canonical=snapshot("life");rejects(()->NoteLabelsProtocol.validateEntry(JsonUtil.copy(raw).put("text","tampered body"),canonical));rejects(()->NoteLabelsProtocol.validateEntry(JsonUtil.copy(raw).put("content_hash",canonical.getString("content_hash")),canonical));
        rejects(()->NoteLabelsProtocol.validateEntry(raw,JsonUtil.copy(canonical).put("text","tampered canonical body")));rejects(()->NoteLabelsProtocol.validateEntry(raw,JsonUtil.copy(canonical).put("content_hash",raw.getString("content_hash"))));
    }
    @Test public void individuallyAuthenticButDifferentVersionOrBaseFieldsNeverMatch()throws Exception{
        JSONObject raw=first("life-v3-list");for(String key:new String[]{"version","change_seq","category","date","text","created_at","updated_at","deleted_at"}){JSONObject other=canonical(raw);if("version".equals(key)||"change_seq".equals(key))other.put(key,other.getLong(key)+1);else if("category".equals(key))other.put(key,"work").put("entity_type","work_note");else if("date".equals(key))other.put(key,"2026-11-03");else if("deleted_at".equals(key)){other.put(key,TIME);other.remove("text");}else if("text".equals(key))other.put(key,"different text");else other.put(key,"2026-11-04T08:00:29.000Z");rehash(other);rejects(()->NoteLabelsProtocol.validateEntry(raw,other));}
        for(String key:new String[]{"version","change_seq"}){JSONObject invalid=JsonUtil.copy(raw).put(key,9007199254740992L);rejects(()->NoteLabelsProtocol.validateEntry(invalid,snapshot("life")));}
        JSONObject invalidDate=JsonUtil.copy(raw).put("date","0000-01-01");rawHash(invalidDate);rejects(()->NoteLabelsProtocol.validateEntry(invalidDate,canonical(invalidDate)));
    }
    @Test public void tombstoneValidationDoesNotEraseBodyOrLabelsOrInventCanonicalContent()throws Exception{
        JSONObject raw=sample("note-work-deleted-detail"),canonical=canonical(raw);String before=raw.toString(),canonicalBefore=canonical.toString();assertFalse(canonical.has("text"));JSONObject checked=NoteLabelsProtocol.validateEntry(raw,canonical);assertTrue(checked.getBoolean("deleted"));assertEquals(raw.getString("text"),checked.getString("text"));assertEquals(raw.getJSONArray("labels").toString(),checked.getJSONArray("labels").toString());assertEquals(before,raw.toString());assertEquals(canonicalBefore,canonical.toString());
        JSONObject falseDeleted=JsonUtil.copy(raw).put("deleted",false);rejects(()->NoteLabelsProtocol.validateEntry(falseDeleted,canonical));
        JSONObject missing=JsonUtil.copy(raw);missing.remove("can_edit");rejects(()->NoteLabelsProtocol.validateEntry(missing,canonical));
    }
}
