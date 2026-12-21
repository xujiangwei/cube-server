package cube.service.harness.store;

import org.json.JSONArray;
import org.json.JSONObject;
import java.sql.Connection;
import static cube.service.harness.store.JdbcRunStore.*;

/** Durable external executions. Submission reservations precede every provider call. */
public final class ExternalExecutionStore {
    private final JdbcRunStore store;
    private final String lock;
    public ExternalExecutionStore(JdbcRunStore store, boolean mysql) {
        this.store = store;
        lock = mysql ? " FOR UPDATE" : "";
    }

    void reserve(Connection c, JSONObject run, JSONObject job, String provider, String mode) throws Exception {
        long now = store.now(c);
        String ref = "execution-" + job.getString("job_id");
        JSONObject task = run.isNull("task_id") ? null : first(rows(c, "SELECT deadline_at FROM harness_task WHERE task_id=? AND mode='managed'", run.getString("task_id")));
        JSONObject pin = new JSONObject(first(rows(c, "SELECT config_json FROM harness_run_config WHERE run_id=?", run.getString("run_id"))).getString("config_json"));
        long deadline = task == null ? run.getLong("created_at") + cube.service.harness.runtime.ExecutionProfiles.execution(pin).getJSONObject("executionLimits").getLong("maxLifetimeMillis") : task.getLong("deadline_at");
        update(c, "INSERT INTO harness_external_execution (execution_ref,task_id,run_id,intent_id,request_hash,mode,status,provider,next_poll_at,deadline_at,created_at,updated_at,job_id) VALUES (?,?,?,?,?,?,'pending',?,?,?,?,?,?)",
                ref, run.isNull("task_id") ? null : run.getString("task_id"), run.getString("run_id"), job.getString("call_id"), job.getString("arguments_hash"), mode, provider, now, deadline, now, now, job.getString("job_id"));
        update(c, "UPDATE harness_tool_job SET status='external',dispatched_at=? WHERE job_id=?", now, job.getString("job_id"));
        if (run.getString("state").equals("running")) {
            update(c, "UPDATE harness_run SET state='waiting_external',wait_started_at=CASE WHEN wait_started_at=0 THEN ? ELSE wait_started_at END,external_wait_started_at=CASE WHEN external_wait_started_at=0 THEN ? ELSE external_wait_started_at END WHERE run_id=?", now, now, run.getString("run_id"));
            run.put("state", "waiting_external");
            store.emit(c, run, "run.waiting_external", new JSONObject().put("executionRef", ref), "broker");
        }
    }

    public JSONArray due() {
        return store.tx(c -> rows(c, "SELECT e.* FROM harness_external_execution e JOIN harness_tool_job j ON j.job_id=e.job_id WHERE e.status IN ('pending','submitting','running','unknown','cancel_requested') AND (e.next_poll_at<=? OR (j.cancel_requested=1 OR e.deadline_at<=?) AND e.status<>'cancel_requested') AND e.lease_until<=? ORDER BY e.next_poll_at,e.execution_ref LIMIT 32", store.now(c), store.now(c), store.now(c)));
    }

