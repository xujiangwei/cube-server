/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.service.harness.execution;

import cube.service.harness.protocol.Contract;
import cube.service.harness.runtime.RuntimeSupport;
import cube.service.harness.store.JdbcRunStore;
import cube.service.harness.store.StoreException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 宿主侧对模型提出的任务阶段产出执行校验；一切生效效果始终以持久执行账本为准。
 *
 * <p>校验涵盖阶段能力映射、契约 schema 加载、请求与响应 schema 一致性、计划版本与依赖图、
 * 重规划变更收敛，以及剔除文案后的策略指纹。</p>
 */
public final class TaskProtocol {

    /**
     * 工具类，禁止实例化。
     */
    private TaskProtocol() {
    }

    /**
     * 将阶段用途映射为所需的模型能力标识。
     *
     * @param purpose 阶段用途，如 {@code model.round} 或 {@code task.plan}
     * @return 对应的能力标识；{@code model.round} 原样返回，其余任务阶段转为 {@code model-*} 形式
     * @throws StoreException 阶段用途不在受支持集合内时抛出 {@code TASK_PHASE_INVALID}
     */
    public static String capability(String purpose) {
        if (purpose.equals("model.round")) {
            return purpose;
        }
        if (!Arrays.asList("task.plan", "task.replan", "task.review", "task.summary").contains(purpose)) {
            throw new StoreException("TASK_PHASE_INVALID");
        }
        return "model." + purpose.replace('.', '-');
    }

