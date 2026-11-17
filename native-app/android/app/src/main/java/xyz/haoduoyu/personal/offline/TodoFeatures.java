package xyz.haoduoyu.personal.offline;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** Explicit online template/presentation actions. No independent executor or background writer. */
public final class TodoFeatures {
    private static final String DOMAIN="todo_features_v1",PREFIX=ApiClient.PREFIX;
    private static final int MAX_TEMPLATES=2000,MAX_OPERATIONS=1000;
    private static final long MAX_INTEGER=9007199254740991L;
    private final LocalRepository core;
    private JSONObject requiredTarget;
    public TodoFeatures(LocalRepository repository){if(repository==null)throw new IllegalArgumentException("Repository required");core=repository;}

    /** UI confirmations/editors keep the source displayed when the user opened them. */
    public TodoFeatures boundTo(JSONObject expected)throws Exception{
        if(expected==null||!JsonUtil.equal(expected,currentTarget()))throw new IOException("工作台来源已变化，原输入保留；请重新核实后操作");
        TodoFeatures bound=new TodoFeatures(core);bound.requiredTarget=JsonUtil.copy(expected);return bound;
    }

    public static String completedMode(JSONObject coreSnapshot){
        try{
            JSONObject target=target(coreSnapshot),domain=coreSnapshot.optJSONObject(DOMAIN);
            JSONObject scopes=domain==null?null:domain.optJSONObject("scopes");
            JSONObject scope=scopes==null?null:scopes.optJSONObject(key(target));
            if(scope==null)return "strike";
            String chosen=scope.optString("local_mode","");if(mode(chosen))return chosen;
            JSONObject prefs=scope.optJSONObject("preferences");
            return prefs!=null&&mode(prefs.optString("completed_mode"))?prefs.optString("completed_mode"):"strike";
        }catch(Exception ignored){return "strike";}
    }
    public JSONObject view(String date)throws Exception{
        day(date);JSONObject target=currentTarget(),value=scope(target,false);
        value.put("target",target).put("effective_mode",completedMode(core.snapshot()));
        JSONObject days=value.optJSONObject("days");value.put("day",days==null?new JSONObject():days.optJSONObject(date)==null?new JSONObject():JsonUtil.copy(days.getJSONObject(date)));
        return value;
    }
    /** Local-only presentation choice remains labelled pending until the server has confirmed it. */
    public void setLocalCompletedMode(String value)throws Exception{
        if(!mode(value))throw new IllegalArgumentException("显示方式无效");
        JSONObject target=currentTarget();mutate(target,s->s.put("local_mode",value).put("message","本机显示选择已保存；服务器尚未确认"));
    }

