package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Native, read-only review workspace. Its last complete account bundle works without a network. */
public final class ReviewActivity extends NativeReadActivity {
    private static final String[] METRICS = {"reads","impressions","fan_impressions","fan_reads","ctr","avg_read_seconds","completion_rate"};
    private static final String[] METRIC_NAMES = {"阅读","展现","粉丝展现","粉丝阅读","CTR","平均阅读时长","完成率"};
    private static final String[] EXTRA_KEYS = {"benchmarkAccounts","benchmarkArticles","notes","accountHealth","reports"};
    private static final String[] EXTRA_NAMES = {"对标账号","对标文章","观察笔记","账号健康","复盘报告"};
    private String account = "V字", tab = "overview", range = "24h", articleRange = "30d", query = "", verdict = "", from = "", to = "", bookId = "";
    private boolean[] selectedMetrics = {true,false,false,false,false,false,false};
    private JSONObject data;
    private Button accountButton;
    private LinearLayout filters;
    private ListView list;
    private Rows adapter;
    private final List<Entry> entries = new ArrayList<>();
    private final List<AlertDialog> dialogs = new ArrayList<>();
    private int articlePage;
    private static final int PAGE_SIZE = 40;
    private String now() { return Instant.now().toString(); }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            account = saved.getString("review.account", "V字"); tab = saved.getString("review.tab", "overview");
            range = saved.getString("review.range", "24h"); articleRange = saved.getString("review.articleRange", "30d");
            query = saved.getString("review.query", ""); verdict = saved.getString("review.verdict", "");
            from = saved.getString("review.from", ""); to = saved.getString("review.to", ""); bookId = saved.getString("review.book", "");
            boolean[] restored = saved.getBooleanArray("review.metrics"); if (restored != null && restored.length == 7) selectedMetrics = restored;
            articlePage = saved.getInt("review.page", 0);
        }
        createPage("内容复盘");
        accountButton = control("账号 · " + account, this::chooseAccount); content.addView(accountButton);
        LinearLayout tabs = horizontal();
        addControl(tabs,"总览", () -> selectTab("overview")); addControl(tabs,"文章库", () -> selectTab("articles"));
        addControl(tabs,"手册", () -> selectTab("playbook")); addControl(tabs,"资料", this::extras);
        content.addView(tabs);
        filters = vertical(); content.addView(filters);
        list = new ListView(this); list.setDividerHeight(dp(1)); list.setBackgroundColor(Color.WHITE);
        adapter = new Rows(); list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> { Entry entry = entries.get(position); if (entry.action != null) entry.action.run(); });
        content.addView(list, new LinearLayout.LayoutParams(-1,0,1));
        render(); reload();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("review.account",account); out.putString("review.tab",tab); out.putString("review.range",range);
        out.putString("review.articleRange",articleRange); out.putString("review.query",query); out.putString("review.verdict",verdict);
        out.putString("review.from",from); out.putString("review.to",to); out.putString("review.book",bookId);
        out.putBooleanArray("review.metrics",selectedMetrics); out.putInt("review.page",articlePage);
    }
    @Override protected void reload() {
        final String requested = account;
        request("review:v2:" + requested, true, api -> ReviewReader.read(api,requested), (result,cached,fetchedAt) -> {
            if (!requested.equals(account)) return;
            data = result.payload; render();
        });
    }
    @Override protected void onReadAccessChanged() {
        for (AlertDialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();
        dialogs.clear(); data = null; bookId = ""; render();
    }
    @Override protected void onDestroy() {
        for (AlertDialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();
        dialogs.clear(); super.onDestroy();
    }
    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this) {
            @Override public AlertDialog create() { AlertDialog result=super.create(); track(result); return result; }
            @Override public AlertDialog show() { AlertDialog result=super.show(); track(result); return result; }
        };
    }
    private void track(AlertDialog dialog) { if(!dialogs.contains(dialog))dialogs.add(dialog);dialog.setOnDismissListener(ignored->dialogs.remove(dialog)); }
    private void chooseAccount() {
        EditText input = new EditText(this); input.setSingleLine(true); input.setText(account); input.setSelectAllOnFocus(true);
        AlertDialog dialog = dialog().setTitle("切换复盘账号").setMessage("输入工作台中的账号名称（最多 120 UTF8 字节）")
                .setView(input).setNegativeButton("取消",null).setPositiveButton("读取",null).create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(v -> {
            try {
                String next = ReviewReader.account(input.getText().toString());
                if (!next.equals(account)) { account = next; data = null; bookId = ""; articlePage = 0; accountButton.setText("账号 · " + account); render(); reload(); }
                dialog.dismiss();
            } catch (IllegalArgumentException bad) { input.setError(bad.getMessage()); }
        })); dialog.show();
    }
    private void selectTab(String selected) { tab = selected; articlePage = 0; render(); }
    private void extras() {
        dialog().setTitle("复盘资料").setItems(EXTRA_NAMES,(d,i) -> selectTab(EXTRA_KEYS[i])).setNegativeButton("取消",null).show();
    }
    private void render() {
        if (filters == null) return;
        filters.removeAllViews(); entries.clear();
        try {
            if (data == null) { row("等待完整副本","首次读取需要登录和联网；读取成功后可离线查看本账号的全部复盘资料。",null); }
            else if ("overview".equals(tab)) overview();
            else if ("articles".equals(tab)) articles();
            else if ("playbook".equals(tab)) playbook();
            else extraList();
        } catch (Exception invalid) { row("资料无法呈现", "请刷新完整复盘副本。" + invalid.getMessage(), null); }
        adapter.notifyDataSetChanged();
    }
    private void overview() throws JSONException {
        Button chooser = control("统计时间 · " + rangeName(range), () -> dialog().setTitle("统计时间")
                .setItems(new String[]{"近 24 小时","本周","上周"},(d,i) -> { range = new String[]{"24h","this","last"}[i]; render(); }).show()); filters.addView(chooser);
        JSONObject m = ReviewMetrics.overview(data,account,range,now());
        row(rangeName(range) + " · " + account,"以当前网页算法计算；周范围按上海时间。有效观察样本 " + m.optInt("observedCount") + " / " + m.optInt("count") + " 篇。",null);
        row("发布量", number(m.opt("count"),false) + " 篇",null);
        row("爆 / 中 / 扑", number(m.opt("hits"),false) + " / " + number(m.opt("middle"),false) + " / " + number(m.opt("flops"),false),null);
        String noSample = !"last".equals(range) && m.optInt("observedCount") == 0 ? "暂无 · 样本未满 24h" : null;
        row("阅读中位数", noSample != null ? noSample : number(m.opt("readsMedian"),false),null);
        row("CTR 中位数", noSample != null ? noSample : number(m.opt("ctrMedian"),true),null);
        row("平均阅读时长", noSample != null ? noSample : duration(m.opt("avgReadSeconds")),null);
        row("平均阅读完成率", noSample != null ? noSample : number(m.opt("completion"),true),null);
        JSONObject samples = m.optJSONObject("samples");
        if (samples != null) for (String key : new String[]{"judged","readsMedian","ctrMedian","avgReadSeconds","completion"}) {
            JSONObject sample = samples.optJSONObject(key); if (sample == null) continue;
            row(label(key) + " · 样本覆盖", sample.optInt("count") + " 篇 · 观察龄 " + number(sample.opt("minHours"),false) + "—" + number(sample.opt("maxHours"),false) + " 小时",null);
        }
        List<JSONObject> reports = objects(array("reports")); reports.sort(Comparator.comparing((JSONObject r) -> str(r,"period_end")).reversed().thenComparing(r -> str(r,"id"),Comparator.reverseOrder()));
        if (!reports.isEmpty()) { JSONObject report = reports.get(0); row("最近复盘 · " + reportName(report), preview(str(report,"summary_md"),220), () -> showReport(report)); }
        row("查看文章库","筛选、搜索、快照指标、判断依据与应用规则",() -> selectTab("articles"));
        row("查看创作手册","当前有效手册、历史版本与规则证据",() -> selectTab("playbook"));
        row("查看复盘资料","对标账号、对标文章、观察笔记、账号健康、报告",this::extras);
    }
    private void articles() throws JSONException {
        search();
        LinearLayout options = horizontal();
        addControl(options, articleRangeName(), () -> dialog().setTitle("发表时间").setItems(new String[]{"近 7 天","近 30 天","全部时间"},(d,i) -> { articleRange = new String[]{"7d","30d","all"}[i]; articlePage=0; render(); }).show());
        addControl(options, verdict.isEmpty() ? "全部判断" : verdict, () -> dialog().setTitle("表现判断").setItems(new String[]{"全部判断","爆","中","扑","待观察"},(d,i) -> { verdict = new String[]{"","爆","中","扑","pending"}[i]; articlePage=0; render(); }).show());
        addControl(options,"日期",this::dateFilters); addControl(options,"指标",this::metricPicker); filters.addView(options);
        if (!from.isEmpty() || !to.isEmpty()) filters.addView(note("自定义日期 · " + (from.isEmpty()?"不限":from) + " 至 " + (to.isEmpty()?"不限":to)));
        List<JSONObject> selected = new ArrayList<>(); String today = ReviewMetrics.day(now());
        String start = "all".equals(articleRange) ? "" : LocalDate.parse(today).minusDays("7d".equals(articleRange)?6:29).toString();
        for (JSONObject r : objects(ReviewMetrics.enrichArticles(data,account))) {
            String day = ReviewMetrics.day(str(r,"published_at")); String v = str(r,"verdict");
            if (!start.isEmpty() && (day.isEmpty() || day.compareTo(start)<0 || day.compareTo(today)>0)) continue;
            if (!from.isEmpty() && (day.isEmpty() || day.compareTo(from)<0) || !to.isEmpty() && (day.isEmpty() || day.compareTo(to)>0)) continue;
            if (!verdict.isEmpty() && !("pending".equals(verdict) ? v.isEmpty() : verdict.equals(v))) continue;
            if (!matches(r,query,"title","topic_category","title_pattern","platform")) continue;
            selected.add(r);
        }
        selected.sort(Comparator.comparing((JSONObject r) -> str(r,"published_at")).reversed().thenComparing(r -> str(r,"created_at"),Comparator.reverseOrder()).thenComparing(r -> str(r,"id"),Comparator.reverseOrder()));
        int pages = Math.max(1,(selected.size()+PAGE_SIZE-1)/PAGE_SIZE); articlePage = Math.min(articlePage,pages-1);
        row("文章库 · " + selected.size() + " 篇","第 " + (articlePage+1) + " / " + pages + " 页 · 每页 " + PAGE_SIZE + " 篇",null);
        for (int i=articlePage*PAGE_SIZE; i<Math.min(selected.size(),(articlePage+1)*PAGE_SIZE);i++) {
            JSONObject r = selected.get(i), observation = ReviewMetrics.observation(r,array("snapshots"),now());
            StringBuilder detail = new StringBuilder(ReviewMetrics.dateTime(str(r,"published_at")));
            detail.append("\n").append("longtail".equals(str(observation,"kind"))?"长尾":str(r,"verdict").isEmpty()?"待观察":str(r,"verdict"));
            for (int n=0;n<METRICS.length;n++) if (selectedMetrics[n]) detail.append(" · ").append(METRIC_NAMES[n]).append(" ").append(ReviewMetrics.formatListMetric(observation,METRICS[n]));
            if (!observation.isNull("hours")) detail.append("\n观察龄 ").append(number(observation.opt("hours"),false)).append(" 小时");
            row(nonempty(str(r,"title"),"未命名文章"),detail.toString(),() -> showArticle(r));
        }
        if (selected.isEmpty()) row("没有符合筛选的文章","可调整时间、判断或搜索词。",null);
        LinearLayout pagination = horizontal();
        Button prev = control("上一页",() -> { articlePage--; render(); list.setSelection(0); }); prev.setEnabled(articlePage>0); pagination.addView(prev,new LinearLayout.LayoutParams(0,-2,1));
        Button next = control("下一页",() -> { articlePage++; render(); list.setSelection(0); }); next.setEnabled(articlePage+1<pages); pagination.addView(next,new LinearLayout.LayoutParams(0,-2,1)); filters.addView(pagination);
    }
    private void search() {
        EditText search = new EditText(this); search.setSingleLine(true); search.setHint("搜索标题、主题、平台"); search.setText(query);
        LinearLayout line=horizontal();line.addView(search,new LinearLayout.LayoutParams(0,-2,1));
        line.addView(control("搜索",()->{query=search.getText().toString();articlePage=0;render();}));filters.addView(line);
        search.setOnEditorActionListener((v,action,event)->{query=search.getText().toString();articlePage=0;render();return true;});
    }
    private void dateFilters() {
        LinearLayout box=vertical(); EditText start=new EditText(this), end=new EditText(this);
        start.setSingleLine(true);end.setSingleLine(true);start.setHint("开始日期 YYYY-MM-DD，可留空");end.setHint("结束日期 YYYY-MM-DD，可留空");start.setText(from);end.setText(to);box.addView(start);box.addView(end);
        AlertDialog dialog=dialog().setTitle("自定义发表日期").setView(box).setNegativeButton("取消",null).setNeutralButton("清除",(d,w)->{from="";to="";articlePage=0;render();}).setPositiveButton("应用",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{try {String a=start.getText().toString().trim(),b=end.getText().toString().trim(); if(!a.isEmpty()) LocalDate.parse(a);if(!b.isEmpty())LocalDate.parse(b);if(!a.isEmpty()&&!b.isEmpty()&&a.compareTo(b)>0)throw new IllegalArgumentException();from=a;to=b;articleRange="all";articlePage=0;dialog.dismiss();render();}catch(Exception bad){start.setError("请按 YYYY-MM-DD 输入有效日期，开始不能晚于结束");}}));dialog.show();
    }
    private void metricPicker() {
        boolean[] next=selectedMetrics.clone();dialog().setTitle("显示指标").setMultiChoiceItems(METRIC_NAMES,next,(d,i,b)->next[i]=b).setNegativeButton("取消",null).setPositiveButton("应用",(d,w)->{selectedMetrics=next;render();}).show();
    }
    private void playbook() throws JSONException {
        List<JSONObject> books=objects(array("playbooks")); books.sort(Comparator.comparingDouble((JSONObject b)->b.optDouble("version",0)).reversed().thenComparing(b->str(b,"published_on"),Comparator.reverseOrder()));
        JSONObject selected=null; for(JSONObject book:books)if(bookId.equals(str(book,"id")))selected=book;
        if(selected==null)for(JSONObject book:books)if("active".equals(str(book,"status"))){selected=book;break;}
        if(selected==null){row("暂无生效手册","历史草稿或归档版本可从版本列表查看。",null);} else {row("创作手册 v"+number(selected.opt("version"),false),bookStatus(str(selected,"status"))+" · 生效日 "+nonempty(str(selected,"published_on"),"暂无"),null);row("手册内容",markdown(str(selected,"content_md")),null); JSONArray rules=selected.optJSONArray("rules"); if(rules!=null)for(JSONObject rule:objects(rules))row(nonempty(str(rule,"text"),"未提供规则文字"),ruleSummary(rule),()->showRule(rule));row("版本变更",markdown(str(selected,"changelog_md")),null);}
        if(!books.isEmpty()) {
            filters.addView(control("版本列表 · "+books.size()+" 版",()->{String[] names=new String[books.size()];for(int i=0;i<books.size();i++){JSONObject b=books.get(i);names[i]="v"+number(b.opt("version"),false)+" · "+bookStatus(str(b,"status"))+" · "+str(b,"published_on");}dialog().setTitle("手册版本").setItems(names,(d,i)->{bookId=str(books.get(i),"id");render();}).show();}));
            if(books.size()>1)filters.addView(control("比较两个版本",()->chooseComparison(books)));
        }
    }
    private void chooseComparison(List<JSONObject> books){String[] names=new String[books.size()];for(int i=0;i<books.size();i++)names[i]="v"+number(books.get(i).opt("version"),false)+" · "+bookStatus(str(books.get(i),"status"));dialog().setTitle("选择基准版本").setItems(names,(d,a)->dialog().setTitle("选择比较版本").setItems(names,(e,b)->{LinearLayout body=vertical();JSONObject left=books.get(a),right=books.get(b);body.addView(heading(names[a]+" → "+names[b]));body.addView(note("手册正文"));body.addView(note(markdown(str(left,"content_md"))));body.addView(note("↓"));body.addView(note(markdown(str(right,"content_md"))));body.addView(heading("规则变化"));Map<String,JSONObject> l=ruleMap(left.optJSONArray("rules")),r=ruleMap(right.optJSONArray("rules"));for(String id:l.keySet())if(!r.containsKey(id))body.addView(note("移除 · "+id+"\n"+str(l.get(id),"text")));for(String id:r.keySet()){JSONObject old=l.get(id),next=r.get(id);if(old==null)body.addView(note("新增 · "+id+"\n"+str(next,"text")));else if(!old.toString().equals(next.toString())){body.addView(note("修改 · "+id));human(body,old,0);body.addView(note("↓"));human(body,next,0);}}body.addView(heading("目标版本变更说明"));body.addView(note(markdown(str(right,"changelog_md"))));showBody("版本比较",body);}).show()).show();}
    private static Map<String,JSONObject> ruleMap(JSONArray rows){Map<String,JSONObject> result=new LinkedHashMap<>();for(JSONObject rule:objects(rows))result.put(str(rule,"rule_id"),rule);return result;}
    private void extraList() {
        int index=Arrays.asList(EXTRA_KEYS).indexOf(tab); if(index<0){row("未知资料","请选择资料入口。",this::extras);return;} search();
        List<JSONObject> rows=objects(array(tab)); rows.removeIf(r->!matches(r,query,"title","name","body_md","topic_focus","platform","judgement","summary_md","period_type"));
        row(EXTRA_NAMES[index]+" · "+rows.size()+" 条","完整副本 · 点击查看详情",null);
        for(JSONObject r:rows){String title="reports".equals(tab)?reportName(r):nonempty(str(r,"title"),nonempty(str(r,"name"),"accountHealth".equals(tab)?nonempty(str(r,"observed_on"),"账号健康")+" · "+nonempty(str(r,"judgement"),"暂无判断"):"观察笔记"));String summary="reports".equals(tab)?str(r,"summary_md"):"notes".equals(tab)?str(r,"note_date")+" · "+noteKind(str(r,"kind"))+"\n"+str(r,"body_md"):"benchmarkAccounts".equals(tab)?str(r,"platform")+" · 粉丝 "+number(r.opt("fans"),false)+"\n"+str(r,"topic_focus"):"benchmarkArticles".equals(tab)?"阅读 "+number(r.opt("reads"),false)+" · "+str(r,"collected_on"):"日展现 "+number(r.opt("impressions_per_day"),false)+" · 日阅读 "+number(r.opt("reads_per_day"),false)+" · CTR "+number(r.opt("ctr"),true);row(title,preview(summary,180),()->showExtra(r));}
        if(rows.isEmpty())row("暂无资料","当前账号和搜索条件下没有记录。",null);
    }
    private void showExtra(JSONObject r){if("reports".equals(tab)){showReport(r);return;}LinearLayout body=vertical();human(body,r,0);if("benchmarkAccounts".equals(tab)){body.addView(heading("该账号的对标文章"));for(JSONObject a:objects(array("benchmarkArticles")))if(str(r,"id").equals(str(a,"benchmark_account_id")))body.addView(control(nonempty(str(a,"title"),"对标文章"),()->showGeneric("对标文章",a)));}if("notes".equals(tab))relatedArticles(body,r.optJSONArray("related_article_ids"));if("benchmarkArticles".equals(tab))relatedArticles(body,r.optJSONArray("used_by_article_ids"));showBody("资料详情",body);}
    private void showArticle(JSONObject row){LinearLayout body=vertical();body.addView(heading(nonempty(str(row,"title"),"未命名文章")));body.addView(note(ReviewMetrics.dateTime(str(row,"published_at"))+" · 上海时间\n"+nonempty(str(row,"verdict"),"待观察")));link(body,str(row,"url"),"查看原文");
        body.addView(heading("24h 判断与依据"));body.addView(note("判断："+nonempty(str(row,"verdict"),"暂无")+"\n可靠样本："+(row.optBoolean("verdict_reliable",false)?"是":"否")));JSONObject basis=row.optJSONObject("verdict_basis");if(basis!=null)human(body,basis,0);JSONObject sample=row.optJSONObject("sample24h");if(sample!=null){body.addView(heading("24h 样本"));snapshot(body,sample);}else body.addView(note("暂无有效 24h 样本；缺失指标保持暂无。"));
        body.addView(heading("全部快照"));List<JSONObject> snaps=new ArrayList<>();for(JSONObject s:objects(array("snapshots")))if(str(row,"id").equals(str(s,"article_id")))snaps.add(s);snaps.sort(Comparator.comparing((JSONObject s)->str(s,"snapshot_date")).reversed().thenComparing(s->str(s,"id"),Comparator.reverseOrder()));if(snaps.isEmpty())body.addView(note("暂无快照"));for(JSONObject s:snaps)body.addView(control(str(s,"snapshot_date")+" · "+number(s.opt("age_hours"),false)+"h · 阅读 "+number(s.opt("reads"),false),()->{LinearLayout details=vertical();snapshot(details,s);showBody("指标快照",details);}));
        body.addView(heading("应用规则"));JSONArray ids=parseArray(row.opt("applied_rule_ids")),rules=row.optJSONArray("applied_rules");if(ids==null)body.addView(note("未记录命中规则"));else if(ids.length()==0)body.addView(note("已记录：未命中规则"));else{Map<String,JSONObject> known=ruleMap(rules);for(int i=0;i<ids.length();i++){String id=String.valueOf(ids.opt(i));JSONObject rule=known.get(id);body.addView(control(id+" · "+(rule==null?"未找到对应规则":str(rule,"text")),()->{if(rule!=null)showRule(rule);}));}}
        body.addView(heading("复盘报告"));boolean found=false;for(JSONObject report:objects(array("reports"))){JSONObject verdicts=report.optJSONObject("verdicts");String day=ReviewMetrics.day(str(row,"published_at"));if(verdicts!=null&&verdicts.has(str(row,"id"))||!day.isEmpty()&&day.compareTo(str(report,"period_start"))>=0&&day.compareTo(str(report,"period_end"))<=0){found=true;body.addView(control(reportName(report),()->showReport(report)));}}if(!found)body.addView(note("暂无关联报告"));
        body.addView(heading("文章资料与参考"));for(String key:new String[]{"platform","topic_category","title_pattern","sample_title","sample_url","source_chat","playbook_version_used","image_count"})field(body,key,row.opt(key));String ref=str(row,"reference_article_id");for(JSONObject a:objects(array("benchmarkArticles")))if(ref.equals(str(a,"id")))body.addView(control("对标文章 · "+str(a,"title"),()->showGeneric("对标文章",a)));showBody("文章详情",body);}
    private void snapshot(LinearLayout body,JSONObject s){for(String key:new String[]{"snapshot_date","age_hours","source","impressions","fan_impressions","reads","fan_reads","ctr","completion_rate","avg_read_seconds","likes","comments","reposts","shares","favorites","revenue"})field(body,key,s.opt(key));for(String key:new String[]{"traffic_sources","completion_curve","audience"}){body.addView(heading(label(key)));humanValue(body,s.opt(key),1);}}
    private void showReport(JSONObject report){LinearLayout body=vertical();body.addView(heading(reportName(report)));body.addView(note(markdown(str(report,"summary_md"))));for(String key:new String[]{"findings","verdicts","metrics"}){body.addView(heading(label(key)));humanValue(body,report.opt(key),0);}field(body,"playbook_version",report.opt("playbook_version"));showBody("复盘报告",body);}
    private void showRule(JSONObject rule){LinearLayout body=vertical();human(body,rule,0);relatedArticles(body,rule.optJSONArray("support_ids"));relatedArticles(body,rule.optJSONArray("counter_ids"));showBody("规则详情",body);}
    private void showGeneric(String title,JSONObject object){LinearLayout body=vertical();human(body,object,0);showBody(title,body);}
    private void relatedArticles(LinearLayout body,JSONArray ids){if(ids==null||ids.length()==0)return;body.addView(heading("关联文章"));for(int i=0;i<ids.length();i++){String id=String.valueOf(ids.opt(i));JSONObject found=null;try{for(JSONObject a:objects(ReviewMetrics.enrichArticles(data,account)))if(id.equals(str(a,"id")))found=a;}catch(JSONException ignored){}if(found==null)body.addView(note("该文章不在当前账号的完整副本中"));else{JSONObject a=found;body.addView(control(str(a,"title"),()->showArticle(a)));}}}
    private void human(LinearLayout body,JSONObject object,int depth){if(object==null){body.addView(note("暂无"));return;}Iterator<String> keys=object.keys();while(keys.hasNext()){String key=keys.next();if(Arrays.asList("id","account","content_hash","deleted_at","benchmark_account_id","article_id","used_by_article_ids","related_article_ids","support_ids","counter_ids").contains(key))continue;Object value=object.opt(key);if(value instanceof JSONObject||value instanceof JSONArray){body.addView(depth<1?heading(label(key)):note(label(key)));humanValue(body,value,depth+1);}else field(body,key,value);}}
    private void humanValue(LinearLayout body,Object value,int depth){if(depth>8){body.addView(note("资料嵌套较深，请在工作台查看该项。"));return;}if(value instanceof JSONObject){JSONObject o=(JSONObject)value;if(o.length()==0)body.addView(note("暂无"));else human(body,o,depth);}else if(value instanceof JSONArray){JSONArray a=(JSONArray)value;if(a.length()>40){body.addView(control("查看全部 "+a.length()+" 项",()->showArray(a)));return;}if(a.length()==0)body.addView(note("暂无"));for(int i=0;i<a.length();i++){Object item=a.opt(i);if(item instanceof JSONObject){body.addView(note("第 "+(i+1)+" 项"));human(body,(JSONObject)item,depth+1);}else if(item instanceof JSONArray)humanValue(body,item,depth+1);else body.addView(note("• "+plain(item)));}}else body.addView(note(plain(value)));}
    private void field(LinearLayout body,String key,Object value){String formatted="ctr".equals(key)||"completion_rate".equals(key)||"ctr_24h".equals(key)||"completion_24h".equals(key)?number(value,true):"avg_read_seconds".equals(key)?duration(value):plain(value);if("status".equals(key))formatted=ruleStatus(formatted);if("kind".equals(key))formatted=noteKind(formatted);body.addView(note(label(key)+"\n"+formatted));if(("url".equals(key)||"profile_url".equals(key)||"sample_url".equals(key))&&value instanceof String)link(body,(String)value,"打开链接");}
    private void link(LinearLayout body,String url,String caption){if(url==null||url.isEmpty())return;Uri uri=Uri.parse(url);if(!"https".equalsIgnoreCase(uri.getScheme())&&!"http".equalsIgnoreCase(uri.getScheme()))return;body.addView(control(caption,()->{try{startActivity(new Intent(Intent.ACTION_VIEW,uri));}catch(ActivityNotFoundException unavailable){dialog().setMessage("设备没有可打开该链接的浏览器").setPositiveButton("知道了",null).show();}}));}
    private void showBody(String title,LinearLayout body){ScrollView scroll=new ScrollView(this);scroll.addView(body);dialog().setTitle(title).setView(scroll).setPositiveButton("关闭",null).show();}
    private void showArray(JSONArray values) {
        ListView items=new ListView(this);
        items.setAdapter(new BaseAdapter(){
            public int getCount(){return values.length();} public Object getItem(int position){return values.opt(position);} public long getItemId(int position){return position;}
            public View getView(int position,View recycled,ViewGroup parent){TextView view=recycled instanceof TextView?(TextView)recycled:note("");Object raw=values.opt(position);String summary;
                if(raw instanceof JSONObject){JSONObject object=(JSONObject)raw;summary=nonempty(str(object,"title"),nonempty(str(object,"text"),nonempty(str(object,"name"),"点击查看详细资料")));}
                else summary=raw instanceof JSONArray?"列表 · "+((JSONArray)raw).length()+" 项":plain(raw);
                view.setText((position+1)+" · "+preview(summary,180));view.setTextIsSelectable(false);view.setMinHeight(dp(48));return view;}
        });
        items.setOnItemClickListener((parent,view,position,id)->{Object raw=values.opt(position);if(raw instanceof JSONObject)showGeneric("第 "+(position+1)+" 项",(JSONObject)raw);else if(raw instanceof JSONArray)showArray((JSONArray)raw);else{LinearLayout body=vertical();body.addView(note(plain(raw)));showBody("第 "+(position+1)+" 项",body);}});
        dialog().setTitle("完整资料 · "+values.length()+" 项").setView(items).setPositiveButton("关闭",null).show();
    }
    private void row(String title,String subtitle,Runnable action){entries.add(new Entry(title,subtitle,action));}
    private JSONArray array(String key){JSONArray result=data==null?null:data.optJSONArray(key);return result==null?new JSONArray():result;}
    private LinearLayout horizontal(){LinearLayout result=new LinearLayout(this);result.setOrientation(LinearLayout.HORIZONTAL);return result;}
    private LinearLayout vertical(){LinearLayout result=new LinearLayout(this);result.setOrientation(LinearLayout.VERTICAL);result.setPadding(dp(12),dp(6),dp(12),dp(6));return result;}
    private Button control(String text,Runnable action){Button button=new Button(this);button.setText(text);button.setAllCaps(false);button.setMinHeight(dp(48));button.setOnClickListener(v->action.run());return button;}
    private void addControl(LinearLayout row,String text,Runnable action){row.addView(control(text,action),new LinearLayout.LayoutParams(0,-2,1));}
    private TextView note(String text){TextView view=new TextView(this);view.setText(nonempty(text,"暂无"));view.setTextSize(15);view.setTextColor(Color.rgb(66,73,77));view.setLineSpacing(dp(3),1);view.setPadding(0,dp(5),0,dp(9));view.setTextIsSelectable(true);return view;}
    private TextView heading(String text){TextView view=note(text);view.setTextSize(18);view.setTextColor(Color.rgb(18,65,58));view.setTypeface(null,android.graphics.Typeface.BOLD);return view;}
    private static List<JSONObject> objects(JSONArray array){List<JSONObject> result=new ArrayList<>();if(array!=null)for(int i=0;i<array.length();i++)if(array.optJSONObject(i)!=null)result.add(array.optJSONObject(i));return result;}
    private static String str(JSONObject object,String key){Object value=object==null?null:object.opt(key);return value==null||value==JSONObject.NULL?"":String.valueOf(value);}
    private static String nonempty(String value,String fallback){return value==null||value.trim().isEmpty()?fallback:value;}
    private static String plain(Object value){if(value==null||value==JSONObject.NULL)return "暂无";if(value instanceof Boolean)return (Boolean)value?"是":"否";return nonempty(String.valueOf(value),"暂无");}
    private static String number(Object value,boolean percent){if(!(value instanceof Number)||!Double.isFinite(((Number)value).doubleValue()))return "暂无";double n=((Number)value).doubleValue();if(percent){try{String formatted=ReviewMetrics.formatListMetric(new JSONObject().put("kind","sample").put("snapshot",new JSONObject().put("ctr",value)),"ctr");return "—".equals(formatted)?"暂无":formatted;}catch(JSONException invalid){return "暂无";}}return n==Math.rint(n)?String.format(Locale.CHINA,"%,.0f",n):String.format(Locale.CHINA,"%,.1f",n);}
    private static String duration(Object value){return value instanceof Number?ReviewMetrics.reviewDuration(value):"暂无";}
    private static String markdown(String value){return value==null||value.trim().isEmpty()?"暂无":value.replaceAll("(?m)^#{1,6}\\s+","").replace("**","").replace("__","").replaceAll("(?m)^\\s*[-*_]{3,}\\s*$","");}
    private static String preview(String value,int length){String clean=markdown(value);return clean.length()>length?clean.substring(0,length)+"…":clean;}
    private static boolean matches(JSONObject row,String query,String...keys){String q=query.trim().toLowerCase(Locale.ROOT);if(q.isEmpty())return true;for(String key:keys)if(str(row,key).toLowerCase(Locale.ROOT).contains(q))return true;return false;}
    private static JSONArray parseArray(Object raw){if(raw instanceof JSONArray)return(JSONArray)raw;if(raw instanceof String)try{return new JSONArray((String)raw);}catch(JSONException ignored){}return null;}
    private String articleRangeName(){return "7d".equals(articleRange)?"近 7 天":"30d".equals(articleRange)?"近 30 天":"全部时间";}
    private static String rangeName(String value){return "this".equals(value)?"本周":"last".equals(value)?"上周":"近 24 小时";}
    private static String bookStatus(String value){return "active".equals(value)?"生效中":"draft".equals(value)?"草稿":"archived".equals(value)?"已归档":value;}
    private static String ruleStatus(String value){return "candidate".equals(value)?"待验证":"trial".equals(value)?"试用中":"kept".equals(value)?"有效":"dropped".equals(value)?"无效":"hold".equals(value)?"观察中":value;}
    private static String noteKind(String value){return "insight".equals(value)?"观察":"decision".equals(value)?"决策":"diagnosis".equals(value)?"诊断":"account_health".equals(value)?"账号健康":value;}
    private static String reportName(JSONObject r){String p=str(r,"period_type");return ("daily".equals(p)?"日报":"three_day".equals(p)?"三日报":"weekly".equals(p)?"周报":p)+" · "+str(r,"period_start")+" 至 "+str(r,"period_end");}
    private static String ruleSummary(JSONObject r){return str(r,"rule_id")+" · "+label(str(r,"section"))+" · "+ruleStatus(str(r,"status"))+"\n"+str(r,"evidence_note");}
    private static String label(String key){String[] keys={"judged","readsMedian","ctrMedian","avgReadSeconds","completion","platform","published_at","topic_category","title_pattern","sample_title","sample_url","source_chat","playbook_version_used","image_count","snapshot_date","age_hours","source","impressions","fan_impressions","reads","fan_reads","ctr","completion_rate","avg_read_seconds","likes","comments","reposts","shares","favorites","revenue","traffic_sources","completion_curve","audience","findings","verdicts","metrics","playbook_version","method","sample_count","sample_ids","high_threshold","low_threshold","high_inclusive","low_inclusive","ties","missing_reads","rule_id","section","text","status","evidence","evidence_note","trials","check","type","value","metric","with_median","without_median","n_with","n_without","keep_topic","drop_topic","title","body","checklist","profile_url","fans","is_featured_author","posting_cadence","topic_focus","title_patterns","structure_notes_md","url","topic","news_hook","word_count","collected_on","note_date","kind","body_md","tags","related_rule_ids","decided_by","observed_on","impressions_per_day","reads_per_day","since_date","platform_notice","judgement","action","resume_on","created_at","updated_at","verified","overturned","reason","verdict","support_ids","counter_ids","date","name","recommendation","search","profile"};String[] names={"判断","阅读中位数","CTR 中位数","平均阅读时长","平均阅读完成率","平台","发表时间","主题分类","标题模式","参考标题","参考链接","来源对话","应用手册版本","图片数","快照日期","观察龄（小时）","来源","展现","粉丝展现","阅读","粉丝阅读","CTR","完成率","平均阅读时长","点赞","评论","转发","分享","收藏","收益","流量来源","完读曲线","读者资料","发现","表现判断","统计指标","手册版本","判断算法","样本数","样本文章","爆阈值","扑阈值","包含上界","包含下界","同值规则","阅读数据缺失","规则编号","所属部分","内容","状态","证据","证据说明","试验","检查条件","类型","值","指标","应用时中位数","未应用中位数","应用文章数","未应用文章数","保留选题","避免选题","标题","正文","自检清单","主页链接","粉丝","优质作者","发布频率","关注主题","标题模式","结构笔记","链接","选题","新闻切口","字数","采集日期","笔记日期","类型","笔记正文","标签","关联规则","决策人","观察日期","每日展现","每日阅读","开始日期","平台通知","判断","行动","恢复日期","创建时间","更新时间","已验证","已推翻","原因","判断","支持文章","反例文章","日期","名称","推荐","搜索","主页"};int i=Arrays.asList(keys).indexOf(key);return i<0?key:names[i];}
    private static final class Entry{final String title,subtitle;final Runnable action;Entry(String title,String subtitle,Runnable action){this.title=title;this.subtitle=subtitle;this.action=action;}}
    private final class Rows extends BaseAdapter{public int getCount(){return entries.size();}public Object getItem(int p){return entries.get(p);}public long getItemId(int p){return p;}public boolean isEnabled(int p){return entries.get(p).action!=null;}public View getView(int position,View recycled,ViewGroup parent){LinearLayout row;TextView title,detail;if(recycled instanceof LinearLayout){row=(LinearLayout)recycled;title=(TextView)row.getChildAt(0);detail=(TextView)row.getChildAt(1);}else{row=vertical();title=heading("");title.setTextIsSelectable(false);detail=note("");detail.setTextIsSelectable(false);row.addView(title);row.addView(detail);}Entry e=entries.get(position);title.setText(e.title+(e.action==null?"":"  ›"));detail.setText(e.subtitle);return row;}}
}
