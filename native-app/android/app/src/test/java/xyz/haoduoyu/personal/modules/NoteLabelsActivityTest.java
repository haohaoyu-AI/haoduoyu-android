package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LabelRepository;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import static org.junit.Assert.*;

/** Real native widgets and native SQLite; all HTTP is intercepted at the four-argument transport. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=NoteLabelsActivityTest.TestApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class NoteLabelsActivityTest {
    private static final String TARGET="合成标签B", DRAFT="synthetic-note-body-draft";
    private ActivityController<NoteLabelsActivity> controller;
    private OfflineRuntime runtime;
    private Fake server;
    private Object previousFactory;
    private ProxySelector previousProxy;
    private final List<URI> escapedNetwork=new CopyOnWriteArrayList<>();

    /** Keep Windows JNI database paths short without changing SQLite mode or any system setting. */
    public static final class TestApplication extends Application {
        private File directory;
        private synchronized File directory(){
            if(directory==null)directory=new File(System.getProperty("java.io.tmpdir"),"nlui-"+UUID.randomUUID().toString().substring(0,8));
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IllegalStateException("Cannot create isolated synthetic DB directory");
            return directory;
        }
        @Override public File getDatabasePath(String name){return new File(directory(),"db");}
        @Override public File getNoBackupFilesDir(){return directory();}
        @Override public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory){return openOrCreateDatabase(name,mode,factory,null);}
        @Override public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory,DatabaseErrorHandler handler){
            return SQLiteDatabase.openDatabase(getDatabasePath(name).getAbsolutePath(),factory,SQLiteDatabase.CREATE_IF_NECESSARY,handler);
        }
    }

    @Before public void isolateRuntimeAndPrewarmHostFramework()throws Exception{
        OfflineRuntime prior=singleton();if(prior!=null)closeRuntime(prior);runtimeField("instance").set(null,null);
        previousFactory=runtimeField("transportFactory").get(null);previousProxy=ProxySelector.getDefault();
        server=new Fake(sample("index-before-archive"),sample("registry-initial"));
        runtimeField("transportFactory").set(null,(Supplier<ApiClient.Transport>)()->server);
        ProxySelector.setDefault(new ProxySelector(){
            public List<Proxy> select(URI uri){escapedNetwork.add(uri);throw new SecurityException("Real network forbidden in label UI tests");}
            public void connectFailed(URI uri,SocketAddress address,IOException failure){}
        });
        bootstrapFramework();
        File database=RuntimeEnvironment.getApplication().getDatabasePath("haoduoyu-offline.db");
        assertTrue("Native test DB must retain a short host path",database.getAbsolutePath().length()<240);
        assertFalse("Each UI test needs a fresh real SQLite database",database.exists());
    }

    @After public void closeWorkersAndRestoreTransport()throws Exception{
        try{
            destroy();OfflineRuntime current=singleton();if(current!=null)closeRuntime(current);runtimeField("instance").set(null,null);
            JobScheduler jobs=(JobScheduler)RuntimeEnvironment.getApplication().getSystemService(Context.JOB_SCHEDULER_SERVICE);if(jobs!=null)jobs.cancelAll();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue("Nothing may escape the fake HTTP transport: "+escapedNetwork,escapedNetwork.isEmpty());
            assertTrue("Protocol headers / transport overload changed: "+server.violations,server.violations.isEmpty());
        }finally{runtimeField("transportFactory").set(null,previousFactory);ProxySelector.setDefault(previousProxy);}
    }

    @Test public void nativeCachedActiveHiddenLabelsAndPendingStatusRemainReadableWithoutUploadConsent()throws Exception{
        server.catalog=sample("registry-with-archives");seed(false);
        String id=new LabelRepository(runtime.repository).enqueueCreate("离线待建标签");
        NoteLabelsActivity page=launch();settle(page);assertEquals(0,webViews(page.getWindow().getDecorView()));
        assertTrue(listText(page).contains("合成标签B"));assertTrue(listText(page).contains("生活"));assertFalse(listText(page).contains("合成标签A\n"));
        assertTrue(listText(page).contains("待处理 · 离线待建标签"));assertTrue(listText(page).contains("已保存在本机"));
        assertTrue(page.state.getText().toString().contains("上传未开启"));
        button(page,"已隐藏").performClick();assertTrue(listText(page).contains("合成标签A"));assertTrue(listText(page).contains("工作"));assertTrue(listText(page).contains("已隐藏，历史关联保留"));
        assertEquals(id,onlyOperation().getString("save_id"));assertTrue(server.posts.isEmpty());
    }

    @Test public void offlineCreatePersistsOneSaveIdAcrossActivityRecreationAndKeepsTheOriginalBodyDraft()throws Exception{
        seed(true);NoteLabelsActivity page=launch();settle(page);
        button(page,"新增标签").performClick();AlertDialog add=ShadowAlertDialog.getLatestAlertDialog();EditText input=find(add.getWindow().getDecorView(),EditText.class);
        assertNotNull(input);input.setText("  cafe\u0301新标签  ");add.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        await("Offline create was not durably queued",()->new LabelRepository(runtime.repository).snapshot().getJSONArray("operations").length()==1);settle(page);
        JSONObject op=onlyOperation();String saveId=op.getString("save_id");assertEquals("café新标签",op.getString("name"));assertFalse(op.getBoolean("attempted"));assertFalse(op.has("wire"));
        await("Local queue status was not rendered",()->listText(page).contains("已保存在本机"));assertFalse(listText(page).contains("已上传"));assertTrue(server.posts.isEmpty());
        SqliteStateStore independent=new SqliteStateStore(RuntimeEnvironment.getApplication());
        try{LocalRepository reopened=new LocalRepository(independent);assertEquals(saveId,new LabelRepository(reopened).snapshot().getJSONArray("operations").getJSONObject(0).getString("save_id"));assertEquals("original unsent note body",reopened.draft(DRAFT));}finally{independent.close();}
        destroy();NoteLabelsActivity restored=launch();settle(restored);assertEquals(saveId,onlyOperation().getString("save_id"));assertEquals(1,new LabelRepository(runtime.repository).snapshot().getJSONArray("operations").length());
        assertEquals("original unsent note body",runtime.repository.draft(DRAFT));assertFalse(viewText(restored.getWindow().getDecorView()).contains("已删除"));assertTrue(server.posts.isEmpty());
    }

    @Test public void permanentDeleteRefreshesThenRequiresConfirmationAndLostReplyNeverLooksDeleted()throws Exception{
        seed(true);server.online=true;NoteLabelsActivity page=launch();settle(page);int reads=server.registryReads;
        clickRow(page,TARGET);AlertDialog first=confirmation(page);assertTrue(server.registryReads>reads);assertTrue(server.posts.isEmpty());
        assertTrue(viewText(first.getWindow().getDecorView()).contains("永久删除此标签及全部关联"));first.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        assertEquals(0,new LabelRepository(runtime.repository).snapshot().getJSONArray("operations").length());assertTrue(server.posts.isEmpty());
        clickRow(page,TARGET);AlertDialog confirmed=confirmation(page);assertNotSame(first,confirmed);confirmed.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        await("Confirmed delete did not use the synthetic transport",()->server.posts.size()==1&&onlyOperation().optString("status").equals("uncertain"));settle(page);
        JSONObject operation=onlyOperation(),post=server.posts.get(0);assertEquals("delete",post.getJSONObject("body").getString("action"));assertEquals(operation.getString("save_id"),post.getJSONObject("body").getString("save_id"));
        assertTrue(listText(page).contains("结果待核实，未自动重试"));assertFalse(viewText(page.getWindow().getDecorView()).contains("已删除"));
        assertEquals("original unsent note body",runtime.repository.draft(DRAFT));assertEquals(0,new LabelRepository(runtime.repository).snapshot().getJSONArray("receipts").length());
    }

    @Test public void failedFreshReadAndMissingUploadConsentNeverCreateOrPostPermanentDeletion()throws Exception{
        seed(true);NoteLabelsActivity page=launch();settle(page);int before=server.calls.size();clickRow(page,TARGET);settle(page);
        assertTrue(server.calls.size()>before);assertTrue(page.state.getText().toString().contains("当前无法连接"));assertNoShowingConfirmation();assertTrue(server.posts.isEmpty());
        assertEquals(0,new LabelRepository(runtime.repository).snapshot().getJSONArray("operations").length());
        runtime.local.submit(()->{runtime.repository.pausePublicUpload();return null;}).get(5,TimeUnit.SECONDS);
        server.online=true;page.reload();settle(page);assertTrue("Cached/online labels remain readable while upload is paused",listText(page).contains(TARGET));
        clickRow(page,TARGET);settle(page);assertNoShowingConfirmation();assertTrue(page.state.getText().toString().contains("上传未开启"));
        assertTrue(server.posts.isEmpty());assertEquals(0,new LabelRepository(runtime.repository).snapshot().getJSONArray("operations").length());
        assertFalse(runtime.repository.publicUploadAllowed(ApiClient.ORIGIN,server.index.getString("scope_id")));
    }

    @Test public void unknownDeleteNeedsExplicitReconfirmationAndOnlyReplaysItsOriginalWireOnce()throws Exception{
        seed(true);LabelRepository labels=new LabelRepository(runtime.repository);long now=System.currentTimeMillis();String id=labels.enqueueConfirmed("delete",TARGET,now);
        JSONObject wire=labels.freeze(id,ApiClient.ORIGIN,server.index.getString("scope_id"),now);labels.markAttempted(id,now);labels.markUncertain(id,"synthetic previous reply lost");
        server.online=true;NoteLabelsActivity page=launch();settle(page);assertTrue(server.posts.isEmpty());assertTrue(listText(page).contains("结果待核实，未自动重试"));
        clickRow(page,"待处理 · "+TARGET);AlertDialog manage=ShadowAlertDialog.getLatestAlertDialog();manage.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        await("Attempted request cancellation was not refused",()->page.state.getText().toString().contains("不能取消"));assertEquals(id,onlyOperation().getString("id"));assertTrue(server.posts.isEmpty());
        clickRow(page,"待处理 · "+TARGET);ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();AlertDialog confirm=confirmation(page);
        assertTrue("Fresh read and opening confirmation must not replay the old request",server.posts.isEmpty());assertTrue(JsonUtil.equal(wire,onlyOperation().getJSONObject("wire")));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();await("Explicit reconfirm did not perform exactly one retry",()->server.posts.size()==1&&onlyOperation().optString("status").equals("uncertain"));settle(page);
        assertTrue(JsonUtil.equal(wire.getJSONObject("body"),server.posts.get(0).getJSONObject("body")));assertTrue(JsonUtil.equal(wire.getJSONObject("headers"),server.posts.get(0).getJSONObject("headers")));
        page.reload();settle(page);assertEquals(1,server.posts.size());assertEquals(id,onlyOperation().getString("save_id"));assertFalse(viewText(page.getWindow().getDecorView()).contains("已删除"));
    }

    private void seed(boolean consent)throws Exception{
        runtime=OfflineRuntime.get(RuntimeEnvironment.getApplication());String scope=server.index.getString("scope_id");
        runtime.local.submit(()->{runtime.repository.discoverPublicTarget(ApiClient.ORIGIN,scope);if(consent)runtime.repository.consentPublicUpload(ApiClient.ORIGIN,scope);
            new LabelRepository(runtime.repository).cacheRegistry(scope,server.catalog,System.currentTimeMillis());runtime.repository.setDraft(DRAFT,"original unsent note body");return null;}).get(5,TimeUnit.SECONDS);
    }
    private NoteLabelsActivity launch(){controller=Robolectric.buildActivity(NoteLabelsActivity.class).create().start().resume().visible();return controller.get();}
    private void destroy(){if(controller!=null){controller.pause().stop().destroy();controller=null;}}
    private static void settle(NoteLabelsActivity page)throws Exception{await("Native label refresh did not finish",()->page.refresh.isEnabled()&&field(page,"network",Future.class).isDone());}
    private JSONObject onlyOperation()throws Exception{JSONArray operations=new LabelRepository(runtime.repository).snapshot().getJSONArray("operations");assertEquals(1,operations.length());return operations.getJSONObject(0);}
    private static AlertDialog confirmation(NoteLabelsActivity page)throws Exception{
        await("Fresh read did not produce an explicit confirmation",()->{AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();return d!=null&&d.isShowing()&&viewText(d.getWindow().getDecorView()).contains("确认操作 · ");});
        assertTrue(page.refresh.isEnabled());return ShadowAlertDialog.getLatestAlertDialog();
    }
    private static void assertNoShowingConfirmation(){AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();assertTrue("No destructive confirmation is permitted",d==null||!d.isShowing());}
    private static ListView list(NoteLabelsActivity page){ListView result=find(page.getWindow().getDecorView(),ListView.class);assertNotNull(result);return result;}
    private static String listText(NoteLabelsActivity page){StringBuilder text=new StringBuilder();ListView list=list(page);for(int i=0;i<list.getAdapter().getCount();i++)text.append(viewText(list.getAdapter().getView(i,null,list)));return text.toString();}
    private static void clickRow(NoteLabelsActivity page,String title){ListView list=list(page);for(int i=0;i<list.getAdapter().getCount();i++){View row=list.getAdapter().getView(i,null,list);TextView heading=find(row,TextView.class);if(heading!=null&&title.contentEquals(heading.getText())){list.performItemClick(row,i,i);return;}}fail("Native label row missing: "+title+"\n"+listText(page));}
    private static Button button(NoteLabelsActivity page,String label){Button found=findButton(page.getWindow().getDecorView(),label);assertNotNull("Native button missing: "+label,found);return found;}
    private static Button findButton(View view,String label){if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=findButton(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private static <T> T find(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=find(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private static String viewText(View view){StringBuilder result=new StringBuilder();if(view instanceof TextView)result.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)result.append(viewText(((ViewGroup)view).getChildAt(i)));return result.toString();}
    private static int webViews(View view){int count=view instanceof WebView?1:0;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)count+=webViews(((ViewGroup)view).getChildAt(i));return count;}
    private static long hostMillis(){return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime());}
    private static void await(String message,Callable<Boolean> condition)throws Exception{long end=hostMillis()+10000;do{Shadows.shadowOf(Looper.getMainLooper()).idle();if(condition.call())return;Thread.sleep(10);}while(hostMillis()<end);fail(message);}
    private static Field runtimeField(String name)throws Exception{Field field=OfflineRuntime.class.getDeclaredField(name);field.setAccessible(true);return field;}
    private static OfflineRuntime singleton()throws Exception{return(OfflineRuntime)runtimeField("instance").get(null);}
    private static <T> T field(Object target,String name,Class<T> type)throws Exception{Field field=target.getClass().getDeclaredField(name);field.setAccessible(true);return type.cast(field.get(target));}
    private static void closeRuntime(OfflineRuntime runtime)throws Exception{
        runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);ExecutorService network=field(runtime,"network",ExecutorService.class);network.submit(()->{}).get(5,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();runtime.local.submit(()->{}).get(5,TimeUnit.SECONDS);network.submit(()->{}).get(5,TimeUnit.SECONDS);Shadows.shadowOf(Looper.getMainLooper()).idle();
        runtime.local.shutdown();network.shutdown();if(!runtime.local.awaitTermination(5,TimeUnit.SECONDS))runtime.local.shutdownNow();if(!network.awaitTermination(5,TimeUnit.SECONDS))network.shutdownNow();
        Field store=LocalRepository.class.getDeclaredField("store");store.setAccessible(true);((SqliteStateStore)store.get(runtime.repository)).close();
    }
    private static void bootstrapFramework()throws Exception{
        assertNull("Host bootstrap must not open an application DB",singleton());
        ExecutorService framework=java.util.concurrent.Executors.newSingleThreadExecutor(task->{Thread thread=new Thread(task,"labels-framework-bootstrap");thread.setDaemon(true);return thread;});
        try{assertNotNull(framework.submit(()->new JobInfo.Builder(1,new ComponentName(RuntimeEnvironment.getApplication(),"xyz.haoduoyu.synthetic.FrameworkBootstrapService")).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)).get(60,TimeUnit.SECONDS));}finally{framework.shutdownNow();}
        ExecutorService nativeLoader=java.util.concurrent.Executors.newSingleThreadExecutor(task->{Thread thread=new Thread(task,"labels-native-host-bootstrap");thread.setDaemon(true);return thread;});
        try{assertTrue(nativeLoader.submit(()->{org.robolectric.nativeruntime.DefaultNativeRuntimeLoader.injectAndLoad();return true;}).get(60,TimeUnit.SECONDS));}finally{nativeLoader.shutdownNow();}
        assertNull("JNI bootstrap must not initialize OfflineRuntime",singleton());
    }
    private static JSONObject sample(String name)throws Exception{
        String configured=System.getProperty("preview3.contract");Path path=configured==null?Paths.get("native-app/verification/preview3-api.synthetic.json"):Paths.get(configured);
        if(!Files.isRegularFile(path))path=Paths.get("../verification/preview3-api.synthetic.json");if(!Files.isRegularFile(path))path=Paths.get("../../verification/preview3-api.synthetic.json");
        JSONObject fixture=new JSONObject(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));assertTrue(fixture.getBoolean("synthetic"));assertFalse(fixture.getBoolean("contains_production_data"));
        JSONArray cases=fixture.getJSONArray("cases");for(int i=0;i<cases.length();i++){JSONObject item=cases.getJSONObject(i);if(name.equals(item.getString("name"))){assertEquals(200,item.getInt("status"));return item.getJSONObject("response").getJSONObject("data");}}throw new AssertionError(name);
    }
    private static final class Fake implements ApiClient.Transport{
        final JSONObject index;
        volatile JSONObject catalog;
        volatile boolean online;
        volatile int registryReads;
        final List<JSONObject> calls=new CopyOnWriteArrayList<>(),posts=new CopyOnWriteArrayList<>();
        final List<String> violations=new CopyOnWriteArrayList<>();
        Fake(JSONObject index,JSONObject catalog){this.index=index;this.catalog=catalog;}
        public ApiClient.Response send(String method,String path,JSONObject body)throws Exception{violations.add("Three-argument transport used");throw new IOException("Four-argument transport required");}
        public ApiClient.Response send(String method,String path,JSONObject body,JSONObject headers)throws Exception{
            if(headers==null)violation("Missing protocol header object");
            if(path.startsWith("/api/v1/note-entries/")){
                if(!"3".equals(headers.optString("X-Note-Labels-Version"))||!"1".equals(headers.optString("X-Note-Labels-Archive"))||headers.length()!=2)violation("Incomplete v3+archive headers");
            }else if(headers.length()!=0)violation("Unexpected headers on core request");
            JSONObject call=new JSONObject().put("method",method).put("path",path).put("body",body==null?JSONObject.NULL:JsonUtil.copy(body)).put("headers",JsonUtil.copy(headers));calls.add(call);
            // Count an attempted write even when the synthetic network is offline.
            if("POST".equals(method)&&"/api/v1/note-entries/labels".equals(path))posts.add(call);
            if(!online)throw new IOException("SYNTHETIC offline; real HTTP forbidden");
            if("GET".equals(method)&&"/api/v1/auth/me".equals(path))return ok(new JSONObject().put("id",ApiClient.PUBLIC_BUSINESS_ID).put("publicBusiness",true));
            if("GET".equals(method)&&"/api/v1/workbench-snapshot/scope".equals(path))
                return ok(new JSONObject().put("projection","current").put("complete",true).put("scope_only",true).put("scope_id",index.getString("scope_id")));
            if("GET".equals(method)&&"/api/v1/workbench-snapshot/index?version=2".equals(path))return ok(JsonUtil.copy(index));
            if("GET".equals(method)&&"/api/v1/note-entries/labels".equals(path)){registryReads++;return ok(JsonUtil.copy(catalog));}
            if("POST".equals(method)&&"/api/v1/note-entries/labels".equals(path))throw new IOException("SYNTHETIC response lost after the server may have committed");
            // A periodic/core refresh may ask for a snapshot; never manufacture its contents.
            if("GET".equals(method)&&path.startsWith("/api/v1/workbench-snapshot"))throw new IOException("SYNTHETIC core snapshot unavailable");
            violation("Unexpected request: "+method+" "+path);return null;
        }
        private void violation(String problem)throws IOException{violations.add(problem);throw new IOException(problem);}
        private static ApiClient.Response ok(JSONObject data)throws Exception{return new ApiClient.Response(200,new JSONObject().put("data",data));}
    }
}
