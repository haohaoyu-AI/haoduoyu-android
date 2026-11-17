package xyz.haoduoyu.personal.memos;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import xyz.haoduoyu.personal.offline.DraftWriteExecutor;
import xyz.haoduoyu.personal.offline.LocalRepository;

/** UI-independent local memo sessions. Accepted writes survive Activity destruction and keep FIFO order. */
public final class NativeMemoEditor {
    public interface Listener { void changed(Session session); void failed(String message); }
    public static final class Session {
        public final String key,slot;
        public String title,body,baseline,error="",predecessorBaseline="";
        public long revision;
        public boolean dirty,saving,composing,durable=true,recovered;
        Session(String key,String slot){this.key=key;this.slot=slot;}
    }
    private final LocalRepository repository;
    private final DraftWriteExecutor writes;
    private final Executor callbacks;
    private final MemoDraftJournal journal;
    private final Listener listener;
    private final String account,scope,identity;
    private final Map<String,String> durable=new ConcurrentHashMap<>(), latestRaw=new ConcurrentHashMap<>();
    private final Map<String,Session> sessions=new ConcurrentHashMap<>();
    private boolean creating;

    public NativeMemoEditor(LocalRepository repository,ExecutorService local,Executor callbacks,File recovery,Listener listener){
        this.repository=repository;this.callbacks=callbacks;this.listener=listener;journal=new MemoDraftJournal(recovery);
        JSONObject state=repository.snapshot();account=state.optString("account_id");scope=state.optString("scope_id");identity=MemoDraftJournal.hash(account+"\n"+scope);
        writes=new DraftWriteExecutor(local,(slot,raw)->{
            journal.write(slot,raw);durable.put(slot,raw);repository.retainNativeMemoDraft(slot,raw,account,scope);callbacks.execute(()->{Session session=sessions.get(slot);if(session!=null&&raw.equals(latestRaw.get(slot))){session.durable=true;listener.changed(session);}});
        },callbacks);
    }
    public String slot(String key){return "native-memo:v1:"+identity+":"+key;}
    private boolean sameIdentity(){JSONObject state=repository.snapshot();return account.equals(state.optString("account_id"))&&scope.equals(state.optString("scope_id"));}
    private void requireIdentity(){if(!sameIdentity())throw new IllegalStateException("工作台身份或范围已变化，原草稿保留，未改写其他账号记录");}
    public List<JSONObject> rows(boolean trash){JSONObject entities=repository.snapshot().optJSONObject("entities");List<JSONObject> list=new ArrayList<>();if(entities==null)return list;
        java.util.Iterator<String> keys=entities.keys();while(keys.hasNext()){JSONObject entry=entities.optJSONObject(keys.next());JSONObject row=entry==null?null:entry.optJSONObject("local");if(row==null||!"memo_note".equals(row.optString("source")))continue;
            JSONObject parent=entities.optJSONObject("memo-group:"+row.optString("group_id"));JSONObject group=parent==null?null:parent.optJSONObject("local");
            boolean deleted=deleted(row)||group!=null&&deleted(group);if(deleted==trash)list.add(row);}
        list.sort(Comparator.comparingLong((JSONObject row)->row.optLong("position")).thenComparing(row->row.optString("source_id")));return list;
    }
    public List<JSONObject> retainedDrafts(){List<JSONObject> retained=new ArrayList<>();for(JSONObject row:rows(false)){String key=row.optString("entity_id"),slot=slot(key);Session session=sessions.get(slot);if(repository.containsDraft(slot)||journal.exists(slot)||session!=null&&session.dirty){JSONObject item=new JSONObject();try{item.put("key",key).put("title",session==null?row.optString("title","未命名笔记"):session.title);retained.add(item);}catch(Exception ignored){}}}return retained;}
    public static boolean deleted(JSONObject row){return row!=null&&(!row.isNull("deleted_at")&&!row.optString("deleted_at").isEmpty()||row.optBoolean("deleted"));}
    public void open(String key,Consumer<Session> ready){writes.execute(()->{try{Session session=load(key);try{repository.setNativeMemoLocation(key,"editor",account,scope);}catch(Exception navigationFailure){session.error="恢复草稿可以查看；界面位置暂未落盘。"+message(navigationFailure);}callbacks.execute(()->ready.accept(session));}catch(Exception failure){callbacks.execute(()->listener.failed(message(failure)));}});}
    private Session load(String key)throws Exception {
        requireIdentity();JSONObject entry=repository.snapshot().getJSONObject("entities").optJSONObject(key);JSONObject row=entry==null?null:entry.optJSONObject("local");
        if(row==null||!"memo_note".equals(row.optString("source"))||deleted(row))throw new IllegalStateException("这篇笔记已不存在或移入回收站，原草稿保留");
        Session session=new Session(key,slot(key));session.title=row.optString("title");session.body=row.optString("body");session.baseline=LocalRepository.nativeMemoBaseline(row);
        String core=repository.draft(session.slot),file=journal.read(session.slot),raw=core;
        if(!file.isEmpty()&&(core.isEmpty()||new JSONObject(file).optLong("sequence")>=new JSONObject(core).optLong("sequence")))raw=file;
        if(!raw.isEmpty()){
            JSONObject recovered=new JSONObject(raw);if(!key.equals(recovered.optString("key"))||!account.equals(recovered.optString("account"))||!scope.equals(recovered.optString("scope")))throw new IllegalStateException("恢复副本身份不一致，未应用，原内容保留");
            String title=recovered.getString("title"),body=recovered.getString("body");
            if(!title.equals(session.title)||!body.equals(session.body)){
                session.title=title;session.body=body;session.baseline=recovered.getString("baseline");session.revision=recovered.optLong("revision");session.dirty=true;session.recovered=true;session.error="已找回本机保留的草稿。";durable.put(session.slot,raw);
                if(LocalRepository.nativeMemoBaseline(row).equals(recovered.optString("predecessor_baseline")))session.baseline=LocalRepository.nativeMemoBaseline(row);
                if(!session.baseline.equals(LocalRepository.nativeMemoBaseline(row)))session.error="笔记内容已在其他位置改变，恢复草稿已保留，未自动覆盖。";
            }
        }
        sessions.put(session.slot,session);return session;
    }
    public void create(Consumer<Session> ready){if(creating)return;creating=true;String token=UUID.randomUUID().toString();writes.execute(()->{try{
        requireIdentity();String key=repository.createNativeMemo(repository.uiState("memo_group",""),token,account,scope);Session session=load(key);callbacks.execute(()->{creating=false;ready.accept(session);});
    }catch(Exception failure){callbacks.execute(()->{creating=false;listener.failed(message(failure));});}});}
    public boolean isCreating(){return creating;}
    public void update(Session session,String title,String body,boolean composing){
        session.composing=composing;if(title.equals(session.title)&&body.equals(session.body))return;
        session.title=title;session.body=body;session.revision++;session.dirty=true;session.error="";session.recovered=false;persist(session);listener.changed(session);
    }
    private String encode(Session session)throws Exception {return safeJson(new JSONObject().put("key",session.key).put("account",account).put("scope",scope).put("title",session.title).put("body",session.body).put("baseline",session.baseline).put("revision",session.revision).put("predecessor_baseline",session.predecessorBaseline).put("sequence",System.currentTimeMillis()).toString());}
    private static String safeJson(String raw){StringBuilder safe=new StringBuilder(raw.length());for(int index=0;index<raw.length();index++){char ch=raw.charAt(index);if(Character.isHighSurrogate(ch)&&index+1<raw.length()&&Character.isLowSurrogate(raw.charAt(index+1))){safe.append(ch).append(raw.charAt(++index));}else if(Character.isSurrogate(ch))safe.append(String.format(java.util.Locale.ROOT,"\\u%04x",(int)ch));else safe.append(ch);}return safe.toString();}
    private void persist(Session session){try{String raw=encode(session);session.durable=false;long revision=session.revision;latestRaw.put(session.slot,raw);
        writes.queueDraft(session.slot,raw,()->{if(session.revision==revision){session.durable=raw.equals(durable.get(session.slot));session.error=session.durable?"核心存储暂时无法写入，恢复副本已保留；尚未保存到笔记。":"输入草稿尚未成功落盘，请保持页面并复制保留。";listener.changed(session);}});
    }catch(Exception failure){session.error=message(failure);listener.changed(session);}}
    /** Save only a frozen copy. The callback never substitutes it for newer widget text. */
    public void save(Session session,Runnable success){
        if(session.composing){session.error="输入法仍在组词，草稿已保留，完成输入后再保存。";listener.changed(session);return;}
        if(session.saving)return;if(!session.dirty){if(success!=null)success.run();return;}
        final String raw,title=session.title,body=session.body,baseline=session.baseline;final long revision=session.revision;
        try{raw=encode(session);}catch(Exception failure){listener.failed(message(failure));return;}
        session.saving=true;
        try{session.predecessorBaseline=LocalRepository.nativeMemoSavedBaseline(repository.snapshot().getJSONObject("entities").getJSONObject(session.key).getJSONObject("local"),title,body);
        }catch(Exception ignored){session.predecessorBaseline="";}

        // Re-persist this exact snapshot before the ordered transaction, even after a previous disk failure.
        writes.queueDraft(session.slot,raw,()->{});
        writes.execute(()->{try{
            requireIdentity();if(!raw.equals(durable.get(session.slot))&&!raw.equals(repository.draft(session.slot)))throw new IllegalStateException("输入草稿尚未成功落盘，未提交保存，请先复制保留");
            JSONObject saved=repository.saveNativeMemoDraft(session.key,baseline,session.slot,raw,title,body,account,scope);
            String cleanup="";try{journal.clearIfMatches(session.slot,raw);}catch(Exception failure){cleanup=message(failure);}final String warning=cleanup;
            callbacks.execute(()->{session.saving=false;session.baseline=LocalRepository.nativeMemoBaseline(saved);session.dirty=session.revision!=revision;session.durable=true;session.error=warning;session.recovered=false;session.predecessorBaseline="";if(session.dirty)persist(session);listener.changed(session);if(success!=null)success.run();});
        }catch(Exception failure){callbacks.execute(()->{session.saving=false;session.durable=raw.equals(durable.get(session.slot))||raw.equals(repository.draft(session.slot));session.error=message(failure);listener.changed(session);});}});
    }
    /** Navigation requires a recoverable disk copy, not a false saved claim or a Binder-sized text bundle. */
    public void checkpoint(Session session,Runnable success){
        if(session==null){success.run();return;}if(session.composing){session.error="输入法仍在组词，请完成输入后返回；当前文字保留。";listener.changed(session);return;}
        if(!session.dirty){success.run();return;}persist(session);long revision=session.revision;
        writes.execute(()->callbacks.execute(()->{if(session.revision!=revision){session.error="仍有新输入，请稍后返回，文字已保留。";listener.changed(session);return;}
            if(session.durable)success.run();else{session.error="输入尚未成功落盘，请保持页面并复制保留。";listener.changed(session);}}));
    }
    public void rememberList(){writes.execute(()->{try{requireIdentity();repository.setNativeMemoLocation("","notes",account,scope);}catch(Exception failure){callbacks.execute(()->listener.failed(message(failure)));}});}
    public void remove(String key,Runnable success){writes.execute(()->{try{
        requireIdentity();JSONObject state=repository.snapshot();JSONObject entry=state.getJSONObject("entities").getJSONObject(key);
        for(int i=0;i<state.getJSONArray("operations").length();i++){JSONObject operation=state.getJSONArray("operations").getJSONObject(i);if(key.equals(operation.optString("entity_id"))&&("frozen".equals(operation.optString("status"))||!entry.isNull("server")))throw new IllegalStateException("保存或删除请求尚待核对，本机正文已保留，未重复提交删除。");}
        Session session=load(key);if(session.dirty){String raw=encode(session);journal.write(session.slot,raw);repository.retainNativeMemoDraft(session.slot,raw,account,scope);repository.saveNativeMemoDraft(key,session.baseline,session.slot,raw,session.title,session.body,account,scope);journal.clearIfMatches(session.slot,raw);}
        repository.remove(key);callbacks.execute(success);
    }catch(Exception failure){callbacks.execute(()->listener.failed(message(failure)));}});}
    public void restore(String key,Runnable success){writes.execute(()->{try{
        requireIdentity();JSONObject row=repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");String groupKey="memo-group:"+row.getString("group_id");JSONObject group=repository.snapshot().getJSONObject("entities").optJSONObject(groupKey);
        if(group!=null&&deleted(group.optJSONObject("local")))repository.restore(groupKey);repository.restore(key);callbacks.execute(success);
    }catch(Exception failure){callbacks.execute(()->listener.failed(message(failure)));}});}
    public static String message(Exception failure){String value=failure.getMessage();return value==null||value.isEmpty()?"本机操作未完成，原文与草稿保留。":value;}
}
