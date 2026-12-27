/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.service.harness.execution;

import cell.util.log.Logger;
import cube.service.harness.store.TaskStore;
import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 带 fence 的任务级调度器，周期性扫描持久任务账本并驱动候选任务推进。
 *
 * <p>每次扫描都从持久化状态重放崩溃前未结算的阶段保留与子任务生成；租约归属与
 * fence 由 {@link TaskStore#advance} 校验，旧 owner 不得覆盖未到期的新租约。</p>
 */
public final class TaskCoordinator implements AutoCloseable {

    /**
     * 持久任务账本，提供候选查询与带 fence 的推进。
     */
    private final TaskStore tasks;

    /**
     * 单条候选任务的推进回调，由宿主注入实际编排逻辑。
     */
    private final Consumer<JSONObject> advance;

    /**
     * 本实例的租约 owner 标识，用于在推进任务时绑定租约归属。
     */
    private final String owner = UUID.randomUUID().toString();

    /**
     * 后台周期扫描执行器；为 null 表示尚未启动或已关闭。
     */
    private ScheduledExecutorService executor;

    /**
     * 以任务账本与推进回调构造调度器，此时不启动后台线程。
     *
     * @param tasks   持久任务账本，提供候选查询与带 fence 的推进
     * @param advance 单条候选任务的推进回调
     */
    public TaskCoordinator(TaskStore tasks, Consumer<JSONObject> advance) {
        this.tasks = tasks;
        this.advance = advance;
    }

    /**
     * 返回本实例的租约 owner 标识，供宿主在推进任务时绑定租约。
     *
     * @return 唯一 owner 字符串。
     */
    public String owner() {
        return owner;
    }

    /**
     * 执行一次候选扫描，逐条调用推进回调；单条失败只记警告，不中断本轮其余任务。
     */
    public void scan() {
        for (Object raw : tasks.candidates()) {
            try {
                advance.accept((JSONObject) raw);
            } catch (RuntimeException error) {
                Logger.w(this.getClass(), "Task scan will retry " + ((JSONObject) raw).getString("task_id"), error);
            }
        }
    }

    /**
     * 启动后台守护单线程调度，首次延迟 500 毫秒、之后每 1000 毫秒执行一次扫描；重复调用无效果。
     */
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "harness-task-coordinator");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            try {
                scan();
            } catch (RuntimeException error) {
                Logger.w(this.getClass(), "Task store scan will retry", error);
            }
        }, 500, 1000, TimeUnit.MILLISECONDS);
    }

    /**
     * 停止后台扫描并释放调度线程；重复调用安全。
     */
    @Override
    public synchronized void close() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }
}