    public void refresh(ApiClient api,String date)throws Exception{
        day(date);JSONObject expected=currentTarget();
        try{verify(api,expected,false);refreshVerified(api,expected,date);}catch(Exception failure){recordFailure(expected,failure);throw failure;}
    }
    public String createTemplate(ApiClient api,String text)throws Exception{
        String normalized=text(text),id=UUID.randomUUID().toString();
        JSONObject body=new JSONObject().put("id",id).put("text",normalized);
        String op=prepare("create","create:"+JsonUtil.sha256(new JSONArray().put(normalized)),"template:"+id,"POST",PREFIX+"/todo-templates",body,new JSONObject());
        submit(api,op,false);return op;
    }
    public String renameTemplate(ApiClient api,String id,String value,long version)throws Exception{
        uuid(id);integer(version,1);JSONObject body=new JSONObject().put("text",text(value)).put("version",version);
        String op=prepare("rename","rename:"+id,"template:"+id,"PATCH",PREFIX+"/todo-templates/"+id,body,new JSONObject().put("id",id));
        submit(api,op,false);return op;
    }
    public String deleteTemplate(ApiClient api,String id,long version)throws Exception{
        uuid(id);integer(version,1);
        String op=prepare("delete","delete:"+id,"template:"+id,"DELETE",PREFIX+"/todo-templates/"+id,new JSONObject().put("version",version),new JSONObject().put("id",id));
        submit(api,op,false);return op;
    }
    public String archiveTemplate(ApiClient api,String id,long version)throws Exception{return setArchived(api,id,version,true);}
    public String restoreTemplate(ApiClient api,String id,long version)throws Exception{return setArchived(api,id,version,false);}
    private String setArchived(ApiClient api,String id,long version,boolean archived)throws Exception{
        uuid(id);integer(version,1);JSONObject expected=currentTarget(),current=scope(expected,false),row=findAnyTemplate(current,id);
        if(!current.optBoolean("catalog_checked")||row==null||row.getLong("version")!=version||archived(row)==archived)
            throw new IOException("请先完整刷新网站在用与归档目录，再按原版本操作");
        String action=archived?"archive":"restore";
        JSONObject before=new JSONObject().put("id",id).put("text",row.getString("text")).put("archived",archived(row));
        String op=prepare(action,action+":"+id,"template:"+id,"POST",PREFIX+"/todo-templates/"+id+"/"+action,new JSONObject().put("version",version),before,expected);
        submit(api,op,false);return op;
    }
    public String useTemplate(ApiClient api,String id,String date)throws Exception{
        uuid(id);day(date);JSONObject current=scope(currentTarget(),false),t=findTemplate(current,id);
        if(t==null)throw new IOException("请先完整刷新常用待办，再选择加入日期");
        JSONObject days=current.optJSONObject("days"),cached=days==null?null:days.optJSONObject(date);JSONArray items=cached==null?null:cached.optJSONArray("items");
        for(int i=0;items!=null&&i<items.length();i++)if(id.equals(items.getJSONObject(i).optString("template_id"))){
            JSONArray ops=current.optJSONArray("operations");for(int n=0;ops!=null&&n<ops.length();n++){JSONObject op=ops.getJSONObject(n);if(("use:"+id+":"+date).equals(op.optString("logical_key"))&&"applied".equals(op.optString("status")))return op.getString("id");}
            throw new IOException("该日期已添加此常用待办，未创建新标识或重复提交");
        }
        JSONObject body=new JSONObject().put("id",UUID.randomUUID().toString()).put("date",date).put("text",t.getString("text")).put("template_id",id);
        String op=prepare("use","use:"+id+":"+date,"day-template:"+date+":"+id,"POST",PREFIX+"/todos",body,new JSONObject().put("template_version",t.getLong("version")));
        submit(api,op,false);return op;
    }
    public String makeTemplate(ApiClient api,String todoKey,String date)throws Exception{
        day(date);JSONObject target=currentTarget(),todo=findTodo(scope(target,false),date,sourceId(todoKey));
        if(todo==null)throw new IOException("请先刷新该日期的待办");
        cleanTodo(todoKey,todo.getLong("version"));
        String id=todo.optString("template_id",UUID.randomUUID().toString());long tv=todo.optLong("template_version",0);
        JSONObject body=new JSONObject().put("date",date).put("version",todo.getLong("version")).put("template_id",id).put("template_version",tv);
        String op=prepare("make","make:"+todoKey,"todo:"+sourceId(todoKey),"POST",PREFIX+"/todos/"+sourceId(todoKey)+"/template",body,new JSONObject().put("todo_key",todoKey).put("text",todo.getString("text")));
        submit(api,op,false);return op;
    }
    public String cancelTemplate(ApiClient api,String todoKey,String date)throws Exception{
        day(date);JSONObject todo=findTodo(scope(currentTarget(),false),date,sourceId(todoKey));
        if(todo==null||!todo.has("template_id"))throw new IOException("该事项没有可核实的常用关联");
        cleanTodo(todoKey,todo.getLong("version"));
        return archiveTemplate(api,todo.getString("template_id"),todo.getLong("template_version"));
    }
    public String changeCompletedMode(ApiClient api,String value)throws Exception{
        setLocalCompletedMode(value);JSONObject prefs=scope(currentTarget(),false).optJSONObject("preferences");
        if(prefs==null)throw new IOException("本机选择已保存；请先联网刷新显示偏好，再确认同步");
        String op=prepare("preference","preference","preference","PATCH",PREFIX+"/todo-preferences",new JSONObject().put("completed_mode",value).put("version",prefs.getLong("version")),JsonUtil.copy(prefs));
        submit(api,op,false);return op;
    }
    /** GET-only reconciliation. It never sends the original mutation again. */
    public void verifyPending(ApiClient api,String operationId)throws Exception{
        JSONObject op=operation(operationId),target=op.getJSONObject("target");try{verify(api,target,false);
        String date=op.getJSONObject("body").optString("date",today());refreshVerified(api,target,date);
        JSONObject current=scope(target,false);String outcome=outcome(op,current);
        updateOperation(target,operationId,o->o.put("status","matched".equals(outcome)?"applied":"unchanged".equals(outcome)?"not_applied":"uncertain")
                .put("message","matched".equals(outcome)?"已核实当前状态符合原请求；未重复提交":"unchanged".equals(outcome)?"当前版本仍与原请求基线一致；需你明确确认后才重试":"当前结果仍无法确认；原请求和输入保留，未重复提交"));
        if("matched".equals(outcome))finishPreference(target,op,current.optJSONObject("preferences"));
        }catch(Exception failure){recordFailure(target,failure);throw failure;}
    }
    /** Called only by an explicit confirmation after GET-only reconciliation. */
    public void explicitRetry(ApiClient api,String operationId)throws Exception{submit(api,operationId,true);}
    public void cancelPrepared(String operationId)throws Exception{
        JSONObject op=operation(operationId);if(op.optBoolean("attempted"))throw new IOException("已尝试的请求必须先核实，不能删除未知结果");
        updateOperation(op.getJSONObject("target"),operationId,o->o.put("status","cancelled").put("message","已取消未发出的本机意图"));
    }

