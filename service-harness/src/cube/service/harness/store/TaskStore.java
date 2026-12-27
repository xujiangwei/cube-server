/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.service.harness.store;

import cube.service.harness.execution.ModelProfiles;
import cube.service.harness.execution.TaskProtocol;
import cube.service.harness.runtime.ExecutionProfiles;
import cube.service.harness.runtime.RuntimeSupport;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static cube.service.harness.store.JdbcRunStore.*;

/**
 * 托管 Task 聚合根：以短事务维护计划、阶段保留、证据引用与预算账本。
 *
 * <p>关键设计点：
 * <ul>
 *   <li>任务状态与子目标推进由持久化租约 fence 串行化，崩溃后按原状态重放，不重复派发；</li>
 *   <li>模型阶段产出统一经 {@link TaskProtocol} 校验后才可改写计划或完成状态；</li>
 *   <li>未知模型效果与未知外部效果均保留物理容量，禁止自动补执行；</li>
 *   <li>单 run 历史数据经兼容投影接入，不调度规划器或后继 run。</li>
 * </ul>
 */
public final class TaskStore {

    /**
     * 底层 JDBC 存储，提供事务、行读取与 SQL 执行。
     */
    private final JdbcRunStore store;

    /**
     * MySQL 的行锁后缀；SQLite 为空字符串。
     */
    private final String lock;

    /**
     * 文件存储服务；为 null 表示该部署未启用受控文件访问。
     */
    private final FileStore files;

    /**
     * 以共享 JDBC 存储构造任务账本，不启用受控文件访问。
     *
     * @param store 底层 JDBC 存储，提供事务、行读取与 SQL 执行
     * @param mysql 是否为 MySQL 方言，决定行级锁定语句后缀
     */
    public TaskStore(JdbcRunStore store, boolean mysql) {
        this(store, mysql, null);
    }

    /**
     * 以共享 JDBC 存储与文件服务构造任务账本。
     *
     * @param store 底层 JDBC 存储，提供事务、行读取与 SQL 执行
     * @param mysql 是否为 MySQL 方言，决定行级锁定语句后缀
     * @param files 文件存储服务，可为 null 表示未启用受控文件访问
     */
    public TaskStore(JdbcRunStore store, boolean mysql, FileStore files) {
        this.store = store;
        lock = mysql ? " FOR UPDATE" : "";
        this.files = files;
    }

    /**
     * 为既有单 run 追加兼容性的单 run 任务投影，只同步状态与用量，不调度规划器或后继 run。
     *
     * @param c 当前数据库连接
     * @param run 单 run 行快照，会被就地写入 task_id
     * @param request run 创建请求，用于提取输入与摘要
     * @throws SQLException SQL 写入失败时抛出
     */
    static void attachSingleRun(Connection c, JSONObject run, JSONObject request) throws SQLException {
        if (!run.isNull("task_id") || run.getString("state").equals("task_control")) {
            return;
        }
        String runId = run.getString("run_id");
        String taskId = "single-" + runId;
        JSONObject input = request.optJSONObject("input");
        if (input == null) {
            input = new JSONObject().put("instruction", "Run " + runId)
                    .put("attachmentIds", new JSONArray());
        }
        JSONObject plan = new JSONObject().put("planVersion", 0)
                .put("subgoals", new JSONArray());
        JSONObject configuration = first(rows(c, "SELECT config_json FROM harness_run_config WHERE run_id=?", runId));
        long lifetime = 300000;
        if (configuration != null) {
            JSONObject execution = new JSONObject(configuration.getString("config_json")).optJSONObject("execution");
            if (execution != null && execution.has("executionLimits")) {
                lifetime = execution.getJSONObject("executionLimits").optLong("maxLifetimeMillis", lifetime);
            }
        }
        update(c, "INSERT INTO harness_task (task_id,tenant,subject_id,request_key,request_hash,state,version,event_seq,goal_json,plan_version,plan_json,memory_json,deadline_at,max_parallel,completion_json,created_at,updated_at,control_run_id,request_json,mode) VALUES (?,?,?,?,?,?,0,0,?,0,?,'{}',?,1,?,?,?,?,?,'single-run')",
                taskId, run.getString("tenant"), run.getString("subject_id"), taskId, hash(request),
                terminal(run.getString("state")) ? run.getString("state") : "running", canonical(input), canonical(plan),
                run.getLong("created_at") + lifetime, canonical(new JSONObject().put("status", "not-inferred")),
                run.getLong("created_at"), run.getLong("updated_at"), runId, canonical(request));
        update(c, "INSERT INTO harness_task_usage (task_id) VALUES (?)", taskId);
        update(c, "UPDATE harness_run SET task_id=? WHERE run_id=? AND task_id IS NULL", taskId, runId);
        run.put("task_id", taskId);
        syncSingleRun(c, run);
    }

    /**
     * 分批回填缺少任务投影的历史单 run，每批最多 256 条。
     *
     * @param c 当前数据库连接
     * @throws SQLException SQL 写入失败时抛出
     */
    static void backfillSingleRuns(Connection c) throws SQLException {
        JSONArray batch;
        do {
            batch = rows(c, "SELECT * FROM harness_run WHERE task_id IS NULL AND state<>'task_control' ORDER BY run_id LIMIT 256");
            for (Object raw : batch) {
                JSONObject run = (JSONObject) raw;
                JSONObject created = first(rows(c, "SELECT data_json FROM harness_event WHERE run_id=? AND event_type='run.created' ORDER BY event_seq LIMIT 1", run.getString("run_id")));
                attachSingleRun(c, run, created == null ? new JSONObject() : new JSONObject(created.getString("data_json")));
            }
        } while (batch.length() == 256);
    }

    /**
     * 将单 run 的状态、输入修订与轮次计数同步到其单 run 任务投影。
     *
     * @param c 当前数据库连接
     * @param run run 行快照
     * @throws SQLException SQL 写入失败时抛出
     */
    static void syncSingleRun(Connection c, JSONObject run) throws SQLException {
        if (run.isNull("task_id")) {
            return;
        }
        JSONObject task = first(rows(c, "SELECT * FROM harness_task WHERE task_id=? AND mode='single-run'", run.getString("task_id")));
        if (task == null) {
            return;
        }
        String taskId = task.getString("task_id");
        String state = terminal(run.getString("state")) ? run.getString("state") : "running";
        JSONObject completion = new JSONObject().put("status", "not-inferred")
                .put("runState", run.getString("state"));
        long sequence = task.getLong("event_seq") + 1;
        update(c, "UPDATE harness_task SET state=?,input_revision=?,completion_json=?,version=version+1,event_seq=?,updated_at=? WHERE task_id=?",
                state, run.getLong("input_revision"), canonical(completion), sequence, run.getLong("updated_at"), taskId);
        update(c, "INSERT INTO harness_task_event (task_id,event_seq,tenant,task_version,event_type,occurred_at,schema_version,data_json) VALUES (?,?,?,?,?,?,1,?)",
                taskId, sequence, task.getString("tenant"), task.getLong("version") + 1, "task.run.updated", run.getLong("updated_at"), canonical(snapshot(run)));
        JSONObject counts = first(rows(c, "SELECT (SELECT COUNT(*) FROM harness_round WHERE run_id=?) AS rounds,(SELECT COUNT(*) FROM harness_tool_call WHERE run_id=?) AS calls", run.getString("run_id"), run.getString("run_id")));
        update(c, "UPDATE harness_task_usage SET rounds=?,tool_calls=? WHERE task_id=?", counts.getLong("rounds"), counts.getLong("calls"), taskId);
    }

    /**
     * 返回指定租户当前未终态的托管任务数量。
     *
     * @param tenant 租户（域）标识
     * @return 活跃托管任务数。
     */
    public long active(String tenant) {
        return store.tx(c -> first(rows(c, "SELECT COUNT(*) AS n FROM harness_task WHERE tenant=? AND mode='managed' AND state NOT IN ('succeeded','failed','cancelled','timed_out')", tenant)).getLong("n"));
    }

