package xyz.haoduoyu.personal.offline;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Serial local work with bounded, coalesced draft writes. Every ordinary task
 * seals the current draft batch, so newer input cannot move ahead of a save,
 * export, navigation checkpoint or other already queued local action.
 */
public final class DraftWriteExecutor extends AbstractExecutorService {
    public interface Writer { void write(String slot, String text) throws Exception; }

    private final ExecutorService worker;
    private final Writer writer;
    private final Executor callbacks;
    private final Object lock = new Object();
    private Batch pending;

    /** The worker must execute tasks serially, in submission order. */
    public DraftWriteExecutor(ExecutorService worker, Writer writer, Executor callbacks) {
        this.worker = Objects.requireNonNull(worker, "Local worker required");
        this.writer = Objects.requireNonNull(writer, "Draft writer required");
        this.callbacks = Objects.requireNonNull(callbacks, "Callback executor required");
    }

    /** Empty text is an intentional, recoverable draft too. */
    public void queueDraft(String slot, String text, Runnable failed) {
        if (slot == null || slot.isEmpty() || text == null)
            throw new IllegalArgumentException("Draft slot and text required");
        synchronized (lock) {
            if (worker.isShutdown()) throw new RejectedExecutionException("Local worker is shut down");
            if (pending != null) {
                pending.drafts.put(slot, new Draft(text, failed));
                return;
            }
            Batch batch = new Batch();
            batch.drafts.put(slot, new Draft(text, failed));
            pending = batch;
            try { worker.execute(batch); }
            catch (RuntimeException failure) {
                if (pending == batch) pending = null;
                throw failure;
            }
        }
    }

    @Override public void execute(Runnable command) {
        Objects.requireNonNull(command, "Local task required");
        synchronized (lock) {
            // This is also used by AbstractExecutorService.submit/invokeAll.
            // No later draft can join a batch scheduled before this action.
            pending = null;
            worker.execute(command);
        }
    }

    private static final class Draft {
        final String text;
        final Runnable failed;
        Draft(String text, Runnable failed) { this.text = text; this.failed = failed; }
    }

    private final class Batch implements Runnable {
        final Map<String, Draft> drafts = new LinkedHashMap<>();

        @Override public void run() {
            Map<String, Draft> ready;
            synchronized (lock) {
                if (pending == this) pending = null;
                ready = new LinkedHashMap<>(drafts);
                drafts.clear();
            }
            // Only this snapshot is written. Input arriving during disk I/O
            // gets a new queued batch and cannot starve a pending local task.
            for (Map.Entry<String, Draft> entry : ready.entrySet()) {
                Draft draft = entry.getValue();
                try { writer.write(entry.getKey(), draft.text); }
                catch (Exception failure) {
                    if (draft.failed != null) {
                        try { callbacks.execute(draft.failed); }
                        catch (RuntimeException callbackFailure) {
                            // A stopped UI executor or broken callback must not
                            // discard other drafts already accepted in this batch.
                        }
                    }
                }
            }
        }
    }

    @Override public void shutdown() {
        synchronized (lock) { pending = null; worker.shutdown(); }
    }

    @Override public List<Runnable> shutdownNow() {
        synchronized (lock) { pending = null; return worker.shutdownNow(); }
    }

    @Override public boolean isShutdown() { return worker.isShutdown(); }
    @Override public boolean isTerminated() { return worker.isTerminated(); }
    @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return worker.awaitTermination(timeout, unit);
    }
}