    private String prepare(String action,String logical,String resource,String method,String path,JSONObject body,JSONObject before)throws Exception{
        return prepare(action,logical,resource,method,path,body,before,currentTarget());
    }
    private String prepare(String action,String logical,String resource,String method,String path,JSONObject body,JSONObject before,JSONObject target)throws Exception{
        checkTarget(target,false);final String[] selected={null};
        mutate(target,s->{JSONArray ops=array(s,"operations");
            for(int i=0;i<ops.length();i++){JSONObject op=ops.getJSONObject(i);if(terminal(op.optString("status")))continue;
                if(logical.equals(op.optString("logical_key"))){
                    JSONObject prior=op.getJSONObject("body");boolean same="create".equals(action)?prior.optString("text").equals(body.optString("text")):
                            "use".equals(action)?true:JsonUtil.equal(prior,body);
                    if(!same)throw new IOException("该事项已有保留的原请求，请先核实；本次输入尚未上传");selected[0]=op.getString("id");return;
                }
                if(resource.equals(op.optString("resource")))throw new IOException("该事项已有待核实请求，请先处理原意图");
            }
            if(ops.length()>=MAX_OPERATIONS)throw new IOException("本机常用操作记录已达安全容量，原记录保留");
            String id=UUID.randomUUID().toString();JSONObject frozen=new JSONObject().put("id",id).put("action",action).put("logical_key",logical).put("resource",resource)
                    .put("target",target).put("method",method).put("path",path).put("body",JsonUtil.copy(body)).put("before",JsonUtil.copy(before))
                    .put("status","prepared").put("attempted",false).put("created_at",System.currentTimeMillis()).put("message","原请求已保存在本机；未自动上传");
            frozen.put("wire_hash",wireHash(frozen));ops.put(frozen);selected[0]=id;
        });return selected[0];
    }
    private void submit(ApiClient api,String operationId,boolean explicit)throws Exception{
        JSONObject op=operation(operationId),target=op.getJSONObject("target");
        if(terminal(op.optString("status")))return;
        if(op.optBoolean("attempted")&&!explicit)throw new IOException("原请求结果待核实，请先选择联网核实；没有创建新请求");
        try{
            verify(api,target,true);String date=op.getJSONObject("body").optString("date",today());refreshVerified(api,target,date);
            JSONObject current=scope(target,false);String state=outcome(op,current);
            if("matched".equals(state)){updateOperation(target,operationId,o->o.put("status","applied").put("message","已核实当前状态符合原请求；未重复提交"));finishPreference(target,op,current.optJSONObject("preferences"));return;}
            if(op.optBoolean("attempted")&&explicit&&!("unchanged".equals(state)||("create".equals(op.getString("action"))&&"unknown".equals(state))))
                throw new IOException("当前状态与原基线不一致，不能重新确认覆盖；原请求保留");
            preflight(op,current);checkTarget(target,true);interrupted();
            updateOperation(target,operationId,o->o.put("attempted",true).put("status","attempted").put("attempted_at",System.currentTimeMillis()).put("message","请求已冻结，结果未确认前不会自动重试"));
            checkTarget(target,true);interrupted();
            JSONObject response=api.object(op.getString("method"),op.getString("path"),op.getJSONObject("body"));
            acknowledgement(op,response);checkTarget(target,false);
            updateOperation(target,operationId,o->o.put("status","applied").put("response",JsonUtil.copy(response)).put("message","服务器已确认保存；主页按同步结果更新"));
            if("preference".equals(op.getString("action")))finishPreference(target,op,response);
            try{refreshVerified(api,target,date);}catch(Exception refreshFailure){recordFailure(target,refreshFailure);mutate(target,s->s.put("message","服务器已确认保存；副本刷新未完成 · "+safe(refreshFailure)));}
        }catch(Exception failure){
            JSONObject latest=operation(operationId);
            if(!"applied".equals(latest.optString("status"))){boolean attempted=latest.optBoolean("attempted");
                updateOperation(target,operationId,o->o.put("status",attempted?"uncertain":"prepared").put("message",safe(failure)));
            }
            recordFailure(target,failure);throw failure;
        }
    }
    private void preflight(JSONObject op,JSONObject current)throws Exception{
        String action=op.getString("action");JSONObject body=op.getJSONObject("body"),before=op.getJSONObject("before");
        if("create".equals(action)){JSONObject row=findAnyTemplate(current,body.getString("id"));if(row!=null)throw new IOException("相同标识已有不同模板，原请求保留");return;}
        if("rename".equals(action)||"delete".equals(action)){
            JSONObject row=findAnyTemplate(current,before.getString("id"));
            if(row==null||row.getLong("version")!=body.getLong("version"))throw new IOException("常用待办已更新，输入和原版本保留，请核对后重新操作");return;
        }
        if("archive".equals(action)||"restore".equals(action)){
            JSONObject row=findAnyTemplate(current,before.getString("id"));
            if(row==null||row.getLong("version")!=body.getLong("version")||archived(row)!=before.getBoolean("archived")||!row.getString("text").equals(before.getString("text")))
                throw new IOException("网站常用项已变化，原标识、正文和版本保留；未覆盖其他位置的更新");return;
        }
        if("preference".equals(action)){
            JSONObject prefs=current.getJSONObject("preferences");if(prefs.getLong("version")!=body.getLong("version"))throw new IOException("显示偏好已在其他位置更新，本机选择保留");return;
        }
        if("use".equals(action)){
            JSONObject template=findTemplate(current,body.getString("template_id"));
            if(template==null||template.getLong("version")!=before.getLong("template_version")||!template.getString("text").equals(body.getString("text")))throw new IOException("常用待办已变化，原文及原标识保留；请刷新后确认");
            JSONArray items=current.getJSONObject("days").getJSONObject(body.getString("date")).getJSONArray("items");
            for(int i=0;i<items.length();i++)if(body.getString("template_id").equals(items.getJSONObject(i).optString("template_id")))throw new IOException("该日期已添加此常用待办，未重复提交");return;
        }
        if("make".equals(action)){
            JSONObject todo=findTodo(current,body.getString("date"),sourceId(before.getString("todo_key")));
            cleanTodo(before.getString("todo_key"),body.getLong("version"));
            if(todo==null||todo.getLong("version")!=body.getLong("version")||!todo.getString("text").equals(before.getString("text")))throw new IOException("原待办已变化，未覆盖其他位置的更新");
            if(todo.has("template_id")&&(!todo.getString("template_id").equals(body.getString("template_id"))||todo.getLong("template_version")!=body.getLong("template_version")))throw new IOException("常用关联已变化，请核对后重新操作");
        }
    }
    private String outcome(JSONObject op,JSONObject current)throws Exception{
        String action=op.getString("action");JSONObject body=op.getJSONObject("body"),before=op.getJSONObject("before");
        if("create".equals(action)){JSONObject t=findAnyTemplate(current,body.getString("id"));return t!=null&&!archived(t)&&t.getLong("version")==1&&t.getString("text").equals(body.getString("text"))?"matched":t==null?"unknown":"different";}
        // Neither list includes deleted tombstones or a receipt. Absence is NOT proof of DELETE success.
        if("delete".equals(action)){JSONObject t=findAnyTemplate(current,before.getString("id"));return t==null?"unknown":t.getLong("version")==body.getLong("version")?"unchanged":"different";}
        if("archive".equals(action)||"restore".equals(action)){
            JSONObject t=findAnyTemplate(current,before.getString("id"));if(t==null)return "unknown";
            if(!t.getString("text").equals(before.getString("text")))return "different";
            if(t.getLong("version")==body.getLong("version")+1&&archived(t)=="archive".equals(action))return "matched";
            return t.getLong("version")==body.getLong("version")&&archived(t)==before.getBoolean("archived")?"unchanged":"different";
        }
        if("rename".equals(action)){JSONObject t=findAnyTemplate(current,before.getString("id"));return t!=null&&t.getLong("version")==body.getLong("version")+1&&t.getString("text").equals(body.getString("text"))?"matched":t!=null&&t.getLong("version")==body.getLong("version")?"unchanged":"different";}
        if("preference".equals(action)){JSONObject p=current.getJSONObject("preferences");return p.getString("completed_mode").equals(body.getString("completed_mode"))&&(p.getLong("version")==body.getLong("version")||p.getLong("version")==body.getLong("version")+1)?"matched":p.getLong("version")==body.getLong("version")?"unchanged":"different";}
        if("use".equals(action)){JSONObject t=findTodo(current,body.getString("date"),body.getString("id"));return t==null?"unchanged":t.getString("text").equals(body.getString("text"))&&t.optString("template_id").equals(body.getString("template_id"))?"matched":"different";}
        if("make".equals(action)){JSONObject t=findTodo(current,body.getString("date"),sourceId(before.getString("todo_key")));if(t==null)return "different";
            if(t.optBoolean("template_active")&&body.getString("template_id").equals(t.optString("template_id"))&&t.getString("text").equals(before.getString("text")))return "matched";
            return t.getLong("version")==body.getLong("version")?"unchanged":"different";
        }return "different";
    }
    private void acknowledgement(JSONObject op,JSONObject response)throws Exception{
        String a=op.getString("action");JSONObject b=op.getJSONObject("body");
        if("create".equals(a)||"rename".equals(a)){JSONObject t=template(response);String expected="create".equals(a)?b.getString("id"):op.getJSONObject("before").getString("id");if(!expected.equals(t.getString("id"))||!b.getString("text").equals(t.getString("text"))||("create".equals(a)&&(archived(t)||t.getLong("version")!=1))||("rename".equals(a)&&t.getLong("version")!=b.getLong("version")+1))throw new IOException("模板保存回执无法核实");}
        else if("archive".equals(a)||"restore".equals(a)){
            JSONObject t=template(response),before=op.getJSONObject("before");
            if(!before.getString("id").equals(t.getString("id"))||!before.getString("text").equals(t.getString("text"))||t.getLong("version")!=b.getLong("version")+1||!t.has("archived_at")||archived(t)!="archive".equals(a))
                throw new IOException("归档或恢复回执无法核实，原请求保留");
        }
        else if("delete".equals(a)){if(!op.getJSONObject("before").getString("id").equals(response.optString("id"))||!Boolean.TRUE.equals(response.opt("deleted")))throw new IOException("模板删除回执无法核实");}
        else if("preference".equals(a)){JSONObject p=preference(response);if(!b.getString("completed_mode").equals(p.getString("completed_mode"))||(p.getLong("version")!=b.getLong("version")&&p.getLong("version")!=b.getLong("version")+1))throw new IOException("偏好保存回执无法核实");}
        else if("use".equals(a)){JSONObject t=todo(response);if(!b.getString("id").equals(t.getString("id"))||!b.getString("date").equals(t.getString("date"))||!b.getString("text").equals(t.getString("text"))||!b.getString("template_id").equals(t.optString("template_id")))throw new IOException("加入日期的回执无法核实");}
        else if("make".equals(a)){JSONObject t=todo(response.getJSONObject("todo")),p=template(response.getJSONObject("template"));if(!sourceId(op.getJSONObject("before").getString("todo_key")).equals(t.getString("id"))||!b.getString("template_id").equals(p.getString("id"))||!p.getString("id").equals(t.optString("template_id")))throw new IOException("设为常用的原子回执无法核实");}
    }

