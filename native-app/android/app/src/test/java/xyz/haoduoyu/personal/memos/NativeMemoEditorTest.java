package xyz.haoduoyu.personal.memos;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.LocalRepository;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Deterministic serial-worker/UI interleavings; all files and identities are synthetic. */
public final class NativeMemoEditorTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private MemoryStore disk;
    private LocalRepository repository;
    private ManualExecutor worker, callbacks;
    private Events events;
    private NativeMemoEditor editor;
    private File directory;
    private String key;

    private static final class MemoryStore implements LocalRepository.Store {
        String raw;
        boolean full;
        int commits;
        @Override public JSONObject read() throws Exception { return raw == null ? null : new JSONObject(raw); }
        @Override public void write(JSONObject state) throws IOException {
            if (full) throw new IOException("synthetic core disk full");
            raw = state.toString(); commits++;
        }
    }
    private static final class ManualExecutor extends AbstractExecutorService {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean stopped;
        @Override public void execute(Runnable command) {
            if (stopped) throw new RejectedExecutionException("synthetic executor stopped");
            tasks.add(command);
        }
        void next() { assertFalse("Expected queued local work", tasks.isEmpty()); tasks.remove().run(); }
        void all() { int count = 0; while (!tasks.isEmpty()) { assertTrue("Queue must be bounded", ++count < 1000); next(); } }
        @Override public void shutdown() { stopped = true; }
        @Override public List<Runnable> shutdownNow() { stopped = true; List<Runnable> pending = new ArrayList<>(tasks); tasks.clear(); return pending; }
        @Override public boolean isShutdown() { return stopped; }
        @Override public boolean isTerminated() { return stopped && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
    }
    private static final class Events implements NativeMemoEditor.Listener {
        final List<String> failures = new ArrayList<>();
        final List<NativeMemoEditor.Session> changes = new ArrayList<>();
        @Override public void changed(NativeMemoEditor.Session session) { changes.add(session); }
        @Override public void failed(String message) { failures.add(message); }
    }
    @Before public void setUp() throws Exception {
        disk = new MemoryStore(); repository = new LocalRepository(disk);
        key = repository.createNativeMemo("", UUID.randomUUID().toString(), "", "");
        directory = temporary.newFolder("app-private-recovery");
        installEditor();
    }
    private void installEditor() {
        worker = new ManualExecutor(); callbacks = new ManualExecutor(); events = new Events();
        editor = new NativeMemoEditor(repository, worker, callbacks, directory, events);
    }
    private void drain() {
        int rounds = 0;
        while (!worker.tasks.isEmpty() || !callbacks.tasks.isEmpty()) {
            assertTrue("Worker/callback cycle must terminate", ++rounds < 100);
            worker.all(); callbacks.all();
        }
    }
    private NativeMemoEditor.Session open(String id) {
        AtomicReference<NativeMemoEditor.Session> ready = new AtomicReference<>();
        editor.open(id, ready::set); drain();
        assertNotNull("Recovered editor must be accessible; failures=" + events.failures, ready.get()); return ready.get();
    }
    private JSONObject row(String id) throws Exception { return repository.snapshot().getJSONObject("entities").getJSONObject(id).getJSONObject("local"); }
    private JSONObject rawDraft(NativeMemoEditor.Session session) throws Exception { return new JSONObject(repository.draft(session.slot)); }
    private MemoDraftJournal journal() { return new MemoDraftJournal(directory); }
    private File journalFile(String slot) { return new File(directory, MemoDraftJournal.hash(slot) + ".json"); }
    private void reopenEditor() throws Exception { repository = new LocalRepository(disk); installEditor(); }
    private JSONObject envelope(String id, String title, String body, long sequence) throws Exception {
        return new JSONObject().put("key", id).put("account", repository.snapshot().getString("account_id"))
                .put("scope", repository.snapshot().getString("scope_id")).put("title", title).put("body", body)
                .put("baseline", LocalRepository.nativeMemoBaseline(row(id))).put("predecessor_baseline", "")
                .put("revision", 1).put("sequence", sequence);
    }

    @Test public void rapidTypingCoalescesToLatestExactRecoverableInputWithoutSubmittingMemo() throws Exception {
        NativeMemoEditor.Session session = open(key); JSONObject before = row(key); int beforeCommits = disk.commits;
        for (int i = 0; i < 100; i++) editor.update(session, "标题🐟", "正文 " + i + "\n第二行", false);
        assertEquals(1, worker.tasks.size()); assertFalse(session.durable); assertTrue(session.dirty);
        drain(); assertEquals(beforeCommits + 1, disk.commits);
        assertEquals("正文 99\n第二行", rawDraft(session).getString("body"));
        assertEquals(repository.draft(session.slot), journal().read(session.slot)); assertTrue(session.durable);
        assertTrue(JsonUtil.equal(before, row(key))); reopenEditor();
        NativeMemoEditor.Session recovered = open(key);
        assertEquals("正文 99\n第二行", recovered.body); assertTrue(recovered.recovered); assertTrue(recovered.dirty);
    }

    @Test public void frozenSaveRunsBeforeNewerInputAndNeverReplacesTheCurrentEditorText() throws Exception {
        NativeMemoEditor.Session session = open(key); AtomicInteger saved = new AtomicInteger();
        editor.update(session, "Frozen title", "Frozen body", false); editor.save(session, saved::incrementAndGet);
        editor.update(session, "New title", "New body", false);
        assertEquals(3, worker.tasks.size()); assertTrue(session.saving);
        worker.next(); assertEquals("Frozen body", rawDraft(session).getString("body"));
        worker.next(); assertEquals("Frozen body", row(key).getString("body")); assertEquals("New body", session.body);
        worker.next(); assertEquals("New body", rawDraft(session).getString("body"));
        callbacks.all(); drain();
        assertEquals(1, saved.get()); assertFalse(session.saving); assertTrue(session.dirty); assertTrue(session.durable);
        assertEquals("New body", session.body); assertEquals("New title", session.title);
        assertEquals(LocalRepository.nativeMemoBaseline(row(key)), rawDraft(session).getString("baseline"));
        editor.save(session, saved::incrementAndGet); drain();
        assertEquals(2, saved.get()); assertFalse(session.dirty); assertEquals("New body", row(key).getString("body"));
        assertFalse(repository.containsDraft(session.slot)); assertEquals("", journal().read(session.slot));
    }

    @Test public void completedSaveWithLostUiCallbackStillRecoversLaterDraftUsingPredecessorBaseline() throws Exception {
        NativeMemoEditor.Session session = open(key);
        editor.update(session, "Saved", "Saved body", false); editor.save(session, () -> fail("Destroyed UI callback must not be needed"));
        editor.update(session, "Later", "Later body after save click", false); worker.all();
        assertEquals("Saved body", row(key).getString("body")); assertFalse(callbacks.tasks.isEmpty());
        reopenEditor(); NativeMemoEditor.Session recovered = open(key);
        assertEquals("Later body after save click", recovered.body);
        assertEquals(LocalRepository.nativeMemoBaseline(row(key)), recovered.baseline);
        assertFalse(recovered.error.contains("其他位置")); editor.save(recovered, null); drain();
        assertEquals("Later body after save click", row(key).getString("body")); assertFalse(recovered.dirty);
    }

    @Test public void unicodeWhitespaceNormalizationAlsoMatchesTheCrashRecoveryPredecessorBaseline() throws Exception {
        NativeMemoEditor.Session session = open(key);
        editor.update(session, "\u3000\u2002标题\u3000", "line one\r\nline two", false); editor.save(session, null);
        editor.update(session, "Later", "Do not misclassify this newer input", false); worker.all();
        assertEquals("标题", row(key).getString("title"));
        reopenEditor(); NativeMemoEditor.Session recovered = open(key);
        assertEquals(LocalRepository.nativeMemoBaseline(row(key)), recovered.baseline);
        assertFalse(recovered.error.contains("其他位置")); editor.save(recovered, null); drain();
        assertEquals("Do not misclassify this newer input", row(key).getString("body"));
    }

    @Test public void switchingRecordsWithPendingSaveAndInputKeepsPerRecordDraftsAndCallbacksSeparate() throws Exception {
        String other = repository.createNativeMemo("", UUID.randomUUID().toString(), "", "");
        NativeMemoEditor.Session first = open(key); AtomicReference<NativeMemoEditor.Session> second = new AtomicReference<>();
        editor.update(first, "First frozen", "First saved body", false); editor.save(first, null);
        editor.open(other, second::set); editor.update(first, "First later", "First later input", false);
        drain(); assertNotNull(second.get());
        editor.update(second.get(), "Second", "Second input", false); drain();
        assertNotEquals(first.slot, second.get().slot);
        assertEquals("First saved body", row(key).getString("body")); assertEquals("", row(other).getString("body"));
        assertEquals("First later input", rawDraft(first).getString("body")); assertEquals("Second input", rawDraft(second.get()).getString("body"));
        assertEquals("First later input", first.body); assertEquals("Second input", second.get().body);
        reopenEditor(); assertEquals("First later input", open(key).body); assertEquals("Second input", open(other).body);
    }

    @Test public void repeatedCreateWhilePendingCannotCreateDuplicateMemoOrExtraDefaultGroup() throws Exception {
        AtomicInteger ready = new AtomicInteger(); int count = repository.snapshot().getJSONObject("entities").length();
        editor.create(session -> ready.incrementAndGet()); editor.create(session -> ready.incrementAndGet());
        assertTrue(editor.isCreating()); assertEquals(1, worker.tasks.size()); worker.all();
        editor.create(session -> ready.incrementAndGet()); assertTrue(editor.isCreating()); callbacks.all();
        assertEquals(1, ready.get()); assertFalse(editor.isCreating());
        assertEquals(count + 1, repository.snapshot().getJSONObject("entities").length());
    }

    @Test public void repeatedSaveWhilePendingIsOneCommitAndOneCompletion() throws Exception {
        NativeMemoEditor.Session session = open(key); AtomicInteger saved = new AtomicInteger();
        editor.update(session, "Only once", "body", false); editor.save(session, saved::incrementAndGet);
        editor.save(session, saved::incrementAndGet); assertEquals(2, worker.tasks.size());
        drain(); assertEquals(1, saved.get()); assertEquals(2, repository.snapshot().getJSONArray("operations").length());
        int commits = disk.commits; editor.save(session, saved::incrementAndGet);
        assertEquals(2, saved.get()); assertEquals(commits, disk.commits); assertTrue(worker.tasks.isEmpty());
    }

    @Test public void composingInputCanBeRecoveredButCannotCommitOrNavigate() throws Exception {
        NativeMemoEditor.Session session = open(key); AtomicInteger completed = new AtomicInteger(); JSONObject before = row(key);
        editor.update(session, "拼音输入", "尚未完成的组词", true);
        editor.save(session, completed::incrementAndGet); editor.checkpoint(session, completed::incrementAndGet); drain();
        assertEquals(0, completed.get()); assertTrue(JsonUtil.equal(before, row(key))); assertTrue(session.dirty);
        assertEquals("尚未完成的组词", rawDraft(session).getString("body")); assertTrue(session.error.contains("输入法"));
        editor.update(session, session.title, session.body, false); editor.save(session, completed::incrementAndGet); drain();
        assertEquals(1, completed.get()); assertEquals("尚未完成的组词", row(key).getString("body"));
    }

    @Test public void checkpointRejectsNavigationWhenNewInputArrivesBeforeItsCallback() throws Exception {
        NativeMemoEditor.Session session = open(key); AtomicInteger navigated = new AtomicInteger();
        editor.update(session, "First", "First input", false); editor.checkpoint(session, navigated::incrementAndGet);
        worker.all(); editor.update(session, "Later", "Later input", false); callbacks.all();
        assertEquals(0, navigated.get()); assertTrue(session.error.contains("新输入")); drain();
        editor.checkpoint(session, navigated::incrementAndGet); drain();
        assertEquals(1, navigated.get()); assertEquals("Later input", rawDraft(session).getString("body"));
        assertEquals("", row(key).getString("body"));
    }

    @Test public void bodyOver64KiBRemainsDurableAfterRejectedSaveAndProcessRecreation() throws Exception {
        NativeMemoEditor.Session session = open(key); String text = "鱼".repeat(21846); AtomicInteger saved = new AtomicInteger();
        editor.update(session, "Oversize", text, false); editor.save(session, saved::incrementAndGet); drain();
        assertEquals(0, saved.get()); assertTrue(session.dirty); assertTrue(session.durable); assertTrue(session.error.contains("64 KiB"));
        assertEquals("", row(key).getString("body")); assertEquals(text, rawDraft(session).getString("body"));
        reopenEditor(); NativeMemoEditor.Session recovered = open(key); assertEquals(text, recovered.body);
        editor.update(recovered, "Fixed", "Within limit", false); editor.save(recovered, saved::incrementAndGet); drain();
        assertEquals(1, saved.get()); assertEquals("Within limit", row(key).getString("body"));
    }

    @Test public void journalOnlyOversizeDraftCanReopenWhileCoreRemainsFull() throws Exception {
        NativeMemoEditor.Session session = open(key); String body = "x".repeat(65537); String persisted = disk.raw; disk.full = true;
        editor.update(session, "Recovery", body, false); drain();
        assertEquals(persisted, disk.raw); assertTrue(session.durable); assertTrue(session.error.contains("恢复副本"));
        assertEquals(body, new JSONObject(journal().read(session.slot)).getString("body"));
        reopenEditor(); NativeMemoEditor.Session recovered = open(key);
        assertEquals(body, recovered.body); assertTrue(recovered.dirty); assertTrue(recovered.durable);
        AtomicInteger left = new AtomicInteger(); editor.checkpoint(recovered, left::incrementAndGet); drain(); assertEquals(1, left.get());
        editor.save(recovered, null); drain(); assertTrue(recovered.dirty); assertEquals("", row(key).getString("body"));
        disk.full = false; editor.update(recovered, "Fixed", "Recovered and fixed", false); editor.save(recovered, null); drain();
        assertFalse(recovered.dirty); assertEquals("Recovered and fixed", row(key).getString("body"));
    }

    @Test public void invalidSurrogateDraftSurvivesJournalOnlyRecoveryExactly() throws Exception {
        NativeMemoEditor.Session session = open(key); String exact = "before\ud800after"; disk.full = true;
        editor.update(session, "Invalid encoding", exact, false); drain();
        assertEquals(exact, new JSONObject(journal().read(session.slot)).getString("body"));
        reopenEditor(); assertEquals(exact, open(key).body);
    }

    @Test public void invalidControlAndEmptyTitleAreNotSilentlyNormalizedOrConsumed() throws Exception {
        NativeMemoEditor.Session session = open(key); String invalid = "visible\u0000control";
        editor.update(session, "", invalid, false); editor.save(session, null); drain();
        assertTrue(session.dirty); assertTrue(session.durable); assertFalse(session.saving);
        assertEquals("", rawDraft(session).getString("title")); assertEquals(invalid, rawDraft(session).getString("body"));
        reopenEditor(); NativeMemoEditor.Session recovered = open(key);
        assertEquals("", recovered.title); assertEquals(invalid, recovered.body); assertEquals("未命名笔记", row(key).getString("title"));
    }

    @Test public void failedJournalWritePreventsFalseSavedOrNavigationSuccessAndKeepsWidgetInput() throws Exception {
        NativeMemoEditor.Session session = open(key); assertTrue(directory.delete()); Files.write(directory.toPath(), new byte[]{1});
        AtomicInteger success = new AtomicInteger(); editor.update(session, "Must retain", "Only widget copy", false);
        editor.save(session, success::incrementAndGet); editor.checkpoint(session, success::incrementAndGet); drain();
        assertEquals(0, success.get()); assertFalse(session.durable); assertTrue(session.dirty); assertFalse(session.saving);
        assertEquals("Only widget copy", session.body); assertEquals("", row(key).getString("body"));
        assertFalse(repository.containsDraft(session.slot)); assertFalse(session.error.isEmpty());
    }

    @Test public void corruptJsonJournalIsReportedAndPreservedRatherThanResetOrReplacedByCoreDraft() throws Exception {
        NativeMemoEditor.Session session = open(key); editor.update(session, "Core good", "Core recoverable body", false); drain();
        byte[] corrupted = "{not valid JSON".getBytes(StandardCharsets.UTF_8); Files.write(journalFile(session.slot).toPath(), corrupted);
        reopenEditor(); AtomicInteger ready = new AtomicInteger(); editor.open(key, ignored -> ready.incrementAndGet()); drain();
        assertEquals(0, ready.get()); assertFalse(events.failures.isEmpty());
        assertArrayEquals(corrupted, Files.readAllBytes(journalFile(session.slot).toPath()));
        assertEquals("Core recoverable body", new JSONObject(repository.draft(session.slot)).getString("body"));
    }

    @Test public void malformedUtf8JournalIsSurfacedWithoutReplacementCharactersOrReset() throws Exception {
        String slot = editor.slot(key); byte[] prefix = envelope(key, "T", "X", 1).toString().getBytes(StandardCharsets.UTF_8);
        int offset = -1; for (int i = 0; i < prefix.length; i++) if (prefix[i] == 'X') { offset = i; break; }
        assertTrue(offset >= 0); prefix[offset] = (byte) 0xff; Files.write(journalFile(slot).toPath(), prefix);
        AtomicInteger ready = new AtomicInteger(); editor.open(key, ignored -> ready.incrementAndGet()); drain();
        assertEquals(0, ready.get()); assertFalse(events.failures.isEmpty());
        assertArrayEquals(prefix, Files.readAllBytes(journalFile(slot).toPath()));
    }

    @Test public void crossRecordOrAccountJournalIsNeverAppliedOrRemoved() throws Exception {
        String slot = editor.slot(key); JSONObject wrong = envelope(key, "Wrong", "Must not apply", 1).put("account", "another-user");
        journal().write(slot, wrong.toString()); AtomicInteger ready = new AtomicInteger();
        editor.open(key, ignored -> ready.incrementAndGet()); drain();
        assertEquals(0, ready.get()); assertTrue(events.failures.get(0).contains("身份")); assertEquals(wrong.toString(), journal().read(slot));
        wrong.put("account", "").put("key", "memo-note:another-record"); journal().write(slot, wrong.toString());
        editor.open(key, ignored -> ready.incrementAndGet()); drain(); assertEquals(0, ready.get());
        assertEquals(wrong.toString(), journal().read(slot)); assertEquals("", row(key).getString("body"));
    }

    @Test public void latestSequenceChoosesJournalOrCoreWithoutDeletingEitherRecoveryCopy() throws Exception {
        String slot = editor.slot(key); JSONObject core = envelope(key, "Core", "Newer core", 20), file = envelope(key, "File", "Older journal", 10);
        repository.setDraft(slot, core.toString()); journal().write(slot, file.toString());
        assertEquals("Newer core", open(key).body); assertEquals(file.toString(), journal().read(slot));
        file.put("sequence", 30).put("body", "Newer journal"); journal().write(slot, file.toString());
        assertEquals("Newer journal", open(key).body); assertEquals(core.toString(), repository.draft(slot));
    }

    @Test public void externalContentChangeRejectsStaleSaveButRetainsBothVersionsAndDraft() throws Exception {
        NativeMemoEditor.Session session = open(key); editor.update(session, "Draft", "My draft", false); drain();
        repository.edit(key, new JSONObject().put("body", "Other editor committed body"));
        JSONObject committed = row(key); editor.save(session, null); drain();
        assertTrue(session.error.contains("改变")); assertTrue(session.dirty); assertTrue(session.durable);
        assertTrue(JsonUtil.equal(committed, row(key))); assertEquals("My draft", rawDraft(session).getString("body"));
        reopenEditor(); NativeMemoEditor.Session recovered = open(key); assertEquals("My draft", recovered.body);
        assertTrue(recovered.error.contains("其他位置"));
    }

    @Test public void staleEditorCannotCommitAfterWorkspaceIdentityChangesAndNewIdentityHasDistinctSlot() throws Exception {
        NativeMemoEditor.Session session = open(key); String oldSlot = session.slot;
        editor.update(session, "Old identity", "Retain old identity draft", false); drain();
        repository.bindAccount("new-synthetic-account"); repository.bindScope("new-synthetic-scope");
        editor.save(session, null); drain(); assertTrue(session.error.contains("身份")); assertTrue(session.dirty);
        assertEquals("", row(key).getString("body")); assertTrue(repository.containsDraft(oldSlot));
        installEditor(); assertNotEquals(oldSlot, editor.slot(key)); assertEquals("", open(key).body);
    }

    @Test public void queuedOldScopeDraftOnlyWritesItsPrivateJournalAfterIdentityChanges() throws Exception {
        NativeMemoEditor.Session session = open(key); JSONObject beforeRow = row(key);
        editor.update(session, "Old scope", "Keep in old-scope journal only", false);
        editor.rememberList();
        repository.bindAccount("new-synthetic-account"); repository.bindScope("new-synthetic-scope");
        JSONObject stateAfterBind = repository.snapshot(); int commitsAfterBind = disk.commits;
        drain();
        assertTrue(JsonUtil.equal(beforeRow, row(key)));
        assertFalse(repository.containsDraft(session.slot));
        assertTrue(JsonUtil.equal(stateAfterBind, repository.snapshot())); assertEquals(commitsAfterBind, disk.commits);
        assertEquals("Keep in old-scope journal only", new JSONObject(journal().read(session.slot)).getString("body"));
        assertTrue(session.durable); assertFalse(events.failures.isEmpty());
    }

    @Test public void interruptedCreateFailureClearsBusyStateAndExplicitRetryCreatesOnlyOneMemo() throws Exception {
        int before = repository.snapshot().getJSONObject("entities").length(); AtomicInteger ready = new AtomicInteger();
        disk.full = true; editor.create(session -> ready.incrementAndGet()); drain();
        assertEquals(0, ready.get()); assertFalse(editor.isCreating()); assertFalse(events.failures.isEmpty());
        assertEquals(before, repository.snapshot().getJSONObject("entities").length());
        disk.full = false; editor.create(session -> ready.incrementAndGet()); drain();
        assertEquals(1, ready.get()); assertFalse(editor.isCreating());
        assertEquals(before + 1, repository.snapshot().getJSONObject("entities").length());
    }

    @Test public void localDeleteFlushesPendingDraftAndRepeatedDeleteRestoreNeverDuplicatesRecord() throws Exception {
        NativeMemoEditor.Session session = open(key); AtomicInteger deleted = new AtomicInteger();
        editor.update(session, "Before deletion", "Exact unsaved body to retain", false);
        editor.remove(key, deleted::incrementAndGet); drain(); assertEquals(1, deleted.get());
        assertTrue(NativeMemoEditor.deleted(row(key))); assertEquals("Exact unsaved body to retain", row(key).getString("body"));
        editor.remove(key, deleted::incrementAndGet); drain(); assertEquals(1, deleted.get()); assertFalse(events.failures.isEmpty());
        editor.restore(key, () -> {}); editor.restore(key, () -> {}); drain();
        assertFalse(NativeMemoEditor.deleted(row(key))); assertEquals("Exact unsaved body to retain", row(key).getString("body"));
        assertEquals(2, repository.snapshot().getJSONObject("entities").length());
        assertEquals(2, repository.snapshot().getJSONArray("operations").length());
    }

    @Test public void frozenMemoSaveOrDeleteNeverChangesAttemptedWireOrDiscardsInput() throws Exception {
        JSONObject parent = repository.nextOperation(); repository.freezeOperation(parent.getString("op_id"), new JSONObject().put("test", "parent"));
        repository.acknowledge(parent.getString("op_id"), row(parent.getString("entity_id")).put("version", 1));
        repository.freezeOperation(repository.nextOperation().getString("op_id"), new JSONObject().put("body", "exact frozen wire"));
        JSONObject frozen = repository.nextOperation(); NativeMemoEditor.Session session = open(key);
        editor.update(session, "Later", "Later draft must remain", false); editor.save(session, null); drain();
        assertTrue(session.dirty); assertTrue(session.error.contains("核对")); editor.remove(key, () -> fail("Unknown write may not be deleted")); drain();
        assertTrue(JsonUtil.equal(frozen, repository.nextOperation())); assertFalse(NativeMemoEditor.deleted(row(key)));
        assertEquals("Later draft must remain", rawDraft(session).getString("body")); assertFalse(events.failures.isEmpty());
    }

    @Test public void rowsFlattenAllGroupsInStablePositionOrderAndHonorParentTrash() throws Exception {
        String groupA = "memo-group:" + row(key).getString("group_id");
        String groupB = repository.create("memo_group", null, null, new JSONObject().put("title", "B").put("position", 1));
        String other = repository.create("memo_note", null, null, new JSONObject().put("title", "B note").put("body", "body")
                .put("group_id", row(groupB).getString("source_id")).put("position", 0));
        String last = repository.createNativeMemo(row(groupA).getString("source_id"), UUID.randomUUID().toString(), "", "");
        List<JSONObject> rows = editor.rows(false); assertEquals(3, rows.size());
        assertTrue(rows.get(0).getString("source_id").compareTo(rows.get(1).getString("source_id")) < 0);
        assertEquals(last, rows.get(2).getString("entity_id"));
        JSONObject state = repository.snapshot(); state.getJSONObject("entities").getJSONObject(groupB).getJSONObject("local").put("deleted_at", "2026-11-09T00:00:00Z");
        disk.write(state); reopenEditor(); assertEquals(2, editor.rows(false).size());
        assertEquals(1, editor.rows(true).size()); assertEquals(other, editor.rows(true).get(0).getString("entity_id"));
    }

    @Test public void journalExactMatchCleanupCannotDeleteNewerInputOrDifferentSlot() throws Exception {
        MemoDraftJournal journal = journal(); journal.write("one", "latest"); journal.write("two", "other");
        journal.clearIfMatches("one", "older"); assertEquals("latest", journal.read("one")); assertEquals("other", journal.read("two"));
        journal.clearIfMatches("one", "latest"); assertEquals("", journal.read("one")); assertEquals("other", journal.read("two"));
    }

    @Test public void journalFileAndTotalCapsPreserveExistingRecoveryCopies() throws Exception {
        MemoDraftJournal journal = journal(); journal.write("retained", "exact old draft");
        assertThrows(IOException.class, () -> journal.write("retained", "x".repeat(8 * 1024 * 1024 + 1)));
        assertEquals("exact old draft", journal.read("retained"));
        for (int i = 0; i < 4; i++) {
            try (RandomAccessFile file = new RandomAccessFile(new File(directory, "synthetic-capacity-" + i), "rw")) { file.setLength(8L * 1024 * 1024); }
        }
        assertThrows(IOException.class, () -> journal.write("new", "must not evict previous drafts"));
        assertEquals("exact old draft", journal.read("retained")); assertFalse(journalFile("new").exists());
    }

    @Test public void orderlyWorkerShutdownStillPersistsAcceptedDraftForNextProcess() throws Exception {
        NativeMemoEditor.Session session = open(key); editor.update(session, "Interrupted", "Accepted before shutdown", false);
        worker.shutdown(); worker.all(); callbacks.all(); assertTrue(worker.isTerminated());
        reopenEditor(); assertEquals("Accepted before shutdown", open(key).body);
    }
}
