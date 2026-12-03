package xyz.haoduoyu.personal;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.TileService;

public final class CaptureTile extends TileService {
    @Override public void onClick() {
        super.onClick();
        Runnable launch=()->{
            Intent open=TodayWidget.capture(this,TodayWidget.QUICK_TODO);
            if(Build.VERSION.SDK_INT>=34)startActivityAndCollapse(PendingIntent.getActivity(this,3,open,PendingIntent.FLAG_IMMUTABLE));
            else startActivityAndCollapse(open);
        };
        if(isLocked())unlockAndRun(launch);else launch.run();
    }
}