    private void refreshVerified(ApiClient api,JSONObject target,String date)throws Exception{
        // No catalog revision is exposed, and core index_hash does not cover templates.
        // Two complete, disjoint collections must repeat unchanged before replacing the cache.
        // This is a bounded stability check, not a cross-request atomic snapshot or deletion receipt.
        JSONObject first=readCatalogPair(api);
        JSONObject prefs=preference(read(api,PREFIX+"/todo-preferences"));
        JSONObject day=dayResponse(read(api,PREFIX+"/todos?date="+date),date);
        JSONObject second=readCatalogPair(api);
        if(!JsonUtil.equal(first,second))throw new IOException("网站常用目录在读取期间发生变化；整份旧副本保留，请稍后手动刷新");
        verify(api,target,false);checkTarget(target,false);interrupted();
        mutate(target,s->{s.put("templates",second.getJSONArray("active")).put("archived_templates",second.getJSONArray("archived"))
                .put("templates_known",true).put("catalog_checked",true).put("catalog_hash",JsonUtil.sha256(second))
                .put("today",second.getString("today")).put("window_start",second.getString("window_start")).put("preferences",prefs)
                .put("fetched_at",System.currentTimeMillis()).put("message","网站在用与归档目录已完整读取并经两轮一致核对；非跨接口原子快照。本机目录未改动。");object(s,"days").put(date,day);});
    }
    private static JSONObject read(ApiClient api,String path)throws Exception{interrupted();return api.object("GET",path,null);}
    private static JSONObject readCatalogPair(ApiClient api)throws Exception{
        JSONObject active=catalog(read(api,PREFIX+"/todo-templates"),false),archived=catalog(read(api,PREFIX+"/todo-templates?archived=1"),true);
        if(!active.getString("today").equals(archived.getString("today"))||!active.getString("window_start").equals(archived.getString("window_start")))
            throw new IOException("网站在用与归档的日期窗口不一致，旧副本保留");
        JSONArray a=active.getJSONArray("items"),b=archived.getJSONArray("items");
        if(a.length()+b.length()>MAX_TEMPLATES)throw new IOException("网站常用目录超过本机完整读取预算，未截断旧副本");
        Set<String> ids=new HashSet<>();for(int i=0;i<a.length();i++)ids.add(a.getJSONObject(i).getString("id"));
        for(int i=0;i<b.length();i++)if(!ids.add(b.getJSONObject(i).getString("id")))throw new IOException("网站在用与归档目录重叠，旧副本保留");
        return new JSONObject().put("active",a).put("archived",b).put("today",active.getString("today")).put("window_start",active.getString("window_start"));
    }
    private void verify(ApiClient api,JSONObject target,boolean writing)throws Exception{
        interrupted();checkTarget(target,writing);long retry=scope(target,false).optLong("retry_at",0);try{retry=Math.max(retry,Long.parseLong(core.uiState("server_retry_until","0")));}catch(NumberFormatException ignored){}
        if(retry>System.currentTimeMillis())throw new IOException("服务端要求稍后重试，原请求保留");
        if(!ApiClient.isPublicBusiness(api.me()))throw new IOException("当前工作台身份未核实，未切换身份或提交");
        WorkbenchScope scope=WorkbenchScope.read(path->read(api,PREFIX+path));
        if(!target.getString("scope_id").equals(scope.id))throw new IOException("工作台范围已改变，缓存和原请求未改绑");checkTarget(target,writing);
    }
    private void checkTarget(JSONObject expected,boolean writing)throws Exception{
        if(!JsonUtil.equal(expected,currentTarget()))throw new IOException("工作台身份已变化，原请求与缓存保留");
        if(writing&&!core.publicUploadAllowed(ApiClient.ORIGIN,expected.getString("scope_id")))throw new IOException("上传未开启或已暂停；本机意图保留，尚未提交");
    }
    private JSONObject currentTarget()throws Exception{
        JSONObject value=target(core.snapshot());
        if(requiredTarget!=null&&!JsonUtil.equal(requiredTarget,value))throw new IOException("工作台来源已变化，原请求和输入未改绑");
        return value;
    }
    private static JSONObject target(JSONObject snapshot)throws Exception{
        JSONObject t=snapshot.optJSONObject("workspace");String scope=snapshot.optString("scope_id"),account=snapshot.optString("account_id");
        if(t==null||!"public".equals(t.optString("mode"))||!ApiClient.ORIGIN.equals(t.optString("origin"))||!scope.matches("[a-f0-9]{64}")||!scope.equals(t.optString("scope_id"))||!account.equals(t.optString("account_id"))||!account.equals(LocalRepository.publicAccountId(ApiClient.ORIGIN,scope)))throw new IOException("请先在首页联网核实当前工作台；原有数据保留");
        return new JSONObject().put("origin",ApiClient.ORIGIN).put("scope_id",scope).put("account_id",account);
    }
    private static String key(JSONObject target){return JsonUtil.sha256(target);}
    private JSONObject scope(JSONObject target,boolean ignored)throws Exception{
        JSONObject state=core.todoFeaturesState(),scopes=state.optJSONObject("scopes"),s=scopes==null?null:scopes.optJSONObject(key(target));
        return s==null?new JSONObject():JsonUtil.copy(s);
    }
    private interface Change{void apply(JSONObject object)throws Exception;}
    private void mutate(JSONObject target,Change change)throws Exception{
        core.mutateTodoFeatures(state->{JSONObject scopes=object(state,"scopes"),s=scopes.optJSONObject(key(target));if(s==null){s=new JSONObject().put("target",JsonUtil.copy(target)).put("operations",new JSONArray()).put("days",new JSONObject());scopes.put(key(target),s);}change.apply(s);});
    }
    private JSONObject operation(String id)throws Exception{
        uuid(id);JSONObject target=currentTarget(),s=scope(target,false);JSONArray ops=s.optJSONArray("operations");
        for(int i=0;ops!=null&&i<ops.length();i++){JSONObject op=ops.getJSONObject(i);if(id.equals(op.optString("id"))){if(!JsonUtil.equal(op.getJSONObject("target"),target)||!wireHash(op).equals(op.optString("wire_hash")))throw new IOException("原请求校验失败，未修改或发送");return JsonUtil.copy(op);}}
        throw new IOException("当前工作台没有该请求，未改绑其他范围");
    }
    private void updateOperation(JSONObject target,String id,Change change)throws Exception{
        mutate(target,s->{JSONArray ops=array(s,"operations");for(int i=0;i<ops.length();i++){JSONObject op=ops.getJSONObject(i);if(id.equals(op.optString("id"))){if(!wireHash(op).equals(op.optString("wire_hash")))throw new IOException("原请求校验失败");change.apply(op);return;}}throw new IOException("原请求不存在");});
    }
    private static String wireHash(JSONObject op)throws Exception{return JsonUtil.sha256(new JSONObject().put("action",op.getString("action")).put("target",op.getJSONObject("target")).put("method",op.getString("method")).put("path",op.getString("path")).put("body",op.getJSONObject("body")).put("before",op.getJSONObject("before")));}
    private void finishPreference(JSONObject target,JSONObject op,JSONObject prefs)throws Exception{
        if(!"preference".equals(op.optString("action"))||prefs==null)return;JSONObject checked=preference(prefs);
        mutate(target,s->{s.put("preferences",checked);if(op.getJSONObject("body").getString("completed_mode").equals(s.optString("local_mode")))s.remove("local_mode");});
    }
    private void recordFailure(JSONObject target,Exception failure)throws Exception{
        long delay=failure instanceof ApiClient.ApiException?((ApiClient.ApiException)failure).retryAfterMillis:0;
        mutate(target,s->{s.put("message",safe(failure));if(delay>0)s.put("retry_at",System.currentTimeMillis()+Math.min(86400000L,delay));});
        if(delay>0)core.setUiState("server_retry_until",Long.toString(System.currentTimeMillis()+Math.min(86400000L,delay)));
    }
    private void cleanTodo(String key,long expected)throws Exception{
        JSONObject snapshot=core.snapshot(),entry=snapshot.getJSONObject("entities").optJSONObject(key);
        if(entry==null||entry.optBoolean("dirty")||entry.optJSONObject("server")==null||entry.getJSONObject("server").getLong("version")!=expected)throw new IOException("该事项仍有本机待处理操作，请先同步并核实后设为常用");
        JSONArray operations=snapshot.getJSONArray("operations");for(int i=0;i<operations.length();i++)if(key.equals(operations.getJSONObject(i).optString("entity_id")))throw new IOException("该事项仍有待同步操作，原内容保留");
    }
    private static JSONObject catalog(JSONObject raw,boolean archived)throws Exception{
        // The current endpoint is unpaginated and has exactly this envelope. Refuse partial/new shapes.
        if(raw.length()!=3||!raw.has("today")||!raw.has("window_start")||!raw.has("items"))throw new IOException("网站常用目录不完整，旧副本保留");
        day(raw.getString("today"));day(raw.getString("window_start"));if(!LocalDate.parse(raw.getString("today")).minusDays(29).toString().equals(raw.getString("window_start")))throw new IOException("常用统计日期窗口无法核实");
        JSONArray rows=raw.getJSONArray("items"),items=new JSONArray();if(rows.length()>MAX_TEMPLATES)throw new IOException("常用待办超过本机完整读取预算，未截断旧副本");Set<String> ids=new HashSet<>();for(int i=0;i<rows.length();i++){JSONObject t=template(rows.getJSONObject(i));if(archived(t)!=archived)throw new IOException("网站常用目录的归档状态不一致");if(!ids.add(t.getString("id")))throw new IOException("常用待办标识重复");items.put(t);}return new JSONObject().put("items",items).put("today",raw.getString("today")).put("window_start",raw.getString("window_start"));
    }
    private static JSONObject template(JSONObject row)throws Exception{
        uuid(row.getString("id"));number(row,"version",1);if(!(row.opt("text") instanceof String))throw new IOException("正文格式无效");text(row.getString("text"));stamp(row.getString("created_at"));stamp(row.getString("updated_at"));
        if(row.has("archived_at")&&!row.isNull("archived_at"))stamp(row.getString("archived_at"));
        if(row.has("deleted_at")&&!row.isNull("deleted_at"))throw new IOException("常用目录包含已删除条目");
        long n=number(row,"completed_days",0);if(n<0||n>30||!(n>=21?"habit":"todo").equals(row.getString("habit_status")))throw new IOException("常用完成统计无法核实");return JsonUtil.copy(row);
    }
    private static JSONObject preference(JSONObject row)throws Exception{
        if(!mode(row.optString("completed_mode")))throw new IOException("显示偏好格式错误");number(row,"version",0);return new JSONObject().put("completed_mode",row.getString("completed_mode")).put("version",row.getLong("version"));
    }
    private static JSONObject dayResponse(JSONObject raw,String expected)throws Exception{
        if(!expected.equals(raw.optString("date")))throw new IOException("待办日期响应不一致");day(raw.getString("today"));preference(new JSONObject().put("completed_mode",raw.getString("completed_mode")).put("version",raw.getLong("preferences_version")));
        JSONArray rows=raw.getJSONArray("items");if(rows.length()>10000)throw new IOException("该日待办超过完整读取预算");Set<String> ids=new HashSet<>();for(int i=0;i<rows.length();i++){JSONObject t=todo(rows.getJSONObject(i));if(!expected.equals(t.getString("date"))||!t.isNull("deleted_at")||!ids.add(t.getString("id")))throw new IOException("日期待办副本无法核实");}return JsonUtil.copy(raw);
    }
    private static JSONObject todo(JSONObject row)throws Exception{
        uuid(row.getString("id"));day(row.getString("date"));if(!(row.opt("text") instanceof String))throw new IOException("正文格式无效");text(row.getString("text"));number(row,"version",1);stamp(row.getString("created_at"));stamp(row.getString("updated_at"));if(!(row.opt("completed") instanceof Boolean)||!row.has("deleted_at"))throw new IOException("待办状态无法核实");
        if(!row.isNull("deleted_at"))stamp(row.getString("deleted_at"));
        if(row.has("template_id")){uuid(row.getString("template_id"));number(row,"template_version",1);if(!(row.opt("template_active") instanceof Boolean))throw new IOException("常用关联状态无法核实");}return JsonUtil.copy(row);
    }
    private static boolean archived(JSONObject row){return row.has("archived_at")&&!row.isNull("archived_at");}
    private static JSONObject findAnyTemplate(JSONObject state,String id)throws Exception{
        JSONObject active=findTemplate(state,id);if(active!=null)return active;
        JSONArray rows=state.optJSONArray("archived_templates");for(int i=0;rows!=null&&i<rows.length();i++){JSONObject t=rows.getJSONObject(i);if(id.equals(t.optString("id")))return t;}return null;
    }
    private static JSONObject findTemplate(JSONObject state,String id)throws Exception{JSONArray rows=state.optJSONArray("templates");for(int i=0;rows!=null&&i<rows.length();i++){JSONObject t=rows.getJSONObject(i);if(id.equals(t.optString("id")))return t;}return null;}
    private static JSONObject findTodo(JSONObject state,String date,String id)throws Exception{JSONObject days=state.optJSONObject("days"),day=days==null?null:days.optJSONObject(date);JSONArray rows=day==null?null:day.optJSONArray("items");for(int i=0;rows!=null&&i<rows.length();i++){JSONObject t=rows.getJSONObject(i);if(id.equals(t.optString("id")))return t;}return null;}
    private static JSONObject object(JSONObject p,String name)throws Exception{JSONObject v=p.optJSONObject(name);if(v==null){v=new JSONObject();p.put(name,v);}return v;}
    private static JSONArray array(JSONObject p,String name)throws Exception{JSONArray v=p.optJSONArray(name);if(v==null){v=new JSONArray();p.put(name,v);}return v;}
    private static boolean mode(String v){return "strike".equals(v)||"hide".equals(v);}
    private static boolean terminal(String v){return "applied".equals(v)||"cancelled".equals(v);}
    private static String sourceId(String key)throws IOException{if(key==null||!key.startsWith("todo:"))throw new IOException("请选择普通日期待办");String id=key.substring(5);uuid(id);return id;}
    private static long number(JSONObject object,String name,long min)throws IOException{Object value=object.opt(name);if(!(value instanceof Number))throw new IOException("整数字段无效");double n=((Number)value).doubleValue();if(!Double.isFinite(n)||n<min||n>=MAX_INTEGER||Math.rint(n)!=n)throw new IOException("整数字段无效");return ((Number)value).longValue();}
    private static void integer(long value,long min)throws IOException{if(value<min||value>=MAX_INTEGER)throw new IOException("版本超出安全范围");}
    private static void uuid(String value)throws IOException{if(value==null||!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw new IOException("标识格式无效");}
    private static void day(String value)throws IOException{try{LocalDate d=LocalDate.parse(value);if(d.getYear()<1||d.getYear()>9999||!d.toString().equals(value))throw new Exception();}catch(Exception bad){throw new IOException("日期格式无效");}}
    private static void stamp(String value)throws IOException{try{Instant.parse(value);}catch(Exception invalid){throw new IOException("时间字段无效");}}
    private static String today(){return LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();}
    private static String text(String value)throws IOException{if(value==null||value.length()>500||value.indexOf(0)>=0)throw new IOException("请输入1–500个字符");for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(i+1>=value.length()||!Character.isLowSurrogate(value.charAt(++i)))throw new IOException("文字格式无效");}else if(Character.isLowSurrogate(c))throw new IOException("文字格式无效");}String trimmed=value.replaceAll("^[\\x09-\\x0D\\x20\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+|[\\x09-\\x0D\\x20\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+$","");if(trimmed.isEmpty())throw new IOException("请输入1–500个字符");return trimmed;}
    private static void interrupted()throws java.io.InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("操作已取消；原请求保留");}
    public static String safe(Exception failure){String value=failure.getMessage();return value==null||value.isEmpty()?"读取或提交未完成，原内容保留":value.substring(0,Math.min(220,value.length()));}
}
