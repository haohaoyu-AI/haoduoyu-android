package xyz.haoduoyu.personal;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Mobile module order from the public web shell at ac1f77c. */
public final class NativeModuleCatalog {
    public static final class Entry {
        public final String id, label, title, icon;
        private Entry(String id, String label, String title, String icon) {
            this.id=id; this.label=label; this.title=title; this.icon=icon;
        }
    }
    private static final List<Entry> MOBILE = Collections.unmodifiableList(Arrays.asList(
        new Entry("review", "内容复盘", "内容复盘", "review"),
        new Entry("todo", "每日待办", "每日待办", "todo"),
        new Entry("notes", "碎碎念", "碎碎念", "notes"),
        new Entry("ideas", "想法池", "想法池", "ideas"),
        new Entry("ai-reports", "AI 日报", "AI 日报", "reminders")
    ));
    private NativeModuleCatalog() {}
    public static List<Entry> mobile() { return MOBILE; }
    /** Legacy links only normalize into the current modules; never expose hidden memos. */
    public static String normalize(String value) {
        if (value==null) return "";
        if ("todos".equals(value)) return "todo";
        if ("life".equals(value)||"work".equals(value)) return "notes";
        if ("reminders".equals(value)) return "ai-reports";
        if ("ai-diagnosis".equals(value)) return value; // Existing native history remains available in Settings.
        if ("media".equals(value)||"home".equals(value)||"overview".equals(value)||"dashboard".equals(value)
                ||"articles".equals(value)||"reviews".equals(value)) return "review";
        for (Entry entry:MOBILE) if(entry.id.equals(value))return entry.id;
        return "";
    }
    public static boolean isCoreTab(String value) {
        return "todo".equals(value)||"notes".equals(value)||"life".equals(value)||"work".equals(value);
    }
    public static String activityName(String value) {
        switch (normalize(value)) {
            case "todo": case "notes": return "xyz.haoduoyu.personal.NativeWorkbenchActivity";
            case "ideas": return "xyz.haoduoyu.personal.NativeIdeasActivity";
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
