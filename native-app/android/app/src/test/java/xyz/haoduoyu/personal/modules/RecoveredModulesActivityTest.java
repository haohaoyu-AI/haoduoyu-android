package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.text.Spanned;
import android.text.style.URLSpan;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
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
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.offline.LocalRepository;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import static org.junit.Assert.*;

/** Synthetic retained archives only. No account, browser, phone or production data is opened. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class,qualifiers="w360dp-h800dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class RecoveredModulesActivityTest {
    private ActivityController<RecoveredModulesActivity> controller;
    private RecoveredModulesActivity activity;
    private RecoveredModulesActivity.Source original;
    private Context app;
    private String id;
    private final CountDownLatch release=new CountDownLatch(1);
    private final AtomicInteger networkCalls=new AtomicInteger();

    @Before public void before()throws Exception {
        app=RuntimeEnvironment.getApplication();original=RecoveredModulesActivity.source;
        remove(IndependentBackupActions.directory(app));
        ModuleRuntime.resetForTests();
        ModuleRuntime.factory=authenticated->{networkCalls.incrementAndGet();throw new AssertionError("Recovered archives must not open a network identity");};
        id=RecoveredModulesCatalogTest.saveArchive(IndependentBackupActions.directory(app),RecoveredModulesCatalogTest.fixture());
    }
    @After public void after()throws Exception {
        release.countDown();close();RecoveredModulesActivity.source=original;
        ModuleRuntime.resetForTests();idle();assertEquals("Unexpected network identity access",0,networkCalls.get());
    }

    @Test public void opensOnlyExactRequestedArchiveOffMainThreadAndNeverCreatesActiveStores()throws Exception {
        JSONObject otherFixture=RecoveredModulesCatalogTest.fixture();otherFixture.put("exported_at","2026-11-08T12:34:56Z");
        String other=RecoveredModulesCatalogTest.saveArchive(IndependentBackupActions.directory(app),otherFixture);
        // An unrelated damaged sibling must not be used as an excuse to choose another archive.
        File sibling=new File(IndependentBackupActions.directory(app),NativeBackupArchiveStore.newActionId()+".json");
        Files.write(sibling.toPath(),"UNRELATED_CORRUPT_SYNTHETIC".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String,byte[]> files=snapshot(app.getFilesDir()),modules=snapshot(app.getNoBackupFilesDir());
        AtomicInteger reads=new AtomicInteger();
        RecoveredModulesActivity.source=(owner,requested)->{
            assertNotSame(Looper.getMainLooper(),Looper.myLooper());assertEquals(id,requested);assertNotEquals(other,requested);
            reads.incrementAndGet();return original.read(owner,requested);
        };
        launch();ready();assertEquals(1,reads.get());assertNotNull(spinner("groups").getAdapter());
        assertTrue(text("notice").contains("独立只读副本"));assertTrue(text("notice").contains("不联网"));
        assertNull(first(root(),WebView.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
        assertFalse(app.getDatabasePath("haoduoyu-offline.db").exists());assertFalse(app.getDatabasePath(LocalDiagnosisStore.DATABASE).exists());
        assertSnapshots(files,snapshot(app.getFilesDir()));assertSnapshots(modules,snapshot(app.getNoBackupFilesDir()));
    }

    @Test public void androidParserNeverCoercesUnknownCoreNumbersBeforeOpeningModules()throws Exception {
        String raw=RecoveredModulesCatalogTest.fixture().toString().replace("\"state\":", "\"unknown_number\":1e999,\"state\":");
        id=RecoveredModulesCatalogTest.saveArchive(IndependentBackupActions.directory(app),raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        launch();ready();assertNotNull(field("catalog",RecoveredModulesCatalog.class));assertEquals(23,spinner("groups").getCount());
        assertArrayEquals(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8),NativeBackupArchiveStore.readOriginal(IndependentBackupActions.directory(app),id));
    }

    @Test public void groupRecordAndFieldNavigationShowsLiteralTextWithoutExecutingHtmlOrLinks()throws Exception {
        launch();ready();RecoveredModulesCatalog catalog=field("catalog",RecoveredModulesCatalog.class);
        assertEquals(catalog.groups.size(),spinner("groups").getCount());assertEquals(2,list().getCount());
        selectRecord(0);selectPart("notes");assertEquals(RecoveredModulesCatalogTest.HTML_TEXT,text("body"));
        TextView body=view("body",TextView.class);assertEquals(0,body.getAutoLinkMask());assertTrue(body.isTextSelectable());
        if(body.getText() instanceof Spanned)assertEquals(0,((Spanned)body.getText()).getSpans(0,body.length(),URLSpan.class).length);
        assertNull(first(root(),WebView.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
        back();assertFalse(activity.isFinishing());assertEquals("",text("body"));assertFalse(button("copy").isEnabled());
        selectGroup(1);assertEquals(catalog.groups.get(1).records.size(),list().getCount());
        if(list().getCount()>0){selectRecord(0);assertEquals(catalog.groups.get(1).records.get(0).title,text("record_title"));}
    }

    @Test public void everyLongFieldSegmentReassemblesExactlyWithoutSplittingSurrogatesAndCopiesSensitivePlaintext()throws Exception {
        launch();ready();selectRecord(0);selectPart("content");assertFalse(button("previous").isEnabled());
        StringBuilder joined=new StringBuilder();int count=0;
        do {
            String segment=text("body");assertTrue(segment.length()<=RecoveredModulesActivity.PAGE_CHARS);assertFalse(segment.isEmpty());
            assertFalse(Character.isHighSurrogate(segment.charAt(segment.length()-1)));assertFalse(Character.isLowSurrogate(segment.charAt(0)));
            joined.append(segment);click("copy");ClipData clip=clipboard().getPrimaryClip();assertNotNull(clip);
            assertEquals(1,clip.getItemCount());assertEquals(segment,clip.getItemAt(0).getText().toString());assertNull(clip.getItemAt(0).getHtmlText());assertNull(clip.getItemAt(0).getIntent());assertNull(clip.getItemAt(0).getUri());
            assertTrue(clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
            count++;if(!button("next").isEnabled())break;click("next");
        }while(count<100);
        assertTrue("Fixture must exercise multiple segments",count>1);assertEquals(RecoveredModulesCatalogTest.LONG_TEXT,joined.toString());
        assertTrue(button("previous").isEnabled());String last=text("body");click("previous");assertNotEquals(last,text("body"));assertTrue(button("next").isEnabled());
    }

    @Test public void explicitEmptyStringIsCopyableAsEmptyRatherThanItsExplanation()throws Exception {
        launch();ready();selectRecord(0);selectPart("summary");
        assertTrue(text("body").contains("明确空字符串"));assertTrue(button("copy").isEnabled());
        assertFalse(button("previous").isEnabled());assertFalse(button("next").isEnabled());click("copy");
        assertEquals("",clipboard().getPrimaryClip().getItemAt(0).getText().toString());
        assertTrue(clipboard().getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
    }

    @Test public void explicitJsonNullIsExplainedButCannotBeCopiedAsFabricatedText()throws Exception {
        launch();ready();selectGroup(7);selectRecord(0);selectPart("platform_notice");
        assertTrue(text("body").contains("空值"));assertFalse(button("copy").isEnabled());
        clipboard().setPrimaryClip(ClipData.newPlainText("synthetic sentinel","UNCHANGED_NULL_SENTINEL"));click("copy");
        assertEquals("UNCHANGED_NULL_SENTINEL",clipboard().getPrimaryClip().getItemAt(0).getText().toString());
        selectPart("is_featured_author");assertEquals("false",text("body"));assertTrue(button("copy").isEnabled());
    }

    @Test public void missingMalformedAndPathLikeIdsNeverCallSourceOrRenderIntentText()throws Exception {
        AtomicInteger reads=new AtomicInteger();RecoveredModulesActivity.source=(owner,requested)->{reads.incrementAndGet();throw new IOException("must not read");};
        for(String invalid:new String[]{null,"","../private","file:///private.json",id+".json",id.toUpperCase(java.util.Locale.ROOT)}){
            launch(invalid);idle();assertTrue(text("status").contains("没有有效"));assertFalse(button("retry").isEnabled());assertNoSelection();
            assertFalse(NativeContentReviewRenderTest.text(root()).contains("UNTRUSTED_INTENT_BODY"));close();
        }
        assertEquals(0,reads.get());
    }

    @Test public void missingValidArchiveDoesNotFallbackToAnExistingArchive()throws Exception {
        String absent=NativeBackupArchiveStore.newActionId();Map<String,byte[]> before=snapshot(app.getFilesDir());
        launch(absent);ready();assertTrue(text("status").contains("未完整核验"));assertNoSelection();
        assertSnapshots(before,snapshot(app.getFilesDir()));
    }

    @Test public void readFailureIsSanitizedHasNoPartialResultAndDoesNotAutomaticallyRetry()throws Exception {
        AtomicInteger calls=new AtomicInteger();RecoveredModulesActivity.source=(owner,requested)->{calls.incrementAndGet();throw new IOException("SECRET_PATH_TOKEN_SYNTHETIC");};
        launch();ready();assertTrue(text("status").contains("未显示部分资料"));assertFalse(NativeContentReviewRenderTest.text(root()).contains("SECRET_PATH_TOKEN_SYNTHETIC"));
        assertNoSelection();idle();assertEquals(1,calls.get());
    }

    @Test public void memoryFailureIsRecoverableWithoutPartialDataOrRawError()throws Exception {
        RecoveredModulesActivity.source=(owner,requested)->{throw new OutOfMemoryError("PRIVATE_MEMORY_SYNTHETIC");};
        launch();ready();assertTrue(text("status").contains("超出当前内存"));assertFalse(NativeContentReviewRenderTest.text(root()).contains("PRIVATE_MEMORY_SYNTHETIC"));
        assertNoSelection();assertTrue(button("retry").isEnabled());
    }

    @Test public void retryImmediatelyClearsOldTextAndControlsThenFailureCannotResurrectSelection()throws Exception {
        launch();ready();selectRecord(0);selectPart("content");click("next");
        CountDownLatch entered=new CountDownLatch(1);AtomicInteger calls=new AtomicInteger();
        RecoveredModulesActivity.source=(owner,requested)->{calls.incrementAndGet();entered.countDown();awaitRelease();throw new IOException("SYNTHETIC_RETRY_FAILURE");};
        click("retry");assertTrue(entered.await(5,TimeUnit.SECONDS));assertNoSelection();assertEquals("",text("record_title"));assertFalse(button("retry").isEnabled());
        // Even a stale accessibility/programmatic click must not use old page offsets.
        click("copy");click("next");click("previous");assertEquals("",text("body"));assertEquals(1,calls.get());
        release.countDown();ready();assertTrue(text("status").contains("未显示部分资料"));assertNoSelection();
    }

    @Test public void successfulRetryRevalidatesSameArchiveAndRestoresOnlySelectedReferences()throws Exception {
        launch();ready();selectRecord(0);selectPart("content");click("next");String expected=text("body");
        AtomicInteger calls=new AtomicInteger();RecoveredModulesActivity.source=(owner,requested)->{assertEquals(id,requested);calls.incrementAndGet();return original.read(owner,requested);};
        click("retry");ready();assertEquals(1,calls.get());assertEquals(expected,text("body"));assertTrue(button("copy").isEnabled());
    }

    @Test public void detailInfoKeepsFullReadonlyCoverageAndOffersExplicitRetryWithoutLosingFieldSelection()throws Exception {
        launch();ready();selectRecord(0);selectPart("content");click("next");String expected=text("body");
        assertEquals(View.GONE,view("notice",TextView.class).getVisibility());assertEquals(View.GONE,view("status",TextView.class).getVisibility());assertEquals(View.GONE,button("retry").getVisibility());
        click("info");AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);assertTrue(dialog.isShowing());
        String details=NativeContentReviewRenderTest.text(dialog.getWindow().getDecorView());
        assertTrue(details.contains("备份资料说明"));assertTrue(details.contains("独立只读副本"));assertTrue(details.contains("不联网"));assertTrue(details.contains("不执行历史队列"));
        assertTrue(details.contains("复盘"));assertTrue(details.contains("AI 日报"));assertTrue(details.contains("提醒"));assertTrue(details.contains("诊断"));assertTrue(details.contains(RecoveredModulesCatalogTest.EXPORTED_AT));
        assertTrue(details.contains("JSON null"));assertTrue(details.contains("不提供复制"));assertNull(first(dialog.getWindow().getDecorView(),WebView.class));
        assertEquals("关闭",dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());assertEquals("重新核验",dialog.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());
        AtomicInteger reads=new AtomicInteger();RecoveredModulesActivity.source=(owner,requested)->{assertEquals(id,requested);reads.incrementAndGet();return original.read(owner,requested);};
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();idle();ready();assertEquals(1,reads.get());assertEquals(expected,text("body"));assertTrue(button("copy").isEnabled());
        click("info");dialog=ShadowAlertDialog.getLatestAlertDialog();dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();assertFalse(dialog.isShowing());assertEquals(1,reads.get());
    }

    @Test public void pausedLateReadCannotRenderAndResumeRereadsExactSameArchive()throws Exception {
        RecoveredModulesCatalog catalog=RecoveredModulesCatalog.read(IndependentBackupActions.directory(app),id);
        CountDownLatch entered=new CountDownLatch(1);AtomicInteger reads=new AtomicInteger();List<String> requestedIds=new ArrayList<>();
        RecoveredModulesActivity.source=(owner,requested)->{synchronized(requestedIds){requestedIds.add(requested);}if(reads.incrementAndGet()==1){entered.countDown();awaitRelease();}return catalog;};
        launch();assertTrue(entered.await(5,TimeUnit.SECONDS));controller.pause();release.countDown();drain();
        assertNull(field("catalog",RecoveredModulesCatalog.class));assertNoSelection();assertFalse(button("retry").isEnabled());
        controller.resume();ready();assertEquals(2,reads.get());assertEquals(java.util.Arrays.asList(id,id),requestedIds);assertEquals(catalog.groups.size(),spinner("groups").getCount());
    }

    @Test public void destroyedLateReadCannotMutateItsDetachedUiOrStartAnyActivity()throws Exception {
        RecoveredModulesCatalog catalog=RecoveredModulesCatalog.read(IndependentBackupActions.directory(app),id);CountDownLatch entered=new CountDownLatch(1);
        RecoveredModulesActivity.source=(owner,requested)->{entered.countDown();awaitRelease();return catalog;};
        launch();assertTrue(entered.await(5,TimeUnit.SECONDS));String before=text("status");ExecutorService reader=field("reader",ExecutorService.class);
        controller.pause().stop().destroy();controller=null;release.countDown();assertTrue(reader.awaitTermination(5,TimeUnit.SECONDS));idle();
        assertEquals(before,text("status"));assertNull(field("catalog",RecoveredModulesCatalog.class));assertNoSelection();assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
    }

    @Test public void pauseDisablesCopyAndNavigationUntilResumed()throws Exception {
        launch();ready();selectRecord(0);selectPart("content");String first=text("body");
        clipboard().setPrimaryClip(ClipData.newPlainText("synthetic sentinel","UNCHANGED_CLIPBOARD"));controller.pause();
        assertFalse(button("copy").isEnabled());assertFalse(button("next").isEnabled());assertFalse(spinner("parts").isEnabled());
        click("copy");click("next");assertEquals(first,text("body"));assertEquals("UNCHANGED_CLIPBOARD",clipboard().getPrimaryClip().getItemAt(0).getText().toString());
        controller.resume();assertTrue(button("copy").isEnabled());assertTrue(button("next").isEnabled());
    }

    @Test public void rotationSavesOnlySelectionIndicesAndRevalidatesBeforeRestoringSameFieldPage()throws Exception {
        launch();ready();selectRecord(0);selectPart("content");click("next");String expected=text("body");int part=spinner("parts").getSelectedItemPosition();
        Bundle state=rotate();assertEquals(0,state.getInt("recovery.group"));assertEquals(0,state.getInt("recovery.record"));assertEquals(part,state.getInt("recovery.part"));assertEquals(1,state.getInt("recovery.page"));
        assertFalse(state.toString().contains(RecoveredModulesCatalogTest.HTML_TEXT));assertFalse(state.toString().contains("aaaaaaaa"));assertFalse(state.toString().contains("content://"));
        assertEquals(expected,text("body"));assertEquals("content",spinner("parts").getSelectedItem().toString());assertTrue(button("copy").isEnabled());
    }

    @Test public void rotationRestoresNonDefaultGroupAndRecordAndNativeBackReturnsToListThenFinishes()throws Exception {
        launch();ready();RecoveredModulesCatalog catalog=field("catalog",RecoveredModulesCatalog.class);int selectedGroup=-1;
        for(int index=1;index<catalog.groups.size();index++)if(!catalog.groups.get(index).records.isEmpty()){selectedGroup=index;break;}
        assertTrue(selectedGroup>0);selectGroup(selectedGroup);selectRecord(0);String title=text("record_title");Bundle state=rotate();
        assertEquals(selectedGroup,state.getInt("recovery.group"));assertEquals(selectedGroup,spinner("groups").getSelectedItemPosition());assertEquals(title,text("record_title"));
        back();assertFalse(activity.isFinishing());assertEquals(View.VISIBLE,field("listPanel",View.class).getVisibility());assertNoDetailSelection();
        click("copy");click("next");click("previous");assertEquals("",text("body"));back();assertTrue(activity.isFinishing());
    }

    @Test public void repeatedBrowsingCopyRetryAndRotationLeaveArchiveModuleFilesAndRealSqliteSentinelByteIdentical()throws Exception {
        SqliteStateStore db=new SqliteStateStore(app);LocalRepository repository=new LocalRepository(db);
        repository.create("note_entry","life","2026-11-09",new JSONObject().put("text","ACTIVE_DATABASE_SYNTHETIC_SENTINEL"));repository.setDraft("active","ACTIVE_DRAFT_SYNTHETIC_SENTINEL");db.close();
        File sentinel=new File(app.getNoBackupFilesDir(),"native-local-ai-reports-v1.json");Files.write(sentinel.toPath(),"ACTIVE_MODULE_SYNTHETIC_SENTINEL".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String,byte[]> files=snapshot(app.getFilesDir()),modules=snapshot(app.getNoBackupFilesDir()),databases=snapshot(app.getDatabasePath("haoduoyu-offline.db").getParentFile());
        launch();ready();selectRecord(0);selectPart("content");click("copy");click("next");rotate();click("retry");ready();back();selectGroup(1);click("retry");ready();
        assertSnapshots(files,snapshot(app.getFilesDir()));assertSnapshots(modules,snapshot(app.getNoBackupFilesDir()));assertSnapshots(databases,snapshot(app.getDatabasePath("haoduoyu-offline.db").getParentFile()));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertNull(first(root(),WebView.class));
    }

    @Test @Config(shadows=DenyingClipboard.class) public void unavailableClipboardFailsGracefullyWithoutChangingTheRecord()throws Exception {
        launch();ready();selectRecord(0);selectPart("notes");String before=text("body");click("copy");
        assertEquals(before,text("body"));assertTrue(button("copy").isEnabled());assertTrue(ShadowToast.getTextOfLatestToast().contains("系统剪贴板不可用"));
        assertFalse(ShadowToast.getTextOfLatestToast().contains("PRIVATE_CLIPBOARD"));
    }
    @Implements(ClipboardManager.class) public static class DenyingClipboard {
        @Implementation protected void setPrimaryClip(ClipData data){throw new SecurityException("PRIVATE_CLIPBOARD_SYNTHETIC");}
    }

    private void launch()throws Exception{launch(id);}
    private void launch(String archive)throws Exception {
        Intent intent=new Intent(app,RecoveredModulesActivity.class).putExtra(RecoveredModulesActivity.EXTRA_ARCHIVE,archive).putExtra(Intent.EXTRA_TEXT,"UNTRUSTED_INTENT_BODY");
        controller=Robolectric.buildActivity(RecoveredModulesActivity.class,intent);activity=controller.get();activity.setTheme(android.R.style.Theme_Material_Light_NoActionBar);controller.create().start().resume().visible();
    }
    private void close()throws Exception {
        if(controller==null)return;ExecutorService reader=field("reader",ExecutorService.class);controller.pause().stop().destroy();controller=null;
        assertTrue(reader.awaitTermination(10,TimeUnit.SECONDS));idle();
    }
    private void ready()throws Exception{await(()->button("retry").isEnabled());}
    private void drain()throws Exception{field("reader",ExecutorService.class).submit(()->{}).get(10,TimeUnit.SECONDS);idle();}
    private Bundle rotate()throws Exception {
        Bundle state=new Bundle();Intent intent=activity.getIntent();ExecutorService reader=field("reader",ExecutorService.class);controller.pause().saveInstanceState(state).stop().destroy();assertTrue(reader.awaitTermination(10,TimeUnit.SECONDS));
        controller=Robolectric.buildActivity(RecoveredModulesActivity.class,intent);activity=controller.get();activity.setTheme(android.R.style.Theme_Material_Light_NoActionBar);controller.create(state).start().restoreInstanceState(state).resume().visible();ready();return state;
    }
    private void selectRecord(int position){assertTrue(list().isEnabled());assertTrue(position<list().getCount());list().performItemClick(null,position,position);idle();}
    private void selectGroup(int position){spinner("groups").setSelection(position);idle();}
    private void selectPart(String name){Spinner parts=spinner("parts");for(int i=0;i<parts.getCount();i++)if(name.equals(parts.getItemAtPosition(i).toString())){parts.setSelection(i);idle();return;}fail("Missing synthetic field "+name);}
    @SuppressWarnings("deprecation") private void back(){activity.onBackPressed();idle();}
    private void assertNoSelection()throws Exception {
        assertNull(field("catalog",RecoveredModulesCatalog.class));assertFalse(spinner("groups").isEnabled());assertFalse(list().isEnabled());assertNoDetailSelection();
        assertTrue(list().getAdapter()==null||list().getCount()==0);assertTrue(spinner("groups").getAdapter()==null||spinner("groups").getCount()==0);
    }
    private void assertNoDetailSelection()throws Exception {
        assertNull(field("selected",RecoveredModulesCatalog.Record.class));assertEquals("",text("body"));assertEquals("",text("page"));
        assertFalse(button("copy").isEnabled());assertFalse(button("previous").isEnabled());assertFalse(button("next").isEnabled());assertFalse(spinner("parts").isEnabled());
        assertEquals(View.GONE,field("detailPanel",View.class).getVisibility());
    }
    private ClipboardManager clipboard(){return(ClipboardManager)app.getSystemService(Context.CLIPBOARD_SERVICE);}
    private View root(){return activity.getWindow().getDecorView();}
    private <T extends View>T view(String name,Class<T> type){View found=root().findViewWithTag("recovery_"+name);assertNotNull(name,found);return type.cast(found);}
    private Button button(String name){return view(name,Button.class);}
    private Spinner spinner(String name){return view(name,Spinner.class);}
    private ListView list(){return view("records",ListView.class);}
    private String text(String name){return view(name,TextView.class).getText().toString();}
    private void click(String name){button(name).performClick();idle();}
    private <T>T field(String name,Class<T> type)throws Exception{java.lang.reflect.Field field=RecoveredModulesActivity.class.getDeclaredField(name);field.setAccessible(true);return type.cast(field.get(activity));}
    private void awaitRelease()throws IOException{boolean done=false;while(!done)try{done=release.await(10,TimeUnit.SECONDS);if(!done)throw new IOException("Synthetic read timeout");}catch(InterruptedException ignored){}}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static void await(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);do{idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic recovered module read did not settle");}
    private static <T extends View>T first(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private static void remove(File file)throws IOException{if(!file.exists())return;if(file.isDirectory()){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child);}if(!file.delete())throw new IOException("Synthetic cleanup failed");}
    private static Map<String,byte[]> snapshot(File root)throws IOException{Map<String,byte[]> result=new TreeMap<>();collect(root,root,result);return result;}
    private static void collect(File root,File current,Map<String,byte[]> result)throws IOException{if(!current.exists())return;if(current.isDirectory()){File[] children=current.listFiles();if(children==null)throw new IOException("Synthetic directory unreadable");for(File child:children)collect(root,child,result);}else result.put(root.toPath().relativize(current.toPath()).toString(),Files.readAllBytes(current.toPath()));}
    private static void assertSnapshots(Map<String,byte[]> before,Map<String,byte[]> after){assertEquals(before.keySet(),after.keySet());for(String path:before.keySet())assertArrayEquals(path,before.get(path),after.get(path));}
}
