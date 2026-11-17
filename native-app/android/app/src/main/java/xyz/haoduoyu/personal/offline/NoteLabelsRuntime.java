package xyz.haoduoyu.personal.offline;

import java.time.LocalDate;
import java.util.concurrent.Future;
import org.json.JSONObject;

/** Native label refreshes and explicit actions, using the original database and sole network owner. */
public final class NoteLabelsRuntime {
    private NoteLabelsRuntime() { }
    /** No SyncEngine, sync enablement, discovery, background retry, or pending-operation submission. */
    public static Future<?> readOnly(OfflineRuntime runtime, String noteKey, String account, String scope,
            LabelSyncEngine.ReadCancellation cancellation, Runnable success, java.util.function.Consumer<Exception> failure) {
        final Exception[] problem = new Exception[1];
        return runtime.runOwnedNetworkTask(client -> {
            // Handle read failures here: the general network wrapper can schedule a write-capable
            // recovery job after Retry-After. This explicit read must never request such recovery.
            try { new LabelSyncEngine(runtime.repository, client).readOnly(noteKey, account, scope, cancellation); }
            catch (Exception failed) { problem[0] = failed; }
        }, () -> {
            if (cancellation.isCancelled()) return;
            if (problem[0] == null) success.run(); else failure.accept(problem[0]);
        }, failed -> { if (!cancellation.isCancelled()) failure.accept(failed); });
    }
    public static void requestRefresh(OfflineRuntime runtime,String date,String noteKey){
        refresh(runtime,date,noteKey,()->{},failure->{});
    }
    public static Future<?> refresh(OfflineRuntime runtime,String date,String noteKey,Runnable success,
            java.util.function.Consumer<Exception> failure){
        if(date!=null&&!date.isEmpty()){
            LocalDate parsed=LocalDate.parse(date);
            if(parsed.getYear()<1||!parsed.toString().equals(date))throw new IllegalArgumentException("日期格式无效");
        }
        return runtime.runOwnedNetworkTask(client->{
          try {
            runtime.repository.mutateLabelState(state->{state.put("enabled",true);if(date!=null&&!date.isEmpty())state.put("wanted_date",date);if(noteKey!=null)state.put("wanted_note",noteKey);});
            if(runtime.repository.workspace().length()==0)new SyncEngine(runtime.repository,client).run();
            LabelSyncEngine.Result result=new LabelSyncEngine(runtime.repository,client).run();
            if(result.committed>0||result.more)runtime.requestSync();
          } catch(Exception problem) {
            try { runtime.repository.mutateLabelState(state->state.put("status",new JSONObject().put("code","error").put("message",LabelSyncEngine.safe(problem)).put("updated_at",System.currentTimeMillis()))); }
            catch(Exception ignored) { }
            throw problem;
          }
        },success,failure);
    }
}
