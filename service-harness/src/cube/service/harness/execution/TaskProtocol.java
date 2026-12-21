package cube.service.harness.execution;

import cube.service.harness.protocol.Contract;
import cube.service.harness.runtime.RuntimeSupport;
import cube.service.harness.store.JdbcRunStore;
import cube.service.harness.store.StoreException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.*;

/** Host validation for model-proposed plans. Effects always come from the execution ledger. */
public final class TaskProtocol {
    private TaskProtocol() {
    }

    public static String capability(String purpose) {
        if (purpose.equals("model.round")) return purpose;
        if (!Arrays.asList("task.plan", "task.replan", "task.review", "task.summary").contains(purpose))
            throw new StoreException("TASK_PHASE_INVALID");
        return "model." + purpose.replace('.', '-') + "-v1";
    }

    public static JSONObject schema(String purpose) {
        try {
            return new JSONObject(new String(Contract.resource("schemas/" + purpose.replace('.', '-') + ".json"),
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException error) {
            throw new StoreException("TASK_SCHEMA_MISSING");
        }
    }

    public static void validate(String purpose, JSONObject value) {
        Contract.validate(value, schema(purpose));
    }

    public static void validateRequest(String purpose, JSONObject value) {
        Contract.validate(value, schema(purpose + "-request"));
        if (!JdbcRunStore.hash(schema(purpose)).equals(JdbcRunStore.hash(value.getJSONObject("responseSchema"))))
            throw new StoreException("TASK_PHASE_SCHEMA_MISMATCH");
    }

    public static JSONObject plan(JSONObject proposal, long version, Set<String> capabilities) {
        validate("task.plan", proposal);
        if (proposal.getLong("planVersion") != version) throw new StoreException("TASK_PLAN_VERSION_CONFLICT");
        Map<String, Set<String>> graph = new TreeMap<>();
        JSONArray subgoals = proposal.getJSONArray("subgoals");
        for (Object raw : subgoals) {
            JSONObject goal = (JSONObject) raw;
            String id = goal.getString("id");
            if (graph.containsKey(id)) throw new StoreException("TASK_PLAN_DUPLICATE_SUBGOAL");
            Set<String> dependencies = RuntimeSupport.strings(goal.getJSONArray("dependencies"));
            if (dependencies.contains(id)) throw new StoreException("TASK_PLAN_CYCLE");
            if (!capabilities.containsAll(RuntimeSupport.strings(goal.getJSONArray("capabilities"))))
                throw new StoreException("TASK_CAPABILITY_UNAVAILABLE");
            graph.put(id, dependencies);
        }
        Set<String> completed = new HashSet<>();
        while (completed.size() < graph.size()) {
            int before = completed.size();
            for (Map.Entry<String, Set<String>> item : graph.entrySet()) {
                if (!graph.keySet().containsAll(item.getValue())) throw new StoreException("TASK_PLAN_DEPENDENCY_NOT_FOUND");
                if (completed.containsAll(item.getValue())) completed.add(item.getKey());
            }
            if (completed.size() == before) throw new StoreException("TASK_PLAN_CYCLE");
        }
        return new JSONObject(proposal.toString());
    }

    public static JSONObject replan(JSONObject current, JSONObject proposal, Set<String> capabilities) {
        validate("task.replan", proposal);
        long base = current.getLong("planVersion");
        if (proposal.getLong("basePlanVersion") != base || proposal.getLong("planVersion") != base + 1)
            throw new StoreException("TASK_PLAN_VERSION_CONFLICT");
        Map<String, JSONObject> goals = new TreeMap<>();
        for (Object raw : current.getJSONArray("subgoals")) {
            JSONObject goal = (JSONObject) raw;
            goals.put(goal.getString("id"), goal);
        }
        Set<String> changed = new HashSet<>();
        for (Object raw : proposal.getJSONArray("changes")) {
            JSONObject change = (JSONObject) raw;
            String id = change.getString("subgoalId");
            if (!changed.add(id)) throw new StoreException("TASK_PLAN_DUPLICATE_CHANGE");
            if (change.getString("operation").equals("remove")) {
                if (change.has("subgoal") || goals.remove(id) == null) throw new StoreException("TASK_PLAN_CHANGE_INVALID");
            } else {
                JSONObject goal = change.getJSONObject("subgoal");
                if (!id.equals(goal.getString("id"))) throw new StoreException("TASK_PLAN_CHANGE_INVALID");
                goals.put(id, goal);
            }
        }
        for (String id : RuntimeSupport.strings(proposal.getJSONArray("nextSubgoals"))) {
            if (!goals.containsKey(id)) throw new StoreException("TASK_SUBGOAL_NOT_FOUND");
        }
        for (Object raw : proposal.getJSONArray("recoveryActions")) {
            if (!goals.containsKey(((JSONObject) raw).getString("subgoalId"))) throw new StoreException("TASK_SUBGOAL_NOT_FOUND");
        }
        return plan(new JSONObject().put("planVersion", base + 1).put("strategy", proposal.getString("reason"))
                .put("budget", proposal.getJSONObject("budget")).put("subgoals", new JSONArray(goals.values())), base + 1, capabilities);
    }

    /** Plan versions and prose reasons cannot make an unchanged execution strategy appear new. */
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
                if (!signatures.keySet().containsAll(local)) continue;
                SortedSet<String> normalized = new TreeSet<>();
                for (String dependency : dependencies) normalized.add(signatures.containsKey(dependency) ? signatures.get(dependency) : dependency);
                goal.put("dependencies", new JSONArray(normalized));
                signatures.put(entry.getKey(), JdbcRunStore.hash(goal));
            }
        }
        if (signatures.size() != goals.size()) throw new StoreException("TASK_PLAN_CYCLE");
        List<String> normalized = new ArrayList<>(signatures.values());
        Collections.sort(normalized);
        return JdbcRunStore.hash(new JSONArray(normalized));
    }
}