    /**
     * 从 classpath 契约资源读取指定阶段的响应 schema。
     *
     * @param purpose 阶段用途，点号替换为连字符后定位 {@code schemas/<purpose>.json}
     * @return 阶段响应 schema 对象
     * @throws StoreException 契约资源缺失或不可读时抛出 {@code TASK_SCHEMA_MISSING}
     */
    public static JSONObject schema(String purpose) {
        try {
            return new JSONObject(new String(Contract.resource("schemas/" + purpose.replace('.', '-') + ".json"),
                    StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new StoreException("TASK_SCHEMA_MISSING");
        }
    }

    /**
     * 按阶段响应 schema 校验模型产出。
     *
     * @param purpose 阶段用途
     * @param value   待校验的阶段产出对象
     */
    public static void validate(String purpose, JSONObject value) {
        Contract.validate(value, schema(purpose));
    }

    /**
     * 校验模型阶段请求及其声明的响应 schema 与宿主契约是否逐字节一致。
     *
     * @param purpose 阶段用途
     * @param value   待校验的模型阶段请求，须含 {@code responseSchema} 字段
     * @throws StoreException 请求与宿主响应 schema 摘要不一致时抛出 {@code TASK_PHASE_SCHEMA_MISMATCH}
     */
    public static void validateRequest(String purpose, JSONObject value) {
        Contract.validate(value, schema(purpose + "-request"));
        if (!JdbcRunStore.hash(schema(purpose)).equals(JdbcRunStore.hash(value.getJSONObject("responseSchema")))) {
            throw new StoreException("TASK_PHASE_SCHEMA_MISMATCH");
        }
    }

    /**
     * 校验模型提交的初始计划：版本、子目标唯一性、无环依赖图与能力可用性。
     *
     * @param proposal    模型提出的计划对象，须通过 {@code task.plan} 契约校验
     * @param version     宿主期望的计划版本号
     * @param capabilities 当前部署可用的能力集合
     * @return 通过校验的计划副本
     * @throws StoreException 版本冲突、子目标重复、依赖缺失或成环、能力不可用时抛出对应错误码
     */
    public static JSONObject plan(JSONObject proposal, long version, Set<String> capabilities) {
        validate("task.plan", proposal);
        if (proposal.getLong("planVersion") != version) {
            throw new StoreException("TASK_PLAN_VERSION_CONFLICT");
        }
        Map<String, Set<String>> graph = new TreeMap<>();
        JSONArray subgoals = proposal.getJSONArray("subgoals");
        for (Object raw : subgoals) {
            JSONObject goal = (JSONObject) raw;
            String id = goal.getString("id");
            if (graph.containsKey(id)) {
                throw new StoreException("TASK_PLAN_DUPLICATE_SUBGOAL");
            }
            Set<String> dependencies = RuntimeSupport.strings(goal.getJSONArray("dependencies"));
            if (dependencies.contains(id)) {
                throw new StoreException("TASK_PLAN_CYCLE");
            }
            if (!capabilities.containsAll(RuntimeSupport.strings(goal.getJSONArray("capabilities")))) {
                throw new StoreException("TASK_CAPABILITY_UNAVAILABLE");
            }
            graph.put(id, dependencies);
        }
        Set<String> completed = new HashSet<>();
        while (completed.size() < graph.size()) {
            int before = completed.size();
            for (Map.Entry<String, Set<String>> item : graph.entrySet()) {
                if (!graph.keySet().containsAll(item.getValue())) {
                    throw new StoreException("TASK_PLAN_DEPENDENCY_NOT_FOUND");
                }
                if (completed.containsAll(item.getValue())) {
                    completed.add(item.getKey());
                }
            }
            if (completed.size() == before) {
                throw new StoreException("TASK_PLAN_CYCLE");
            }
        }
        return new JSONObject(proposal.toString());
    }

    /**
     * 在现行计划上应用重规划变更并复验生成的新计划。
     *
     * @param current      宿主当前生效的计划对象
     * @param proposal     模型提出的重规划对象，须通过 {@code task.replan} 契约校验
     * @param capabilities 当前部署可用的能力集合
     * @return 通过校验的新版本计划对象
     * @throws StoreException 版本冲突、重复变更、变更内容非法、引用缺失或新计划校验失败时抛出对应错误码
     */
    public static JSONObject replan(JSONObject current, JSONObject proposal, Set<String> capabilities) {
        validate("task.replan", proposal);
        long base = current.getLong("planVersion");
        if (proposal.getLong("basePlanVersion") != base || proposal.getLong("planVersion") != base + 1) {
            throw new StoreException("TASK_PLAN_VERSION_CONFLICT");
        }
        Map<String, JSONObject> goals = new TreeMap<>();
        for (Object raw : current.getJSONArray("subgoals")) {
            JSONObject goal = (JSONObject) raw;
            goals.put(goal.getString("id"), goal);
        }
        Set<String> changed = new HashSet<>();
        for (Object raw : proposal.getJSONArray("changes")) {
            JSONObject change = (JSONObject) raw;
            String id = change.getString("subgoalId");
            if (!changed.add(id)) {
                throw new StoreException("TASK_PLAN_DUPLICATE_CHANGE");
            }
            if (change.getString("operation").equals("remove")) {
                if (change.has("subgoal") || goals.remove(id) == null) {
                    throw new StoreException("TASK_PLAN_CHANGE_INVALID");
                }
            } else {
                JSONObject goal = change.getJSONObject("subgoal");
                if (!id.equals(goal.getString("id"))) {
                    throw new StoreException("TASK_PLAN_CHANGE_INVALID");
                }
                goals.put(id, goal);
            }
        }
        for (String id : RuntimeSupport.strings(proposal.getJSONArray("nextSubgoals"))) {
            if (!goals.containsKey(id)) {
                throw new StoreException("TASK_SUBGOAL_NOT_FOUND");
            }
        }
        for (Object raw : proposal.getJSONArray("recoveryActions")) {
            if (!goals.containsKey(((JSONObject) raw).getString("subgoalId"))) {
                throw new StoreException("TASK_SUBGOAL_NOT_FOUND");
            }
        }
        return plan(new JSONObject()
                .put("planVersion", base + 1)
                .put("strategy", proposal.getString("reason"))
                .put("budget", proposal.getJSONObject("budget"))
                .put("subgoals", new JSONArray(goals.values())), base + 1, capabilities);
    }

    /**
     * 计算剔除标题与说明文案、归一化依赖与能力集合后的执行策略指纹。
     *
     * <p>计划版本号与自然语言理由不能让未改变的执行策略被判定为新策略；依赖以拓扑哈希替代，
     * 存在无法归约的环时拒绝。</p>
     *
     * @param plan 待计算指纹的计划对象
     * @return 归一化子目标签名数组的摘要
     * @throws StoreException 依赖图存在环时抛出 {@code TASK_PLAN_CYCLE}
     */
    public static String fingerprint(JSONObject plan) {
        Map<String, JSONObject> goals = new TreeMap<>();
        for (Object raw : plan.getJSONArray("subgoals")) {
            JSONObject goal = new JSONObject(raw.toString());
            goal.remove("title");
            goal.getJSONObject("acceptance").remove("description");
            goal.put("dependencies", new JSONArray(new TreeSet<>(RuntimeSupport.strings(goal.getJSONArray("dependencies")))));
            goal.put("capabilities", new JSONArray(new TreeSet<>(RuntimeSupport.strings(goal.getJSONArray("capabilities")))));
            String id = goal.getString("id");
            goal.remove("id");
            goals.put(id, goal);
        }
        Map<String, String> signatures = new HashMap<>();
        for (int pass = 0; pass <= goals.size(); pass++) {
            for (Map.Entry<String, JSONObject> entry : goals.entrySet()) {
                JSONObject goal = new JSONObject(entry.getValue().toString());
                Set<String> dependencies = RuntimeSupport.strings(goal.getJSONArray("dependencies"));
                Set<String> local = new HashSet<>(dependencies);
                local.retainAll(goals.keySet());
                if (!signatures.keySet().containsAll(local)) {
                    continue;
                }
                SortedSet<String> normalized = new TreeSet<>();
                for (String dependency : dependencies) {
                    normalized.add(signatures.containsKey(dependency) ? signatures.get(dependency) : dependency);
                }
                goal.put("dependencies", new JSONArray(normalized));
                signatures.put(entry.getKey(), JdbcRunStore.hash(goal));
            }
        }
        if (signatures.size() != goals.size()) {
            throw new StoreException("TASK_PLAN_CYCLE");
        }
        List<String> normalized = new ArrayList<>(signatures.values());
        Collections.sort(normalized);
        return JdbcRunStore.hash(new JSONArray(normalized));
    }
}
