package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.LabelRepository;
import xyz.haoduoyu.personal.offline.LabelSyncEngine;
import xyz.haoduoyu.personal.offline.NoteLabelsProtocol;
import xyz.haoduoyu.personal.offline.NoteLabelsRuntime;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

/** Native registry management; destructive actions require a fresh read and an immediate confirmation. */
public final class NoteLabelsActivity extends NativeReadActivity {
    private OfflineRuntime runtime;
    private LabelRepository labels;
    private final List<Row> rows=new ArrayList<>();
    private final List<AlertDialog> dialogs=new ArrayList<>();
    private Rows adapter;
    private boolean hidden,active;
    private long generation;
    private Future<?> network;
    private final Runnable listener=()->{if(active)render();};
    private static final class Row {
        final String title,detail,name,id;
        final boolean archived,operation;
        Row(String title,String detail,String name,String id,boolean archived,boolean operation){this.title=title;this.detail=detail;this.name=name;this.id=id;this.archived=archived;this.operation=operation;}
    }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);hidden=saved!=null&&saved.getBoolean("labels.hidden",false);createPage("碎碎念标签");
        try{runtime=OfflineRuntime.get(this);labels=new LabelRepository(runtime.repository);}
        catch(Exception failure){state.setText("标签资料暂不可读取，原数据库保留");refresh.setEnabled(false);return;}
        TextView note=text("标签会用于生活和工作碎碎念。删除自建标签只移除标签及关联，正文保留；内置标签仅隐藏。",14,MUTED);localControls.addView(note);
        LinearLayout actions=new LinearLayout(this);
        Button add=button("新增标签");add.setOnClickListener(v->create());actions.addView(add,new LinearLayout.LayoutParams(0,-2,1));
        Button selected=button("可用标签");Button archived=button("已隐藏");
        selected.setOnClickListener(v->{hidden=false;render();});archived.setOnClickListener(v->{hidden=true;render();});
        actions.addView(selected,new LinearLayout.LayoutParams(0,-2,1));actions.addView(archived,new LinearLayout.LayoutParams(0,-2,1));localControls.addView(actions);
        ListView list=new ListView(this);list.setDividerHeight(dp(1));adapter=new Rows();list.setAdapter(adapter);
        list.setOnItemClickListener((parent,view,position,id)->choose(rows.get(position)));content.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        active=true;render();reload();
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putBoolean("labels.hidden",hidden);}
    @Override protected void onResume(){super.onResume();active=true;if(runtime!=null){runtime.listen(listener);render();}}
    @Override protected void onPause(){active=false;generation++;if(network!=null)network.cancel(true);if(runtime!=null)runtime.unlisten(listener);super.onPause();}
    @Override protected void onDestroy(){for(AlertDialog dialog:new ArrayList<>(dialogs))dialog.dismiss();dialogs.clear();super.onDestroy();}
    @Override protected void reload(){
        if(runtime==null)return;long target=++generation;refresh.setEnabled(false);state.setText("正在核实工作台与完整标签…");
        network=NoteLabelsRuntime.refresh(runtime,null,null,()->{if(active&&target==generation){refresh.setEnabled(true);render();}},error->{if(active&&target==generation){refresh.setEnabled(true);render();state.setText("标签刷新未完成 · "+LabelSyncEngine.safe(error)+" · 本机内容保留");}});
    }
    private AlertDialog show(AlertDialog.Builder builder){AlertDialog dialog=builder.show();dialogs.add(dialog);dialog.setOnDismissListener(d->dialogs.remove(dialog));return dialog;}
    private void render(){
        if(labels==null||adapter==null)return;
        rows.clear();try{
            JSONObject catalog=labels.registry(),snapshot=labels.snapshot();
            JSONArray archived=catalog.optJSONArray("archived_labels");java.util.Set<String> hiddenNames=new java.util.HashSet<>();
            for(int i=0;archived!=null&&i<archived.length();i++)hiddenNames.add(archived.getJSONObject(i).getString("name"));
            java.util.Set<String> names=new java.util.TreeSet<>();names.add("生活");names.add("工作");
            JSONArray custom=catalog.optJSONArray("labels");for(int i=0;custom!=null&&i<custom.length();i++)names.add(custom.getJSONObject(i).getString("name"));
            if(catalog.optBoolean("known"))for(String name:names)if(hidden==hiddenNames.contains(name)){
                boolean builtin="生活".equals(name)||"工作".equals(name);
                rows.add(new Row(name,(builtin?"内置分类标签":"自建标签")+(hidden?" · 已隐藏，历史关联保留":" · 点按管理"),name,"",hidden,false));
            }
            JSONArray operations=snapshot.optJSONArray("operations");int pending=operations==null?0:operations.length();
            for(int i=0;operations!=null&&i<operations.length();i++){
                JSONObject operation=operations.getJSONObject(i);String action=operation.optString("action");
                String status=operation.optString("status"),message=operation.optString("error");
                rows.add(new Row("待处理 · "+operation.optString("name"),actionName(action)+" · "+("uncertain".equals(status)?"结果待核实，未自动重试":"已保存在本机")+(message.isEmpty()?"":"\n"+message),operation.optString("name"),operation.getString("id"),false,true));
            }
            if(rows.isEmpty())rows.add(new Row(hidden?"没有已隐藏标签":"尚无可显示标签",catalog.optBoolean("known")?"可新增标签；正文及历史记录保持原样":"请联网刷新一次，核实当前标签与工作台", "","",false,false));
            JSONObject labelStatus=snapshot.optJSONObject("status");
            boolean allowed=runtime.repository.publicUploadAllowed("https://haoduoyu.xyz",runtime.repository.snapshot().optString("scope_id"));
            state.setText((catalog.optBoolean("known")?(catalog.optBoolean("stale")?"显示上次标签副本":"显示已保存的标签") : "标签尚未完整读取")+" · "+pending+" 项待处理"+(!allowed?" · 上传未开启":"")+(labelStatus==null?"":"\n"+labelStatus.optString("message")));
        }catch(Exception problem){state.setText("标签副本无法验证，原记录保留，请刷新");}
        adapter.notifyDataSetChanged();
    }
    private void create(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("1–32 个字符");input.setContentDescription("新标签名称");
        AlertDialog dialog=show(new AlertDialog.Builder(this).setTitle("新增标签").setView(input).setPositiveButton("保存在本机",null).setNegativeButton("取消",null));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->{
            final String name;try{name=NoteLabelsProtocol.normalizeCustomName(input.getText().toString());}catch(Exception invalid){input.setError(invalid.getMessage());return;}
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            runtime.local.execute(()->{try{labels.enqueueCreate(name);runOnUiThread(()->{if(!active)return;dialog.dismiss();render();Toast.makeText(this,"已保存在本机；按原上传设置同步",Toast.LENGTH_SHORT).show();reload();});}catch(Exception failure){runOnUiThread(()->{if(active){dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);input.setError(LabelSyncEngine.safe(failure));}});}});
        });
    }
    private void choose(Row row){
        if(row.name.isEmpty())return;
        if(row.operation){
            show(new AlertDialog.Builder(this).setTitle(row.title).setMessage(row.detail+"\n\n未发出的操作可取消；结果待核实的原请求不会后台自动重试。")
                .setPositiveButton("联网核实并重新确认",(dialog,which)->prepareReconfirm(row))
                .setNeutralButton("取消未发出操作",(dialog,which)->local(()->labels.cancel(row.id))).setNegativeButton("关闭",null));
        }else if(row.archived)prepare("restore",row.name,null);
        else prepare("delete",row.name,null);
    }
    private void prepareReconfirm(Row row){prepare("reconfirm",row.name,row.id);}
    private void prepare(String action,String name,String operationId){
        long target=++generation;refresh.setEnabled(false);state.setText("正在联网核实标签；尚未提交删除或隐藏…");
        network=NoteLabelsRuntime.refresh(runtime,null,null,()->{if(!active||target!=generation)return;refresh.setEnabled(true);render();
            try{
                JSONObject catalog=labels.registry();if(!catalog.optBoolean("known")||catalog.optBoolean("stale")||System.currentTimeMillis()-catalog.optLong("fetched_at")>60000)throw new IllegalStateException("请先完整刷新标签，再确认操作");
                if(!runtime.repository.publicUploadAllowed("https://haoduoyu.xyz",runtime.repository.snapshot().optString("scope_id")))throw new IllegalStateException("请先回到首页核实工作台目标并开启上传，再执行联网标签管理");
                boolean builtin="生活".equals(name)||"工作".equals(name);
                String detail="reconfirm".equals(action)?"将使用原保存标识及原请求再次核实。这不会创建新请求；返回后仍以当前标签状态为准。":
                    "restore".equals(action)?"恢复显示此标签；不会重写任何碎碎念正文。":builtin?"隐藏内置标签，历史关联与正文保留，可在已隐藏中恢复。":"永久删除此标签及全部关联。碎碎念正文保留；此操作无法撤销。";
                show(new AlertDialog.Builder(this).setTitle(("restore".equals(action)?"恢复标签 · ":"确认操作 · ")+name).setMessage(detail+"\n\n此操作需要联网即时提交；结果未知时不会自动重复。").setPositiveButton("确认",(dialog,which)->local(()->{if(operationId!=null)labels.reconfirm(operationId,System.currentTimeMillis());else labels.enqueueConfirmed(action,name,System.currentTimeMillis());})).setNegativeButton("取消",null));
            }catch(Exception failure){state.setText(LabelSyncEngine.safe(failure));}
        },failure->{if(active&&target==generation){refresh.setEnabled(true);render();state.setText("尚未执行 · "+LabelSyncEngine.safe(failure));}});
    }
    private interface Work{void run()throws Exception;}
    private void local(Work work){runtime.local.execute(()->{try{work.run();runOnUiThread(()->{if(active){render();reload();}});}catch(Exception failure){runOnUiThread(()->{if(active)state.setText(LabelSyncEngine.safe(failure));});}});}
    private static String actionName(String action){switch(action){case "create":return "创建标签";case "delete":return "移除标签";case "archive":return "隐藏标签";case "restore":return "恢复标签";default:return "标签操作";}}
    private final class Rows extends BaseAdapter{
        public int getCount(){return rows.size();}public Object getItem(int position){return rows.get(position);}public long getItemId(int position){return position;}
        public View getView(int position,View reusable,ViewGroup parent){LinearLayout row;if(reusable instanceof LinearLayout)row=(LinearLayout)reusable;else{row=new LinearLayout(NoteLabelsActivity.this);row.setOrientation(LinearLayout.VERTICAL);row.setPadding(dp(14),dp(12),dp(14),dp(12));row.addView(text("",17,INK));row.addView(text("",13,MUTED));}Row value=rows.get(position);((TextView)row.getChildAt(0)).setText(value.title);((TextView)row.getChildAt(1)).setText(value.detail);return row;}
    }
}
