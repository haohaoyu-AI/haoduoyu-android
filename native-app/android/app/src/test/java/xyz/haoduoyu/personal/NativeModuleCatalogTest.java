package xyz.haoduoyu.personal;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public final class NativeModuleCatalogTest {
    @Test public void mobileOrderMatchesCurrentWebsite() {
        List<String> ids=new ArrayList<>(),labels=new ArrayList<>();
        for(NativeModuleCatalog.Entry row:NativeModuleCatalog.mobile()){ids.add(row.id);labels.add(row.label);}
        assertEquals(Arrays.asList("todo","notes","review","ai-reports","ai-diagnosis"),ids);
        assertEquals(Arrays.asList("待办","碎碎念","复盘","AI 日报","AI诊断"),labels);
    }
    @Test public void hiddenMemoHasNoNavigationAlias() {
        for(String value:Arrays.asList("memo","memos","memo-trash","memo_trash","settings",null,"","unknown"))assertEquals("",NativeModuleCatalog.normalize(value));
        assertFalse(NativeModuleCatalog.isCoreTab("memo"));
    }
    @Test public void legacyRoutesBecomeCurrentModules() {
        assertEquals("todo",NativeModuleCatalog.normalize("todos"));
        assertEquals("notes",NativeModuleCatalog.normalize("life"));
        assertEquals("notes",NativeModuleCatalog.normalize("work"));
        assertEquals("review",NativeModuleCatalog.normalize("media"));
        assertEquals("ai-reports",NativeModuleCatalog.normalize("reminders"));
    }
    @Test public void trashHidesOnlyMemoSourcesWithoutEditingStoredRows() {
        for(String source:Arrays.asList("todo","unscheduled_todo","note_entry","legacy_daily_note"))assertTrue(NativeModuleCatalog.visibleTrashSource(source));
        for(String source:Arrays.asList("memo_note","memo_group","unknown",null))assertFalse(NativeModuleCatalog.visibleTrashSource(source));
    }
    @Test(expected=UnsupportedOperationException.class) public void navigationCatalogCannotBeMutated() { NativeModuleCatalog.mobile().clear(); }
}
