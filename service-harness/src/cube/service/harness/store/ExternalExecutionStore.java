/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.service.harness.store;

import cube.service.harness.runtime.ExecutionProfiles;
import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.Connection;
import java.util.Arrays;

import static cube.service.harness.store.JdbcRunStore.*;

/**
 * 持久外部执行账本；任何提供方调用前必须先写入提交保留。
 *
 * <p>关键设计点：
 * <ul>
 *   <li>提交保留先落库，再驱动提供方；中断的 {@code submitting} 只按原 {@code executionRef} 对账，绝不重复提交；</li>
 *   <li>回调与轮询回执须同时绑定 provider、requestHash 与 incarnation，并受租约 fence 校验；</li>
 *   <li>未知效果保留物理容量、按 1/5/30/300 秒有界退避重试，终态回执幂等结算并唤醒 run 等待。</li>
 * </ul>
 */
public final class ExternalExecutionStore {

    /**
     * 底层 JDBC 存储，提供事务、行读取、SQL 执行与事件写入。
     */
    private final JdbcRunStore store;

    /**
     * MySQL 的行锁后缀；SQLite 为空字符串。
     */
    private final String lock;

    /**
     * 以共享 JDBC 存储构造外部执行账本。
     *
     * @param store 底层 JDBC 存储，提供事务、行读取与事件写入
     * @param mysql 是否为 MySQL 方言，决定行级锁定语句后缀
     */
    public ExternalExecutionStore(JdbcRunStore store, boolean mysql) {
        this.store = store;
        lock = mysql ? " FOR UPDATE" : "";
    }

    /**
     * 写入外部执行保留并把工具作业与 run 切换到外部等待状态，仅限同包 Broker 在事务内调用。
     *
     * @param c        当前数据库连接
     * @param run      所属 run 行快照，会被就地更新为 {@code waiting_external}
     * @param job      触发外部执行的工具作业行
     * @param provider 提供方 operation 标识
     * @param mode     外部执行模式，取值为 {@code job} 或 {@code session}
     * @throws Exception 持久化或事件写入失败时抛出
     */
    void reserve(Connection c, JSONObject run, JSONObject job, String provider, String mode) throws Exception {
        long now = store.now(c);
        String ref = "execution-" + job.getString("job_id");
        JSONObject task = run.isNull("task_id") ? null : first(rows(c, "SELECT deadline_at FROM harness_task WHERE task_id=? AND mode='managed'", run.getString("task_id")));
        JSONObject pin = new JSONObject(first(rows(c, "SELECT config_json FROM harness_run_config WHERE run_id=?", run.getString("run_id"))).getString("config_json"));
        long deadline = task == null ? run.getLong("created_at") + ExecutionProfiles.execution(pin).getJSONObject("executionLimits").getLong("maxLifetimeMillis") : task.getLong("deadline_at");
        update(c, "INSERT INTO harness_external_execution (execution_ref,task_id,run_id,intent_id,request_hash,mode,status,provider,next_poll_at,deadline_at,created_at,updated_at,job_id) VALUES (?,?,?,?,?,?,'pending',?,?,?,?,?,?)",
                ref, run.isNull("task_id") ? null : run.getString("task_id"), run.getString("run_id"), job.getString("call_id"), job.getString("arguments_hash"), mode, provider, now, deadline, now, now, job.getString("job_id"));
        update(c, "UPDATE harness_tool_job SET status='external',dispatched_at=? WHERE job_id=?", now, job.getString("job_id"));
        if (run.getString("state").equals("running")) {
            update(c, "UPDATE harness_run SET state='waiting_external',wait_started_at=CASE WHEN wait_started_at=0 THEN ? ELSE wait_started_at END,external_wait_started_at=CASE WHEN external_wait_started_at=0 THEN ? ELSE external_wait_started_at END WHERE run_id=?", now, now, run.getString("run_id"));
            run.put("state", "waiting_external");
            store.emit(c, run, "run.waiting_external", new JSONObject().put("executionRef", ref), "broker");
        }
    }

    /**
     * 读取最多 32 条到期待对账的外部执行条目（含未提交、运行、未知与取消请求状态）。
     *
     * @return 待扫描的外部执行行数组。
     */
    public JSONArray due() {
        return store.tx(c -> rows(c, "SELECT e.* FROM harness_external_execution e JOIN harness_tool_job j ON j.job_id=e.job_id WHERE e.status IN ('pending','submitting','running','unknown','cancel_requested') AND (e.next_poll_at<=? OR (j.cancel_requested=1 OR e.deadline_at<=?) AND e.status<>'cancel_requested') AND e.lease_until<=? ORDER BY e.next_poll_at,e.execution_ref LIMIT 32", store.now(c), store.now(c), store.now(c)));
    }

