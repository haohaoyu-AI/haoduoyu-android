package xyz.haoduoyu.personal.live;

import android.content.*;
import androidx.work.*;
import java.io.IOException;
import org.json.*;

/** One stable todo ID per submission. Once creation succeeds, retries only write the tag. */
public final class WidgetTodoWorker extends Worker {
    static final String FAILED = "widget-todo-failed-";
    public WidgetTodoWorker(Context c, WorkerParameters parameters) { super(c,parameters); }

    static void enqueue(Context c,String id,String date,String text,String tag) {
        Data data = new Data.Builder().putString(TodayData.OWNER,TodayData.owner(c)).putString("create",id).putString("text",text)
                .putString("date",date).putString("tag",tag).build();
        WorkManager.getInstance(c).enqueueUniqueWork("widget-todo-"+id,ExistingWorkPolicy.KEEP,
                new OneTimeWorkRequest.Builder(WidgetTodoWorker.class).setInputData(data)
                        .setConstraints(FocusWorker.ONLINE).build());
    }

    static void clearDraft(Context c,String id) {
        TodayData.prefs(c).edit().remove(FAILED+id).remove("widget-todo-created-"+id).commit();
    }

    @Override public Result doWork() { return submit(getApplicationContext(),getInputData()); }

    static Result submit(Context c, Data data) {
        String id = data.getString("create"), tag = data.getString("tag");
        String checkpoint = "widget-todo-created-"+id;
        SharedPreferences prefs = TodayData.prefs(c);
        boolean created = prefs.getBoolean(checkpoint,false);
        String owner = data.getString(TodayData.OWNER);
        if (owner == null) owner = "";
        TodayData.Session session = new TodayData.Session(c,false);
        try {
            if (!session.original.equals(owner)) throw new TodayData.ApiError(401,"OWNER_CHANGED");
            if (!created) {
                session.send("/todos","POST",new JSONObject().put("id",id)
                        .put("date",data.getString("date")).put("text",data.getString("text")));
                created = true;
                prefs.edit().putBoolean(checkpoint,true).commit();
            }
            if (!"全部".equals(tag)) session.send("/todo-tags/"+id,"PUT",new JSONObject().put("tag",tag));
            clearDraft(c,id);
            return Result.success();
        } catch (TodayData.ApiError e) {
            if (e.retryable()) return Result.retry();
            boolean login = e.status == 401; // 没登录：原文照样留着，回 App 登录后点挂件「＋待办」再发
            JSONObject draft = new JSONObject(data.getKeyValueMap());
            try { draft.put("created",created).put("reason",login ? "未登录" : e.code.isEmpty() ? "HTTP " + e.status : e.code); }
            catch (JSONException invalid) { throw new IllegalStateException(invalid); }
            synchronized (Focus.class) {
                String prefix = TodayData.owner(c).equals(owner) ? "" : "unverified-";
                prefs.edit().putString(prefix+FAILED+id,draft.toString()).commit();
            }
            TodaySurfaces.message(c,(created ? "待办已保存，标签未保存" : login ? "未登录，已保留原文" : "添加失败，已保留原文")
                    + (login ? "。回 App 登录后点挂件「＋待办」再发" : "。点挂件「＋待办」可处理"));
            return Result.failure();
        } catch (IOException | JSONException e) { return Result.retry(); }
        finally {
            // A successful creation must appear in “全部” even if its separate tag write failed.
            if (!TodayData.signedOut(c)) TodayWorker.refreshRows(c);
        }
    }
}
