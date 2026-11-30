package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import xyz.haoduoyu.personal.offline.ApiClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Synthetic responses only: no authenticated network or user database. */
public final class ReviewReaderTest {
    static final String ACCOUNT="V字", HASH="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    interface Handler { JSONObject get(String path,int call) throws Exception; }
    static final class Fake implements ModuleApi {
        final List<String> paths=new ArrayList<>(); final Handler handler;
        Fake(Handler handler){this.handler=handler;}
        public JSONObject object(String path)throws Exception{paths.add(path);return handler.get(path,paths.size());}
        public JSONArray array(String path){throw new AssertionError("Review uses wrapped object GET pages only");}
    }
    static JSONObject page(JSONArray items,long revision,boolean more)throws Exception{return new JSONObject().put("items",items).put("has_more",more).put("read_revision",revision);}
    static String id(int n){return String.format("00000000-0000-4000-8000-%012d",n);}
    static JSONObject row(int n)throws Exception{return new JSONObject().put("id",id(n)).put("account",ACCOUNT).put("content_hash",HASH);}
    static JSONArray rows(int first,int count)throws Exception{JSONArray rows=new JSONArray();for(int i=0;i<count;i++)rows.put(row(first+i));return rows;}
    static JSONObject golden()throws Exception{String configured=System.getProperty("review.contract");Path path=configured==null?Paths.get("../verification/modules-read-contracts.synthetic.json"):Paths.get(configured);if(!Files.isRegularFile(path))path=Paths.get("../../verification/modules-read-contracts.synthetic.json");if(!Files.isRegularFile(path))path=Paths.get("native-app/verification/modules-read-contracts.synthetic.json");return new JSONObject(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));}
    static JSONObject goldenPage(String resource)throws Exception{for(int i=0;i<golden().getJSONArray("golden").length();i++){JSONObject entry=golden().getJSONArray("golden").getJSONObject(i);if((resource+"_list").equals(entry.getString("label")))return entry.getJSONObject("body").getJSONObject("data");}throw new AssertionError(resource);}
    @Test public void goldenEightCollectionsRetainOpaqueHashesAndNullableMetrics()throws Exception{
        Fake api=new Fake((path,call)->{for(String resource:ReviewReader.RESOURCES)if(path.startsWith("/api/v1/review/"+resource+"?"))return goldenPage(resource);throw new AssertionError(path);});
        ModuleData loaded=ReviewReader.read(api,ACCOUNT);assertTrue(loaded.complete);assertEquals(8,api.paths.size());assertEquals(42,loaded.payload.getLong("read_revision"));
        for(int i=0;i<api.paths.size();i++){assertTrue(api.paths.get(i).contains("account=V%E5%AD%97"));if(i>0)assertTrue(api.paths.get(i).endsWith("&read_revision=42"));}
        JSONObject article=loaded.payload.getJSONArray("articles").getJSONObject(0);assertEquals(goldenPage("articles").getJSONArray("items").getJSONObject(0).getString("content_hash"),article.getString("content_hash"));assertTrue(loaded.payload.getJSONArray("snapshots").length()>0);
        assertEquals(goldenPage("snapshots").getJSONArray("items").getJSONObject(0).getDouble("ctr"),loaded.payload.getJSONArray("snapshots").getJSONObject(0).getDouble("ctr"),0);
    }
    @Test public void paginationUses100OffsetAndSafeLongRevision()throws Exception{
        long revision=9007199254740991L;Fake api=new Fake((path,call)->path.contains("/notes?")?page(path.contains("offset=100")?rows(1001,1):rows(1,100),revision,!path.contains("offset=100")):page(new JSONArray(),revision,false));
        ModuleData result=ReviewReader.read(api,ACCOUNT);assertEquals(101,result.payload.getJSONArray("notes").length());assertTrue(api.paths.stream().anyMatch(p->p.contains("offset=100&read_revision="+revision)));assertEquals(revision,result.payload.getLong("read_revision"));
    }
    @Test public void terminal100AndEmptyPagesAreComplete()throws Exception{
        Fake api=new Fake((path,call)->page(path.contains("/notes?")?rows(1,100):new JSONArray(),7,false));assertEquals(100,ReviewReader.read(api,ACCOUNT).payload.getJSONArray("notes").length());assertEquals(8,api.paths.size());
        assertEquals(0,ReviewReader.read(new Fake((p,c)->page(new JSONArray(),1,false)),"unknown-account").payload.getJSONArray("articles").length());
    }
    @Test public void revisionMismatchRestartsWholeBatchOnce()throws Exception{
        Fake api=new Fake((path,call)->page(new JSONArray(),call==2?8:7,false));assertTrue(ReviewReader.read(api,ACCOUNT).complete);assertEquals(10,api.paths.size());assertTrue(api.paths.get(2).contains("/articles?"));assertFalse(api.paths.get(2).contains("read_revision"));
    }
    @Test public void repeatedRevisionMismatchFailsAfterOnlyTwoWholeAttempts()throws Exception{
        Fake api=new Fake((path,call)->page(new JSONArray(),path.contains("/articles?")?7:8,false));expectFailure(api);assertEquals(4,api.paths.size());
    }
    @Test public void apiRevisionErrorAlsoRestartsOnceAndNetworkErrorsDoNotRetry()throws Exception{
        Fake api=new Fake((path,call)->{if(call==2)throw new ApiClient.ApiException(409,"READ_REVISION_CHANGED","synthetic");return page(new JSONArray(),7,false);});assertTrue(ReviewReader.read(api,ACCOUNT).complete);assertEquals(10,api.paths.size());
        Fake offline=new Fake((path,call)->{throw new IOException("synthetic offline");});expectFailure(offline);assertEquals(1,offline.paths.size());
    }
    @Test public void duplicateIdsNeverBecomeSilentDeduplicationSuccess()throws Exception{
        Fake api=new Fake((path,call)->page(path.contains("/notes?")?new JSONArray().put(row(1)).put(row(1)):new JSONArray(),7,false));expectFailure(api);
        Fake acrossPages=new Fake((path,call)->path.contains("/notes?")?page(path.contains("offset=100")?rows(100,1):rows(1,100),7,!path.contains("offset=100")):page(new JSONArray(),7,false));expectFailure(acrossPages);
    }
    @Test public void malformedPaginationAndRevisionFailWithoutACompleteResult()throws Exception{
        for(JSONObject invalid:new JSONObject[]{new JSONObject().put("items",new JSONArray()).put("has_more",true).put("read_revision",7),page(new JSONArray(),7,false).put("has_more","false"),page(new JSONArray(),7,false).put("read_revision",1.5),page(new JSONArray(),7,false).put("read_revision",9007199254740992L),page(new JSONArray(),7,false).put("read_revision",JSONObject.NULL)})expectFailure(new Fake((p,c)->invalid));
    }
    @Test public void foreignAccountRowsAndKnownForeignSnapshotsAreFilteredButUnknownOrphansFail()throws Exception{
        Fake scoped=new Fake((path,call)->page(path.contains("/articles?")?new JSONArray().put(row(1)).put(row(2).put("account","other")):path.contains("/snapshots?")?new JSONArray().put(row(3).put("article_id",id(1))).put(row(4).put("article_id",id(2))):new JSONArray(),7,false));ModuleData result=ReviewReader.read(scoped,ACCOUNT);assertEquals(1,result.payload.getJSONArray("articles").length());assertEquals(1,result.payload.getJSONArray("snapshots").length());
        Fake orphan=new Fake((path,call)->page(path.contains("/snapshots?")?new JSONArray().put(row(4).put("article_id",id(999))):new JSONArray(),7,false));expectFailure(orphan);
    }
    @Test public void accountNamesAreStringsEncodedOnceWithUtf8Bound()throws Exception{
        assertEquals("V字",ReviewReader.account(" V字 "));String forty=String.join("",java.util.Collections.nCopies(40,"字"));assertEquals(forty,ReviewReader.account(forty));try{ReviewReader.account(forty+"a");fail();}catch(IllegalArgumentException expected){}
        for(String invalid:new String[]{""," ","name\nsecond","name\tsecond"})try{ReviewReader.account(invalid);fail();}catch(IllegalArgumentException expected){}
        Fake api=new Fake((p,c)->page(new JSONArray(),7,false));ReviewReader.read(api,"name+other &字");assertTrue(api.paths.get(0).contains("account=name%2Bother+%26%E5%AD%97&offset=0"));
    }
    @Test public void detailUsesAllowlistedUuidPathWithoutAnyQuery()throws Exception{
        Fake api=new Fake((p,c)->row(1));assertEquals(id(1),ReviewReader.detail(api,"articles",id(1)).getString("id"));assertEquals("/api/v1/review/articles/"+id(1),api.paths.get(0));
        try{ReviewReader.detail(api,"articles?account=other",id(1));fail();}catch(IllegalArgumentException expected){}
        try{ReviewReader.detail(api,"articles","../other");fail();}catch(IllegalArgumentException expected){}assertEquals(1,api.paths.size());
    }
    @Test public void oversizedUtf8BundleFailsWithExplicitBudgetInsteadOfTruncating()throws Exception{
        char[] chars=new char[4*1024*1024+1];java.util.Arrays.fill(chars,'字');JSONObject giant=row(1).put("body_md",new String(chars));Fake api=new Fake((p,c)->page(p.contains("/notes?")?new JSONArray().put(giant):new JSONArray(),7,false));try{ReviewReader.read(api,ACCOUNT);fail();}catch(ReviewReader.ReadFailure expected){assertEquals("READ_BUDGET",expected.code);}
    }
    private static void expectFailure(Fake api)throws Exception{try{ReviewReader.read(api,ACCOUNT);fail("An incomplete, duplicated, or stale bundle must never be marked complete");}catch(IOException expected){}}

    @Test public void benchmarkArticlesPreserveAll101RowsAndTheirParentAndUsageMetadata() throws Exception {
        String parent = id(500);
        Fake api = new Fake((path, call) -> {
            if (path.contains("/benchmark-accounts?")) return page(new JSONArray().put(row(500)), 42, false);
            if (!path.contains("/benchmark-articles?")) return page(new JSONArray(), 42, false);
            boolean next = path.contains("offset=100");
            JSONArray rows = next ? rows(101, 1) : rows(1, 100);
            for (int index = 0; index < rows.length(); index++) {
                rows.getJSONObject(index).put("benchmark_account_id", parent)
                        .put("used_by_article_ids", next ? new JSONArray().put(id(201)) : new JSONArray());
            }
            return page(rows, 42, !next);
        });
        JSONArray stored = ReviewReader.read(api, ACCOUNT).payload.getJSONArray("benchmarkArticles");
        assertEquals(101, stored.length());
        assertEquals(id(100), stored.getJSONObject(99).getString("id"));
        assertEquals(id(101), stored.getJSONObject(100).getString("id"));
        assertEquals(id(201), stored.getJSONObject(100).getJSONArray("used_by_article_ids").getString(0));
        assertTrue(api.paths.contains("/api/v1/review/benchmark-articles?account=V%E5%AD%97&offset=100&read_revision=42"));
    }
}
