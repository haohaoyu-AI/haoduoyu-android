package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import android.text.Editable;
import android.text.TextWatcher;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.TodoFeatures;

/** Native template CRUD and completed-display preferences, backed by the sole core network owner. */
public final class TodoFeaturesActivity extends NativeReadActivity {
    public static final String EXTRA_DATE="date",EXTRA_TODO_KEY="todo_key";
    interface Bridge {
        JSONObject view(String date)throws Exception;
        void localMode(String mode)throws Exception;
        default void localMode(String mode,JSONObject target)throws Exception{localMode(mode);}
        Future<?> run(String action,JSONObject args,Runnable success,Consumer<Exception> failure);
        default void listen(Runnable listener) { }
        default void unlisten(Runnable listener) { }
    }
    interface Provider { Bridge open(TodoFeaturesActivity activity)throws Exception; }
    static Provider provider=RuntimeBridge::new;
    private Bridge bridge;
    private String date,todoIntent="";
    private Button dateButton,modeButton,offlineButton,archiveButton;
    private ListView list;
    private Rows adapter;
    private JSONObject model=new JSONObject();
    private final List<Row> rows=new ArrayList<>();
    private final List<AlertDialog> dialogs=new ArrayList<>();
    private Future<?> task;
    private boolean active,busy,verified,showCopy,accessDenied,refreshPending,showArchived;
    private long generation;
    private String editorText="",editorId="";
    private JSONObject editorTarget;
    private long editorVersion;
    private boolean editorOpen,restoringEditor;
    private final Runnable listener=()->{if(active&&!busy)render();};
    private static final class Row {
        final String type,title,detail,id;final JSONObject value;
        Row(String type,String title,String detail,String id,JSONObject value){this.type=type;this.title=title;this.detail=detail;this.id=id;this.value=value;}
    }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);date=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        String wanted=saved==null?getIntent().getStringExtra(EXTRA_DATE):saved.getString("features.date");
        if(validDate(wanted))date=wanted;
        todoIntent=saved==null?getIntent().getStringExtra(EXTRA_TODO_KEY):"";if(todoIntent==null)todoIntent="";
        accessDenied=saved!=null&&saved.getBoolean("features.denied",false);
        showArchived=saved!=null&&saved.getBoolean("features.archived",false);
        createPage("网站常用与显示");
        try{bridge=provider.open(this);}catch(Exception problem){state.setText("本机资料暂不可读取，原数据保留");refresh.setEnabled(false);return;}
        TextView info=text("这里管理网站常用目录，与首页本机常用分开，不自动合并或迁移。网站常用可加入所选日期；归档可恢复，已有日期待办保留。联网操作保存原请求，未知结果不自动重发。",14,MUTED);localControls.addView(info);
        LinearLayout toolbar=new LinearLayout(this);
        dateButton=button("");dateButton.setContentDescription("选择常用待办加入日期");dateButton.setOnClickListener(v->chooseDate());
        toolbar.addView(dateButton,new LinearLayout.LayoutParams(0,-2,1));
        Button create=button("新增网站常用");create.setOnClickListener(v->edit(null));toolbar.addView(create,new LinearLayout.LayoutParams(0,-2,1));localControls.addView(toolbar);
        modeButton=button("");modeButton.setContentDescription("网站完成后的显示方式");modeButton.setOnClickListener(v->chooseMode());localControls.addView(modeButton);
        localControls.addView(text("网站显示偏好可在此联网保存。首页已明确选择的本机显示方式优先，不会被这里的选择覆盖；此页不自动双向同步。",13,MUTED));
        archiveButton=button("");archiveButton.setOnClickListener(v->{showArchived=!showArchived;render();});localControls.addView(archiveButton);
        Button existing=button("管理所选日期的网站常用关联");existing.setOnClickListener(v->existingTodos());localControls.addView(existing);
        offlineButton=button("查看本机保存的副本");offlineButton.setOnClickListener(v->show(new AlertDialog.Builder(this).setTitle("查看保存的工作台副本？")
            .setMessage("当前登录身份尚未在线核实。这是本机已绑定工作台的上次完整副本，可能不属于当前登录会话。确认后只查看，不会自动提交操作。")
            .setPositiveButton("查看副本",(dialog,which)->{showCopy=true;render();}).setNegativeButton("取消",null)));localControls.addView(offlineButton);
        list=new ListView(this);list.setDividerHeight(dp(1));
        // This page has editable controls above a long catalog. Make those controls a scrolling
        // header so narrow screens, large text and landscape retain a usable catalog viewport.
        ((ViewGroup)localControls.getParent()).removeView(localControls);list.addHeaderView(localControls,null,false);
        adapter=new Rows();list.setAdapter(adapter);list.setOnItemClickListener((parent,view,position,id)->{int index=position-list.getHeaderViewsCount();if(index>=0&&index<rows.size())select(rows.get(index));});
        content.addView(list,new LinearLayout.LayoutParams(-1,0,1));active=true;render();reload();
        if(saved!=null&&saved.getBoolean("features.editor.open",false))try{
            editorText=saved.getString("features.editor.text","");editorId=saved.getString("features.editor.id","");editorVersion=saved.getLong("features.editor.version",0);String source=saved.getString("features.editor.target","");editorTarget=source.isEmpty()?null:new JSONObject(source);restoringEditor=true;
            edit(editorId.isEmpty()?null:args("id",editorId,"text",editorText,"version",editorVersion));
        }catch(Exception ignored){state.setText("编辑内容保留失败，请查看待处理原请求；原数据库未修改");}
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString("features.date",date);out.putBoolean("features.archived",showArchived);out.putBoolean("features.denied",accessDenied);out.putBoolean("features.editor.open",editorOpen);out.putString("features.editor.text",editorText);out.putString("features.editor.id",editorId);out.putLong("features.editor.version",editorVersion);out.putString("features.editor.target",editorTarget==null?"":editorTarget.toString());}
    @Override protected void onResume(){active=true;super.onResume();if(bridge!=null){bridge.listen(listener);render();}}
    @Override protected void onPause(){active=false;busy=false;verified=false;showCopy=false;refreshPending=false;generation++;if(task!=null)task.cancel(true);if(bridge!=null)bridge.unlisten(listener);super.onPause();}
    @Override protected void onDestroy(){for(AlertDialog d:new ArrayList<>(dialogs))d.dismiss();dialogs.clear();super.onDestroy();}
    @Override protected void reload(){if(bridge!=null)run("refresh",args("date",date),null);}
    private AlertDialog show(AlertDialog.Builder builder){AlertDialog dialog=builder.show();dialogs.add(dialog);dialog.setOnDismissListener(d->dialogs.remove(dialog));return dialog;}
    private void run(String action,JSONObject args,Runnable success){
        if(bridge==null)return;
        // Coalesce date changes behind the current operation. Never cancel or replay writes.
        if(busy){if("refresh".equals(action))refreshPending=true;return;}
        if(!args.has("source_target")&&model.optJSONObject("target")!=null)try{args.put("source_target",new JSONObject(model.getJSONObject("target").toString()));}catch(Exception invalid){state.setText("工作台来源无法核实，未提交");return;}
        final String requestedDate="refresh".equals(action)?args.optString("date"):date;
        final long target=++generation;busy=true;refresh.setEnabled(false);state.setText("refresh".equals(action)?"正在联网核实工作台与完整副本…":"正在处理；原请求会先保存在本机，结果未确认不会自动重复…");
        task=bridge.run(action,args,()->{if(!active||target!=generation)return;busy=false;if(!"cancel".equals(action)&&requestedDate.equals(date)&&!refreshPending){verified=true;showCopy=true;accessDenied=false;}refresh.setEnabled(true);render();if(success!=null)success.run();
            if(refreshPending){refreshPending=false;reload();return;}
            if(!todoIntent.isEmpty()){String key=todoIntent;todoIntent="";openTodo(key);}},failure->{if(!active||target!=generation)return;busy=false;refresh.setEnabled(true);
            boolean denied=failure instanceof ApiClient.ApiException&&(((ApiClient.ApiException)failure).status==401||((ApiClient.ApiException)failure).status==403);
            if(denied){verified=false;showCopy=false;accessDenied=true;refreshPending=false;for(AlertDialog d:new ArrayList<>(dialogs))d.dismiss();}
            render();if(denied){content.setVisibility(View.INVISIBLE);offlineButton.setVisibility(View.GONE);}state.setText("未完成 · "+TodoFeatures.safe(failure)+" · 请查看已保存的待处理记录，未确认前不会自动重试");Toast.makeText(this,TodoFeatures.safe(failure),Toast.LENGTH_LONG).show();
            if(refreshPending){refreshPending=false;reload();}});
    }
    private void render(){
        if(bridge==null||adapter==null)return;
        rows.clear();dateButton.setText(date+" · 北京");
        try{
            model=bridge.view(date);String mode=model.optString("effective_mode","strike");
            modeButton.setText("网站完成后："+("hide".equals(mode)?"隐藏已完成":"划线显示")+(model.has("local_mode")?" · 本机选择待确认":""));
            offlineButton.setVisibility(verified||accessDenied?View.GONE:View.VISIBLE);
            archiveButton.setText(showArchived?"返回网站在用常用":"查看网站已归档常用");
            boolean mayShow=!accessDenied&&(verified||showCopy);
            if(!mayShow)rows.add(new Row("info","尚未展示上次副本","正在核实当前会话；离线时可主动确认查看本机副本","",new JSONObject()));
            else{
                boolean archiveKnown=model.optBoolean("catalog_checked")&&model.optJSONArray("archived_templates")!=null;
                JSONArray templates=model.optJSONArray(showArchived?"archived_templates":"templates");
                if(showArchived&&!archiveKnown)rows.add(new Row("info","尚未完整读取网站归档目录","这份旧副本只包含在用常用项；联网完整刷新后才能查看归档，不能据此判断没有归档。","",new JSONObject()));
                for(int i=0;templates!=null&&i<templates.length();i++){
                    JSONObject item=templates.getJSONObject(i);boolean added=added(item.getString("id"));
                    rows.add(new Row(showArchived?"archived":"template",item.getString("text"),(showArchived?"网站已归档 · 点按恢复\n":added?"网站在用 · 所选日期已添加 · ":"网站在用 · 点按加入 "+date+"／改名／归档\n")+"近30天已完成 "+item.getLong("completed_days")+" 天"+("habit".equals(item.optString("habit_status"))?" · 习惯":""),item.getString("id"),item));
                }
                JSONArray ops=model.optJSONArray("operations");
                for(int i=0;ops!=null&&i<ops.length();i++){JSONObject op=ops.getJSONObject(i);String status=op.optString("status");if("applied".equals(status)||"cancelled".equals(status))continue;
                    JSONObject body=op.getJSONObject("body");String label=body.optString("text",body.optString("completed_mode",op.optString("action")));
                    rows.add(new Row("operation","待处理 · "+label,(op.optBoolean("attempted")?"结果待核实；未自动重复":"仅保存在本机，尚未确认提交")+"\n"+op.optString("message"),op.getString("id"),op));}
                if(rows.isEmpty())rows.add(new Row("info",model.optBoolean("templates_known")?(showArchived?"还没有网站已归档常用":"还没有网站在用常用"):"尚未完整读取网站常用目录",showArchived?"归档的常用项可恢复，既有待办保留":"可新增网站常用，或将该日期已同步待办设为网站常用；本机目录保持独立","",new JSONObject()));
            }
            if(!busy)state.setText((verified?"当前工作台已核实":showCopy?"本机副本 · 当前会话未在线核实":"当前会话待核实")+"\n"+model.optString("message","副本与原请求独立保留"));
            content.setVisibility(accessDenied?View.INVISIBLE:View.VISIBLE);
        }catch(Exception invalid){rows.add(new Row("info","工作台副本暂不可读取","请回首页核实工作台，再刷新；原数据库保持不变","",new JSONObject()));state.setText(TodoFeatures.safe(invalid));}
        adapter.notifyDataSetChanged();
    }
    private boolean added(String templateId)throws Exception{JSONObject day=model.optJSONObject("day");JSONArray items=day==null?null:day.optJSONArray("items");for(int i=0;items!=null&&i<items.length();i++)if(templateId.equals(items.getJSONObject(i).optString("template_id")))return true;return false;}
    private void chooseDate(){LocalDate d=LocalDate.parse(date);new DatePickerDialog(this,(picker,y,m,day)->{date=LocalDate.of(y,m+1,day).toString();verified=false;showCopy=false;render();reload();},d.getYear(),d.getMonthValue()-1,d.getDayOfMonth()).show();}
    private void chooseMode(){
        final JSONObject source=model.optJSONObject("target");
        show(new AlertDialog.Builder(this).setTitle("网站完成后的显示方式").setItems(new String[]{"划线显示","隐藏已完成"},(dialog,index)->{
            String mode=index==0?"strike":"hide";try{bridge.localMode(mode,source);render();run("mode",args("mode",mode,"source_target",source==null?JSONObject.NULL:source),null);}catch(Exception failure){state.setText("本机选择未保存 · "+TodoFeatures.safe(failure));}
        }).setNegativeButton("取消",null));
    }
    private void select(Row row){
        if(busy||"info".equals(row.type))return;
        if("operation".equals(row.type)){
            show(new AlertDialog.Builder(this).setTitle(row.title).setMessage(row.detail+"\n\n核实只读取服务器。需要重试时先核实，再明确确认原请求；不会更换标识或自动提高版本。")
                .setPositiveButton("仅联网核实",(dialog,which)->run("verify",args("id",row.id),null))
                .setNeutralButton("重新确认原请求",(dialog,which)->confirmRetry(row))
                .setNegativeButton(row.value.optBoolean("attempted")?"关闭":"取消未发出意图",(dialog,which)->{if(!row.value.optBoolean("attempted"))run("cancel",args("id",row.id),null);}));return;
        }
        if("archived".equals(row.type)){archive(row.value,true);return;}
        final JSONObject source=model.optJSONObject("target");
        try{boolean already=added(row.id);String[] labels={already?"所选日期已添加（不重复提交）":"加入 "+date,"改名","归档网站常用项（可恢复）"};
            show(new AlertDialog.Builder(this).setTitle(row.title).setItems(labels,(dialog,index)->{if(index==0){if(!already)run("use",args("id",row.id,"date",date,"source_target",source==null?JSONObject.NULL:source),null);}else if(index==1)edit(row.value,source);else archive(row.value,false,source);}).setNegativeButton("关闭",null));
        }catch(Exception invalid){state.setText(TodoFeatures.safe(invalid));}
    }
    private void confirmRetry(Row row){
        show(new AlertDialog.Builder(this).setTitle("确认核实并重试原请求？").setMessage("将先重新读取当前状态，仍符合原版本时才使用原标识和原请求提交。若其他位置已更新，不覆盖，并保留原意图。")
            .setPositiveButton("确认",(dialog,which)->run("retry",args("id",row.id),null)).setNegativeButton("取消",null));
    }
    private void edit(JSONObject item){edit(item,model.optJSONObject("target"));}
    private void edit(JSONObject item,JSONObject source){
        EditText input=new EditText(this);input.setSingleLine(false);input.setMinLines(3);input.setMaxLines(8);input.setGravity(android.view.Gravity.TOP);input.setHint("1–500 个字符");input.setContentDescription("常用待办正文");
        if(!restoringEditor){editorText=item==null?"":item.optString("text");editorId=item==null?"":item.optString("id");editorVersion=item==null?0:item.optLong("version");editorTarget=source;}restoringEditor=false;editorOpen=true;input.setText(editorText);
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){editorText=s.toString();}public void afterTextChanged(Editable value){}});
        AlertDialog dialog=show(new AlertDialog.Builder(this).setTitle(item==null?"新增常用待办":"修改常用待办名称").setView(input).setPositiveButton("联网保存",null).setNegativeButton("取消",null));
        dialog.setOnDismissListener(d->{dialogs.remove(dialog);if(!isChangingConfigurations())editorOpen=false;});
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String value=input.getText().toString();if(value.trim().isEmpty()||value.length()>500||value.indexOf(0)>=0){input.setError("请输入1–500个字符");return;}
            try{JSONObject a=args("text",value,"source_target",editorTarget==null?JSONObject.NULL:editorTarget);if(item!=null)a.put("id",item.getString("id")).put("version",item.getLong("version"));run(item==null?"create":"rename",a,dialog::dismiss);}catch(Exception invalid){input.setError(TodoFeatures.safe(invalid));}});
    }
    private void archive(JSONObject item,boolean restore){archive(item,restore,model.optJSONObject("target"));}
    private void archive(JSONObject item,boolean restore,JSONObject source){
        show(new AlertDialog.Builder(this).setTitle(restore?"恢复网站常用项？":"归档网站常用项？")
            .setMessage(item.optString("text")+"\n\n"+(restore?"恢复后可再次加入日期，不会自动添加或重复已有待办。":"从网站在用目录移到已归档，之后可恢复。已有日期待办的正文和完成记录保留。")+"首页本机常用目录不变。")
            .setPositiveButton(restore?"恢复":"归档",(dialog,which)->run(restore?"restore":"archive",args("id",item.optString("id"),"version",item.optLong("version"),"source_target",source==null?JSONObject.NULL:source),null)).setNegativeButton("取消",null));
    }
    private void existingTodos(){
        if(!verified){state.setText("请先联网刷新所选日期，核实事项版本后管理常用关联");return;}
        JSONObject day=model.optJSONObject("day");JSONArray items=day==null?null:day.optJSONArray("items");
        if(items==null||items.length()==0){Toast.makeText(this,"该日期没有已读取的待办",Toast.LENGTH_SHORT).show();return;}
        String[] labels=new String[items.length()];for(int i=0;i<labels.length;i++)labels[i]=items.optJSONObject(i).optString("text")+(items.optJSONObject(i).optBoolean("template_active")?" · 常用":"");
        show(new AlertDialog.Builder(this).setTitle(date+" · 待办常用关联").setItems(labels,(dialog,index)->openTodo("todo:"+items.optJSONObject(index).optString("id"))).setNegativeButton("关闭",null));
    }
    private void openTodo(String key){
        JSONObject day=model.optJSONObject("day");JSONArray items=day==null?null:day.optJSONArray("items");JSONObject item=null;
        for(int i=0;items!=null&&i<items.length();i++){JSONObject candidate=items.optJSONObject(i);if(key.equals("todo:"+candidate.optString("id"))){item=candidate;break;}}
        if(item==null){state.setText("该待办尚未出现在所选日期的完整服务器副本，请先同步并刷新");return;}
        final boolean common=item.optBoolean("template_active");final JSONObject source=model.optJSONObject("target");
        show(new AlertDialog.Builder(this).setTitle(item.optString("text")).setMessage(common?"归档整个网站常用模板，可从已归档目录恢复；已有待办保留，本机目录不变。":"将此事项设为网站常用，使用服务器核实的原版本。如原常用已归档，请先从归档目录恢复。仍有本机待同步操作时会保留原文并暂停。")
            .setPositiveButton(common?"归档网站常用":"设为网站常用",(dialog,which)->run(common?"unmake":"make",args("key",key,"date",date,"source_target",source==null?JSONObject.NULL:source),null)).setNegativeButton("取消",null));
    }
    private static JSONObject args(Object... pairs){JSONObject object=new JSONObject();try{for(int i=0;i<pairs.length;i+=2)object.put((String)pairs[i],pairs[i+1]);return object;}catch(Exception invalid){throw new IllegalArgumentException(invalid);}}
    private static boolean validDate(String value){try{LocalDate d=LocalDate.parse(value);return d.getYear()>=1&&d.getYear()<=9999&&d.toString().equals(value);}catch(Exception ignored){return false;}}
    private final class Rows extends BaseAdapter{
        public int getCount(){return rows.size();}public Object getItem(int position){return rows.get(position);}public long getItemId(int position){return position;}
        public View getView(int position,View reuse,ViewGroup parent){LinearLayout row;if(reuse instanceof LinearLayout)row=(LinearLayout)reuse;else{row=new LinearLayout(TodoFeaturesActivity.this);row.setOrientation(LinearLayout.VERTICAL);row.setPadding(dp(14),dp(12),dp(14),dp(12));row.addView(text("",17,INK));row.addView(text("",13,MUTED));}Row value=rows.get(position);((TextView)row.getChildAt(0)).setText(value.title);((TextView)row.getChildAt(1)).setText(value.detail);return row;}
    }
    private static final class RuntimeBridge implements Bridge{
        final OfflineRuntime runtime;final TodoFeatures features;
        private volatile String pendingMode;
        private volatile Future<?> modeWrite;
        RuntimeBridge(TodoFeaturesActivity activity)throws Exception{runtime=OfflineRuntime.get(activity);features=new TodoFeatures(runtime.repository);}
        public JSONObject view(String date)throws Exception{JSONObject value=features.view(date);Future<?> write=modeWrite;if(write!=null&&write.isDone())pendingMode=null;String chosen=pendingMode;if(chosen!=null)value.put("local_mode",chosen).put("effective_mode",chosen);return value;}
        public void localMode(String mode)throws Exception{localMode(mode,features.view(LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()).getJSONObject("target"));}
        @Override public void localMode(String mode,JSONObject target)throws Exception{final TodoFeatures bound=features.boundTo(target);pendingMode=mode;modeWrite=runtime.local.submit(()->{bound.setLocalCompletedMode(mode);runtime.changed();return null;});runtime.changed();}
        public void listen(Runnable listener){runtime.listen(listener);}public void unlisten(Runnable listener){runtime.unlisten(listener);}
        public Future<?> run(String action,JSONObject args,Runnable success,Consumer<Exception> failure){
            return runtime.runOwnedNetworkTask(client->{
                if("mode".equals(action)){Future<?> pending=modeWrite;if(pending!=null)pending.get();}
                // Identity is established on the homepage, never by a read-page fallback that can write.
                if(runtime.repository.workspace().length()==0)throw new java.io.IOException("请先回首页联网核实工作台；此页不会自动建立或切换上传身份");
                TodoFeatures bound="refresh".equals(action)?features:features.boundTo(args.optJSONObject("source_target"));
                switch(action){
                    case "refresh":bound.refresh(client,args.getString("date"));break;
                    case "create":bound.createTemplate(client,args.getString("text"));break;
                    case "rename":bound.renameTemplate(client,args.getString("id"),args.getString("text"),args.getLong("version"));break;
                    case "archive":bound.archiveTemplate(client,args.getString("id"),args.getLong("version"));break;
                    case "restore":bound.restoreTemplate(client,args.getString("id"),args.getLong("version"));break;
                    case "use":bound.useTemplate(client,args.getString("id"),args.getString("date"));break;
                    case "make":bound.makeTemplate(client,args.getString("key"),args.getString("date"));break;
                    case "unmake":bound.cancelTemplate(client,args.getString("key"),args.getString("date"));break;
                    case "mode":bound.changeCompletedMode(client,args.getString("mode"));break;
                    case "verify":bound.verifyPending(client,args.getString("id"));break;
                    case "retry":bound.explicitRetry(client,args.getString("id"));break;
                    case "cancel":bound.cancelPrepared(args.getString("id"));break;
                    default:throw new IllegalArgumentException("未知常用操作");
                }
            },()->{if("use".equals(action)||"make".equals(action))runtime.requestSync();success.run();},failure);
        }
    }
}