    /** Only pending can submit. An interrupted submitting state always reconciles its original ref. */
    public JSONObject claim(String ref, String owner) {
        return store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            long now = store.now(c);
            if (row == null || settled(row.getString("status")) || row.getLong("lease_until") > now) return null;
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
            return row.put("lease_owner", owner).put("lease_fence", fence).put("status", state).put("submit", submit).put("cancel", cancel);
        });
    }

    public void defer(String ref, long fence, boolean unknown) {
        store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            if (row == null || settled(row.getString("status")) || row.getLong("lease_fence") != fence) return null;
            int attempt = row.getInt("poll_attempt") + 1;
            long delay = attempt == 1 ? 1000 : attempt == 2 ? 5000 : attempt == 3 ? 30000 : 300000;
            String state = unknown ? "unknown" : row.getString("status");
            update(c, "UPDATE harness_external_execution SET status=?,poll_attempt=?,next_poll_at=?,lease_until=0 WHERE execution_ref=?", state, attempt, store.now(c) + delay, ref);
            if (unknown) update(c, "UPDATE harness_tool_job SET status='unknown',effect_status='unknown' WHERE job_id=? AND actual_finished=0", row.getString("job_id"));
            return null;
        });
    }

    /** Authorization failed before the provider received the reservation. */
    public void unsent(String ref, long fence) {
        store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            if (row != null && row.getLong("lease_fence") == fence && row.getString("status").equals("submitting"))
                settle(c, row, "cancelled", ToolJobStore.error("TOOL_REVOKED"));
            return null;
        });
    }

    /** Called only by an installed provider callback or the matching fenced poll. */
    public void receive(String provider, JSONObject receipt, Long fence) {
        store.tx(c -> {
            String ref = receipt.getString("executionRef");
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, id(ref)));
            if (row == null || !provider.equals(row.getString("provider")) || !row.getString("request_hash").equals(receipt.getString("requestHash"))) throw new StoreException("EXTERNAL_REFERENCE_CONFLICT");
            String incarnation = id(receipt.getString("incarnation"));
            if (!row.isNull("instance_id") && !row.getString("instance_id").equals(incarnation)) throw new StoreException("EXTERNAL_INCARNATION_CONFLICT");
            if (fence != null && row.getLong("lease_fence") != fence) return null;
            String state = receipt.getString("state");
            if (!java.util.Arrays.asList("running", "completed", "cancelled", "failed", "unknown").contains(state)) throw new StoreException("EXTERNAL_STATE_INVALID");
            JSONObject result = state.equals("completed") ? new JSONObject().put("status", "success").put("artifacts", new JSONArray()).put("dataJson", canonical(receipt.getJSONObject("result"))) : ToolJobStore.error(state.equals("cancelled") ? "TOOL_CANCELLED" : "EXTERNAL_EXECUTION_FAILED");
            if (settled(row.getString("status"))) {
                if (settled(state) && (!state.equals(row.getString("status")) || !hash(result).equals(row.getString("result_hash")))) throw new StoreException("EXTERNAL_RESULT_CONFLICT");
                return null;
            }
            update(c, "UPDATE harness_external_execution SET instance_id=?,event_cursor=? WHERE execution_ref=?", incarnation, receipt.optString("cursor", row.optString("event_cursor", "")), ref);
            if (settled(state)) settle(c, row, state, result);
            else {
                update(c, "UPDATE harness_external_execution SET status=?,updated_at=? WHERE execution_ref=?", row.getString("status").equals("cancel_requested") ? "cancel_requested" : state, store.now(c), ref);
                update(c, "UPDATE harness_tool_job SET status=?,effect_status=? WHERE job_id=? AND actual_finished=0", state.equals("unknown") ? "unknown" : "external", state.equals("unknown") ? "unknown" : "none", row.getString("job_id"));
            }
            return null;
        });
    }

    public void cursor(String ref, long fence, String cursor, JSONArray events) {
        if (cursor.length() > 256 || events.length() > 100 || canonical(events).length() > 32768) throw new StoreException("EXTERNAL_EVENTS_LIMIT");
        store.tx(c -> {
            JSONObject row = first(rows(c, "SELECT * FROM harness_external_execution WHERE execution_ref=?" + lock, ref));
            if (row == null || row.getLong("lease_fence") != fence || cursor.equals(row.optString("event_cursor", ""))) return null;
            update(c, "UPDATE harness_external_execution SET event_cursor=? WHERE execution_ref=?", cursor, ref);
            JSONObject run = first(rows(c, "SELECT * FROM harness_run WHERE run_id=?" + lock, row.getString("run_id")));
            store.emit(c, run, "external.events", new JSONObject().put("executionRef", ref).put("cursor", cursor).put("events", events), "broker");
            return null;
        });
    }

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
        store.emit(c, run, "external." + state, new JSONObject().put("executionRef", row.getString("execution_ref")).put("resultHash", hash(result)), "broker");
        TaskStore.requestSummary(store, c, run, hash(result), "external." + state);
    }

    private static boolean settled(String state) { return java.util.Arrays.asList("completed", "cancelled", "failed").contains(state); }
}
