package xyz.haoduoyu.personal;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Insets;
import android.os.Looper;
import android.text.Spanned;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.BaseInputConnection;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

/** Framework-only shell and closed routing checks. No data, runtime or HTTP is opened. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h800dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public final class NativePageShellTest {
    private ActivityController<Activity> controller;
    private Activity activity;
    private NativePageShell shell;
    private final List<String> routes=new ArrayList<>();
    @Before public void create() {
        controller=Robolectric.buildActivity(Activity.class);
        activity=controller.get();activity.setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        controller.create().start().resume().visible();
        shell=new NativePageShell(activity,"review",new NativePageShell.Callbacks(){
            public void onSettings(View anchor){routes.add("settings");}
            public void onNavigate(String page){routes.add(page);}
        });activity.setContentView(shell.host);Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    @After public void close(){controller.pause().stop().destroy();}
    @Test public void everyPageSharesCurrentCatalogAndNoMemoOrStandaloneReminder() {
        assertSame(shell.headingRow,shell.root.getChildAt(0));
        assertSame(shell.heading,shell.headingRow.getChildAt(0));
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT,shell.heading.getLayoutParams().height);
        assertSame(shell.settingsButton,shell.headingRow.getChildAt(1));
        Button pageAction=shell.button("页面操作");shell.addHeadingAction(pageAction);
        assertSame(pageAction,shell.headingRow.getChildAt(1));
        assertSame(shell.settingsButton,shell.headingRow.getChildAt(2));
        assertEquals(5,shell.navigation.getChildCount());
        for(int i=0;i<5;i++){
            NativeModuleCatalog.Entry entry=NativeModuleCatalog.mobile().get(i);
            Button button=(Button)shell.navigation.getChildAt(i);
            assertEquals(entry.label,button.getText().toString());assertEquals("native_tab_"+entry.id,button.getTag());
            assertEquals("review".equals(entry.id),button.isSelected());assertNotNull(button.getCompoundDrawables()[1]);button.performClick();
        }
        shell.settingsButton.performClick();
        assertEquals(Arrays.asList("todo","notes","review","ai-reports","ai-diagnosis","settings"),routes);
    }
    @Test public void cutoutsAndKeyboardReserveSpaceAndRestoreNavigation() {
        WindowInsets keyboard=new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(),Insets.of(7,24,9,20))
            .setInsets(WindowInsets.Type.displayCutout(),Insets.of(15,40,12,0)).setInsets(WindowInsets.Type.ime(),Insets.of(0,0,0,270)).setVisible(WindowInsets.Type.ime(),true).build();
        shell.host.dispatchApplyWindowInsets(keyboard);
        assertEquals(View.GONE,shell.navigation.getVisibility());assertTrue(shell.isKeyboardVisible());
        assertEquals(15,shell.root.getPaddingLeft());assertEquals(40,shell.root.getPaddingTop());assertEquals(12,shell.root.getPaddingRight());assertEquals(270,shell.root.getPaddingBottom());
        shell.host.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(),Insets.of(7,24,9,20)).setVisible(WindowInsets.Type.ime(),false).build());
        assertEquals(View.VISIBLE,shell.navigation.getVisibility());assertEquals(0,shell.root.getPaddingBottom());assertEquals(96,shell.navigation.getLayoutParams().height);
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void wrappedHeadingKeepsTheNamedSettingsTargetReachable() {
        shell.setHeading("Work notes and archived drafts");
        shell.heading.setTextSize(TypedValue.COMPLEX_UNIT_PX, shell.dp(52));
        shell.addHeadingAction(shell.button("操作"));
        shell.host.measure(View.MeasureSpec.makeMeasureSpec(shell.dp(320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(shell.dp(640), View.MeasureSpec.EXACTLY));
        shell.host.layout(0,0,shell.host.getMeasuredWidth(),shell.host.getMeasuredHeight());

        assertTrue(shell.heading.isAccessibilityHeading());
        assertTrue(shell.heading.getLineCount()>1);
        assertTrue(shell.heading.getHeight()>=shell.heading.getLayout().getHeight());
        assertEquals("设置",shell.settingsButton.getContentDescription());
        assertEquals(shell.dp(48),shell.settingsButton.getWidth());
        assertEquals(shell.dp(48),shell.settingsButton.getHeight());
        assertTrue(shell.heading.getRight()<=shell.settingsButton.getLeft());
        assertTrue(shell.settingsButton.performClick());
        assertEquals(Arrays.asList("settings"),routes);
    }
    @Test public void fullscreenReparentsSameComposingEditorAndRestoresExactPosition() {
        EditText editor=new EditText(activity);editor.setText("保留正在输入的汉字");editor.setSelection(2,5);
        Object composing=new Object();editor.getText().setSpan(composing,2,5,Spanned.SPAN_COMPOSING|Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        shell.content.addView(new View(activity));LinearLayout.LayoutParams original=new LinearLayout.LayoutParams(-1,180);shell.content.addView(editor,original);shell.content.addView(new View(activity));
        int originalIndex=shell.content.indexOfChild(editor);
        shell.setFullscreen(editor,true);assertTrue(shell.isFullscreen());assertNotSame(shell.content,editor.getParent());assertEquals(2,editor.getSelectionStart());assertEquals(5,editor.getSelectionEnd());assertEquals(2,editor.getText().getSpanStart(composing));
        shell.setFullscreen(editor,false);assertFalse(shell.isFullscreen());assertSame(shell.content,editor.getParent());assertEquals(originalIndex,shell.content.indexOfChild(editor));assertSame(original,editor.getLayoutParams());assertEquals("保留正在输入的汉字",editor.getText().toString());assertEquals(2,editor.getText().getSpanStart(composing));
    }
    @Test public void routeTableUsesOnlyNamedNativeActivitiesAndSingleTopHints() {
        for(NativeModuleCatalog.Entry entry:NativeModuleCatalog.mobile()){
            Intent intent=NativeNavigation.intent(activity,entry.id);
            assertEquals(NativeModuleCatalog.activityName(entry.id),intent.getComponent().getClassName());
            assertEquals(entry.id,intent.getStringExtra(NativeNavigation.OPEN_TAB));assertNull(intent.getData());
            assertTrue((intent.getFlags()&Intent.FLAG_ACTIVITY_CLEAR_TOP)!=0);assertTrue((intent.getFlags()&Intent.FLAG_ACTIVITY_SINGLE_TOP)!=0);
        }
    }
    @Test public void settingsUsesOnlyMainGearHintAndIsNotABottomModule(){Intent intent=NativeNavigation.settingsIntent(activity);assertEquals("xyz.haoduoyu.personal.NativeWorkbenchActivity",intent.getComponent().getClassName());assertTrue(intent.getBooleanExtra(NativeNavigation.OPEN_SETTINGS,false));assertFalse(intent.hasExtra(NativeNavigation.OPEN_TAB));assertEquals("",NativeModuleCatalog.normalize("settings"));}
    @Test(expected=IllegalArgumentException.class) public void hiddenMemoCannotProduceIntent(){NativeNavigation.intent(activity,"memo");}
}
