package xyz.haoduoyu.personal.modules;

import org.json.JSONArray;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import java.time.YearMonth;
import java.time.LocalDate;
import xyz.haoduoyu.personal.WorkbenchChrome;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import xyz.haoduoyu.personal.NativeModuleCatalog;
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.NativeNavigation;
import xyz.haoduoyu.personal.WorkbenchTheme;
import xyz.haoduoyu.personal.offline.ApiClient;

/** Native AI 日报, with the historical reminder and report layout. No automatic HTTP or generation. */
public final class NativeAiDailyActivity extends Activity implements NativePageShell.Callbacks {
    private NativePageShell shell;
    private NativeReportCalendar calendar;
    private LinearLayout body,decisions;
    private LinearLayout calendarChooser, week, weekDays;
    private Button toggleMonth;
    private boolean monthExpanded;
    private Button weeklyTab;
    private java.util.List<JSONObject> weekly=java.util.Collections.emptyList();
    private String weeklyError="",weeklyAccount="V字";
    private long weeklySavedAt;
    private TextView status;
    private Button remindersTab, reportsTab, onePageTab, offlineButton, importReminders, importReports;
    private Dialog sheet;
    private String selectedDate, visibleMonth, selectedTab="reminders", sheetKind="";
    private LocalRemindersStore reminders;
    private LocalAiReportsStore reports;
    private LocalRemindersStore.Entry reminderDay;
    private LocalAiReportsStore.Entry reportCollection;
    private String reminderError="", reportError="";
    private boolean ready, resumed;
    private volatile boolean alive;
    private volatile long generation;
    private long retryAt;
    private Future<?> pending;
    private final ExecutorService localReader=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable unlock=this::updateImportButtons;
    private ModuleCache.Entry offlineCandidate;
    private String offlineKind="", offlineDay="";
    private boolean offlineViewed;

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);alive=true;selectedDate=AIReportsReader.today();
        if(saved!=null&&!opensToday(getIntent())){
            String day=saved.getString("aiDaily.date",selectedDate);if(validCalendarDay(day))selectedDate=day;
            String tab=saved.getString("aiDaily.tab","reminders");if("weekly".equals(tab) || "reports".equals(tab) || "onepage".equals(tab))selectedTab=tab;
        }
        visibleMonth=selectedDate.substring(0,7);
        if(saved!=null&&!opensToday(getIntent())){
            String month=saved.getString("aiDaily.month",visibleMonth);if(validCalendarDay(month+"-01"))visibleMonth=month;
            monthExpanded=saved.getBoolean("aiDaily.monthExpanded");
            retryAt=saved.getLong("aiDaily.retryAt",0);
        }
        consumeToday();reminders=new LocalRemindersStore(this);reports=new LocalAiReportsStore(this);
        shell=new NativePageShell(this,"ai-reports",this);shell.setHeading("AI 日报");setContentView(shell.host);buildPage();paintCalendar();loadLocal();
        if(saved!=null&&"settings".equals(saved.getString("aiDaily.sheet")))showSettings();
    }
    private void buildPage(){
        decisions=card();decisions.setTag("pending_decisions");shell.content.addView(decisions,cardSpace());
        LinearLayout tabs=row();
        remindersTab=action("每日提醒",()->selectTab("reminders"));reportsTab=action("日报",()->selectTab("reports"));
        onePageTab=action("一页纸",()->selectTab("onepage"));weeklyTab=action("周报",()->selectTab("weekly"));
        for (Button section : new Button[]{onePageTab,reportsTab,weeklyTab,remindersTab}) {
            section.setPadding(dp(2),dp(6),dp(2),dp(6));
            section.setTextSize(14);
            tabs.addView(section,new LinearLayout.LayoutParams(0,-2,1));
        }
        shell.content.addView(tabs,new LinearLayout.LayoutParams(-1,-2));
        calendarChooser = column();
        LinearLayout controls = row();
        Button previousWeek = action("‹", () -> shiftWeek(-1));
        Button nextWeek = action("›", () -> shiftWeek(1));
        previousWeek.setContentDescription("上一周");
        nextWeek.setContentDescription("下一周");
        toggleMonth = action("", () -> {
            monthExpanded = !monthExpanded;
            visibleMonth = selectedDate.substring(0, 7);
            paintCalendar();
        });
        toggleMonth.setTag("ai_calendar_toggle");
        controls.addView(previousWeek, new LinearLayout.LayoutParams(dp(48), -2));
        controls.addView(toggleMonth, new LinearLayout.LayoutParams(0, -2, 1));
        controls.addView(nextWeek, new LinearLayout.LayoutParams(dp(48), -2));
        calendarChooser.addView(controls);
        week = column();
        weekDays = row();
        week.addView(weekDays);
        calendarChooser.addView(week);
        calendar=new NativeReportCalendar(this,"ai_day_",this::moveMonth,this::selectDate);
        calendar.setContentDescription("AI 日报月日历");
        LinearLayout.LayoutParams calendarSpace=new LinearLayout.LayoutParams(-1,-2);
        calendarSpace.topMargin=dp(8);
        calendarChooser.addView(calendar);
        shell.content.addView(calendarChooser,calendarSpace);
        status=text("正在读取本机记录…",13,WorkbenchTheme.MUTED);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams statusSpace=new LinearLayout.LayoutParams(-1,-2);statusSpace.topMargin=dp(16);shell.content.addView(status,statusSpace);
        offlineButton=action("查看上次离线副本",this::showOfflineChoice);offlineButton.setVisibility(View.GONE);shell.content.addView(offlineButton,new LinearLayout.LayoutParams(-1,dp(44)));
        body=column();body.setTag("ai_daily_body");body.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);shell.content.addView(body,new LinearLayout.LayoutParams(-1,-2));paintTabs();
    }
    private void paintTabs(){
        Button selected = "reports".equals(selectedTab) ? reportsTab : "weekly".equals(selectedTab) ? weeklyTab
                : "onepage".equals(selectedTab) ? onePageTab : remindersTab;
        for (Button button : new Button[]{remindersTab, reportsTab, onePageTab, weeklyTab}) {
            boolean active = button == selected;
            button.setSelected(active);
            button.setTextColor(WorkbenchTheme.color(this, active ? WorkbenchTheme.ACCENT : WorkbenchTheme.MUTED));
            button.setBackground(WorkbenchChrome.tab(this, active));
        }
        updateCalendarVisibility();
    }

    private void updateCalendarVisibility() {
        boolean dated = "reports".equals(selectedTab) || "reminders".equals(selectedTab);
        calendarChooser.setVisibility(dated ? View.VISIBLE : View.GONE);
        week.setVisibility(dated && !monthExpanded ? View.VISIBLE : View.GONE);
        calendar.setVisibility(dated && monthExpanded ? View.VISIBLE : View.GONE);
    }
    private void selectTab(String tab){if(!"weekly".equals(tab)&&!"reminders".equals(tab)&&!"reports".equals(tab)&&!"onepage".equals(tab))return;selectedTab=tab;paintTabs();if(ready)paintPanel();}
    private void paintCalendar(){
        LocalDate selected = LocalDate.parse(selectedDate);
        LocalDate monday = selected.minusDays(selected.getDayOfWeek().getValue() - 1L);
        String verb = monthExpanded ? "收起月历" : "展开月历";
        toggleMonth.setText(monthExpanded ? verb + "  ▴" : selected.getYear() + " 年 " + selected.getMonthValue() + " 月  ▾");
        toggleMonth.setContentDescription(verb);
        LinearLayout controls = (LinearLayout) toggleMonth.getParent();
        controls.getChildAt(0).setVisibility(monthExpanded ? View.INVISIBLE : View.VISIBLE);
        controls.getChildAt(2).setVisibility(monthExpanded ? View.INVISIBLE : View.VISIBLE);
        weekDays.removeAllViews();
        for (int i = 0; i < 7; i++) {
            LocalDate day = monday.plusDays(i);
            String iso = day.toString();
            Button choice = action("一二三四五六日".substring(i, i + 1) + "\n" + day.getDayOfMonth(), () -> selectDate(iso));
            choice.setTag("ai_week_" + iso);
            choice.setPadding(0, dp(6), 0, dp(6));
            choice.setSelected(day.equals(selected));
            choice.setContentDescription(iso + (day.equals(selected) ? "，已选择" : ""));
            choice.setEnabled(validCalendarDay(iso));
            if (day.equals(selected)) choice.setTextColor(WorkbenchTheme.color(this, WorkbenchTheme.ACCENT));
            weekDays.addView(choice, new LinearLayout.LayoutParams(0, -2, 1));
        }
        calendar.display(YearMonth.parse(visibleMonth),selectedDate,Collections.emptySet());
        updateCalendarVisibility();
    }

    private void shiftWeek(int amount) {
        selectDate(LocalDate.parse(selectedDate).plusWeeks(amount).toString());
    }
    private void moveMonth(int amount){
        try{String next=YearMonth.parse(visibleMonth).plusMonths(amount).toString();if(validCalendarDay(next+"-01")){visibleMonth=next;paintCalendar();}}catch(java.time.DateTimeException ignored){}
    }
    private void selectDate(String day){if(!validCalendarDay(day))return;selectedDate=day;visibleMonth=day.substring(0,7);paintCalendar();loadLocal();}
    private void loadLocal(){
        decisions.removeAllViews();decisions.addView(text("正在读取待拍板事项…",14,WorkbenchTheme.MUTED));
        cancelPending();long target=++generation;String day=selectedDate;ready=false;body.removeAllViews();clearOffline();setStatus("正在读取本机记录…");
        pending=localReader.submit(()->{
            LocalRemindersStore.Entry localReminders=null;LocalAiReportsStore.Entry localReports=null;String remindersFailure="",reportsFailure="";
            try{localReminders=reminders.readDay(day);}catch(Exception invalid){remindersFailure="本机提醒副本无法读取；原资料保留";}
            try{localReports=reports.read();}catch(Exception invalid){reportsFailure="本机 AI 汇报副本无法读取；原资料保留";}
            java.util.List<JSONObject> weeks=new java.util.ArrayList<>();String weekFailure="";
            ContentReviewLocalStore store=new ContentReviewLocalStore(this);
            long savedAt=0;String account=weeklyAccount;try{
                ContentReviewLocalStore.Entry cached=store.read(account);
                if(cached!=null)savedAt=cached.savedAt;
                JSONArray rows=cached==null?null:cached.data.payload.optJSONArray("reports");
                for(int i=0;rows!=null&&i<rows.length();i++){JSONObject r=rows.optJSONObject(i);
                    if(r!=null&&"weekly".equals(r.optString("period_type"))&&account.equals(r.optString("account"))&&r.isNull("deleted_at"))weeks.add(r);}
            }catch(Exception invalid){weekFailure="有账号的周报副本读取失败";}
            weeks.sort(java.util.Comparator.comparing((JSONObject r)->r.optString("period_end")).reversed());
            String weekIssue=weekFailure;long weekStamp=savedAt;
            LocalRemindersStore.Entry reminderResult=localReminders;LocalAiReportsStore.Entry reportsResult=localReports;String re=remindersFailure,ae=reportsFailure;
            ui.post(()->{if(!current(target,day))return;pending=null;weekly=weeks;weeklyError=weekIssue;weeklySavedAt=weekStamp;reminderDay=reminderResult;reportCollection=reportsResult;reminderError=re;reportError=ae;ready=true;paintPanel();updateImportButtons();});
        });
    }
    private void paintPanel(){
        body.removeAllViews();
        try{
            decisions.removeAllViews();
            TextView heading = text("待拍板", 20, WorkbenchTheme.INK);
            heading.setTypeface(null, Typeface.BOLD);
            decisions.addView(heading);
            java.util.List<String> open=new java.util.ArrayList<>();
            if(reminderDay!=null)for(ReminderPresentation.Card row:ReminderPresentation.cards(reminderDay.data,selectedDate))open.addAll(ReportDetails.decisions(row.summary));
            if(open.isEmpty())decisions.addView(text(reminderDay==null?"尚未读取这天的提醒":"这天没有待拍板事项",14,WorkbenchTheme.MUTED));
            else {
                decisions.addView(text("只读 · 在 Grok 对话里回复", 14, WorkbenchTheme.MUTED));
                for (String item : open) {
                    LinearLayout line = row();
                    line.setGravity(Gravity.CENTER_VERTICAL);
                    line.setMinimumHeight(dp(48));
                    android.widget.ImageView marker = new android.widget.ImageView(this);
                    marker.setImageDrawable(WorkbenchTheme.icon(this, "decision", WorkbenchTheme.MUTED));
                    marker.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    line.addView(marker, new LinearLayout.LayoutParams(dp(20), dp(20)));
                    LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(0, -2, 1);
                    space.leftMargin = dp(12);
                    line.addView(text(item, 16, WorkbenchTheme.INK), space);
                    decisions.addView(line);
                }
            }
            if("weekly".equals(selectedTab)){
                setStatus(weeklyError.isEmpty()?(weeklySavedAt==0?"尚未读取这个账号的周报":"本机周报副本 · "+stamp(weeklySavedAt)+" 导入"):weeklyError);
                if(weekly.isEmpty())body.addView(empty("本机暂无周报"));
                for(JSONObject row:weekly){LinearLayout box=card();box.addView(text(row.optString("account")+"　"+row.optString("period_start")+" 至 "+row.optString("period_end"),14,WorkbenchTheme.MUTED));TextView md=text("",16,WorkbenchTheme.INK);md.setText(ReportsActivity.markdown(row.optString("summary_md")));box.addView(md);body.addView(box,cardSpace());}
                body.addView(action("周报账号 · "+weeklyAccount,()->{
                    android.widget.EditText accountName=new android.widget.EditText(this);accountName.setSingleLine(true);accountName.setText(weeklyAccount);
                    new android.app.AlertDialog.Builder(this).setTitle("周报账号").setView(accountName).setNegativeButton("取消",null)
                        .setPositiveButton("查看",(dialog,which)->{try{weeklyAccount=ReviewReader.account(accountName.getText().toString());loadLocal();}catch(IllegalArgumentException bad){setStatus(bad.getMessage());}}).show();
                }));
                body.addView(action("从网页版读取周报",this::readWeekly));return;
            }
            if("reminders".equals(selectedTab)){
                if(!reminderError.isEmpty()){setStatus(reminderError);addWebsiteRead("reminders");return;}
                setStatus(reminderDay==null?"":"本机保存的提醒 · "+stamp(reminderDay.importedAt)+" 导入");
                if(reminderDay==null){body.addView(empty("本机暂无工作提醒"));addWebsiteRead("reminders");return;}
                paintReminders(reminderDay.data,true);
            }else{
                if(!reportError.isEmpty()){setStatus(reportError);addWebsiteRead("reports");return;}
                String provenance=reportCollection==null?"":"本机保存的汇报 · "+stamp(reportCollection.importedAt)+" 导入";
                if(reportCollection!=null && !"onepage".equals(selectedTab)){int unknown=AiDailyPresentation.unknownDates(reportCollection.data);if(unknown>0)provenance+="\n另有 "+unknown+" 条工作日期未知的汇报，原文保留。";}
                setStatus(provenance);
                if(reportCollection==null){body.addView(empty("onepage".equals(selectedTab) ? "本机暂无一页纸" : "本机暂无汇报"));addWebsiteRead("reports");return;}
                paintReports(reportCollection.data,true);
            }
        }catch(Exception invalid){body.removeAllViews();setStatus("本机内容格式无法验证；原资料保留");}
    }
    private void readWeekly(){
        cancelPending();final long ticket=++generation;String account=weeklyAccount,day=selectedDate;setStatus("正在读取 "+account+" 的周报…");
        pending=ModuleRuntime.get(this).load("content-review:"+account,true,api->ReviewReader.read(api,account),new ModuleRuntime.Callback(){
            public void cached(ModuleCache.Entry entry){if(current(ticket,day))setStatus("正在核对网站，本机周报仍可查看");}
            public void scopeChanged(){if(current(ticket,day))setStatus("正在核对网站身份");}
            public void loaded(ModuleData data,long at,boolean saved){if(current(ticket,day))setStatus("网站身份尚未核实，可以重新读取");}
            public void scopedLoaded(ModuleData data,String scope,long at,boolean saved){
                if(!current(ticket,day))return;
                pending=localReader.submit(()->{
                    try{new ContentReviewLocalStore(NativeAiDailyActivity.this).save(account,data,at,"explicit_remote_read",scope);
                        ui.post(()->{if(current(ticket,day))loadLocal();});}
                    catch(Exception problem){ui.post(()->{if(current(ticket,day))setStatus("周报保存失败，请重新读取");});}
                });
            }
            public void failed(Exception problem,boolean cached){if(current(ticket,day)){pending=null;setStatus("周报读取失败 · "+message(problem)+"，可重新读取");}}
        });
    }
    private void addWebsiteRead(String kind){
        Button read=action("从网页版读取"+("reports".equals(kind)?"已有汇报":"当天提醒"),()->importOnline(kind));
        read.setTag("ai_daily_read_"+kind);read.setContentDescription("从网页版只读读取，不上传本机记录");
        body.addView(read,new LinearLayout.LayoutParams(-1,dp(48)));
        TextView hint=text("只读取已有数据，完整核验后存入本机；不会上传或生成内容。",12,WorkbenchTheme.MUTED);
        body.addView(hint,new LinearLayout.LayoutParams(-1,-2));
    }
    private void paintReminders(ModuleData data,boolean local)throws Exception{
        if(new ReminderNotifications(this).done(selectedDate))body.addView(text("这天的通知已在本机标记完成",14,WorkbenchTheme.MUTED));
        List<ReminderPresentation.Card> cards=ReminderPresentation.cards(data,selectedDate);
        if(cards.isEmpty()){body.addView(empty(local?"本机暂无工作提醒":"暂无工作提醒"));return;}
        for (ReminderPresentation.Card reminder : cards) {
            LinearLayout card = card();
            String original = reminder.summary;
            boolean listedAbove = local && !ReportDetails.decisions(original).isEmpty();
            String preview = listedAbove ? ReportDetails.withoutDecisionSection(original) : original;
            TextView summary = text("", 14, WorkbenchTheme.INK);
            summary.setText(ReportsActivity.markdown(preview));
            summary.setVisibility(preview.isEmpty() ? View.GONE : View.VISIBLE);
            summary.setTextIsSelectable(true);
            cssLineHeight(summary, 1.8f);
            summary.setTag("ai_reminder_summary");
            card.addView(summary);
            if (listedAbove) {
                Button originalText = shell.button("查看提醒原文");
                originalText.setOnClickListener(v -> {
                    boolean expand = !originalText.isSelected();
                    originalText.setSelected(expand);
                    originalText.setText(expand ? "收起提醒原文" : "查看提醒原文");
                    summary.setVisibility(expand || !preview.isEmpty() ? View.VISIBLE : View.GONE);
                    summary.setText(ReportsActivity.markdown(expand ? original : preview));
                });
                card.addView(originalText, new LinearLayout.LayoutParams(-2, -2));
            }
            body.addView(card, cardSpace());
        }
    }
    private void paintReports(ModuleData data,boolean local)throws Exception{
        if ("onepage".equals(selectedTab)) {
            AiDailyPresentation.Report latest = AiDailyPresentation.newestOnePager(data);
            if (latest == null) { body.addView(empty("还没有一页纸")); return; }
            LinearLayout summary = card();
            summary.setTag("ai_onepage");
            summary.addView(text(latest.author + " · " + latest.submitted, 13, WorkbenchTheme.MUTED));
            TextView content = text("", 16, WorkbenchTheme.INK);
            content.setText(ReportsActivity.markdown(latest.body));
            content.setTextIsSelectable(true);
            cssLineHeight(content, 1.8f);
            summary.addView(content);
            body.addView(summary, cardSpace());
            return;
        }
        Map<String,List<AiDailyPresentation.Report>> groups=AiDailyPresentation.groups(data,selectedDate);int count=0;for(List<?> rows:groups.values())count+=rows.size();
        if(count==0){body.addView(empty(local?"本机暂无汇报":"暂无汇报"));return;}
        for(Map.Entry<String,List<AiDailyPresentation.Report>> group:groups.entrySet()){
            if("其他作者".equals(group.getKey())&&group.getValue().isEmpty())continue;
            LinearLayout section=column();section.setTag("ai_group_"+group.getKey());section.setContentDescription(group.getKey());
            int color=authorColor(group.getKey());
            if("其他作者".equals(group.getKey())){TextView heading=text(group.getKey(),16,color);heading.setTypeface(null,Typeface.BOLD);section.addView(heading);}
            if(group.getValue().isEmpty()){TextView missing=empty("暂无汇报");missing.setContentDescription(group.getKey()+"：暂无汇报");section.addView(missing);}
            for(AiDailyPresentation.Report report:group.getValue()){
                LinearLayout card=card();card.setTag("ai_report_"+report.id);card.setContentDescription(report.submitted);card.setTooltipText(report.submitted);
                TextView author=text(report.author+"：",14,color);author.setTypeface(null,Typeface.BOLD);author.setTag("ai_report_author");card.addView(author);
                TextView content=text("",14,WorkbenchTheme.INK);content.setText(ReportsActivity.markdown(report.body));content.setTextIsSelectable(true);cssLineHeight(content,1.8f);content.setTag("ai_report_body");
                LinearLayout.LayoutParams prose=new LinearLayout.LayoutParams(-1,-2);prose.topMargin=dp(12);card.addView(content,prose);section.addView(card,cardSpace());
            }
            body.addView(section,new LinearLayout.LayoutParams(-1,-2));
        }
    }
    private static int authorColor(String group){
        switch(group){
            case "Grok bot": return 0xff9a4b16;
            case "Gemini": return 0xff5b4ab2;
            case "GPT": return 0xff146c54;
            default: return 0xff315f8c;
        }
    }
    @Override public void onSettings(View anchor){showSettings();}
    private void showSettings(){
        LinearLayout controls=column();controls.addView(action("工作台设置",()->{dismissSheet();NativeNavigation.openSettings(this);}));controls.addView(action("重新读取本机记录",()->{dismissSheet();loadLocal();}));
        Button reminderImport=action("导入当日在线提醒",()->{dismissSheet();importOnline("reminders");});controls.addView(reminderImport);
        Button reportImport=action("导入在线 AI 汇报",()->{dismissSheet();importOnline("reports");});controls.addView(reportImport);
        if(offlineCandidate!=null&&offlineViewed)controls.addView(action("将当前离线副本存入本机",this::adoptOffline));
        controls.addView(action("本机每日通知",()->{dismissSheet();startActivity(new Intent(this,NativeRemindersActivity.class).putExtra(NativeRemindersActivity.EXTRA_NOTIFICATION_SETTINGS,true));}));
        openSheet("settings","设置",controls);importReminders=reminderImport;importReports=reportImport;updateImportButtons();
    }
    /** The only network entry. Cached/offline/partial deliveries can never be silently imported. */
    private void importOnline(String kind){
        if(!"reports".equals(kind)&&!"reminders".equals(kind))return;
        cancelPending();long target=++generation;String day=selectedDate;ready=false;if(!"reports".equals(kind) || !"onepage".equals(selectedTab))selectedTab=kind;paintTabs();clearOffline();body.removeAllViews();
        if(SystemClock.elapsedRealtime()<retryAt){setStatus("在线读取暂时受限；本机资料保留，请稍后再试");updateImportButtons();return;}
        setStatus("reports".equals(kind)?"正在读取在线 AI 汇报…":"正在读取在线工作提醒…");
        ModuleRuntime.Fetcher fetcher="reports".equals(kind)?AIReportsReader::read:api->RemindersReader.fetch(api,day);
        pending=ModuleRuntime.get(this).load("reports".equals(kind)?"ai-reports-all":"work-reminders:"+day,"reports".equals(kind),fetcher,new ModuleRuntime.Callback(){
            @Override public void cached(ModuleCache.Entry entry){if(current(target,day))setStatus("当前范围有上次完整在线副本；正在核对新内容，尚未存入本机");}
            @Override public void scopeChanged(){if(current(target,day)){body.removeAllViews();setStatus("正在核对在线身份；本机资料保留");}}
            @Override public void loaded(ModuleData data,long at,boolean saved){if(current(target,day)){pending=null;body.removeAllViews();setStatus("在线读取未完整验证，未替换本机副本");updateImportButtons();}}
            @Override public void scopedLoaded(ModuleData data,String scope,long at,boolean saved){
                if(!current(target,day))return;pending=null;
                if(scope==null||scope.isEmpty()){setStatus("在线身份范围无法验证，未存入本机");return;}
                saveImport(data,kind,day,target,LocalRemindersStore.Origin.VERIFIED_ONLINE,scope);
            }
            @Override public void offlineAvailable(ModuleCache.Entry entry,Exception failure){
                if(!current(target,day))return;offlineButton.setVisibility(View.VISIBLE);offlineButton.setOnClickListener(v->{if(current(target,day)){offlineCandidate=entry;offlineKind=kind;offlineDay=day;showOfflineChoice();}});
            }
            @Override public void failed(Exception failure,boolean cached){
                if(!current(target,day))return;pending=null;body.removeAllViews();boolean denied=failure instanceof ApiClient.ApiException&&(((ApiClient.ApiException)failure).status==401||((ApiClient.ApiException)failure).status==403);
                if(denied)clearOffline();else if(reminderDay!=null||reportCollection!=null){ready=true;paintPanel();} addWebsiteRead(kind);setStatus("在线导入未完成；本机资料未替换 · "+(denied?"登录或访问权限需要核对":message(failure)));
                long delay=failure instanceof ApiClient.ApiException?((ApiClient.ApiException)failure).retryAfterMillis:0;if(delay>0)retryAt=SystemClock.elapsedRealtime()+Math.min(delay,86400000L);updateImportButtons();
            }
        });updateImportButtons();
    }
    private void saveImport(ModuleData data,String kind,String day,long target,LocalRemindersStore.Origin origin,String scope){
        setStatus("正在存入本机…");
        pending=localReader.submit(()->{
            try{
                if(!current(target,day))return;
                if("reports".equals(kind))reports.importComplete(data,System.currentTimeMillis(),origin,scope);
                else{ReminderPresentation.cards(data,day);reminders.importCompleteDay(day,data,System.currentTimeMillis(),origin,scope);}
                ui.post(()->{if(current(target,day)){pending=null;loadLocal();}});
            }catch(Exception invalid){ui.post(()->{if(current(target,day)){pending=null;body.removeAllViews();setStatus("在线副本未完整保存到本机；原资料保留");updateImportButtons();}});}
        });
    }
    private void showOfflineChoice(){
        ModuleCache.Entry entry=offlineCandidate;if(entry==null)return;String kind=offlineKind,day=offlineDay;long target=generation;
        LinearLayout controls=column();controls.addView(text("当前无法在线核实身份。这份保存于 "+stamp(entry.fetchedAt)+" 的副本可能属于以前的登录身份。查看不会自动将它存入本机记录。",14,WorkbenchTheme.INK));
        controls.addView(action("查看离线副本",()->{
            dismissSheet();if(!current(target,day))return;body.removeAllViews();
            try{if(!"reports".equals(kind) || !"onepage".equals(selectedTab))selectedTab=kind;paintTabs();if("reports".equals(kind))paintReports(entry.data,false);else paintReminders(entry.data,false);offlineViewed=true;setStatus("离线副本 · 当前身份未在线核实；尚未存入本机");}
            catch(Exception invalid){body.removeAllViews();clearOffline();setStatus("离线副本格式无法验证；未存入本机");}
        }));controls.addView(action("取消",()->{dismissSheet();offlineCandidate=null;offlineKind="";offlineDay="";}));openSheet("offline","查看保存的离线副本？",controls);
    }
    private void adoptOffline(){
        if(offlineCandidate==null||!offlineViewed||!selectedDate.equals(offlineDay))return;ModuleCache.Entry chosen=offlineCandidate;String kind=offlineKind,day=offlineDay;
        dismissSheet();cancelPending();long target=++generation;saveImport(chosen.data,kind,day,target,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,chosen.scope);
    }
    private void openSheet(String kind,String title,LinearLayout controls){
        dismissSheet();sheetKind=kind;Dialog dialog=new Dialog(this);sheet=dialog;dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel=column();GradientDrawable surface=WorkbenchTheme.surface(this,0xfff9f7f5,24,true);surface.setCornerRadii(new float[]{dp(24),dp(24),dp(24),dp(24),0,0,0,0});panel.setBackground(surface);
        LinearLayout head=row();head.setGravity(Gravity.CENTER_VERTICAL);head.setPadding(dp(16),dp(16),dp(16),dp(16));TextView heading=text(title,18,WorkbenchTheme.INK);head.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        Button close=action("×",this::dismissSheet);close.setContentDescription("关闭");close.setTextSize(22);head.addView(close,new LinearLayout.LayoutParams(dp(44),dp(44)));panel.addView(head);
        controls.setPadding(dp(16),dp(16),dp(16),dp(24));ScrollView scroll=new ScrollView(this);scroll.addView(controls);panel.addView(scroll,new LinearLayout.LayoutParams(-1,-2));dialog.setContentView(panel);dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d->{if(sheet==dialog){sheet=null;sheetKind="";importReminders=null;importReports=null;}});
        Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));window.setGravity(Gravity.BOTTOM);window.setDimAmount(.25f);}dialog.show();
        if(window!=null){window.setLayout(-1,-2);panel.post(()->{int max=Math.max(dp(120),shell.host.getHeight()-dp(12));if(dialog.isShowing()&&panel.getHeight()>max){window.setLayout(-1,max);scroll.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));}});}
    }
    private void dismissSheet(){Dialog old=sheet;sheet=null;sheetKind="";importReminders=null;importReports=null;if(old!=null)old.dismiss();}
    private void clearOffline(){offlineCandidate=null;offlineViewed=false;offlineKind="";offlineDay="";offlineButton.setVisibility(View.GONE);if("offline".equals(sheetKind))dismissSheet();}
    private void updateImportButtons(){ui.removeCallbacks(unlock);long delay=retryAt-SystemClock.elapsedRealtime();boolean enabled=pending==null&&delay<=0;if(importReminders!=null)importReminders.setEnabled(enabled);if(importReports!=null)importReports.setEnabled(enabled);if(alive&&delay>0)ui.postDelayed(unlock,delay);}
    private boolean current(long target,String day){return alive&&generation==target&&day.equals(selectedDate);}
    private void cancelPending(){if(pending!=null)pending.cancel(true);pending=null;}
    @Override public void onNavigate(String tab){if("ai-reports".equals(NativeModuleCatalog.normalize(tab)))return;cancelPending();generation++;NativeNavigation.open(this,tab);finish();}
    @Override protected void onResume(){super.onResume();alive=true;if(resumed)loadLocal();resumed=true;updateImportButtons();}
    @Override protected void onPause(){alive=false;generation++;cancelPending();ui.removeCallbacks(unlock);super.onPause();}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);if(opensToday(intent)){monthExpanded=false;selectedTab="reminders";selectedDate=AIReportsReader.today();visibleMonth=selectedDate.substring(0,7);paintTabs();paintCalendar();loadLocal();}consumeToday();}
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("aiDaily.monthExpanded",monthExpanded);out.putString("aiDaily.date",selectedDate);out.putString("aiDaily.month",visibleMonth);out.putString("aiDaily.tab",selectedTab);out.putString("aiDaily.sheet",sheetKind);out.putLong("aiDaily.retryAt",retryAt);super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){alive=false;generation++;cancelPending();dismissSheet();localReader.shutdownNow();ui.removeCallbacksAndMessages(null);super.onDestroy();}
    private static boolean opensToday(Intent intent){return intent!=null&&intent.getBooleanExtra(ReminderNotifications.EXTRA_OPEN_TODAY,false);}
    private void consumeToday(){if(getIntent()!=null)getIntent().removeExtra(ReminderNotifications.EXTRA_OPEN_TODAY);}
    private static boolean validCalendarDay(String day){return AIReportsReader.validDay(day)&&!day.startsWith("0000-");}
    private static String stamp(long at){return DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(AIReportsReader.BEIJING).format(java.time.Instant.ofEpochMilli(at));}
    private static String message(Exception failure){if(failure instanceof ApiClient.TransportException)return "当前无法连接网络";String value=failure.getMessage();return value==null||value.isEmpty()?"请稍后再试":value.substring(0,Math.min(value.length(),180));}
    private void setStatus(String value){status.setText(value);status.setVisibility(value.isEmpty()?View.GONE:View.VISIBLE);}
    private TextView empty(String value){TextView result=text(value,14,WorkbenchTheme.MUTED);result.setPadding(0,dp(16),0,dp(16));return result;}
    private LinearLayout card(){LinearLayout result=column();result.setPadding(dp(16),dp(12),dp(16),dp(12));result.setBackground(WorkbenchTheme.surface(this,WorkbenchTheme.SURFACE,16,true));return result;}
    private LinearLayout.LayoutParams cardSpace(){LinearLayout.LayoutParams result=new LinearLayout.LayoutParams(-1,-2);result.topMargin=dp(16);return result;}
    private int dp(int value){return WorkbenchTheme.dp(this,value);}
    private LinearLayout column(){LinearLayout result=new LinearLayout(this);result.setOrientation(LinearLayout.VERTICAL);return result;}
    private LinearLayout row(){LinearLayout result=new LinearLayout(this);result.setOrientation(LinearLayout.HORIZONTAL);return result;}
    private Button action(String value,Runnable action){Button result=shell.button(value);result.setOnClickListener(v->action.run());return result;}
    private TextView text(String value,int size,int color){TextView result=shell.text(value,size,color);result.setIncludeFontPadding(false);cssLineHeight(result,1.6f);return result;}
    private static void cssLineHeight(TextView view,float multiplier){int leading=Math.max(0,Math.round(view.getTextSize()*multiplier)-view.getPaint().getFontMetricsInt(null));if(Build.VERSION.SDK_INT>=28)view.setFallbackLineSpacing(false);view.setLineSpacing(leading,1f);view.setPadding(0,leading/2,0,leading-leading/2);}
}