    /**
     * 按幂等键查询既有托管任务，并校验请求摘要一致。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param key 任务幂等请求键
     * @param request 请求对象
     * @return 任务视图对象；不存在时返回 null。
     */
    public JSONObject find(String tenant, String subject, String key, JSONObject request) {
        return store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_task WHERE tenant=? AND subject_id=? AND request_key=?", id(tenant), id(subject), id(key)));
            if (row == null) {
                return null;
            }
            if (!hash(request).equals(row.getString("request_hash"))) {
                throw new StoreException("IDEMPOTENCY_CONFLICT");
            }
            return view(c, row);
        });
    }

    /**
     * 在独立事务中创建托管任务并绑定控制 run。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param key 任务幂等请求键
     * @param request 请求对象
     * @param controlRun 控制 run 标识
     * @return 新创建或幂等重放的任务视图对象。
     */
    public JSONObject create(String tenant, String subject, String key, JSONObject request, String controlRun) {
        return store.tx(c -> create(c, tenant, subject, key, request, controlRun));
    }

    /**
     * 在给定事务中创建托管任务；重复幂等键原样重放，摘要冲突或策略缺失直接拒绝。
     *
     * @param c 当前数据库连接
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param key 任务幂等请求键
     * @param request 请求对象
     * @param controlRun 控制 run 标识
     * @return 新创建或幂等重放的任务视图对象。
     * @throws SQLException SQL 写入失败时抛出
     */
    JSONObject create(Connection c, String tenant, String subject, String key, JSONObject request, String controlRun) throws SQLException {
        JSONObject prior = first(rows(c, "SELECT * FROM harness_task WHERE tenant=? AND subject_id=? AND request_key=?" + lock, id(tenant), id(subject), id(key)));
        if (prior != null) {
            if (!hash(request).equals(prior.getString("request_hash"))) {
                throw new StoreException("IDEMPOTENCY_CONFLICT");
            }
            return view(c, prior);
        }
        JSONObject control = store.run(c, tenant, subject, controlRun, true);
        if (!control.getString("state").equals("task_control")) {
            throw new StoreException("TASK_CONTROL_INVALID");
        }
        JSONObject policy = pinned(c, controlRun).optJSONObject("taskLimits");
        if (policy == null) {
            throw new StoreException("TASK_POLICY_MIGRATION_REQUIRED");
        }
        JSONObject requested = request.optJSONObject("budget");
        if (requested == null) {
            requested = new JSONObject();
        }
        long now = store.now(c);
        String taskId = UUID.randomUUID().toString();
        long deadline = now + Math.min(request.optLong("deadlineMillis", 86400000), policy.optLong("wallMillis", 86400000));
        JSONObject memory = new JSONObject().put("goal", request.getJSONObject("input"))
                .put("constraints", new JSONArray())
                .put("inputs", new JSONArray())
                .put("completed", new JSONArray())
                .put("openItems", new JSONArray());
        String parent = request.optString("parentTaskId", "");
        if (!parent.isEmpty() && !terminal(task(c, tenant, subject, parent, true).getString("state"))) {
            throw new StoreException("TASK_PARENT_ACTIVE");
        }
        update(c, "INSERT INTO harness_task (task_id,tenant,subject_id,request_key,request_hash,state,version,event_seq,goal_json,plan_version,plan_json,memory_json,input_revision,deadline_at,max_parallel,recovery_attempts,completion_json,created_at,updated_at,control_run_id,request_json,parent_task_id,budget_rounds,budget_tool_calls,budget_planning_calls,budget_summary_calls,budget_active_millis,budget_input_bytes) VALUES (?,?,?,?,?,'planning',0,0,?,0,?,?,0,?,?,0,?,?,?,?,?,?,?,?,?,?,?,?)",
                taskId, tenant, subject, key, hash(request), canonical(request.getJSONObject("input")),
                canonical(new JSONObject().put("planVersion", 0)
                        .put("subgoals", new JSONArray())), canonical(memory), deadline,
                request.optInt("maxParallel", 2), canonical(new JSONObject().put("status", "in_progress")), now, now, controlRun, canonical(request), parent.isEmpty() ? null : parent,
                limit(requested, policy, "rounds", 256), limit(requested, policy, "toolCalls", 1024), limit(requested, policy, "planningCalls", 16),
                limit(requested, policy, "summaryCalls", 32), limit(requested, policy, "activeMillis", 21600000),
                Math.min(262144, Math.min(requested.optLong("inputBytes", 131072), policy.optLong("inputBytes", 262144))));
        update(c, "INSERT INTO harness_task_usage (task_id) VALUES (?)", taskId);
        update(c, "UPDATE harness_run SET task_id=? WHERE run_id=?", taskId, controlRun);
        retain(c, taskId, deadline + 86400000);
        update(c, "UPDATE harness_file_pin SET expires_at=CASE WHEN expires_at<? THEN ? ELSE expires_at END WHERE run_id=?", deadline + 86400000, deadline + 86400000, controlRun);
        inherit(c, taskId, parent, request.optJSONArray("evidenceReferences"), tenant, subject, now);
        JSONObject task = task(c, tenant, subject, taskId, true);
        event(c, task, "task.created", new JSONObject().put("goal", request.getJSONObject("input")));
        return view(c, task);
    }

    /**
     * 取请求值、租户策略值与默认上限三者中的最小值。
     *
     * @param request 请求对象
     * @param policy 租户任务策略
     * @param name 限额字段名
     * @param value 默认上限值
     * @return 生效的限额值。
     */
    private static long limit(JSONObject request, JSONObject policy, String name, long value) {
        return Math.min(value, Math.min(request.optLong(name, value), policy.optLong(name, value)));
    }

    /**
     * 从父任务已完成的证据中复制被引用的证据到新任务。
     *
     * @param c 当前数据库连接
     * @param taskId 托管任务标识
     * @param parent 父任务标识，空字符串表示无父任务
     * @param references 待继承的证据引用数组，可为 null
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param now 当前毫秒时间戳
     * @throws SQLException SQL 写入失败或引用非法时抛出
     */
    private void inherit(Connection c, String taskId, String parent, JSONArray references, String tenant, String subject, long now) throws SQLException {
        if (references == null) {
            return;
        }
        if (parent.isEmpty() && references.length() > 0) {
            throw new StoreException("TASK_EVIDENCE_PARENT_REQUIRED");
        }
        for (Object raw : references) {
            JSONObject ref = (JSONObject) raw;
            JSONObject evidence = first(rows(c, "SELECT e.* FROM harness_task_evidence e JOIN harness_task t ON t.task_id=e.task_id WHERE e.task_id=? AND e.run_id=? AND e.intent_id=? AND e.result_hash=? AND e.effect_state='completed' AND t.tenant=? AND t.subject_id=?",
                    parent, ref.getString("runId"), ref.getString("intent"), ref.getString("resultHash"), tenant, subject));
            if (evidence == null) {
                throw new StoreException("TASK_EVIDENCE_REFERENCE_INVALID");
            }
            update(c, "INSERT INTO harness_task_evidence (task_id,evidence_id,run_id,intent_id,result_hash,effect_state,input_revision,citation_json,created_at) VALUES (?,?,?,?,?,'completed',0,?,?)",
                    taskId, evidence.getString("evidence_id"), ref.getString("runId"), ref.getString("intent"), ref.getString("resultHash"), evidence.getString("citation_json"), now);
        }
    }

    /**
     * 查询最多 256 条待推进的托管任务候选，包含存在未决模型作业或子 run 的任务。
     *
     * @return 候选任务行数组（含 task_id、tenant、subject_id）。
     */
    public JSONArray candidates() {
        return store.tx(c -> rows(c, "SELECT t.task_id,t.tenant,t.subject_id FROM harness_task t WHERE t.mode='managed' AND (t.state NOT IN ('succeeded','failed','cancelled','timed_out','blocked') OR t.state='blocked' AND t.deadline_at<=? OR EXISTS (SELECT 1 FROM harness_model_job j WHERE j.run_id=t.control_run_id AND j.actual_finished=0) OR EXISTS (SELECT 1 FROM harness_task_run x JOIN harness_run r ON r.run_id=x.run_id WHERE x.task_id=t.task_id AND r.state NOT IN ('succeeded','failed','cancelled','timed_out'))) ORDER BY t.lease_until,t.updated_at,t.task_id LIMIT 256", store.now(c)));
    }

    /**
     * 带租约 fence 的可重放推进：结算阶段、累计预算、收集子任务并保留待启动的子 run 请求。
     *
     * <p>仅当前 owner 或无有效租约时可推进；终态与预算耗尽会级联取消未决作业。</p>
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @param owner 当前租约 owner 标识
     * @param capabilities 当前部署可用的能力集合
     * @return 含 starts、cancelRuns、fence 与 review 的推进结果；无推进权限时返回 null。
     */
    public JSONObject advance(String tenant, String subject, String taskId, String owner, Set<String> capabilities) {
        return store.tx(c -> {
            JSONObject task = task(c, tenant, subject, taskId, true);
            long now = store.now(c);
            if (task.getLong("lease_until") > now && !owner.equals(task.optString("lease_owner"))) {
                return null;
            }
            long fence = task.getLong("lease_fence") + 1;
            update(c, "UPDATE harness_task SET lease_owner=?,lease_fence=?,lease_until=? WHERE task_id=?", owner, fence, now + 30000, taskId);
            task.put("lease_owner", owner)
                    .put("lease_fence", fence);
            settleStages(c, task, capabilities);
            account(c, task, now);
            retain(c, taskId, task.getLong("deadline_at") + 86400000);
            if (!terminal(task.getString("state")) && task.getLong("deadline_at") <= now) {
                finish(c, task, "timed_out", "TASK_DEADLINE_EXCEEDED");
            }
            if (terminal(task.getString("state"))) {
                cancelJobs(c, task);
                return view(c, task).put("cancelRuns", currentRuns(c, taskId))
                        .put("fence", fence);
            }
            collectChildren(c, task);
            JSONObject usage = first(rows(c, "SELECT * FROM harness_task_usage WHERE task_id=?", taskId));
            if (usage.getLong("active_millis") >= task.getLong("budget_active_millis")) {
                finish(c, task, "failed", "TASK_BUDGET_EXHAUSTED");
            }
            if (terminal(task.getString("state"))) {
                return view(c, task).put("cancelRuns", currentRuns(c, taskId))
                        .put("fence", fence);
            }
            int active = activeChildren(c, taskId);
            boolean needsChild = first(rows(c, "SELECT COUNT(*) AS n FROM harness_task_subgoal WHERE task_id=? AND plan_version=? AND required=1 AND state<>'accepted'", taskId, task.getLong("plan_version"))).getInt("n") > 0;
            if (active == 0 && needsChild && (usage.getLong("rounds") >= task.getLong("budget_rounds") || usage.getLong("tool_calls") >= task.getLong("budget_tool_calls"))) {
                finish(c, task, "failed", "TASK_BUDGET_EXHAUSTED");
                return view(c, task).put("cancelRuns", currentRuns(c, taskId))
                        .put("fence", fence);
            }
            JSONObject stage = first(rows(c, "SELECT stage_id FROM harness_task_stage WHERE task_id=? AND status IN ('pending','review_ready')", taskId));
            JSONObject memory = new JSONObject(task.getString("memory_json"));
            if (stage == null && memory.optBoolean("summaryPending") && task.getLong("plan_version") > 0
                    && task.getInt("pending_replan") == 0 && !task.getString("state").equals("blocked")
                    && usage.getLong("summary_calls") < task.getLong("budget_summary_calls")) {
                String digest = hash(context(c, task));
                if (first(rows(c, "SELECT stage_id FROM harness_task_stage WHERE task_id=? AND purpose='task.summary' AND source_digest=?", taskId, digest)) == null) {
                    enqueueStage(c, task, "task.summary");
                    stage = first(rows(c, "SELECT stage_id FROM harness_task_stage WHERE task_id=? AND status='pending'", taskId));
                }
            }
            if (stage == null && active == 0 && task.getInt("pending_replan") != 0) {
                update(c, "UPDATE harness_task SET state='replanning',pending_replan=0 WHERE task_id=?", taskId);
                task.put("state", "replanning")
                        .put("pending_replan", 0);
            }
            String state = task.getString("state");
            if (stage == null && active == 0 && Arrays.asList("planning", "replanning", "reviewing").contains(state)) {
                enqueueStage(c, task, state.equals("planning") ? "task.plan" : state.equals("replanning") ? "task.replan" : "task.review");
            }
            JSONArray starts = new JSONArray();
            if (stage == null && task.getString("state").equals("running") && task.getInt("pending_replan") == 0) {
                JSONArray goals = rows(c, "SELECT * FROM harness_task_subgoal WHERE task_id=? AND plan_version=? ORDER BY subgoal_id", taskId, task.getLong("plan_version"));
                Set<String> accepted = new HashSet<>();
                for (Object raw : goals) {
                    JSONObject goal = (JSONObject) raw;
                    if (goal.getString("state").equals("accepted")) {
                        accepted.add(goal.getString("subgoal_id"));
                    }
                }
                for (Object raw : goals) {
                    JSONObject goal = (JSONObject) raw;
                    String gs = goal.getString("state");
                    if (gs.equals("starting")) {
                        starts.put(childRequest(task, goal));
                    }
                    else if (gs.equals("pending") && active < task.getInt("max_parallel") && accepted.containsAll(RuntimeSupport.strings(new JSONArray(goal.getString("dependencies_json"))))) {
                        update(c, "UPDATE harness_task_subgoal SET state='starting',updated_at=? WHERE task_id=? AND subgoal_id=?", now, taskId, goal.getString("subgoal_id"));
                        starts.put(childRequest(task, goal));
                        active++;
                    }
                }
                boolean complete = goals.length() > 0;
                for (Object raw : goals) {
                    JSONObject goal = (JSONObject) raw;
                    if (goal.getInt("required") == 1 && !goal.getString("state").equals("accepted")) {
                        complete = false;
                    }
                }
                if (complete && active == 0 && starts.length() == 0) {
                    update(c, "UPDATE harness_task SET state='reviewing' WHERE task_id=?", taskId);
                    task.put("state", "reviewing");
                    event(c, task, "task.review.requested", new JSONObject());
                }
            }
            JSONObject result = view(c, task).put("starts", starts)
                    .put("fence", fence);
            JSONObject review = first(rows(c, "SELECT outcome_json FROM harness_task_stage WHERE task_id=? AND purpose='task.review' AND status='review_ready' ORDER BY created_at DESC LIMIT 1", taskId));
            if (review != null) {
                result.put("review", new JSONObject(review.getString("outcome_json")).getJSONObject("decision"));
            }
            return result;
        });
    }

    /**
     * 构造子 run 创建请求，继承原任务的模型、运行时与技能声明。
     *
     * @param task 任务行快照
     * @param goal 处于 starting 状态的子目标行
     * @return 含 key 与 request 的子 run 启动描述。
     */
    private JSONObject childRequest(JSONObject task, JSONObject goal) {
        JSONObject original = new JSONObject(task.getString("request_json"));
        JSONObject child = new JSONObject().put("input", new JSONObject(goal.getString("objective_json")))
                .put("taskId", task.getString("task_id"))
                .put("subgoalId", goal.getString("subgoal_id"));
        for (String field : Arrays.asList("model", "runtime", "skills")) {
            if (original.has(field)) {
                child.put(field, original.get(field));
            }
        }
        return new JSONObject().put("key", childKey(task, goal))
                .put("request", child);
    }

    /**
     * 按任务、子目标、计划版本与代数计算子 run 的确定性幂等键。
     *
     * @param task 任务行快照
     * @param goal 子目标行
     * @return 子 run 幂等键。
     */
    private static String childKey(JSONObject task, JSONObject goal) {
        return "task-child-" + hash(new JSONArray().put(task.getString("task_id"))
                .put(goal.getString("subgoal_id"))
                .put(goal.getLong("plan_version"))
                .put(goal.getInt("generation")));
    }

    /**
     * 在 run 创建事务内校验预留并绑定子 run 到子目标，发布 run.created 之前调用。
     *
     * @param store 底层 JDBC 存储，提供事务、行读取与 SQL 执行
     * @param c 当前数据库连接
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param key 子 run 幂等请求键
     * @param runId 新建子 run 标识
     * @param request 请求对象
     * @throws SQLException SQL 写入失败或校验冲突时抛出
     */
    static void bindChild(JdbcRunStore store, Connection c, String tenant, String subject, String key, String runId, JSONObject request) throws SQLException {
        if (!request.has("taskId") && !request.has("subgoalId")) {
            return;
        }
        if (!request.has("taskId") || !request.has("subgoalId")) {
            throw new StoreException("TASK_SUBGOAL_REQUIRED");
        }
        TaskStore tasks = new TaskStore(store, store.mysql());
        JSONObject task = tasks.task(c, tenant, subject, request.getString("taskId"), true);
        JSONObject goal = first(rows(c, "SELECT * FROM harness_task_subgoal WHERE task_id=? AND subgoal_id=?" + tasks.lock, request.getString("taskId"), request.getString("subgoalId")));
        if (goal == null) {
            throw new StoreException("TASK_SUBGOAL_NOT_FOUND");
        }
        if (!task.getString("state").equals("running") || task.getInt("pending_replan") != 0 || task.getLong("deadline_at") <= store.now(c)
                || !goal.getString("state").equals("starting") || goal.getLong("plan_version") != task.getLong("plan_version") || !childKey(task, goal).equals(key)) {
            throw new StoreException("TASK_RESERVATION_STALE");
        }
        if (!hash(request.getJSONObject("input")).equals(hash(new JSONObject(goal.getString("objective_json"))))) {
            throw new StoreException("TASK_SUBGOAL_INPUT_MISMATCH");
        }
        update(c, "INSERT INTO harness_task_run (task_id,subgoal_id,run_id,generation,plan_version,request_key,created_at) VALUES (?,?,?,?,?,?,?)", task.getString("task_id"), goal.getString("subgoal_id"), runId, goal.getInt("generation"), goal.getLong("plan_version"), key, store.now(c));
        update(c, "UPDATE harness_run SET task_id=?,subgoal_id=?,plan_version=? WHERE run_id=?", task.getString("task_id"), goal.getString("subgoal_id"), task.getLong("plan_version"), runId);
        update(c, "UPDATE harness_task_subgoal SET state='running',current_run_id=?,updated_at=? WHERE task_id=? AND subgoal_id=?", runId, store.now(c), task.getString("task_id"), goal.getString("subgoal_id"));
        tasks.event(c, task, "task.subgoal.started", new JSONObject().put("subgoalId", goal.getString("subgoal_id"))
                .put("runId", runId)
                .put("generation", goal.getInt("generation")));
    }

    /**
     * 构造子 run 的配置 pin，注入任务上下文并收紧输入字节与重复调用预算。
     *
     * @param c 当前数据库连接
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param request 子 run 创建请求，须含 taskId
     * @return 子 run 配置 pin 对象。
     * @throws SQLException SQL 读取失败或任务不存在时抛出
     */
    public JSONObject childPin(Connection c, String tenant, String subject, JSONObject request) throws SQLException {
        JSONObject task = task(c, tenant, subject, request.getString("taskId"), true);
        JSONObject continuity = context(c, task);
        if (!task.isNull("summary_json")) {
            continuity.put("summary", new JSONObject(task.getString("summary_json")));
        }
        JSONObject pin = pinned(c, task.getString("control_run_id")).put("taskContext", continuity);
        JSONObject policy = ExecutionProfiles.execution(pin).getJSONObject("contextPolicy");
        policy.put("maxInputBytes", Math.min(policy.getInt("maxInputBytes"), task.getInt("budget_input_bytes")));
        policy.put("taskState", true);
        JSONObject limits = ExecutionProfiles.execution(pin).getJSONObject("executionLimits");
        int repeatedCalls = limits.optInt("maxRepeatedCalls", 3);
        limits.put("maxRepeatedCalls", repeatedCalls > 0 ? Math.min(3, repeatedCalls) : 3);
        return pin;
    }

    /**
     * 在源检查点登记有界摘要请求，不中断运行中的子任务。
     *
     * @param store 底层 JDBC 存储，提供事务、行读取与 SQL 执行
     * @param c 当前数据库连接
     * @param run run 行快照
     * @param digest 源快照摘要
     * @param reason 摘要触发来源
     * @throws SQLException SQL 写入失败时抛出
     */
    static void requestSummary(JdbcRunStore store, Connection c, JSONObject run, String digest, String reason) throws SQLException {
        if (run.isNull("task_id")) {
            return;
        }
        TaskStore tasks = new TaskStore(store, store.mysql());
        JSONObject task = tasks.task(c, run.getString("tenant"), run.getString("subject_id"), run.getString("task_id"), true);
        if (!task.getString("mode").equals("managed") || terminal(task.getString("state"))) {
            return;
        }
        JSONObject memory = new JSONObject(task.getString("memory_json"));
        JSONArray checkpoints = memory.optJSONArray("checkpoints");
        if (checkpoints == null) {
            checkpoints = new JSONArray();
        }
        for (Object raw : checkpoints) {
            JSONObject checkpoint = (JSONObject) raw;
            if (digest.equals(checkpoint.getString("digest")) && run.getString("run_id").equals(checkpoint.getString("runId"))) {
                return;
            }
        }
        checkpoints.put(new JSONObject()
                .put("runId", run.getString("run_id"))
                .put("digest", digest)
                .put("reason", reason));
        if (checkpoints.length() > 64) {
            checkpoints.remove(0);
        }
        memory.put("checkpoints", checkpoints)
                .put("summaryPending", true);
        update(c, "UPDATE harness_task SET memory_json=? WHERE task_id=?", canonical(memory), task.getString("task_id"));
        tasks.event(c, task, "task.summary.requested", new JSONObject().put("runId", run.getString("run_id"))
                .put("sourceDigest", digest)
                .put("reason", reason));
    }

    /**
     * 检查 run 关联任务是否允许进入新一轮。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param runId run 标识
     * @return 阻塞错误码；空字符串表示允许推进。
     */
    public String checkpoint(String tenant, String subject, String runId) {
        return store.tx(c -> {
            JSONObject run = store.run(c, tenant, subject, runId, false);
            if (run.isNull("task_id") || run.getString("state").equals("task_control")) {
                return "";
            }
            JSONObject task = task(c, tenant, subject, run.getString("task_id"), false);
            if (!task.getString("mode").equals("managed")) {
                return "";
            }
            if (terminal(task.getString("state"))) {
                return "TASK_STOPPED";
            }
            if (task.getString("state").equals("blocked")) {
                return "TASK_BLOCKED";
            }
            if (task.getInt("pending_replan") != 0) {
                return "TASK_REPLAN_CHECKPOINT";
            }
            if (task.getLong("deadline_at") <= store.now(c)) {
                return "TASK_DEADLINE_EXCEEDED";
            }
            JSONObject usage = first(rows(c, "SELECT * FROM harness_task_usage WHERE task_id=?", task.getString("task_id")));
            if (usage.getLong("active_millis") >= task.getLong("budget_active_millis")) {
                return "TASK_BUDGET_EXHAUSTED";
            }
            return "";
        });
    }

    /**
     * 在权威意图写入事务内预留轮次或工具调用计数，并累计请求输入字节。
     *
     * @param store 底层 JDBC 存储，提供事务、行读取与 SQL 执行
     * @param c 当前数据库连接
     * @param run run 行快照
     * @param kind 入账类别，取值为 round 或 tool
     * @param payload 含 request 的入账载荷
     * @throws SQLException SQL 写入失败或预算拒绝时抛出
     */
    static void admit(JdbcRunStore store, Connection c, JSONObject run, String kind, JSONObject payload) throws SQLException {
        if (run.isNull("task_id")) {
            return;
        }
        JSONObject task = first(rows(c, "SELECT * FROM harness_task WHERE task_id=?" + (store.mysql() ? " FOR UPDATE" : ""), run.getString("task_id")));
        if (task == null || !task.optString("mode").equals("managed")) {
            return;
        }
        if (terminal(task.getString("state")) || task.getLong("deadline_at") <= store.now(c)) {
            throw new StoreException("TASK_DEADLINE_EXCEEDED");
        }
        if (task.getString("state").equals("blocked")) {
            throw new StoreException("TASK_BLOCKED");
        }
        if (task.getInt("pending_replan") != 0) {
            throw new StoreException("TASK_REPLAN_CHECKPOINT");
        }
        String column = kind.equals("round") ? "rounds" : "tool_calls";
        String budget = kind.equals("round") ? "budget_rounds" : "budget_tool_calls";
        JSONObject usage = first(rows(c, "SELECT * FROM harness_task_usage WHERE task_id=?", task.getString("task_id")));
        if (usage.getLong(column) >= task.getLong(budget) || usage.getLong("active_millis") >= task.getLong("budget_active_millis")) {
            throw new StoreException("TASK_BUDGET_EXHAUSTED");
        }
        long bytes = kind.equals("round") ? canonical(payload.getJSONObject("request")).getBytes(StandardCharsets.UTF_8).length : 0;
        update(c, "UPDATE harness_task_usage SET " + column + "=" + column + "+1,input_bytes=input_bytes+? WHERE task_id=?", bytes, task.getString("task_id"));
    }

    /**
     * 校验阶段预算与请求体积后入队一个模型阶段作业。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @param purpose 阶段用途
     * @throws SQLException SQL 写入失败或校验拒绝时抛出
     */
    private void enqueueStage(Connection c, JSONObject task, String purpose) throws SQLException {
        String taskId = task.getString("task_id");
        int used = first(rows(c, "SELECT COUNT(*) AS n FROM harness_task_stage WHERE task_id=? AND purpose=?", taskId, purpose)).getInt("n");
        int maximum = purpose.equals("task.plan") ? 4 : purpose.equals("task.replan") ? 8 : purpose.equals("task.review") ? 4 : 32;
        JSONObject usage = first(rows(c, "SELECT * FROM harness_task_usage WHERE task_id=?", taskId));
        String counter = purpose.equals("task.summary") ? "summary_calls" : "planning_calls";
        if (used >= maximum || usage.getLong(counter) >= task.getLong(purpose.equals("task.summary") ? "budget_summary_calls" : "budget_planning_calls")) {
            finish(c, task, "blocked", "TASK_PHASE_BUDGET_EXHAUSTED");
            return;
        }
        JSONObject pin = pinned(c, task.getString("control_run_id"));
        JSONObject context = context(c, task);
        int sequence = task.getInt("stage_sequence") + 1;
        String stage = "task-stage-" + sequence;
        String source = hash(context);
        JSONObject model = pin.getJSONObject("model");
        JSONObject execution = ExecutionProfiles.execution(pin);
        JSONObject generation = model.optJSONObject("generation");
        JSONObject request = new JSONObject().put("purpose", purpose)
                .put("taskId", taskId)
                .put("planVersion", task.getLong("plan_version"))
                .put("phaseSequence", used + 1)
                .put("inputRevision", task.getLong("input_revision"))
                .put("sourceDigest", source)
                .put("taskContext", context)
                .put("responseSchema", TaskProtocol.schema(purpose))
                .put("generation", new JSONObject(generation == null ? "{}" : generation.toString())
                .put("maxRepairs", 0))
                .put("maxRepairs", 0)
                .put("outputReserve", execution.getJSONObject("contextPolicy").getLong("outputReserve"));
        TaskProtocol.validateRequest(purpose, request);
        int maximumBytes = Math.min(task.getInt("budget_input_bytes"), execution.getJSONObject("contextPolicy").getInt("maxInputBytes"));
        if (canonical(request).getBytes(StandardCharsets.UTF_8).length > maximumBytes) {
            finish(c, task, "blocked", "TASK_CONTEXT_TOO_LARGE");
            return;
        }
        String runId = task.getString("control_run_id");
        String intentHash = hash(request);
        String job = hash(new JSONArray().put(runId)
                .put(stage)
                .put(1));
        long now = store.now(c);
        update(c, "UPDATE harness_run SET input_revision=?,fence=? WHERE run_id=?", task.getLong("input_revision"), task.getLong("lease_fence"), runId);
        update(c, "INSERT INTO harness_round (run_id,intent_id,attempt,tenant,intent_hash,payload_json,origin_fence,status,input_revision,admitted_at) VALUES (?,?,1,?,?,?,?,'pending',?,?)", runId, stage, task.getString("tenant"), intentHash, canonical(new JSONObject().put("request", request)), task.getLong("lease_fence"), task.getLong("input_revision"), now);
        update(c, "INSERT INTO harness_usage (run_id,round_id,attempt,tenant,estimated_input,estimated_output,revision) VALUES (?,?,1,?,?,?,0)", runId, stage, task.getString("tenant"), canonical(request).getBytes(StandardCharsets.UTF_8).length, request.getLong("outputReserve"));
        update(c, "INSERT INTO harness_model_job (job_id,run_id,tenant,subject_id,round_id,attempt,origin_fence,intent_hash,model_id,profile_digest,request_hash,request_json,status,actual_finished,cancel_requested,created_at,purpose,required_capability) VALUES (?,?,?,?,?,1,?,?,?,?,?,?,'queued',0,0,?,?,?)",
                job, runId, task.getString("tenant"), task.getString("subject_id"), stage, task.getLong("lease_fence"), intentHash, model.getString("id"), ModelProfiles.adapterDigest(model.optString("adapter", "scripted")), hash(request), canonical(request), now, purpose, TaskProtocol.capability(purpose));
        update(c, "INSERT INTO harness_task_stage (task_id,stage_id,purpose,plan_version,input_revision,source_digest,job_id,status,created_at) VALUES (?,?,?,?,?,?,?,'pending',?)", taskId, stage, purpose, task.getLong("plan_version"), task.getLong("input_revision"), source, job, now);
        update(c, "UPDATE harness_task_usage SET " + counter + "=" + counter + "+1 WHERE task_id=?", taskId);
        update(c, "UPDATE harness_task SET stage_sequence=? WHERE task_id=?", sequence, taskId);
        task.put("stage_sequence", sequence);
        if (purpose.equals("task.summary")) {
            JSONObject memory = new JSONObject(task.getString("memory_json")).put("summaryPending", false);
            update(c, "UPDATE harness_task SET memory_json=? WHERE task_id=?", canonical(memory), taskId);
            task.put("memory_json", canonical(memory));
        }
        event(c, task, "task.phase.started", new JSONObject().put("purpose", purpose)
                .put("stageId", stage)
                .put("jobId", job)
                .put("sourceDigest", source));
    }

    /**
     * 结算待处理的模型阶段作业，按产出应用计划、复核或摘要。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @param capabilities 当前部署可用的能力集合
     * @throws SQLException SQL 写入失败时抛出
     */
    private void settleStages(Connection c, JSONObject task, Set<String> capabilities) throws SQLException {
        JSONArray stages = rows(c, "SELECT s.*,j.actual_finished,j.status AS job_status,j.outcome_json AS job_outcome FROM harness_task_stage s JOIN harness_model_job j ON j.job_id=s.job_id WHERE s.task_id=? AND s.status='pending' ORDER BY s.created_at", task.getString("task_id"));
        for (Object raw : stages) {
            JSONObject stage = (JSONObject) raw;
            if (stage.getInt("actual_finished") == 0) {
                if (stage.getString("job_status").equals("unknown") && !terminal(task.getString("state"))) {
                    finish(c, task, "failed", "TASK_MODEL_EFFECT_UNKNOWN");
                }
                continue;
            }
            JSONObject outcome = new JSONObject(stage.getString("job_outcome"));
            String purpose = stage.getString("purpose");
            update(c, "UPDATE harness_task_stage SET status='settled',outcome_json=?,completed_at=? WHERE task_id=? AND stage_id=?", canonical(outcome), store.now(c), task.getString("task_id"), stage.getString("stage_id"));
            JSONObject job = first(rows(c, "SELECT run_id,round_id FROM harness_model_job WHERE job_id=?", stage.getString("job_id")));
            update(c, "UPDATE harness_round SET status='confirmed',result_json=?,result_hash=? WHERE run_id=? AND intent_id=? AND attempt=1", canonical(outcome), hash(outcome), job.getString("run_id"), job.getString("round_id"));
            JSONObject usage = outcome.optJSONObject("usage");
            if (usage != null) {
                update(c, "UPDATE harness_usage SET actual_input=?,actual_output=?,revision=revision+1 WHERE run_id=? AND round_id=? AND attempt=1 AND actual_input IS NULL", usage.getLong("input"), usage.getLong("output"), job.getString("run_id"), job.getString("round_id"));
            }
            if (terminal(task.getString("state")) || task.getString("state").equals("blocked")) {
                continue;
            }
            if (stage.getLong("input_revision") != task.getLong("input_revision") || stage.getLong("plan_version") != task.getLong("plan_version")) {
                event(c, task, "task.phase.obsolete", new JSONObject().put("stageId", stage.getString("stage_id")));
                continue;
            }
            try {
                if (!outcome.getString("status").equals("success")) {
                    throw new StoreException(outcome.optString("errorCode", "TASK_PHASE_FAILED"));
                }
                JSONObject decision = outcome.getJSONObject("decision");
                TaskProtocol.validate(purpose, decision);
                if (purpose.equals("task.plan") || purpose.equals("task.replan")) {
                    JSONObject plan = purpose.equals("task.plan") ? TaskProtocol.plan(decision, 1, capabilities) : TaskProtocol.replan(new JSONObject(task.getString("plan_json")), decision, capabilities);
                    applyPlan(c, task, plan, purpose, stage.getString("source_digest"));
                    if (purpose.equals("task.replan")) {
                        for (Object action : decision.getJSONArray("recoveryActions")) {
                            if (((JSONObject) action).getString("action").equals("wait_user")) {
                                finish(c, task, "blocked", "TASK_USER_INPUT_REQUIRED");
                            }
                        }
                    }
                } else if (purpose.equals("task.review")) {
                    validateReferences(c, task, decision.getJSONArray("evidence"));
                    JSONObject completion = new JSONObject().put("status", "in_progress")
                            .put("review", decision);
                    update(c, "UPDATE harness_task SET completion_json=? WHERE task_id=?", canonical(completion), task.getString("task_id"));
                    task.put("completion_json", canonical(completion));
                    if (decision.getString("verdict").equals("satisfied") && decision.getString("nextAction").equals("complete") && decision.getJSONArray("missingEvidence").length() == 0) {
                        update(c, "UPDATE harness_task_stage SET status='review_ready' WHERE task_id=? AND stage_id=?", task.getString("task_id"), stage.getString("stage_id"));
                    }
                    else if (decision.getString("nextAction").equals("replan")) {
                        update(c, "UPDATE harness_task SET state='replanning' WHERE task_id=?", task.getString("task_id"));
                        task.put("state", "replanning");
                    } else {
                        finish(c, task, "blocked", "TASK_REVIEW_MISSING_EVIDENCE");
                    }
                } else {
                    if (!stage.getString("source_digest").equals(decision.getString("sourceDigest"))) {
                        throw new StoreException("TASK_SUMMARY_SOURCE_MISMATCH");
                    }
                    validateReferences(c, task, decision.getJSONArray("evidence"));
                    update(c, "UPDATE harness_task SET summary_json=? WHERE task_id=?", canonical(decision), task.getString("task_id"));
                    task.put("summary_json", canonical(decision));
                }
                event(c, task, "task.phase.completed", new JSONObject().put("purpose", purpose)
                        .put("stageId", stage.getString("stage_id")));
            } catch (RuntimeException error) {
                String code = error instanceof StoreException ? ((StoreException) error).code : "TASK_PHASE_SCHEMA_INVALID";
                update(c, "UPDATE harness_task SET last_error_json=? WHERE task_id=?", canonical(new JSONObject().put("errorCode", code)), task.getString("task_id"));
                task.put("last_error_json", canonical(new JSONObject()
                        .put("errorCode", code)));
                event(c, task, "task.phase.rejected", new JSONObject().put("purpose", purpose)
                        .put("errorCode", code));
                if (purpose.equals("task.summary")) {
                    event(c, task, "task.summary.fallback", new JSONObject().put("sourceDigest", stage.getString("source_digest")));
                }
            }
        }
    }

    /**
     * 校验并应用计划：防重复策略、核对附件与预算、更新子目标与计划版本。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @param plan 待应用的计划对象
     * @param source 触发来源阶段
     * @param digest 计划来源摘要
     * @throws SQLException SQL 写入失败或校验拒绝时抛出
     */
    private void applyPlan(Connection c, JSONObject task, JSONObject plan, String source, String digest) throws SQLException {
        String taskId = task.getString("task_id");
        String strategy = TaskProtocol.fingerprint(plan);
        String fingerprint = hash(new JSONObject().put("plan", strategy)
                .put("inputRevision", task.getLong("input_revision"))
                .put("evidence", evidenceReferences(c, taskId))
                .put("error", task.optString("last_error_json", "")));
        JSONObject previousPlan = first(rows(c, "SELECT input_revision FROM harness_task_plan WHERE task_id=? AND plan_version=?", taskId, task.getLong("plan_version")));
        boolean revised = previousPlan != null && previousPlan.getLong("input_revision") < task.getLong("input_revision");
        if (source.equals("task.replan") && strategy.equals(task.optString("normalized_fingerprint")) && !revised) {
            finish(c, task, "blocked", "TASK_REPEATED_PLAN");
            return;
        }
        Set<String> attachments = new HashSet<>(RuntimeSupport.strings(new JSONObject(task.getString("goal_json")).getJSONArray("attachmentIds")));
        JSONObject memory = new JSONObject(task.getString("memory_json"));
        for (Object raw : memory.getJSONArray("inputs")) {
            attachments.addAll(RuntimeSupport.strings(((JSONObject) raw).getJSONObject("input").getJSONArray("attachmentIds")));
        }
        for (Object raw : plan.getJSONArray("subgoals")) {
            if (!attachments.containsAll(RuntimeSupport.strings(((JSONObject) raw).getJSONObject("objective").getJSONArray("attachmentIds")))) {
                throw new StoreException("TASK_ATTACHMENT_NOT_BOUND");
            }
        }
        JSONObject budget = plan.getJSONObject("budget");
        if (budget.getLong("rounds") > task.getLong("budget_rounds") || budget.getLong("toolCalls") > task.getLong("budget_tool_calls") || budget.getLong("activeMillis") > task.getLong("budget_active_millis")) {
            throw new StoreException("TASK_PLAN_BUDGET_INVALID");
        }
        if (first(rows(c, "SELECT fingerprint FROM harness_task_plan WHERE task_id=? AND fingerprint=?", taskId, fingerprint)) != null) {
            finish(c, task, "blocked", "TASK_REPEATED_PLAN");
            return;
        }
        Map<String, JSONObject> goals = new HashMap<>();
        for (Object raw : plan.getJSONArray("subgoals")) {
            goals.put(((JSONObject) raw).getString("id"), (JSONObject) raw);
        }
        JSONArray existing = rows(c, "SELECT * FROM harness_task_subgoal WHERE task_id=?", taskId);
        long now = store.now(c);
        for (Object raw : existing) {
            JSONObject old = (JSONObject) raw;
            if (!goals.containsKey(old.getString("subgoal_id"))) {
                update(c, "UPDATE harness_task_subgoal SET state='superseded',updated_at=? WHERE task_id=? AND subgoal_id=?", now, taskId, old.getString("subgoal_id"));
            }
        }
        for (JSONObject goal : goals.values()) {
            JSONObject old = first(rows(c, "SELECT * FROM harness_task_subgoal WHERE task_id=? AND subgoal_id=?", taskId, goal.getString("id")));
            boolean accepted = old != null && old.getString("state").equals("accepted") && !revised
                    && goalFingerprint(goal).equals(old.getString("strategy_fingerprint"));
            if (old == null) {
                update(c, "INSERT INTO harness_task_subgoal (task_id,subgoal_id,title,objective_json,dependencies_json,acceptance_json,capabilities_json,state,generation,recovery_attempts,plan_version,evidence_json,required,strategy_fingerprint,created_at,updated_at) VALUES (?,?,?,?,?,?,?,'pending',0,0,?,'[]',?,?,?,?)",
                        taskId, goal.getString("id"), goal.getString("title"), canonical(goal.getJSONObject("objective")), canonical(goal.getJSONArray("dependencies")), canonical(goal.getJSONObject("acceptance")), canonical(goal.getJSONArray("capabilities")), plan.getLong("planVersion"), goal.getBoolean("required") ? 1 : 0, goalFingerprint(goal), now, now);
            }
            else {
                update(c, "UPDATE harness_task_subgoal SET title=?,objective_json=?,dependencies_json=?,acceptance_json=?,capabilities_json=?,state=?,generation=generation+?,current_run_id=?,plan_version=?,required=?,strategy_fingerprint=?,updated_at=? WHERE task_id=? AND subgoal_id=?",
                        goal.getString("title"), canonical(goal.getJSONObject("objective")), canonical(goal.getJSONArray("dependencies")), canonical(goal.getJSONObject("acceptance")), canonical(goal.getJSONArray("capabilities")), accepted ? "accepted" : "pending", accepted ? 0 : 1, accepted ? old.opt("current_run_id") : null, plan.getLong("planVersion"), goal.getBoolean("required") ? 1 : 0, goalFingerprint(goal), now, taskId, goal.getString("id"));
            }
        }
        update(c, "INSERT INTO harness_task_plan (task_id,plan_version,source,input_revision,plan_json,evidence_summary_json,fingerprint,created_at) VALUES (?,?,?,?,?,?,?,?)", taskId, plan.getLong("planVersion"), source, task.getLong("input_revision"), canonical(plan), canonical(evidence(c, taskId)), fingerprint, now);
        update(c, "UPDATE harness_task SET plan_version=?,plan_json=?,normalized_fingerprint=?,progress_fingerprint=?,state='running',pending_replan=0 WHERE task_id=?", plan.getLong("planVersion"), canonical(plan), strategy, fingerprint, taskId);
        task.put("plan_version", plan.getLong("planVersion"))
                .put("plan_json", canonical(plan))
                .put("normalized_fingerprint", strategy)
                .put("state", "running")
                .put("pending_replan", 0);
        updateMemoryCheckpoint(c, task);
        event(c, task, "task.plan.accepted", new JSONObject().put("plan", plan)
                .put("sourceDigest", digest)
                .put("fingerprint", fingerprint));
    }

    /**
     * 计算单个子目标的策略指纹。
     *
     * @param goal 计划中的子目标对象
     * @return 子目标策略指纹。
     */
    private static String goalFingerprint(JSONObject goal) {
        return TaskProtocol.fingerprint(new JSONObject().put("subgoals", new JSONArray()
                .put(goal)));
    }

    /**
     * 判断任务状态是否已进入终态。
     *
     * @param state 任务状态
     * @return true 表示已终态。
     */
    public static boolean terminal(String state) {
        return Arrays.asList("succeeded", "failed", "cancelled", "timed_out").contains(state);
    }

    /**
     * 按可信身份读取任务行，必要时加行锁。
     *
     * @param c 当前数据库连接
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @param write 是否对任务行加写锁
     * @return 任务行对象。
     * @throws SQLException SQL 读取失败或任务不存在时抛出
     */
    private JSONObject task(Connection c, String tenant, String subject, String taskId, boolean write) throws SQLException {
        JSONObject row = first(rows(c, "SELECT * FROM harness_task WHERE task_id=? AND tenant=? AND subject_id=?" + (write ? lock : ""), id(taskId), id(tenant), id(subject)));
        if (row == null) {
            throw new StoreException("TASK_NOT_FOUND");
        }
        return row;
    }

    /**
     * 读取指定 run 的配置 pin。
     *
     * @param c 当前数据库连接
     * @param runId run 标识
     * @return 配置 pin 对象。
     * @throws SQLException SQL 读取失败或配置缺失时抛出
     */
    private JSONObject pinned(Connection c, String runId) throws SQLException {
        JSONObject row = first(rows(c, "SELECT config_json FROM harness_run_config WHERE run_id=?", runId));
        if (row == null) {
            throw new StoreException("TASK_CONFIGURATION_MISSING");
        }
        return new JSONObject(row.getString("config_json"));
    }

    /**
     * 读取任务完整视图，含子目标、run、预算、用量与外部等待。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @return 任务视图对象。
     */
    public JSONObject read(String tenant, String subject, String taskId) {
        return store.tx(c -> view(c, task(c, tenant, subject, taskId, false)));
    }

    /**
     * 组装任务当前视图对象。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @return 任务视图对象。
     * @throws SQLException SQL 读取失败时抛出
     */
    private JSONObject view(Connection c, JSONObject task) throws SQLException {
        String taskId = task.getString("task_id");
        JSONArray goals = new JSONArray();
        for (Object raw : rows(c, "SELECT * FROM harness_task_subgoal WHERE task_id=? ORDER BY subgoal_id", taskId)) {
            JSONObject goal = (JSONObject) raw;
            goals.put(new JSONObject()
                    .put("id", goal.getString("subgoal_id"))
                    .put("title", goal.getString("title"))
                    .put("state", goal.getString("state"))
                    .put("dependencies", new JSONArray(goal.getString("dependencies_json")))
                    .put("acceptance", new JSONObject(goal.getString("acceptance_json")))
                    .put("capabilities", new JSONArray(goal.getString("capabilities_json")))
                    .put("required", goal.getInt("required") == 1)
                    .put("generation", goal.getInt("generation"))
                    .put("recoveryAttempts", goal.getInt("recovery_attempts"))
                    .put("runId", goal.isNull("current_run_id") ? null : goal.getString("current_run_id"))
                    .put("planVersion", goal.getLong("plan_version"))
                    .put("evidence", new JSONArray(goal.getString("evidence_json"))));
        }
        JSONArray runs = new JSONArray();
        for (Object raw : currentRuns(c, taskId)) {
            runs.put(snapshot((JSONObject) raw));
        }
        JSONObject budget = new JSONObject().put("rounds", task.getLong("budget_rounds"))
                .put("toolCalls", task.getLong("budget_tool_calls"))
                .put("planningCalls", task.getLong("budget_planning_calls"))
                .put("summaryCalls", task.getLong("budget_summary_calls"))
                .put("activeMillis", task.getLong("budget_active_millis"))
                .put("inputBytes", task.getLong("budget_input_bytes"));
        JSONArray waits = rows(c, "SELECT execution_ref,status,provider,mode,next_poll_at,deadline_at,run_id FROM harness_external_execution WHERE task_id=? AND status IN ('pending','submitting','running','unknown','cancel_requested') ORDER BY next_poll_at", taskId);
        JSONObject planned = first(rows(c, "SELECT input_revision FROM harness_task_plan WHERE task_id=? AND plan_version=?", taskId, task.getLong("plan_version")));
        return new JSONObject().put("taskId", taskId)
                .put("state", task.getString("state"))
                .put("mode", task.getString("mode"))
                .put("version", task.getLong("version"))
                .put("eventSeq", task.getLong("event_seq"))
                .put("goal", new JSONObject(task.getString("goal_json")))
                .put("inputRevision", task.getLong("input_revision"))
                .put("planVersion", task.getLong("plan_version"))
                .put("plannedInputRevision", planned == null ? 0 : planned.getLong("input_revision"))
                .put("plan", new JSONObject(task.getString("plan_json")))
                .put("subgoals", goals)
                .put("runs", runs)
                .put("budget", budget)
                .put("usage", first(rows(c, "SELECT * FROM harness_task_usage WHERE task_id=?", taskId)))
                .put("waiting", waits)
                .put("activeChildren", activeChildren(c, taskId))
                .put("maxParallel", task.getInt("max_parallel"))
                .put("recoveryAttempts", task.getInt("recovery_attempts"))
                .put("deadlineAt", task.getLong("deadline_at"))
                .put("completion", new JSONObject(task.getString("completion_json")))
                .put("lastError", task.isNull("last_error_json") ? null : new JSONObject(task.getString("last_error_json")))
                .put("parentTaskId", task.isNull("parent_task_id") ? null : task.getString("parent_task_id"))
                .put("createdAt", task.getLong("created_at"))
                .put("updatedAt", task.getLong("updated_at"));
    }

    /**
     * 按游标分页读取任务事件并附带当前任务快照。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @param after 起始事件游标（不含该序号）
     * @param limit 最大返回条数
     * @return 含 events、nextCursor 与 snapshot 的对象。
     */
    public JSONObject events(String tenant, String subject, String taskId, long after, int limit) {
        if (after < 0 || limit < 1 || limit > 1000) {
            throw new StoreException("INVALID_CURSOR");
        }
        return store.tx(c -> {
            JSONObject task = task(c, tenant, subject, taskId, false);
            JSONArray events = new JSONArray();
            long cursor = after;
            for (Object raw : rows(c, "SELECT * FROM harness_task_event WHERE task_id=? AND event_seq>? ORDER BY event_seq LIMIT " + limit, taskId, after)) {
                JSONObject row = (JSONObject) raw;
                cursor = row.getLong("event_seq");
                events.put(new JSONObject()
                        .put("taskId", taskId)
                        .put("eventSeq", cursor)
                        .put("taskVersion", row.getLong("task_version"))
                        .put("type", row.getString("event_type"))
                        .put("occurredAt", row.getLong("occurred_at"))
                        .put("schemaVersion", row.getInt("schema_version"))
                        .put("data", new JSONObject(row.getString("data_json"))));
            }
            return new JSONObject().put("events", events)
                    .put("nextCursor", cursor)
                    .put("snapshot", view(c, task));
        });
    }

    /**
     * 追加一条任务事件并推进任务版本与事件序号。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @param type 事件类型
     * @param data 事件数据
     * @throws SQLException SQL 写入失败时抛出
     */
    private void event(Connection c, JSONObject task, String type, JSONObject data) throws SQLException {
        long version = task.getLong("version") + 1;
        long sequence = task.getLong("event_seq") + 1;
        long now = store.now(c);
        update(c, "UPDATE harness_task SET version=?,event_seq=?,updated_at=? WHERE task_id=?", version, sequence, now, task.getString("task_id"));
        update(c, "INSERT INTO harness_task_event (task_id,event_seq,tenant,task_version,event_type,occurred_at,schema_version,data_json) VALUES (?,?,?,?,?,?,1,?)",
                task.getString("task_id"), sequence, task.getString("tenant"), version, type, now, canonical(data));
        task.put("version", version)
                .put("event_seq", sequence)
                .put("updated_at", now);
    }

    /**
     * 幂等追加任务补充输入，必要时标记待重规划并返回最新任务视图。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @param key 补充输入幂等键
     * @param request 请求对象
     * @return 最新任务视图对象。
     */
    public JSONObject message(String tenant, String subject, String taskId, String key, JSONObject request) {
        return store.tx(c -> {
            JSONObject task = task(c, tenant, subject, taskId, true);
            if (task.getString("mode").equals("single-run")) {
                throw new StoreException("TASK_SINGLE_RUN_USE_RUN_MESSAGES");
            }
            JSONObject prior = first(rows(c, "SELECT * FROM harness_task_message WHERE task_id=? AND request_key=?", taskId, id(key)));
            if (prior != null) {
                if (!hash(request).equals(prior.getString("request_hash"))) {
                    throw new StoreException("IDEMPOTENCY_CONFLICT");
                }
                return new JSONObject(prior.getString("response_json"));
            }
            if (terminal(task.getString("state"))) {
                throw new StoreException("TASK_SUCCESSOR_REQUIRED");
            }
            JSONArray attachments = request.getJSONObject("input").getJSONArray("attachmentIds");
            if (attachments.length() > 0 && files == null) {
                throw new StoreException("FILES_DISABLED");
            }
            if (files != null) {
                files.bind(c, tenant, subject, task.getString("control_run_id"), attachments);
            }
            if (request.has("evidenceReferences")) {
                validateReferences(c, task, request.getJSONArray("evidenceReferences"));
            }
            long revision = task.getLong("input_revision") + 1;
            update(c, "UPDATE harness_task_subgoal SET state='pending' WHERE task_id=? AND state='starting'", taskId);
            JSONObject memory = new JSONObject(task.getString("memory_json"));
            memory.getJSONArray("inputs").put(new JSONObject()
                    .put("inputRevision", revision)
                    .put("input", request.getJSONObject("input")));
            String state = task.getLong("plan_version") == 0 ? "planning" : "running";
            update(c, "UPDATE harness_task SET input_revision=?,memory_json=?,pending_replan=?,state=?,summary_json=NULL WHERE task_id=?", revision, canonical(memory), task.getLong("plan_version") == 0 ? 0 : 1, state, taskId);
            task.put("input_revision", revision)
                    .put("memory_json", canonical(memory))
                    .put("pending_replan", task.getLong("plan_version") == 0 ? 0 : 1)
                    .put("state", state).remove("summary_json");
            event(c, task, "task.input.appended", new JSONObject().put("inputRevision", revision)
                    .put("input", request.getJSONObject("input")));
            retain(c, taskId, task.getLong("deadline_at") + 86400000);
            JSONObject result = view(c, task);
            update(c, "INSERT INTO harness_task_message (task_id,request_key,request_hash,response_json,created_at) VALUES (?,?,?,?,?)", taskId, key, hash(request), canonical(result), store.now(c));
            return result;
        });
    }

    /**
     * 基于任务原始请求与补充消息构造后继任务请求，剔除会话字段与旧证据引用。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @param message 含 input 的补充消息
     * @return 后继任务请求对象。
     */
    public JSONObject successorRequest(String tenant, String subject, String taskId, JSONObject message) {
        return store.tx(c -> {
            JSONObject task = task(c, tenant, subject, taskId, false);
            JSONObject request = new JSONObject(task.getString("request_json"));
            for (String field : Arrays.asList("conversationId", "conversationSequence", "newConversation", "conversationInstructions", "parentRunId")) {
                request.remove(field);
            }
            request.put("parentTaskId", taskId)
                    .put("input", message.getJSONObject("input"));
            request.remove("evidenceReferences");
            return request;
        });
    }

    /**
     * 取消未终态任务并级联请求取消其未决作业。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @return 取消后的任务视图对象。
     */
    public JSONObject cancel(String tenant, String subject, String taskId) {
        return store.tx(c -> {
            JSONObject task = task(c, tenant, subject, taskId, true);
            if (!terminal(task.getString("state"))) {
                finish(c, task, "cancelled", "TASK_CANCELLED");
            }
            cancelJobs(c, task);
            return view(c, task);
        });
    }

    /**
     * 级联标记任务关联队列中未完成的模型、工具与外部执行作业为取消请求。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @throws SQLException SQL 写入失败时抛出
     */
    private void cancelJobs(Connection c, JSONObject task) throws SQLException {
        String taskId = task.getString("task_id");
        JSONObject cancelled = new JSONObject().put("status", "error")
                .put("errorCode", "TASK_CANCELLED")
                .put("audit", new JSONArray())
                .put("cancellationObserved", true);
        update(c, "UPDATE harness_model_job SET status='finished',actual_finished=1,cancel_requested=1,outcome_json=? WHERE status='queued' AND actual_finished=0 AND run_id IN (SELECT run_id FROM harness_run WHERE task_id=?)", canonical(cancelled), taskId);
        update(c, "UPDATE harness_model_job SET cancel_requested=1 WHERE actual_finished=0 AND run_id IN (SELECT run_id FROM harness_run WHERE task_id=?)", taskId);
        update(c, "UPDATE harness_tool_job SET cancel_requested=1 WHERE actual_finished=0 AND run_id IN (SELECT run_id FROM harness_run WHERE task_id=?)", taskId);
        update(c, "UPDATE harness_external_execution SET next_poll_at=? WHERE task_id=? AND status IN ('pending','submitting','running','unknown','cancel_requested')", store.now(c), taskId);
    }

    /**
     * 幂等将任务置为指定终态或阻塞态，写入完成结果与错误码。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @param state 目标状态
     * @param code 错误码，可为空字符串
     * @throws SQLException SQL 写入失败时抛出
     */
    private void finish(Connection c, JSONObject task, String state, String code) throws SQLException {
        if (terminal(task.getString("state"))) {
            return;
        }
        JSONObject completion = new JSONObject(task.getString("completion_json")).put("status", state)
                .put("errorCode", code);
        update(c, "UPDATE harness_task SET state=?,completion_json=?,last_error_json=?,pending_replan=0 WHERE task_id=?", state, canonical(completion), canonical(new JSONObject().put("errorCode", code)), task.getString("task_id"));
        task.put("state", state)
                .put("completion_json", canonical(completion))
                .put("last_error_json", canonical(new JSONObject()
                .put("errorCode", code)))
                .put("pending_replan", 0);
        event(c, task, "task." + state, completion);
        if (terminal(state)) {
            retain(c, task.getString("task_id"), store.now(c) + 86400000);
        }
    }

    /**
     * 延长任务关联文件与文件绑定的保留期限。
     *
     * @param c 当前数据库连接
     * @param taskId 托管任务标识
     * @param until 文件保留截止毫秒时间戳
     * @throws SQLException SQL 写入失败时抛出
     */
    private void retain(Connection c, String taskId, long until) throws SQLException {
        update(c, "UPDATE harness_file SET expires_at=CASE WHEN expires_at<? THEN ? ELSE expires_at END WHERE status='ready' AND (run_id IN (SELECT run_id FROM harness_run WHERE task_id=?) OR file_id IN (SELECT b.file_id FROM harness_file_binding b JOIN harness_run r ON r.run_id=b.run_id WHERE r.task_id=?))", until, until, taskId, taskId);
        update(c, "UPDATE harness_file_pin SET expires_at=CASE WHEN expires_at<? THEN ? ELSE expires_at END WHERE run_id IN (SELECT run_id FROM harness_run WHERE task_id=?)", until, until, taskId);
    }

    /**
     * 校验任务归属后读取其当前所有子 run 行。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @return 子 run 行数组。
     */
    public JSONArray currentRuns(String tenant, String subject, String taskId) {
        return store.tx(c -> {
            task(c, tenant, subject, taskId, false);
            return currentRuns(c, taskId);
        });
    }

    /**
     * 读取任务当前所有非控制 run 行（事务内）。
     *
     * @param c 当前数据库连接
     * @param taskId 托管任务标识
     * @return 子 run 行数组。
     * @throws SQLException SQL 读取失败时抛出
     */
    private JSONArray currentRuns(Connection c, String taskId) throws SQLException {
        return rows(c, "SELECT * FROM harness_run WHERE task_id=? AND state<>'task_control' ORDER BY created_at,run_id", taskId);
    }

    /**
     * 统计处于 starting 或 running 状态的子目标数量。
     *
     * @param c 当前数据库连接
     * @param taskId 托管任务标识
     * @return 活跃子目标数。
     * @throws SQLException SQL 读取失败时抛出
     */
    private int activeChildren(Connection c, String taskId) throws SQLException {
        return first(rows(c, "SELECT COUNT(*) AS n FROM harness_task_subgoal WHERE task_id=? AND state IN ('starting','running')", taskId)).getInt("n");
    }

    /**
     * 读取任务已确认的证据引用详情。
     *
     * @param c 当前数据库连接
     * @param taskId 托管任务标识
     * @return 证据详情数组。
     * @throws SQLException SQL 读取失败时抛出
     */
    private JSONArray evidence(Connection c, String taskId) throws SQLException {
        JSONArray result = new JSONArray();
        for (Object raw : rows(c, "SELECT * FROM harness_task_evidence WHERE task_id=? ORDER BY evidence_id", taskId)) {
            JSONObject row = (JSONObject) raw;
            result.put(new JSONObject(row.getString("citation_json"))
                    .put("runId", row.getString("run_id"))
                    .put("intent", row.getString("intent_id"))
                    .put("resultHash", row.getString("result_hash"))
                    .put("effectStatus", row.getString("effect_state"))
                    .put("inputRevision", row.getLong("input_revision")));
        }
        return result;
    }

    /**
     * 读取任务证据的精简引用列表。
     *
     * @param c 当前数据库连接
     * @param taskId 托管任务标识
     * @return 证据引用数组。
     * @throws SQLException SQL 读取失败时抛出
     */
    private JSONArray evidenceReferences(Connection c, String taskId) throws SQLException {
        JSONArray result = new JSONArray();
        for (Object raw : evidence(c, taskId)) {
            JSONObject fact = (JSONObject) raw;
            result.put(new JSONObject()
                    .put("runId", fact.getString("runId"))
                    .put("intent", fact.getString("intent"))
                    .put("resultHash", fact.getString("resultHash"))
                    .put("type", fact.optString("type"))
                    .put("inputRevision", fact.getLong("inputRevision")));
        }
        return result;
    }

    /**
     * 校验全部证据引用均指向本任务已完成的证据。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @param references 待校验的证据引用数组
     * @throws SQLException SQL 读取失败或引用无效时抛出
     */
    private void validateReferences(Connection c, JSONObject task, JSONArray references) throws SQLException {
        for (Object raw : references) {
            JSONObject ref = (JSONObject) raw;
            if (first(rows(c, "SELECT evidence_id FROM harness_task_evidence WHERE task_id=? AND run_id=? AND intent_id=? AND result_hash=? AND effect_state='completed'", task.getString("task_id"), ref.getString("runId"), ref.getString("intent"), ref.getString("resultHash"))) == null) {
                throw new StoreException("TASK_EVIDENCE_REFERENCE_INVALID");
            }
        }
    }

    /**
     * 构造供模型阶段使用的任务上下文快照，含目标、输入、计划、子目标、能力与证据。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @return 任务上下文对象。
     * @throws SQLException SQL 读取失败时抛出
     */
    private JSONObject context(Connection c, JSONObject task) throws SQLException {
        JSONObject memory = new JSONObject(task.getString("memory_json"));
        JSONObject snapshot = view(c, task);
        JSONObject pin = pinned(c, task.getString("control_run_id"));
        Set<String> capabilities = new TreeSet<>(RuntimeSupport.strings(pin.getJSONObject("runtime").getJSONArray("capabilities")));
        capabilities.addAll(RuntimeSupport.strings(pin.getJSONObject("model").getJSONArray("capabilities")));
        JSONObject selection = pin.optJSONObject("selection");
        if (selection != null && selection.has("tools")) {
            capabilities.addAll(RuntimeSupport.strings(selection.getJSONArray("tools")));
        }
        JSONArray skills = new JSONArray();
        for (Object raw : pin.getJSONArray("releases")) {
            JSONObject release = (JSONObject) raw;
            JSONObject manifest = release.getJSONObject("manifest");
            skills.put(new JSONObject()
                    .put("digest", release.getString("digest"))
                    .put("name", manifest.getString("name"))
                    .put("description", manifest.optString("description"))
                    .put("tools", manifest.getJSONArray("tools")));
        }
        for (Object raw : snapshot.getJSONArray("subgoals")) {
            JSONObject goal = (JSONObject) raw;
            JSONArray references = new JSONArray();
            for (Object item : goal.getJSONArray("evidence")) {
                JSONObject fact = (JSONObject) item;
                references.put(new JSONObject()
                        .put("runId", fact.getString("runId"))
                        .put("intent", fact.getString("intent"))
                        .put("resultHash", fact.getString("resultHash")));
            }
            goal.put("evidence", references);
        }
        return new JSONObject().put("goal", new JSONObject(task.getString("goal_json")))
                .put("constraints", memory.getJSONArray("constraints"))
                .put("inputs", memory.getJSONArray("inputs"))
                .put("inputRevision", task.getLong("input_revision"))
                .put("checkpoints", memory.optJSONArray("checkpoints") == null ? new JSONArray() : memory.getJSONArray("checkpoints"))
                .put("plan", new JSONObject(task.getString("plan_json")))
                .put("subgoals", snapshot.getJSONArray("subgoals"))
                .put("availableCapabilities", new JSONArray(capabilities))
                .put("skills", skills)
                .put("usage", snapshot.getJSONObject("usage"))
                .put("evidence", evidenceReferences(c, task.getString("task_id")))
                .put("unresolvedError", task.isNull("last_error_json") ? new JSONObject() : new JSONObject(task.getString("last_error_json")))
                .put("budget", snapshot.getJSONObject("budget"));
    }

    /**
     * 累计任务活动时长、外部等待时长与 prompt/completion token 用量。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @param now 当前毫秒时间戳
     * @throws SQLException SQL 写入失败时抛出
     */
    private void account(Connection c, JSONObject task, long now) throws SQLException {
        String taskId = task.getString("task_id");
        long active = 0, waiting = 0;
        for (Object raw : currentRuns(c, taskId)) {
            JSONObject run = (JSONObject) raw;
            long end = terminal(run.getString("state")) ? run.getLong("updated_at") : now;
            long wait = run.getLong("wait_accumulated_millis");
            if (run.getLong("wait_started_at") > 0) {
                wait += Math.max(0, end - run.getLong("wait_started_at"));
            }
            active += Math.max(0, end - run.getLong("created_at") - wait);
            waiting += wait;
        }
        for (Object raw : rows(c, "SELECT j.dispatched_at,s.completed_at FROM harness_task_stage s JOIN harness_model_job j ON j.job_id=s.job_id WHERE s.task_id=? AND j.dispatched_at IS NOT NULL", taskId)) {
            JSONObject stage = (JSONObject) raw;
            active += Math.max(0, (stage.isNull("completed_at") ? now : stage.getLong("completed_at")) - stage.getLong("dispatched_at"));
        }
        JSONObject tokens = first(rows(c, "SELECT COALESCE(SUM(COALESCE(u.actual_input,u.estimated_input)),0) AS prompt,COALESCE(SUM(COALESCE(u.actual_output,u.estimated_output)),0) AS completion FROM harness_usage u JOIN harness_run r ON r.run_id=u.run_id WHERE r.task_id=?", taskId));
        update(c, "UPDATE harness_task_usage SET active_millis=CASE WHEN active_millis>? THEN active_millis ELSE ? END,external_wait_millis=?,prompt_tokens=?,completion_tokens=? WHERE task_id=?", active, active, waiting, tokens.getLong("prompt"), tokens.getLong("completion"), taskId);
    }

    /**
     * 收集已结束子 run 的证据并判定子目标验收或触发恢复流程。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @throws SQLException SQL 写入失败时抛出
     */
    private void collectChildren(Connection c, JSONObject task) throws SQLException {
        String taskId = task.getString("task_id");
        for (Object raw : rows(c, "SELECT s.*,r.state AS run_state,r.execution_settlement FROM harness_task_subgoal s JOIN harness_run r ON r.run_id=s.current_run_id WHERE s.task_id=? AND s.state='running'", taskId)) {
            JSONObject goal = (JSONObject) raw;
            String runId = goal.getString("current_run_id");
            if (goal.getString("execution_settlement").equals("unknown")) {
                finish(c, task, "failed", "TASK_EFFECT_UNKNOWN");
                return;
            }
            if (!terminal(goal.getString("run_state"))) {
                continue;
            }
            JSONArray accepted = new JSONArray();
            long inputRevision = pinned(c, runId).getJSONObject("taskContext").getLong("inputRevision");
            Set<String> types = new HashSet<>();
            for (Object callRaw : rows(c, "SELECT q.*,j.effect_status FROM harness_tool_call q LEFT JOIN harness_tool_job j ON j.run_id=q.run_id AND j.call_id=q.intent_id AND j.attempt=q.attempt WHERE q.run_id=? AND q.status='confirmed' AND (j.actual_finished=1 AND j.effect_status='completed' OR j.job_id IS NULL AND q.admitted_at>0)", runId)) {
                JSONObject call = (JSONObject) callRaw;
                JSONObject result = new JSONObject(call.getString("result_json"));
                if (!result.optString("status").equals("success")) {
                    continue;
                }
                JSONObject payload = new JSONObject(call.getString("payload_json"));
                String type = payload.optString("tool", payload.optString("type", "tool"));
                if (type.equals("context.read_result")) {
                    continue;
                }
                types.add(type);
                JSONObject citation = new JSONObject().put("runId", runId)
                        .put("intent", call.getString("intent_id"))
                        .put("resultHash", call.getString("result_hash"))
                        .put("type", type)
                        .put("payload", payload)
                        .put("result", result)
                        .put("effectStatus", "completed");
                String evidenceId = hash(new JSONArray().put(runId)
                        .put(call.getString("intent_id"))
                        .put(call.getInt("attempt")));
                if (first(rows(c, "SELECT evidence_id FROM harness_task_evidence WHERE task_id=? AND evidence_id=?", taskId, evidenceId)) == null) {
                    update(c, "INSERT INTO harness_task_evidence (task_id,evidence_id,subgoal_id,run_id,intent_id,result_hash,effect_state,input_revision,citation_json,created_at) VALUES (?,?,?,?,?,?,'completed',?,?,?)", taskId, evidenceId, goal.getString("subgoal_id"), runId, call.getString("intent_id"), call.getString("result_hash"), inputRevision, canonical(citation), store.now(c));
                }
                accepted.put(citation);
            }
            JSONObject acceptance = new JSONObject(goal.getString("acceptance_json"));
            boolean satisfied = goal.getString("run_state").equals("succeeded") && accepted.length() >= acceptance.getInt("minEvidence") && types.containsAll(RuntimeSupport.strings(acceptance.getJSONArray("evidenceTypes")));
            String state = satisfied ? "accepted" : "needs_recovery";
            update(c, "UPDATE harness_task_subgoal SET state=?,evidence_json=?,updated_at=? WHERE task_id=? AND subgoal_id=?", state, canonical(accepted), store.now(c), taskId, goal.getString("subgoal_id"));
            event(c, task, "task.subgoal." + state, new JSONObject().put("subgoalId", goal.getString("subgoal_id"))
                    .put("runId", runId)
                    .put("evidence", accepted));
            updateMemoryCheckpoint(c, task);
            JSONObject runResult = first(rows(c, "SELECT result_json FROM harness_result WHERE run_id=?", runId));
            JSONObject diagnostic = runResult == null ? new JSONObject() : new JSONObject(runResult.getString("result_json"));
            String failure = diagnostic.optJSONObject("result") == null ? diagnostic.optString("errorCode") : diagnostic.getJSONObject("result").optString("errorCode");
            if (!satisfied && !task.getString("state").equals("blocked") && !Arrays.asList("TASK_REPLAN_CHECKPOINT", "TASK_STOPPED", "TASK_BLOCKED").contains(failure)) {
                if (goal.getInt("recovery_attempts") >= 3 || task.getInt("recovery_attempts") >= 8) {
                    finish(c, task, "blocked", "TASK_RECOVERY_EXHAUSTED");
                    return;
                }
                int recovery = task.getInt("recovery_attempts") + 1;
                int goalRecovery = goal.getInt("recovery_attempts") + 1;
                update(c, "UPDATE harness_task_subgoal SET recovery_attempts=? WHERE task_id=? AND subgoal_id=?", goalRecovery, taskId, goal.getString("subgoal_id"));
                JSONObject error = new JSONObject().put("errorCode", failure.isEmpty() ? "TASK_SUBGOAL_UNACCEPTED" : failure)
                        .put("subgoalId", goal.getString("subgoal_id"));
                update(c, "UPDATE harness_task SET recovery_attempts=?,pending_replan=1,last_error_json=? WHERE task_id=?", recovery, canonical(error), taskId);
                task.put("recovery_attempts", recovery)
                        .put("pending_replan", 1)
                        .put("last_error_json", canonical(error));
            }
        }
    }

    /**
     * 标记任务记忆需要生成摘要检查点。
     *
     * @param c 当前数据库连接
     * @param task 任务行快照
     * @throws SQLException SQL 写入失败时抛出
     */
    private void updateMemoryCheckpoint(Connection c, JSONObject task) throws SQLException {
        JSONObject memory = new JSONObject(task.getString("memory_json")).put("summaryPending", true);
        update(c, "UPDATE harness_task SET memory_json=? WHERE task_id=?", canonical(memory), task.getString("task_id"));
        task.put("memory_json", canonical(memory));
    }

    /**
     * 返回任务完成校验所需的上下文、证据与控制 run 标识。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @return 含 task、evidence 与 controlRunId 的对象。
     */
    public JSONObject completionContext(String tenant, String subject, String taskId) {
        return store.tx(c -> {
            JSONObject task = task(c, tenant, subject, taskId, false);
            return new JSONObject().put("task", context(c, task))
                    .put("evidence", evidence(c, taskId))
                    .put("controlRunId", task.getString("control_run_id"));
        });
    }

    /**
     * 按租约 fence 与验收守卫结算任务成功或阻塞。
     *
     * @param tenant 租户（域）标识
     * @param subject 联系人标识
     * @param taskId 托管任务标识
     * @param fence 租约 fence
     * @param guard 完成守卫判定对象
     * @return 结算后的任务视图对象。
     */
    public JSONObject complete(String tenant, String subject, String taskId, long fence, JSONObject guard) {
        return store.tx(c -> {
            JSONObject task = task(c, tenant, subject, taskId, true);
            if (task.getLong("lease_fence") != fence || task.getLong("lease_until") <= store.now(c)) {
                throw new StoreException("TASK_FENCE_LOST");
            }
            if (terminal(task.getString("state"))) {
                return view(c, task);
            }
            JSONObject review = first(rows(c, "SELECT stage_id,outcome_json FROM harness_task_stage WHERE task_id=? AND status='review_ready' AND input_revision=? AND plan_version=?", taskId, task.getLong("input_revision"), task.getLong("plan_version")));
            if (review == null || task.getInt("pending_replan") != 0) {
                throw new StoreException("TASK_REVIEW_STALE");
            }
            boolean pending = first(rows(c, "SELECT COUNT(*) AS n FROM harness_task_subgoal WHERE task_id=? AND plan_version=? AND required=1 AND state<>'accepted'", taskId, task.getLong("plan_version"))).getInt("n") > 0;
            boolean unsettled = first(rows(c, "SELECT COUNT(*) AS n FROM harness_model_job WHERE run_id IN (SELECT run_id FROM harness_run WHERE task_id=?) AND actual_finished=0", taskId)).getInt("n") > 0
                    || first(rows(c, "SELECT COUNT(*) AS n FROM harness_tool_job WHERE run_id IN (SELECT run_id FROM harness_run WHERE task_id=?) AND actual_finished=0", taskId)).getInt("n") > 0
                    || first(rows(c, "SELECT COUNT(*) AS n FROM harness_external_execution WHERE task_id=? AND status NOT IN ('completed','cancelled','failed')", taskId)).getInt("n") > 0;
            if (pending || unsettled || activeChildren(c, taskId) > 0 || !guard.optBoolean("satisfied", false)) {
                JSONObject completion = new JSONObject(task.getString("completion_json")).put("guard", guard);
                task.put("completion_json", canonical(completion));
                finish(c, task, "blocked", "TASK_COMPLETION_GUARD_REJECTED");
            } else {
                JSONObject completion = new JSONObject().put("status", "succeeded")
                        .put("guard", guard)
                        .put("review", new JSONObject(review.getString("outcome_json")).getJSONObject("decision"))
                        .put("evidence", evidence(c, taskId));
                update(c, "UPDATE harness_task SET state='succeeded',completion_json=? WHERE task_id=?", canonical(completion), taskId);
                task.put("state", "succeeded")
                        .put("completion_json", canonical(completion));
                event(c, task, "task.succeeded", completion);
                retain(c, taskId, store.now(c) + 86400000);
            }
            update(c, "UPDATE harness_task_stage SET status='settled' WHERE task_id=? AND stage_id=?", taskId, review.getString("stage_id"));
            return view(c, task);
        });
    }
}