    /**
     * 按租约认领一条到期的外部执行；仅 {@code pending} 可首次提交，中断的提交只按原引用对账。
     *
     * @param ref   持久外部执行引用
     * @param owner 当前认领者标识
     * @return 带新租约 fence 与 {@code submit}/{@code cancel} 标志的行；无可用条目时返回 null
     */
    public JSONObject claim(String ref, String owner) {
        return store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            long now = store.now(c);
            if (row == null || settled(row.getString("status")) || row.getLong("lease_until") > now) {
                return null;
            }
            JSONObject job = first(rows(c, "SELECT * FROM harness_tool_job WHERE job_id=?", row.getString("job_id")));
            boolean cancel = job.getInt("cancel_requested") != 0 || row.getLong("deadline_at") <= now || row.getString("status").equals("cancel_requested");
            boolean submit = row.getString("status").equals("pending") && !cancel;
            if (row.getString("status").equals("pending") && cancel) {
                settle(c, row, "cancelled", ToolJobStore.error("TOOL_CANCELLED"));
                return null;
            }
            long fence = row.getLong("lease_fence") + 1;
            String state = cancel ? "cancel_requested" : submit ? "submitting" : row.getString("status");
            update(c, "UPDATE harness_external_execution SET lease_owner=?,lease_fence=?,lease_until=?,status=? WHERE execution_ref=?", owner, fence, now + 30000, state, ref);
            return row.put("lease_owner", owner)
                    .put("lease_fence", fence)
                    .put("status", state)
                    .put("submit", submit)
                    .put("cancel", cancel);
        });
    }

    /**
     * 延后一次未结算的对账；未知效果标记 {@code unknown} 并保留物理容量。
     *
     * @param ref     持久外部执行引用
     * @param fence   认领时取得的租约 fence
     * @param unknown 本次调用是否失败并导致上游效果未知
     */
    public void defer(String ref, long fence, boolean unknown) {
        store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            if (row == null || settled(row.getString("status")) || row.getLong("lease_fence") != fence) {
                return null;
            }
            int attempt = row.getInt("poll_attempt") + 1;
            long delay = attempt == 1 ? 1000 : attempt == 2 ? 5000 : attempt == 3 ? 30000 : 300000;
            String state = unknown ? "unknown" : row.getString("status");
            update(c, "UPDATE harness_external_execution SET status=?,poll_attempt=?,next_poll_at=?,lease_until=0 WHERE execution_ref=?", state, attempt, store.now(c) + delay, ref);
            if (unknown) {
                update(c, "UPDATE harness_tool_job SET status='unknown',effect_status='unknown' WHERE job_id=? AND actual_finished=0", row.getString("job_id"));
            }
            return null;
        });
    }

    /**
     * 授权在提供方收到保留前即失败，将未发出的执行结算为取消。
     *
     * @param ref   持久外部执行引用
     * @param fence 认领时取得的租约 fence
     */
    public void unsent(String ref, long fence) {
        store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            if (row != null && row.getLong("lease_fence") == fence && row.getString("status").equals("submitting")) {
                settle(c, row, "cancelled", ToolJobStore.error("TOOL_REVOKED"));
            }
            return null;
        });
    }

    /**
     * 接收已安装提供方回调或匹配 fence 的轮询回执，完成身份核验与幂等结算。
     *
     * @param provider 回调提供方的 operation 标识
     * @param receipt  含 executionRef、requestHash、incarnation、state 及可选 result/cursor 的回执
     * @param fence    轮询时的租约 fence；回调优先投递时为 null
     * @throws StoreException 引用、实例或结果与既有记录冲突，或状态非法时抛出对应错误码
     */
    public void receive(String provider, JSONObject receipt, Long fence) {
        store.tx(c -> {
            String ref = receipt.getString("executionRef");
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, id(ref)));
            if (row == null || !provider.equals(row.getString("provider")) || !row.getString("request_hash").equals(receipt.getString("requestHash"))) {
                throw new StoreException("EXTERNAL_REFERENCE_CONFLICT");
            }
            String incarnation = id(receipt.getString("incarnation"));
            if (!row.isNull("instance_id") && !row.getString("instance_id").equals(incarnation)) {
                throw new StoreException("EXTERNAL_INCARNATION_CONFLICT");
            }
            if (fence != null && row.getLong("lease_fence") != fence) {
                return null;
            }
            String state = receipt.getString("state");
            if (!Arrays.asList("running", "completed", "cancelled", "failed", "unknown").contains(state)) {
                throw new StoreException("EXTERNAL_STATE_INVALID");
            }
            JSONObject result = state.equals("completed")
                    ? new JSONObject()
                            .put("status", "success")
                            .put("artifacts", new JSONArray())
                            .put("dataJson", canonical(receipt.getJSONObject("result")))
                    : ToolJobStore.error(state.equals("cancelled") ? "TOOL_CANCELLED" : "EXTERNAL_EXECUTION_FAILED");
            if (settled(row.getString("status"))) {
                if (settled(state) && (!state.equals(row.getString("status")) || !hash(result).equals(row.getString("result_hash")))) {
                    throw new StoreException("EXTERNAL_RESULT_CONFLICT");
                }
                return null;
            }
            update(c, "UPDATE harness_external_execution SET instance_id=?,event_cursor=? WHERE execution_ref=?", incarnation, receipt.optString("cursor", row.optString("event_cursor", "")), ref);
            if (settled(state)) {
                settle(c, row, state, result);
            } else {
                update(c, "UPDATE harness_external_execution SET status=?,updated_at=? WHERE execution_ref=?", row.getString("status").equals("cancel_requested") ? "cancel_requested" : state, store.now(c), ref);
                update(c, "UPDATE harness_tool_job SET status=?,effect_status=? WHERE job_id=? AND actual_finished=0", state.equals("unknown") ? "unknown" : "external", state.equals("unknown") ? "unknown" : "none", row.getString("job_id"));
            }
            return null;
        });
    }

    /**
     * 校验并推进事件游标，向所属 run 追加 {@code external.events} 事件。
     *
     * @param ref    持久外部执行引用
     * @param fence  认领时取得的租约 fence
     * @param cursor 新事件游标
     * @param events 本次读取的事件数组
     * @throws StoreException 游标或事件数量/体积超出上限时抛出 {@code EXTERNAL_EVENTS_LIMIT}
     */
    public void cursor(String ref, long fence, String cursor, JSONArray events) {
        if (cursor.length() > 256 || events.length() > 100 || canonical(events).length() > 32768) {
            throw new StoreException("EXTERNAL_EVENTS_LIMIT");
        }
        store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            if (row == null || row.getLong("lease_fence") != fence || cursor.equals(row.optString("event_cursor", ""))) {
                return null;
            }
            update(c, "UPDATE harness_external_execution SET event_cursor=? WHERE execution_ref=?", cursor, ref);
            JSONObject run = first(rows(c, "SELECT * FROM harness_run WHERE run_id=?" + lock, row.getString("run_id")));
            store.emit(c, run, "external.events", new JSONObject()
                    .put("executionRef", ref)
                    .put("cursor", cursor)
                    .put("events", events), "broker");
            return null;
        });
    }

    /**
     * 幂等结算终态：写入结果与账本，累加外部等待时长，唤醒 run 并请求摘要。
     *
     * @param c      当前数据库连接
     * @param row    待结算的外部执行行
     * @param state  终态，取值为 {@code completed}/{@code cancelled}/{@code failed}
     * @param result 结算结果对象
     * @throws Exception 持久化或事件写入失败时抛出
     */
    private void settle(Connection c, JSONObject row, String state, JSONObject result) throws Exception {
        long now = store.now(c);
        update(c, "UPDATE harness_external_execution SET status=?,result_json=?,result_hash=?,updated_at=?,lease_until=0 WHERE execution_ref=?", state, canonical(result), hash(result), now, row.getString("execution_ref"));
        update(c, "UPDATE harness_tool_job SET status='finished',actual_finished=1,runner_finished=1,effect_status=?,result_json=?,finished_at=? WHERE job_id=? AND actual_finished=0", state.equals("completed") ? "completed" : "none", canonical(result), now, row.getString("job_id"));
        JSONObject run = first(rows(c, "SELECT * FROM harness_run WHERE run_id=?" + lock, row.getString("run_id")));
        if (first(rows(c, "SELECT COUNT(*) AS n FROM harness_external_execution WHERE run_id=? AND status NOT IN ('completed','cancelled','failed')", row.getString("run_id"))).getInt("n") == 0) {
            if (run.getLong("external_wait_started_at") > 0) {
                update(c, "UPDATE harness_run SET external_wait_accumulated_millis=external_wait_accumulated_millis+?,external_wait_started_at=0 WHERE run_id=?", Math.max(0, now - run.getLong("external_wait_started_at")), run.getString("run_id"));
            }
            if (run.getString("state").equals("waiting_external")) {
                MessageStore.endWait(store, c, run);
                update(c, "UPDATE harness_run SET state='running' WHERE run_id=?", run.getString("run_id"));
                run.put("state", "running");
            }
        }
        store.emit(c, run, "external." + state, new JSONObject()
                .put("executionRef", row.getString("execution_ref"))
                .put("resultHash", hash(result)), "broker");
        TaskStore.requestSummary(store, c, run, hash(result), "external." + state);
    }

    /**
     * 判断状态是否为不可再推进的终态。
     *
     * @param state 外部执行状态
     * @return true 表示已结算终态。
     */
    private static boolean settled(String state) {
        return Arrays.asList("completed", "cancelled", "failed").contains(state);
    }
}
