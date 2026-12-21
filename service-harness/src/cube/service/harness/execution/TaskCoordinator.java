package cube.service.harness.execution;

import cube.service.harness.store.TaskStore;
import org.json.JSONObject;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Fenced task scheduling. Every scan replays durable reservations after a crash. */
public final class TaskCoordinator implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(TaskCoordinator.class.getName());
    private final TaskStore tasks;
    private final Consumer<JSONObject> advance;
    private final String owner = UUID.randomUUID().toString();
    private ScheduledExecutorService executor;

    public TaskCoordinator(TaskStore tasks, Consumer<JSONObject> advance) {
        this.tasks = tasks;
        this.advance = advance;
    }

    public String owner() { return owner; }

    public void scan() {
        for (Object raw : tasks.candidates()) {
            try { advance.accept((JSONObject) raw); }
            catch (RuntimeException error) { LOG.log(Level.WARNING, "Task scan will retry " + ((JSONObject) raw).getString("task_id"), error); }
        }
    }

    public synchronized void start() {
        if (executor != null) return;
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "harness-task-coordinator");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            try { scan(); }
            catch (RuntimeException error) { LOG.log(Level.WARNING, "Task store scan will retry", error); }
        }, 500, 1000, TimeUnit.MILLISECONDS);
    }

    public synchronized void close() {
        if (executor != null) { executor.shutdownNow(); executor = null; }
    }
}
