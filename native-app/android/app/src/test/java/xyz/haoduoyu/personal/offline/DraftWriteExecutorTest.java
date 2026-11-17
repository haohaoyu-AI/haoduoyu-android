package xyz.haoduoyu.personal.offline;

import org.junit.Test;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Deterministic draft ordering contracts; no Android, network or user data. */
public final class DraftWriteExecutorTest {
    private static final class MemoryStore implements LocalRepository.Store {
        String raw;
        boolean failNextWrite;
        @Override public JSONObject read() throws Exception { return raw == null ? null : new JSONObject(raw); }
        @Override public void write(JSONObject state) throws IOException {
            if (failNextWrite) {
                failNextWrite = false;
                throw new IOException("Synthetic rejected transaction");
            }
            raw = state.toString();
        }
    }

    private static final class ManualWorker extends AbstractExecutorService {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean shutdown;
        @Override public void execute(Runnable task) {
            if (shutdown) throw new RejectedExecutionException("Synthetic stopped worker");
            tasks.add(task);
        }
        void runNext() { tasks.remove().run(); }
        void runAll() { while (!tasks.isEmpty()) runNext(); }
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            List<Runnable> remaining = new ArrayList<>(tasks);
            tasks.clear();
            return remaining;
        }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
    }

    @Test public void repeatedTypingCoalescesWithinOneBatchAndPreservesOtherEditors() {
        ManualWorker worker = new ManualWorker();
        List<String> writes = new ArrayList<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker,
                (slot, text) -> writes.add(slot + "=" + text), Runnable::run);
        executor.queueDraft("body", "first", null);
        executor.queueDraft("title", "title", null);
        executor.queueDraft("body", "latest", null);
        executor.queueDraft("emptied", "", null);
        assertEquals(1, worker.tasks.size());
        worker.runAll();
        assertEquals(Arrays.asList("body=latest", "title=title", "emptied="), writes);
    }

    @Test public void savingCannotConsumeTextTypedAfterItsSubmission() {
        ManualWorker worker = new ManualWorker();
        Map<String, String> drafts = new HashMap<>();
        List<String> saved = new ArrayList<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, drafts::put, Runnable::run);
        executor.queueDraft("composer", "first saved item", null);
        executor.execute(() -> saved.add(drafts.remove("composer")));
        executor.queueDraft("composer", "next unfinished item", null);
        assertEquals(3, worker.tasks.size());
        worker.runAll();
        assertEquals(Collections.singletonList("first saved item"), saved);
        assertEquals("next unfinished item", drafts.get("composer"));
    }

    @Test public void repositorySaveConsumesOnlyItsOwnDraftAndNewInputSurvivesRestart() throws Exception {
        ManualWorker worker = new ManualWorker();
        MemoryStore disk = new MemoryStore();
        LocalRepository repository = new LocalRepository(disk);
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, repository::setDraft, Runnable::run);
        String slot = "composer:todo:2026-11-09";
        executor.queueDraft(slot, "已保存的中文待办🐟", null);
        Future<String> saved = executor.submit(() -> repository.createFromDraft("todo", null, "2026-11-09",
                new JSONObject().put("text", "已保存的中文待办🐟"), slot));
        executor.queueDraft(slot, "下一条尚未保存的输入\n保留完整文本", null);
        worker.runAll();
        LocalRepository reopened = new LocalRepository(disk);
        JSONObject state = reopened.snapshot();
        assertEquals(1, state.getJSONObject("entities").length());
        assertEquals(1, state.getJSONArray("operations").length());
        assertEquals("已保存的中文待办🐟", state.getJSONObject("entities").getJSONObject(saved.get())
                .getJSONObject("local").getString("text"));
        assertEquals("下一条尚未保存的输入\n保留完整文本", reopened.draft(slot));
    }

    @Test public void rejectedRepositorySaveLeavesNoPhantomRecordAndRetainsLatestRecoverableInput() throws Exception {
        ManualWorker worker = new ManualWorker();
        MemoryStore disk = new MemoryStore();
        LocalRepository repository = new LocalRepository(disk);
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, repository::setDraft, Runnable::run);
        String slot = "composer:todo:2026-11-09";
        executor.queueDraft(slot, "original draft", null);
        Future<String> rejected = executor.submit(() -> {
            disk.failNextWrite = true;
            return repository.createFromDraft("todo", null, "2026-11-09",
                    new JSONObject().put("text", "original draft"), slot);
        });
        executor.queueDraft(slot, "latest recovery text", null);
        worker.runAll();
        ExecutionException failure = assertThrows(ExecutionException.class, rejected::get);
        assertTrue(failure.getCause() instanceof IOException);
        LocalRepository reopened = new LocalRepository(disk);
        assertEquals(0, reopened.snapshot().getJSONObject("entities").length());
        assertEquals(0, reopened.snapshot().getJSONArray("operations").length());
        assertEquals("latest recovery text", reopened.draft(slot));
    }

    @Test public void anAlreadyRunningDraftBatchCannotStealNewInputAheadOfAnAction() {
        ManualWorker worker = new ManualWorker();
        List<String> order = new ArrayList<>();
        AtomicReference<DraftWriteExecutor> executor = new AtomicReference<>();
        executor.set(new DraftWriteExecutor(worker, (slot, text) -> {
            order.add("draft:" + text);
            if ("before".equals(text)) executor.get().queueDraft(slot, "during write", null);
        }, Runnable::run));
        executor.get().queueDraft("composer", "before", null);
        executor.get().execute(() -> order.add("save"));
        worker.runAll();
        assertEquals(Arrays.asList("draft:before", "save", "draft:during write"), order);
    }

    @Test public void submittedFuturesAreDraftBoundariesToo() throws Exception {
        ManualWorker worker = new ManualWorker();
        Map<String, String> drafts = new HashMap<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, drafts::put, Runnable::run);
        executor.queueDraft("editor", "before export", null);
        Future<String> exported = executor.submit(() -> drafts.get("editor"));
        executor.queueDraft("editor", "after export", null);
        worker.runAll();
        assertEquals("before export", exported.get());
        assertEquals("after export", drafts.get("editor"));
    }

    @Test public void aFailedDraftNotifiesOnlyItsLatestCallbackAndDoesNotStopOtherLocalWork() {
        ManualWorker worker = new ManualWorker(), callbacks = new ManualWorker();
        List<String> events = new ArrayList<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, (slot, text) -> {
            if ("full".equals(slot)) throw new IOException("Synthetic full disk");
            events.add(slot + "=" + text);
        }, callbacks);
        executor.queueDraft("full", "superseded", () -> fail("Superseded callback must not run"));
        executor.queueDraft("full", "latest", () -> events.add("latest failed"));
        executor.queueDraft("other", "preserved", null);
        executor.execute(() -> events.add("action"));
        worker.runAll();
        assertEquals(Arrays.asList("other=preserved", "action"), events);
        assertEquals(1, callbacks.tasks.size());
        callbacks.runAll();
        assertEquals(Arrays.asList("other=preserved", "action", "latest failed"), events);
    }

    @Test public void rejectedFailureCallbackCannotDiscardSiblingDrafts() {
        ManualWorker worker = new ManualWorker();
        List<String> events = new ArrayList<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, (slot, text) -> {
            if ("full".equals(slot)) throw new IOException("Synthetic full disk");
            events.add(slot + "=" + text);
        }, callback -> { throw new RejectedExecutionException("Synthetic stopped UI executor"); });
        executor.queueDraft("full", "rejected", () -> fail("Callback must not be dispatched"));
        executor.queueDraft("sibling", "preserved", null);
        executor.execute(() -> events.add("action"));
        worker.runAll();
        assertEquals(Arrays.asList("sibling=preserved", "action"), events);
    }

    @Test public void throwingFailureCallbackCannotDiscardSiblingDrafts() {
        ManualWorker worker = new ManualWorker();
        List<String> events = new ArrayList<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, (slot, text) -> {
            if ("full".equals(slot)) throw new IOException("Synthetic full disk");
            events.add(slot + "=" + text);
        }, Runnable::run);
        executor.queueDraft("full", "rejected", () -> { throw new IllegalStateException("Synthetic callback error"); });
        executor.queueDraft("sibling", "preserved", null);
        executor.execute(() -> events.add("action"));
        worker.runAll();
        assertEquals(Arrays.asList("sibling=preserved", "action"), events);
    }

    @Test public void orderlyShutdownStillWritesAcceptedDraftsAndRejectsNewInput() throws Exception {
        ManualWorker worker = new ManualWorker();
        List<String> writes = new ArrayList<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker,
                (slot, text) -> writes.add(text), Runnable::run);
        executor.queueDraft("composer", "accepted", null);
        executor.shutdown();
        assertTrue(executor.isShutdown());
        assertFalse(executor.isTerminated());
        assertThrows(RejectedExecutionException.class, () -> executor.queueDraft("composer", "rejected", null));
        worker.runAll();
        assertEquals(Collections.singletonList("accepted"), writes);
        assertTrue(executor.awaitTermination(1, TimeUnit.SECONDS));
    }

    @Test public void invalidInputCannotCreateOrReplaceAcceptedDraftWork() {
        ManualWorker worker = new ManualWorker();
        List<String> writes = new ArrayList<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker,
                (slot, text) -> writes.add(text), Runnable::run);
        executor.queueDraft("composer", "retained", null);
        assertThrows(IllegalArgumentException.class, () -> executor.queueDraft("", "bad", null));
        assertThrows(IllegalArgumentException.class, () -> executor.queueDraft("composer", null, null));
        assertThrows(NullPointerException.class, () -> executor.execute(null));
        assertEquals(1, worker.tasks.size());
        worker.runAll();
        assertEquals(Collections.singletonList("retained"), writes);
    }

    @Test public void realSerialWorkerKeepsSaveAndRapidPostSaveTypingInSubmissionOrder() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        Map<String, String> drafts = new HashMap<>();
        DraftWriteExecutor executor = new DraftWriteExecutor(worker, drafts::put, Runnable::run);
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1);
        try {
            Future<?> blocker = executor.submit(() -> {
                blocked.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) executor.queueDraft("editor", "saved " + i, null);
            Future<String> saved = executor.submit(() -> drafts.remove("editor"));
            for (int i = 0; i < 100; i++) executor.queueDraft("editor", "new " + i, null);
            Future<String> latest = executor.submit(() -> drafts.get("editor"));
            release.countDown();
            blocker.get(5, TimeUnit.SECONDS);
            assertEquals("saved 99", saved.get(5, TimeUnit.SECONDS));
            assertEquals("new 99", latest.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
