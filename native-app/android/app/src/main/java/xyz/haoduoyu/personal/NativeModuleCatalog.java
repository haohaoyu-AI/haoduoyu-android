package xyz.haoduoyu.personal;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Current web modules, deliberately independent of the historical visual theme.
 * Verified public shell 9ee30aaf... on 2026-11-09. Hidden modules keep their data.
 */
public final class NativeModuleCatalog {
    public static final class Entry {
        public final String id, label, title, icon;
        private Entry(String id, String label, String title, String icon) {
            this.id=id; this.label=label; this.title=title; this.icon=icon;
        }
    }
    private static final List<Entry> MOBILE = Collections.unmodifiableList(Arrays.asList(
        new Entry("todo", "待办", "每日待办", "todo"),
        new Entry("notes", "碎碎念", "碎碎念", "notes"),
        new Entry("review", "复盘", "内容复盘", "review"),
        new Entry("ai-reports", "AI 日报", "AI 日报", "reminders"),
        new Entry("ai-diagnosis", "AI诊断", "AI诊断", "review")
    ));
    private NativeModuleCatalog() {}
    public static List<Entry> mobile() { return MOBILE; }
    /** Legacy links only normalize into the current modules; never expose hidden memos. */
    public static String normalize(String value) {
        if (value==null) return "";
        if ("todos".equals(value)) return "todo";
        if ("life".equals(value)||"work".equals(value)) return "notes";
        if ("reminders".equals(value)) return "ai-reports";
        if ("media".equals(value)) return "review";
        for (Entry entry:MOBILE) if(entry.id.equals(value))return entry.id;
        return "";
    }
    public static boolean isCoreTab(String value) {
        return "todo".equals(value)||"notes".equals(value)||"life".equals(value)||"work".equals(value);
    }
    public static String activityName(String value) {
        switch (normalize(value)) {
            case "todo": case "notes": return "xyz.haoduoyu.personal.NativeWorkbenchActivity";
            case "review": return "xyz.haoduoyu.personal.modules.NativeContentReviewActivity";
            case "ai-reports": return "xyz.haoduoyu.personal.modules.NativeAiDailyActivity";
            case "ai-diagnosis": return "xyz.haoduoyu.personal.modules.NativeAiDiagnosisActivity";
            default: return "";
        }
    }
    public static String iconName(String value) {
        String normalized=normalize(value);
        for(Entry entry:MOBILE)if(entry.id.equals(normalized))return entry.icon;
        return "";
    }
    public static boolean visibleTrashSource(String source) {
        return "todo".equals(source)||"unscheduled_todo".equals(source)
            ||"note_entry".equals(source)||"legacy_daily_note".equals(source);
    }
}
