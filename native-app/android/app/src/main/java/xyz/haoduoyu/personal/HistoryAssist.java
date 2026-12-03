package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.EditText;
import org.json.*;
import java.util.*;
import xyz.haoduoyu.personal.offline.*;

final class HistoryAssist {
    private final Activity activity;
    private final OfflineRuntime runtime;
    HistoryAssist(Activity activity,OfflineRuntime runtime){this.activity=activity;this.runtime=runtime;}
    private void failure(String detail){WebsiteAssist.message(activity,detail);}
    void backfill(String label){
        JSONObject snapshot=runtime.repository.snapshot();
        WebsiteAssist.query(activity,runtime,snapshot,api->WebsiteAssist.post(api,"/note-entries/label-backfill",new JSONObject().put("label",label)),result->{
            JSONArray items=result.optJSONArray("items");
            if(items==null||items.length()==0){failure(result.optBoolean("off")?"网站已关闭标签建议":"最近半年没有匹配记录");return;}
            String[] titles=new String[items.length()];boolean[] chosen=new boolean[titles.length];
            for(int i=0;i<titles.length;i++){JSONObject item=items.optJSONObject(i);titles[i]=item==null?"无效记录":item.optString("date")+"　"+item.optString("text");}
            new AlertDialog.Builder(activity).setTitle("选择要补「"+label+"」的记录").setMultiChoiceItems(titles,chosen,(d,i,v)->chosen[i]=v)
                    .setNegativeButton("取消",null).setPositiveButton("确认补标签",(d,w)->applyLabels(snapshot,label,items,chosen)).show();
        },this::failure);
    }
    private void applyLabels(JSONObject snapshot,String label,JSONArray items,boolean[] chosen){
        final List<String> problems=new ArrayList<>();
        final int[] completed={0};
        WebsiteAssist.query(activity,runtime,snapshot,api->{
            for(int i=0;i<chosen.length;i++)if(chosen[i]){
                try{
                    JSONObject item=items.getJSONObject(i);String id=java.util.UUID.fromString(item.getString("id")).toString(),key="note-entry:"+id;
                    String path=ApiClient.PREFIX+"/note-entries/"+id;
                    JSONObject raw=api.object("GET",path,null,NoteLabelsProtocol.headers());
                    if(!sameContent(raw,item)||raw.optInt("labels_version")!=3||!raw.optBoolean("can_edit")||raw.optBoolean("deleted")||!raw.isNull("deleted_at"))
                        throw new IllegalStateException("历史记录已变化");
                    JSONArray labels=NoteLabelsProtocol.normalizeLabels(raw.getJSONArray("labels"));
                    boolean exists=false;for(int j=0;j<labels.length();j++)if(label.equals(labels.getString(j)))exists=true;
                    if(!exists){
                        if(!sameRevision(raw,item))throw new IllegalStateException("版本已更新，请重新获取建议");
                        labels.put(label);
                        JSONObject current=runtime.repository.snapshot(),entry=current.getJSONObject("entities").optJSONObject(key);
                        if(!sameWorkspace(snapshot,current))throw new IllegalStateException("工作台已切换");
                        if(entry!=null){
                            synchronized(runtime.repository){
                                current=runtime.repository.snapshot();entry=current.getJSONObject("entities").getJSONObject(key);
                                if(!sameWorkspace(snapshot,current)||entry.optBoolean("dirty")||entry.has("conflict")||!sameRevision(entry.getJSONObject("local"),item))throw new IllegalStateException("本机已有修改");
                                LabelRepository registry=new LabelRepository(runtime.repository);
                                registry.cacheEntry(current.getString("scope_id"),key,entry.getJSONObject("server"),raw);
                                runtime.repository.editNoteWithLabels(key,item.getString("text"),labels);
                            }
                        }else{
                            if(!runtime.repository.workspace().optBoolean("upload_consented"))throw new IllegalStateException("跨端补标签需要上传授权");
                            JSONObject body=new JSONObject().put("category",raw.getString("category")).put("date",raw.getString("date"))
                                    .put("text",raw.getString("text")).put("version",raw.getLong("version")).put("labels",labels).put("save_id",UUID.randomUUID().toString());
                            JSONObject saved=api.object("PUT",path,body,NoteLabelsProtocol.headers());
                            if(!id.equals(saved.optString("id"))||saved.optLong("version")<=raw.optLong("version"))throw new IllegalStateException("保存回执待核对");
                        }
                    }
                    completed[0]++;
                }catch(Exception changed){
                    JSONObject item=items.optJSONObject(i);
                    String date=item==null?"":item.optString("date");
                    String detail=changed.getMessage()==null?"请重新读取":changed.getMessage();
                    problems.add(date+" · "+detail);
                    if(changed instanceof ApiClient.TransportException)throw changed;
                    if(changed instanceof ApiClient.ApiException){
                        int status=((ApiClient.ApiException)changed).status;
                        if(status==401||status==403||status==429||status>=500)throw changed;
                    }
                }
            }
            return new JSONObject();
        },r->backfillReceipt(completed[0],problems,null),why->backfillReceipt(completed[0],problems,why));
    }
    private void backfillReceipt(int count,List<String> problems,String interrupted){
        if(count>0){runtime.changed();runtime.requestSync();}
        List<String> lines=new ArrayList<>(problems);
        if(interrupted!=null)lines.add("已暂停后续记录，请稍后重新获取建议。"+interrupted);
        if(lines.isEmpty()){failure("已处理 "+count+" 条记录");return;}
        new AlertDialog.Builder(activity).setTitle("已处理 "+count+" 条").setMessage(String.join("\n",lines))
                .setPositiveButton("知道了",null).show();
    }
    static boolean sameRevision(JSONObject row,JSONObject candidate){
        return candidate.optLong("version",-2)==row.optLong("version",-1)&&sameContent(row,candidate);
    }
    static boolean sameContent(JSONObject row,JSONObject candidate){
        return candidate.optString("id").equals(row.optString("source_id",row.optString("id")))
                &&candidate.optString("date").equals(row.optString("date"))&&candidate.optString("category").equals(row.optString("category"))
                &&candidate.optString("text").equals(row.optString("text"));
    }
    static boolean sameWorkspace(JSONObject a,JSONObject b){return a.optString("scope_id").equals(b.optString("scope_id"))&&a.optString("account_id").equals(b.optString("account_id"));}
    void noteSuggestions(JSONObject shown){
        JSONObject snapshot=runtime.repository.snapshot();LabelRepository registry=new LabelRepository(runtime.repository);
        String key=shown.optString("entity_id");JSONObject base=registry.labelsForNote(snapshot,key);
        if(!base.optBoolean("known")||base.optBoolean("stale")){failure("先读取这条碎碎念的完整标签，再请求建议");return;}
        new AlertDialog.Builder(activity).setTitle("向网站请求碎碎念建议").setMessage("发送这条记录的文字及标签供网站分析。你可以逐条选择建议。")
            .setNegativeButton("取消",null).setPositiveButton("分析",(d,w)->WebsiteAssist.query(activity,runtime,snapshot,
            api->WebsiteAssist.post(api,"/note-suggest",new JSONObject().put("text",shown.getString("text")).put("labels",new LocalFeatureRepository(runtime.repository).availableLabelNames()).put("current",base.getJSONArray("labels"))),
            result->{
                List<String> choices=new ArrayList<>();List<JSONObject> proposals=new ArrayList<>();
                JSONArray tasks=result.optJSONArray("todos");if(tasks==null){tasks=new JSONArray();if(result.optJSONObject("todo")!=null)tasks.put(result.optJSONObject("todo"));}
                for(int i=0;i<tasks.length();i++){JSONObject p=tasks.optJSONObject(i);if(p!=null&&!p.optString("text").isEmpty()){choices.add("新建待办 · "+p.optString("text")+" · "+WebsiteAssist.destination(p,shown.optString("date"),false));proposals.add(p);}}
                JSONArray tags=result.optJSONArray("labels");int taskCount=choices.size();
                for(int i=0;tags!=null&&i<tags.length();i++)choices.add("添加标签 · "+tags.optString(i));
                if(choices.isEmpty()){failure("这条碎碎念没有新的建议");return;}
                new AlertDialog.Builder(activity).setTitle("选择要采用的建议").setItems(choices.toArray(new String[0]),(menu,i)->
                    new AlertDialog.Builder(activity).setMessage(choices.get(i)).setNegativeButton("取消",null).setPositiveButton("确认",(confirm,which)->runtime.local.execute(()->{
                        try{synchronized(runtime.repository){JSONObject now=runtime.repository.snapshot();
                            if(!sameWorkspace(snapshot,now)||!JsonUtil.equal(shown,now.getJSONObject("entities").getJSONObject(key).getJSONObject("local")))throw new IllegalStateException("记录已变化，请重新读取");
                            if(i<taskCount){JSONObject p=proposals.get(i);String receipt="note-suggestion:"+key+":"+shown.optString("version")+":"+JsonUtil.sha256(p);
                                if(!runtime.repository.uiState(receipt,"").isEmpty())throw new IllegalStateException("这条建议已转为待办");
                                runtime.repository.applyNoteSuggestion(p,shown.optString("date"),now.optString("account_id"),now.optString("scope_id"),receipt);
                            }else{JSONObject verified=registry.labelsForNote(now,key);
                                if(!JsonUtil.equal(base,verified))throw new IllegalStateException("标签已变化，请重新读取");
                                JSONArray merged=new JSONArray(base.getJSONArray("labels").toString());merged.put(tags.getString(i-taskCount));
                                runtime.repository.editNoteWithLabels(key,shown.getString("text"),NoteLabelsProtocol.normalizeLabels(merged));}
                        }runtime.changed();runtime.requestSync();activity.runOnUiThread(()->failure("已保存到本机"));}
                        catch(Exception problem){activity.runOnUiThread(()->failure(problem.getMessage()));}
                    })).show()).setNegativeButton("关闭",null).show();
            },this::failure)).show();
    }
    void body(){
        JSONObject state=runtime.repository.snapshot();
        WebsiteAssist.query(activity,runtime,state,api->api.object("GET",ApiClient.PREFIX+"/body-summary",null),data->bodyMenu(state,data),this::failure);
    }
    private void bodyMenu(JSONObject state,JSONObject data){
        String[] choices={"本周","上周","背景说明"};
        new AlertDialog.Builder(activity).setTitle("身体周小结").setItems(choices,(d,index)->{
            if(index==2){
                EditText text=new EditText(activity);text.setText(data.optString("context"));
                new AlertDialog.Builder(activity).setTitle("背景说明").setView(text).setNegativeButton("关闭",null)
                        .setPositiveButton("保存到网站",(dialog,w)->{
                            if(!canUpload())return;
                            String contextText=text.getText().toString();
                            WebsiteAssist.query(activity,runtime,state,api->api.object("PUT",ApiClient.PREFIX+"/body-summary/context",new JSONObject().put("text",contextText)),s->failure("背景说明已保存"),this::failure);
                        }).show();return;
            }
            String week=index==0?"current":"last";JSONObject value=data.optJSONObject(week);
            AlertDialog.Builder sheet=new AlertDialog.Builder(activity).setTitle(choices[index]+"身体小结")
                    .setMessage(formatBody(value)).setNegativeButton("关闭",null);
            if(data.optBoolean("configured"))sheet.setPositiveButton(value==null?"生成":"重新生成",(dialog,w)->{
                if(!canUpload())return;
                WebsiteAssist.query(activity,runtime,state,api->WebsiteAssist.post(api,"/body-summary",new JSONObject().put("week",week).put("redo",value!=null)),
                    saved->new AlertDialog.Builder(activity).setTitle(choices[index]+"身体小结").setMessage(formatBody(saved)).setPositiveButton("完成",null).show(),this::failure);
            });
            sheet.show();
        }).setNegativeButton("关闭",null).show();
    }
    private boolean canUpload(){if(runtime.repository.workspace().optBoolean("upload_consented"))return true;failure("请先在同步设置中允许向当前网站保存");return false;}
    static String formatBody(JSONObject value){
        if(value==null)return "这周还没有生成小结";
        if(value.optBoolean("empty"))return "这周没有可汇总的记录";
        List<String> lines=new ArrayList<>();lines.add(value.optString("week_start")+" 至 "+value.optString("week_end"));lines.add(value.optString("headline"));
        JSONObject stats=value.optJSONObject("stats");
        String[][] fields={{"bowel","排便"},{"normal","正常"},{"loose","偏稀"},{"hard","偏硬"},{"accidents","漏出"},{"discomfort","不舒服"}};
        for(String[] field:fields)if(stats!=null&&!stats.isNull(field[0])){String line=field[1]+"　"+stats.optString(field[0]);JSONObject prev=value.optJSONObject("previous");
            if(value.optInt("previous_weeks")>=2&&prev!=null&&!prev.isNull(field[0]))line+="　以往周均 "+prev.optString(field[0]);lines.add(line);}
        JSONArray sections=value.optJSONArray("sections");for(int i=0;sections!=null&&i<sections.length();i++){JSONObject section=sections.optJSONObject(i);if(section==null)continue;lines.add(section.optString("title"));addLines(lines,section.optJSONArray("points"));}
        addLines(lines,value.optJSONArray("alerts"));return String.join("\n",lines);
    }
    private static void addLines(List<String> lines,JSONArray arr){for(int i=0;arr!=null&&i<arr.length();i++)lines.add("• "+arr.optString(i));}
}
