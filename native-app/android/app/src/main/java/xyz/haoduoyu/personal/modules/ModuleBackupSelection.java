package xyz.haoduoyu.personal.modules;

import android.content.Context;
import java.time.Instant;
import java.util.*;
import org.json.*;

/** Owns no business state. Enumeration only offers identifiers, capture validates one whole unit. */
public final class ModuleBackupSelection {
    public static final class Choice {
        public final String module,identity,label;
        Choice(String module,String identity,String label){this.module=module;this.identity=identity;this.label=label;}
        public String toString(){return label;}
    }
    public static final class Listing {
        public final List<Choice> choices;public final String summary;
        Listing(List<Choice> choices,String summary){this.choices=Collections.unmodifiableList(new ArrayList<>(choices));this.summary=summary;}
    }
    private ModuleBackupSelection(){}
    public static Listing list(Context context) throws Exception {
        List<Choice> choices=new ArrayList<>();StringBuilder note=new StringBuilder();
        try{List<String> accounts=new ContentReviewLocalStore(context).backupAccounts();for(String account:accounts)choices.add(new Choice("review",account,"复盘账号 · "+label(account)));note.append("复盘：").append(accounts.size()).append(" 个账号。\n");}catch(Exception invalid){note.append("复盘清单无法核对；未跳过损坏文件或恢复原子文件。\n");}
        try{boolean present=new LocalAiReportsStore(context).backupPresent();if(present)choices.add(new Choice("ai_reports","ai_reports","AI 日报 · 全部已保存汇报"));note.append(present?"AI 日报：有本机集合。\n":"AI 日报：未保存本机集合。\n");}catch(Exception invalid){note.append("AI 日报清单无法核对。\n");}
        try{List<String> days=new LocalRemindersStore(context).backupDays();for(String day:days)choices.add(new Choice("reminders",day,"提醒日期 · "+day));note.append("提醒：").append(days.size()).append(" 个日期。\n");}catch(Exception invalid){note.append("提醒清单无法核对；未跳过或修复文件。\n");}
        try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)){JSONArray sources=store.backupSources();for(int i=0;i<sources.length();i++){JSONObject source=sources.getJSONObject(i);String scope=source.getString("scope");choices.add(new Choice("diagnosis",scope,"诊断来源 "+(i+1)+" · "+scope.substring(0,8)+" · 含全部历史"));}note.append("诊断：").append(sources.length()).append(" 个来源。\n");}catch(Exception invalid){note.append("诊断清单无法核对；未建库、重置或修改选择。\n");}
        ModuleBackupSnapshot.interrupted();return new Listing(choices,note.toString()+"清单只定位资料，导出前才完整核验所选范围；其他范围未检查。");
    }
    public static JSONObject capture(Context context,Choice choice) throws Exception {
        if(choice==null)throw new java.io.IOException("没有明确选择导出范围");ModuleBackupSnapshot.Budget budget=new ModuleBackupSnapshot.Budget();JSONObject section;
        switch(choice.module){
            case "review":section=new ContentReviewLocalStore(context).backupSnapshot(budget,choice.identity);break;
            case "ai_reports":if(!"ai_reports".equals(choice.identity))throw new java.io.IOException("汇报范围无效");section=new LocalAiReportsStore(context).backupSnapshot(budget);break;
            case "reminders":section=new LocalRemindersStore(context).backupSnapshot(budget,choice.identity);break;
            case "diagnosis":try(LocalDiagnosisStore store=new LocalDiagnosisStore(context)){section=store.backupSnapshot(budget,choice.identity);}break;
            default:throw new java.io.IOException("导出范围无效");
        }
        ModuleBackupSnapshot.interrupted();return SelectedModuleBackup.document(choice.module,choice.identity,section,Instant.now().toString());
    }
    private static String label(String value){StringBuilder out=new StringBuilder();int at=0,n=0;while(at<value.length()&&n++<100){int cp=value.codePointAt(at);at+=Character.charCount(cp);out.appendCodePoint(Character.isISOControl(cp)||Character.getType(cp)==Character.FORMAT?' ':cp);}if(at<value.length())out.append('…');return out.toString();}
}
