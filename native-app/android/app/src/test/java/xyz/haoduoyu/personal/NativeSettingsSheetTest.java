package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Native settings geometry and navigation only. No real account, transport, or production data. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public final class NativeSettingsSheetTest {
    private ActivityController<Activity> controller;
    private NativeSettingsSheet sheet;
    private final List<Integer> actions=new ArrayList<>();
    @After public void close(){if(sheet!=null)sheet.dismiss();if(controller!=null)controller.pause().stop().destroy();RuntimeEnvironment.setFontScale(1f);}
    private Activity activity(){controller=Robolectric.buildActivity(Activity.class);controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);Activity a=controller.setup().visible().get();a.setContentView(new LinearLayout(a));return a;}
    private NativeSettingsSheet open(boolean notes){sheet=new NativeSettingsSheet(activity(),notes,actions::add);sheet.show();return sheet;}
    private View root()throws Exception{Field f=NativeSettingsSheet.class.getDeclaredField("dialog");f.setAccessible(true);return ((Dialog)f.get(sheet)).getWindow().getDecorView().findViewWithTag("native_settings_host");}
    private void click(String tag)throws Exception{View v=root().findViewWithTag(tag);assertNotNull("Missing real native control "+tag,v);assertTrue(v.performClick());}
    private void page(String name)throws Exception{click("native_settings_page_"+name);}
    private void action(int id)throws Exception{click(NativeSettingsSheet.ACTION_TAG+id);}

    @Test public void groupedHomeDoesNotReadOrUploadAndExcludesHiddenAndUnsupportedControls()throws Exception{
        open(false);assertTrue(sheet.isShowing());assertTrue(actions.isEmpty());
        assertEquals(1,count(root(),NativeSettingsSheet.ACTION_TAG+NativeSettingsSheet.READ_WEBSITE));
        for(String page:new String[]{"sync","backup","recovery","tools"})assertNotNull(root().findViewWithTag("native_settings_page_"+page));
        String home=text(root());assertFalse(home.contains("备忘录"));assertFalse(home.contains("API Key"));assertFalse(home.contains("安全"));
        assertTrue(home.contains("从网页版读取数据"));assertFalse(home.contains("立即同步"));
        View read=root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+NativeSettingsSheet.READ_WEBSITE);
        assertTrue(read.performClick());assertTrue(read.performClick());assertEquals(java.util.Arrays.asList(100),actions);assertFalse(sheet.isShowing());
    }
    @Test public void backReturnsHomeThenClosesWithoutDispatching()throws Exception{
        open(false);page("sync");assertNotNull(root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+1));
        assertTrue(sheet.handleBack());assertNotNull(root().findViewWithTag("native_settings_page_sync"));assertTrue(sheet.isShowing());
        assertTrue(sheet.handleBack());assertFalse(sheet.isShowing());assertFalse(sheet.handleBack());assertTrue(actions.isEmpty());
    }
    @Test public void completedModeLivesInTodoSettingsAndKeepsTheSettingsOpen()throws Exception{
        open(false);sheet.setCompletedMode("hide");
        assertNull(root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+NativeSettingsSheet.COMPLETED_MODE));
        page("todo");
        View choice=root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+NativeSettingsSheet.COMPLETED_MODE);
        assertNotNull(choice);assertEquals("完成后显示方式，隐藏已完成",choice.getContentDescription().toString());
        action(NativeSettingsSheet.COMPLETED_MODE);assertEquals(java.util.Arrays.asList(104),actions);assertTrue(sheet.isShowing());
        sheet.setCompletedMode("strike");assertEquals("完成后显示方式，划线显示",choice.getContentDescription().toString());
        Bundle saved = new Bundle();
        sheet.saveState(saved);
        sheet.dismiss();
        sheet.restore(saved);
        assertTrue(text(root()).contains("划线显示"));
        assertTrue(sheet.handleBack());
        assertNull(root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+NativeSettingsSheet.COMPLETED_MODE));
        assertEquals(java.util.Arrays.asList(104),actions);
        assertTrue(sheet.handleBack());assertFalse(sheet.isShowing());
    }
    @Test public void closeAlwaysDismissesNestedSettingsAndRepeatedShowDoesNotStack()throws Exception{
        open(false);View original=root();sheet.show();assertSame(original,root());page("backup");click("native_settings_close");assertFalse(sheet.isShowing());assertTrue(actions.isEmpty());
        sheet.show();assertNotNull(root().findViewWithTag("native_settings_page_backup"));sheet.dismiss();
    }
    @Test public void eachGroupRoutesOnlyItsFunctionalControls()throws Exception{
        open(false);String[] groups={"sync","backup","recovery","tools"};int[][] ids={{100,16,1,0,2},{101,102,4,10,12,9},{5,3,11,7,2},{15,14,103,6}};
        for(int g=0;g<groups.length;g++)for(int id:ids[g]){sheet.show();page(groups[g]);assertNull(root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+13));action(id);assertEquals(Integer.valueOf(id),actions.get(actions.size()-1));assertFalse(sheet.isShowing());}
    }
    @Test public void notesToolsStayConditionalAndDoNotRestoreMemoRoutes()throws Exception{
        open(false);page("tools");for(int id=17;id<=19;id++)assertNull(root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+id));sheet.dismiss();
        sheet=new NativeSettingsSheet(controller.get(),true,actions::add);sheet.show();page("tools");for(int id=17;id<=19;id++)assertNotNull(root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+id));assertFalse(text(root()).contains("备忘录"));
    }
    @Test public void recreationRestoresGroupAndScrollButNeverReplaysAnAction()throws Exception{
        open(true);page("tools");measure(root(),320,540);android.widget.ScrollView scroll=(android.widget.ScrollView)root().findViewWithTag("native_settings_scroll");scroll.scrollTo(0,70);
        Bundle out=new Bundle();sheet.saveState(out);sheet.dismiss();sheet=new NativeSettingsSheet(controller.get(),true,actions::add);sheet.restore(out);measure(root(),320,540);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertTrue(sheet.isShowing());assertEquals(out.getInt("settings.scroll"),((android.widget.ScrollView)root().findViewWithTag("native_settings_scroll")).getScrollY());assertEquals("tools",out.getString("settings.page"));assertNotNull(root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+18));assertTrue(actions.isEmpty());
        assertTrue(sheet.handleBack());assertNotNull(root().findViewWithTag("native_settings_page_sync"));
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) public void cloudRendersBoundedNativeSettingsAt360And320()throws Exception{
        open(false);assertNull(controller.get().getActionBar());
        for(int[] size:new int[][]{{360,800},{320,740}}){zeroInsets(root());measure(root(),size[0],size[1]);assertFits(root());write(root(),"native-settings-home-"+size[0]+"x"+size[1]+".png",false);
            for(String group:new String[]{"todo","sync","backup","recovery"}){page(group);measure(root(),size[0],size[1]);assertFits(root());write(root(),"native-settings-"+group+"-"+size[0]+"x"+size[1]+".png",false);sheet.handleBack();}}
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) public void largeFontAndLandscapeStayBoundedAndScrollable()throws Exception{
        RuntimeEnvironment.setFontScale(1.5f);open(true);zeroInsets(root());measure(root(),320,540);assertFits(root());
        page("todo");measure(root(),320,540);assertFits(root());
        View completed=root().findViewWithTag(NativeSettingsSheet.ACTION_TAG+NativeSettingsSheet.COMPLETED_MODE);assertTrue(completed.getMeasuredHeight()>=48);assertTrue(text(completed).contains("划线显示"));
        sheet.handleBack();
        page("tools");zeroInsets(root());measure(root(),320,540);assertFits(root());assertEquals(320,root().getMeasuredWidth());
        android.widget.ScrollView scroll=(android.widget.ScrollView)root().findViewWithTag("native_settings_scroll");assertTrue(scroll.getChildAt(0).getMeasuredHeight()>scroll.getMeasuredHeight());
        assertButtonTextFits(root().findViewWithTag("native_settings_back"));assertButtonTextFits(root().findViewWithTag("native_settings_close"));
        write(root(),"native-settings-tools-320x540-font150.png",false);measure(root(),740,320);assertFits(root());write(root(),"native-settings-tools-740x320-font150.png",false);
        click("native_settings_close");assertFalse(sheet.isShowing());assertTrue(actions.isEmpty());
    }
    /** The immutable preview12 menu labels/IDs, rendered by the same native PopupMenu. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) public void reproducePreview12LongPopupAtNarrowPhoneWidths()throws Exception{
        Activity a=activity();LinearLayout host=new LinearLayout(a);host.setGravity(android.view.Gravity.RIGHT);Button gear=new Button(a);gear.setText("设置");host.addView(gear,new LinearLayout.LayoutParams(44,44));a.setContentView(host);
        String[] names={"立即同步","工作台与同步授权","冲突与保留副本","回收站","导出记录备份","本机草稿","工作台原生页面","旧版资料","关于好多鱼","导出已发布记录 CSV","本机备份只读检查","已保留正文副本","整份备份独立副本","备忘录","未来待办","返回每日待办","本机与同步状态"};
        for(int width:new int[]{360,320}){measure(host,width,740);PopupMenu menu=new PopupMenu(a,gear);for(int id=0;id<names.length;id++)if(id!=13)menu.getMenu().add(0,id,id,names[id]);menu.show();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Field f=PopupMenu.class.getDeclaredField("mPopup");f.setAccessible(true);Object helper=f.get(menu);Object popup=helper.getClass().getMethod("getPopup").invoke(helper);ListView list=(ListView)popup.getClass().getMethod("getListView").invoke(popup);
            assertEquals(16,list.getAdapter().getCount());assertTrue("popup width was "+list.getMeasuredWidth(),list.getMeasuredWidth()>0);assertTrue("popup width was "+list.getMeasuredWidth()+" / "+width,list.getMeasuredWidth()<width);
            View popupRoot=list.getRootView();int popupWidth=list.getMeasuredWidth();
            popupRoot.measure(View.MeasureSpec.makeMeasureSpec(popupWidth,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(696,View.MeasureSpec.AT_MOST));
            popupRoot.layout(0,0,popupRoot.getMeasuredWidth(),popupRoot.getMeasuredHeight());
            assertTrue("Actual native popup must contain visible menu rows",list.getChildCount()>0);
            // Native popup decor and list at the measured menu width, within the phone height.
            write(popupRoot,"preview12-settings-long-popup-"+width+".png",true);menu.dismiss();}
    }
    private static void assertButtonTextFits(View view){TextView button=(TextView)view;assertEquals(1,button.getLineCount());assertTrue(button.getPaint().measureText(button.getText().toString())<=button.getMeasuredWidth()-button.getPaddingLeft()-button.getPaddingRight());assertTrue(button.getMeasuredHeight()>=44);}
    private static void zeroInsets(View root){root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).build());}
    private static void measure(View root,int width,int height){root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height);}
    private static void assertFits(View root){if(!(root instanceof ViewGroup))return;ViewGroup p=(ViewGroup)root;for(int i=0;i<p.getChildCount();i++){View c=p.getChildAt(i);if(c.getVisibility()==View.GONE)continue;assertTrue(c.getClass()+" left",c.getLeft()>=0);assertTrue(c.getClass()+" right",c.getRight()<=p.getMeasuredWidth());assertFits(c);}}
    private static int count(View root,String tag){int n=tag.equals(root.getTag())?1:0;if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++)n+=count(((ViewGroup)root).getChildAt(i),tag);return n;}
    private static String text(View root){String s=root instanceof TextView?((TextView)root).getText().toString():"";if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++)s+="\n"+text(((ViewGroup)root).getChildAt(i));return s;}
    private static void write(View root,String name,boolean old)throws Exception{
        int w=root.getMeasuredWidth(),h=root.getMeasuredHeight();assertTrue(w>0&&h>0);Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(b));File dir=new File("../../../validation/native-backup-v14");assertTrue(dir.isDirectory()||dir.mkdirs());File file=new File(dir,name);try(FileOutputStream out=new FileOutputStream(file)){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));}b.recycle();assertTrue(file.length()>1024);
        JSONObject receipt=new JSONObject().put("image",name).put("width",w).put("height",h).put("renderer","Robolectric native Android View.draw / Skia").put("synthetic_data_only",true).put("actual_device_acceptance",false).put("preview12_popup_baseline",old).put("theme","Theme.Material.Light.NoActionBar").put("insets","App-content renders use explicit zero system/cutout/IME insets. Baseline is actual native PopupMenu decor/list at measured menu width and bounded phone height; no crop.").put("limitation","Cloud rendering only; not OPPO or physical-device acceptance.");Files.write(new File(dir,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }
}
