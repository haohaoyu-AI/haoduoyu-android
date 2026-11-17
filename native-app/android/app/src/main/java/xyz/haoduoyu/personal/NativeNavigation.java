package xyz.haoduoyu.personal;

import android.app.Activity;
import android.content.Intent;

/** Closed native route table. No caller-provided class, URL or memo route is executed. */
public final class NativeNavigation {
    public static final String OPEN_TAB="open_native_tab";
    public static final String OPEN_SETTINGS="open_native_settings";
    private NativeNavigation() {}
    public static Intent intent(Activity activity,String value) {
        String page=NativeModuleCatalog.normalize(value),name=NativeModuleCatalog.activityName(page);
        if(name.isEmpty())throw new IllegalArgumentException("此模块未开放");
        return new Intent().setClassName(activity,name).putExtra(OPEN_TAB,page)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    public static void open(Activity activity,String page) { activity.startActivity(intent(activity,page)); }
    public static Intent settingsIntent(Activity activity) {
        return new Intent().setClassName(activity,"xyz.haoduoyu.personal.NativeWorkbenchActivity")
            .putExtra(OPEN_SETTINGS,true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    public static void openSettings(Activity activity) { activity.startActivity(settingsIntent(activity)); }
}
