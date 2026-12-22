package arenareset;

import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

/** Runs work on the main thread within a time budget per tick. Usable from any thread; futures complete on main. */
final class TickWorker implements Runnable {

    interface Action {
        void run(int index) throws Exception;
    }

    private static final int BATCH = 64;

    /** Each job does one step and returns true when finished. */
    private final Queue<BooleanSupplier> queue = new ConcurrentLinkedQueue<>();
    private final long budgetNanos;
    private long deadline;

    TickWorker(double budgetMillis) {
        this.budgetNanos = (long) (Math.clamp(budgetMillis, 0.5, 40) * 1_000_000);
    }

    <T> CompletableFuture<T> call(Callable<T> task) {
        CompletableFuture<T> done = new CompletableFuture<>();
        queue.add(() -> {
            try {
                done.complete(task.call());
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
            return true;
        });
        return done;
    }

    /** Runs the action for 0 to count - 1, spread over as many ticks as it needs. */
    CompletableFuture<Void> each(int count, Action action) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        int[] next = {0};
        queue.add(() -> {
            try {
                for (int i = 0; i < BATCH && next[0] < count && System.nanoTime() < deadline; i++) {
                    action.run(next[0]++);
                }
            } catch (Throwable t) {
                done.completeExceptionally(t);
                return true;
            }
            return next[0] == count && done.complete(null);
        });
        return done;
    }

    @Override
    public void run() {
        deadline = System.nanoTime() + budgetNanos;
        BooleanSupplier job;
        while (System.nanoTime() < deadline && (job = queue.poll()) != null) {
            if (!job.getAsBoolean()) {
                queue.add(job); // back of the queue, so arenas share the budget fairly
            }
        }
    }
}
