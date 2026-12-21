package cube.service.harness.test;

import cube.service.harness.execution.*;
import cube.service.harness.runtime.*;
import cube.service.harness.store.*;
import org.json.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static cube.service.harness.test.RuntimeTest.*;

/** Deterministic integration coverage of durable plans, generations, evidence and review. */
public final class TaskPlatformTest {
    private static TaskStore tasks;
    private static ProfileRegistry registry;
    private static ModelDispatcher dispatcher;
    private static RunCoordinator coordinator;
    private static Properties settings;
    private static String session;
    private static final Set<String> CAPS = new HashSet<>(Arrays.asList("model.round", "model.task-plan-v1",
            "model.task-replan-v1", "model.task-review-v1", "model.task-summary-v1", "resources", "resource.read"));

    private static JSONObject envelope(String action) {
        JSONObject value = ExecutionTest.envelope("task-worker", "task-instance", action).put("protocolVersion", 4)
                .put("capabilities", new JSONArray(Arrays.asList("model.round", "model.task-plan-v1", "model.task-replan-v1", "model.task-review-v1", "model.task-summary-v1")));
        if (session != null && !action.equals("describe")) value.put("sessionId", session);
        return value;
    }

    private static void prepare() throws Exception {
        root = Files.createTempDirectory(Paths.get("D:/Xu/tmp"), "cube-task-test-");
        Properties p = new Properties();
        settings = p;
        String file = System.getProperty("task.test.config", "");
        if (!file.isEmpty()) {
            try (java.io.InputStream in = Files.newInputStream(Paths.get(file))) { p.load(in); }
            check("true".equals(p.getProperty("store.test.disposable")), "Disposable database required");
        } else {
            p.setProperty("store.dialect", "sqlite"); p.setProperty("store.database", "task_test");
            p.setProperty("store.identity", "task-test-identity-123456");
            p.setProperty("store.sqlite.root", root.toString());
            p.setProperty("store.sqlite.file", root.resolve("task_test.db").toString());
        }
        p.setProperty("execution.tenant.templates", templateDirectory().toString());
        config = new StoreConfig(p); StoreBootstrap.selfCheck(config); setup();
        Map<String, byte[]> files = entries("Task evidence fixture");
        release = upload(zip(manifest(files), files)).getString("digest");
        catalog.lifecycle(T, release, 1, "ready");
        JSONObject definition = task("1", release, "scripted", 4096);
        definition.getJSONObject("contextPolicy").put("maxInputBytes", 131072);
        definition.getJSONObject("contextPolicy").put("taskState", true);
        profiles.configure(p, T, definition, root.resolve("execution"));
        JSONObject policy = catalog.tenantPolicy(T);
        policy.put("taskLimits", DefaultProfiles.taskLimits());
        policy.put("version", JdbcRunStore.hash(policy));
        new ProfileRegistry(catalog).publish(T, policy);
        catalog.bind(T, "policy", "default", "default@" + policy.getString("version"), catalog.active(T, "policy", "default").getLong("version"));
        registry = new ProfileRegistry(catalog, null, ExecutionProfiles.load(p));
        tasks = new TaskStore(store, config.mysql());
        ModelJobStore jobs = new ModelJobStore(store, config.mysql());
        coordinator = new RunCoordinator(store, jobs, catalog, identity, resources);
        p.setProperty("worker.task-worker.role", "model"); p.setProperty("worker.task-worker.model", "scripted");
        p.setProperty("worker.task-worker.backend", "task-backend"); p.setProperty("backend.task-backend.capacity", "2");
        p.setProperty("worker.task-worker.capacity", "2");
        dispatcher = new ModelDispatcher(jobs, p, 60000);
        JSONObject descriptor = ExecutionTest.descriptor("task-backend").put("capacity", 2).put("maxInputBytes", 262144).put("maxWireBytes", 262144);
        session = dispatcher.apply(envelope("describe").put("descriptor", descriptor), 1, () -> true).getString("sessionId");
    }

    private static String create(String text, JSONObject budget) {
        JSONObject request = RuntimeTest.request(text);
        request.put("skills", new JSONArray().put("test/guide"));
        if (budget != null) request.put("budget", budget);
        String key = key();
        String control = registry.createTaskControl(identity, key, request, pin -> {}).getString("runId");
        JSONObject task = tasks.create(T, S, key, request, control);
        check(tasks.find(T, S, key, request).getString("taskId").equals(task.getString("taskId")), "Task creation replay");
        return task.getString("taskId");
    }

    private static JSONObject advance(String id) { return tasks.advance(T, S, id, "test-owner", CAPS); }

    private static JSONObject goal(String id, String... dependencies) {
        return new JSONObject().put("id", id).put("title", id).put("objective", RuntimeTest.request("Read evidence for " + id).getJSONObject("input"))
                .put("dependencies", new JSONArray(Arrays.asList(dependencies))).put("acceptance", new JSONObject().put("description", "Host tool evidence")
                        .put("minEvidence", 1).put("evidenceTypes", new JSONArray().put("resource.read")))
                .put("capabilities", new JSONArray().put("resources")).put("required", true);
    }

    private static JSONObject plan(JSONObject... goals) {
        return new JSONObject().put("planVersion", 1).put("strategy", "Read independent sources then combine")
                .put("subgoals", new JSONArray(Arrays.asList(goals))).put("budget", new JSONObject().put("rounds", 256).put("toolCalls", 1024).put("activeMillis", 21600000));
    }

    private static JSONObject poll() {
        return dispatcher.apply(envelope("poll"), 1, () -> true).optJSONObject("job");
    }

    private static JSONObject pollUntil() throws Exception {
        for (int i = 0; i < 30; i++) {
            JSONObject job = poll();
            if (job != null && job.getString("purpose").equals("task.summary")) {
                respondSummary(job);
                continue;
            }
            if (job != null) return job;
            Thread.sleep(10);
        }
        return null;
    }

    private static void respond(JSONObject job, JSONObject decision) {
        check(job != null, "Expected dispatched model job");
        dispatcher.apply(envelope("actual_finished").put("report", ExecutionTest.report(job, decision, true)), 1, () -> true);
    }

    private static void summary() {
        JSONObject job = poll();
        check(job != null && job.getString("purpose").equals("task.summary"), "Summary checkpoint");
        respondSummary(job);
    }

    private static void respondSummary(JSONObject job) {
        String digest = new JSONObject(job.getString("requestJson")).getString("sourceDigest");
        respond(job, new JSONObject().put("sourceDigest", digest).put("progress", "Durable checkpoint")
                .put("decisions", new JSONArray()).put("openItems", new JSONArray()).put("evidence", new JSONArray()));
    }

    private static List<String> starts(JSONObject work) {
        List<String> result = new ArrayList<>();
        if (!work.has("starts")) return result;
        for (Object raw : work.getJSONArray("starts")) {
            JSONObject start = (JSONObject) raw;
            String run = registry.createRun(identity, start.getString("key"), start.getJSONObject("request")).getString("runId");
            check(registry.createRun(identity, start.getString("key"), start.getJSONObject("request")).getString("runId").equals(run), "Generation replay");
            result.add(run);
        }
        return result;
    }

    private static void succeed(String run) throws Exception {
        coordinator.step(identity, run);
        JSONObject job = pollUntil();
        check(job != null && job.getString("runId").equals(run), "Child dispatch " + (job == null ? "null" : job.toString()));
        JSONObject call = new JSONObject().put("proposalId", "read-1").put("tool", "resource.read")
                .put("argumentsJson", new JSONObject().put("release", release).put("path", "guide.txt").put("offset", 0).put("limit", 1024).toString());
        respond(job, new JSONObject().put("kind", "tool_calls").put("calls", new JSONArray().put(call)));
        JSONObject next = null;
        for (int i = 0; i < 8 && next == null; i++) {
            coordinator.step(identity, run);
            next = poll();
        }
        respond(next, new JSONObject().put("kind", "final").put("text", "Evidence read"));
        coordinator.step(identity, run);
        check(store.read(T, S, run).getJSONObject("snapshot").getString("state").equals("succeeded"), "Child completion");
    }

    private static void graphAndReview() throws Exception {
        String id = create("Read A and B then combine", null);
        advance(id); respond(poll(), plan(goal("a"), goal("b"), goal("c", "a", "b")));
        advance(id); summary();
        JSONObject work = advance(id);
        check(work.getJSONArray("starts").length() == 2, "Two ready roots");
        check(advance(id).getJSONArray("starts").length() == 2, "Crash reservation replay");
        List<String> roots = starts(work);
        check(advance(id).getJSONArray("starts").length() == 0, "Parallelism capped at two");
        succeed(roots.get(0));
        check(advance(id).getJSONArray("starts").length() == 0, "Dependent waits for both roots");
        succeed(roots.get(1)); advance(id); summary();
        List<String> finalRuns = starts(advance(id));
        check(finalRuns.size() == 1, "Dependent unlocked");
        JSONObject continuity = catalog.pinned(T, S, finalRuns.get(0)).getJSONObject("taskContext");
        JSONObject reference = continuity.getJSONArray("evidence").getJSONObject(0);
        JSONObject readback = new JSONObject(reference.toString()).put("offset", 0).put("limit", 8192);
        readback.remove("type"); readback.remove("inputRevision");
        JSONObject page = (JSONObject) resources.invoke(identity, finalRuns.get(0), "context.read_result", readback);
        check(page.getString("resultHash").equals(reference.getString("resultHash")), "Cross-run original evidence read");
        fail("TASK_EVIDENCE_REFERENCE_INVALID", () -> resources.invoke(identity, finalRuns.get(0), "context.read_result",
                new JSONObject(readback.toString()).put("resultHash", String.join("", Collections.nCopies(64, "0")))));
        fail("RESOURCE_FORBIDDEN", () -> resources.invoke(new ProfileRegistry.Identity(T, S, Collections.emptySet()),
                finalRuns.get(0), "context.read_result", readback));
        succeed(finalRuns.get(0)); advance(id); summary(); advance(id); advance(id);
        JSONObject review = poll();
        check(review.getString("purpose").equals("task.review"), "Final review phase");
        JSONArray evidence = tasks.completionContext(T, S, id).getJSONArray("evidence");
        check(evidence.length() == 3, "Built-in host evidence collected");
        JSONArray references = new JSONArray();
        for (Object raw : evidence) {
            JSONObject fact = (JSONObject) raw;
            references.put(new JSONObject().put("runId", fact.getString("runId")).put("intent", fact.getString("intent")).put("resultHash", fact.getString("resultHash")));
        }
        respond(review, new JSONObject().put("verdict", "satisfied").put("satisfiedConditions", new JSONArray().put("All sources read"))
                .put("missingEvidence", new JSONArray()).put("evidence", references).put("nextAction", "complete"));
        work = advance(id);
        JSONObject completed = tasks.complete(T, S, id, work.getLong("fence"), new JSONObject().put("satisfied", true));
        check(completed.getString("state").equals("succeeded"), "Task completion");
        check(completed.getJSONObject("usage").getLong("rounds") == 6, "Cross-run round accounting");
        check(tasks.events(T, S, id, 0, 1000).getJSONArray("events").length() > 10, "Durable task events");
        pass("Task DAG, two-way concurrency, generation replay, source-bound evidence, summary and review");
    }

    private static void validation() throws Exception {
        fail("TASK_PLAN_CYCLE", () -> TaskProtocol.plan(plan(goal("a", "b"), goal("b", "a")), 1, CAPS));
        fail("TASK_CAPABILITY_UNAVAILABLE", () -> TaskProtocol.plan(plan(goal("a").put("capabilities", new JSONArray().put("missing"))), 1, CAPS));
        fail("TASK_PLAN_VERSION_CONFLICT", () -> TaskProtocol.plan(plan(goal("a")), 2, CAPS));
        JSONObject original = plan(goal("a"), goal("b", "a"));
        JSONObject renamed = plan(goal("x"), goal("y", "x"));
        renamed.getJSONArray("subgoals").getJSONObject(0).put("objective", original.getJSONArray("subgoals").getJSONObject(0).getJSONObject("objective"));
        renamed.getJSONArray("subgoals").getJSONObject(1).put("objective", original.getJSONArray("subgoals").getJSONObject(1).getJSONObject("objective"));
        check(TaskProtocol.fingerprint(original).equals(TaskProtocol.fingerprint(renamed)), "Renaming cannot evade strategy fingerprint");
        pass("Strict phase version, DAG, capabilities and normalized strategy validation");
    }

    private static long bindings(String id) throws Exception {
        try (Connection c = config.connect(); PreparedStatement s = c.prepareStatement(
                "SELECT COUNT(*) FROM harness_task_run WHERE task_id=?")) {
            s.setString(1, id);
            try (ResultSet rows = s.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }

    private static void childCreationRecovery() throws Exception {
        AtomicReference<String> fault = new AtomicReference<>();
        JdbcRunStore interrupted = new JdbcRunStore(config, boundary -> {
            if (fault.compareAndSet(boundary, null)) throw new IllegalStateException("Injected child transaction interruption");
        });
        ProfileRegistry interruptedRegistry = new ProfileRegistry(new CatalogStore(interrupted, config.mysql()),
                null, ExecutionProfiles.load(settings));
        for (String boundary : Arrays.asList("beforeCommit", "afterCommit")) {
            String id = create("Recover child creation at " + boundary, new JSONObject().put("summaryCalls", 0));
            advance(id); respond(poll(), plan(goal("a")));
            JSONObject reserved = advance(id).getJSONArray("starts").getJSONObject(0);
            String key = reserved.getString("key");
            JSONObject request = reserved.getJSONObject("request");
            fail(boundary.equals("beforeCommit") ? "STORE_UNAVAILABLE" : "STORE_COMMIT_OUTCOME_UNKNOWN",
                    () -> interruptedRegistry.createRun(identity, key, request, pin -> fault.set(boundary)));
            boolean committed = boundary.equals("afterCommit");
            check(bindings(id) == (committed ? 1 : 0), "Atomic child binding at " + boundary);
            JSONObject goal = tasks.read(T, S, id).getJSONArray("subgoals").getJSONObject(0);
            check(goal.getString("state").equals(committed ? "running" : "starting"), "No partial generation state");
            String priorRun = goal.optString("runId");
            try (Connection c = config.connect(); PreparedStatement s = c.prepareStatement(
                    "UPDATE harness_task SET lease_until=0 WHERE task_id=?")) {
                s.setString(1, id); s.executeUpdate();
            }
            TaskStore reopened = new TaskStore(new JdbcRunStore(config), config.mysql());
            JSONObject replay = reopened.advance(T, S, id, "restarted-owner", CAPS);
            check(replay.getJSONArray("starts").length() == (committed ? 0 : 1), "Restart replays only unbound reservations");
            if (!committed) check(replay.getJSONArray("starts").getJSONObject(0).getString("key").equals(key), "Stable generation key");
            ProfileRegistry reopenedRegistry = new ProfileRegistry(new CatalogStore(new JdbcRunStore(config), config.mysql()),
                    null, ExecutionProfiles.load(settings));
            String run = reopenedRegistry.createRun(identity, key, request).getString("runId");
            check(!committed || priorRun.equals(run), "Lost commit receipt replays original run");
            check(reopenedRegistry.createRun(identity, key, request).getString("runId").equals(run), "Duplicate creation replay");
            check(reopened.advance(T, S, id, "restarted-owner", CAPS).getJSONArray("starts").length() == 0
                    && bindings(id) == 1, "Repeated scans retain exactly one child");
            reopened.cancel(T, S, id);
            coordinator.step(identity, run);
        }
        pass("Child creation rollback, lost commit receipt, reopened stores and duplicate scans preserve one generation");
    }

    private static JSONObject replan(long base, JSONObject replacement) {
        return new JSONObject().put("basePlanVersion", base).put("planVersion", base + 1).put("reason", "Use a different evidence route")
                .put("changes", new JSONArray().put(new JSONObject().put("operation", "upsert").put("subgoalId", replacement.getString("id")).put("subgoal", replacement)))
                .put("nextSubgoals", new JSONArray().put(replacement.getString("id"))).put("recoveryActions", new JSONArray()
                        .put(new JSONObject().put("subgoalId", replacement.getString("id")).put("action", "retry").put("reason", "Changed source")))
                .put("budget", plan(replacement).getJSONObject("budget"));
    }

    private static List<String> begin(String id, JSONObject proposal) {
        advance(id); respond(poll(), proposal);
        return starts(advance(id));
    }

    private static String repeatedFailure(String id) throws Exception {
        String run = begin(id, plan(goal("a"))).get(0);
        JdbcRunStore.Lease lease = running(run, 60000);
        for (int n = 0; n < 3; n++) ProgressTest.step(lease, n, "resource.read", ProgressTest.args(0),
                new JSONObject().put("status", "error").put("artifacts", new JSONArray()).put("errorCode", "SCHEMA_INVALID"));
        store.release(lease, version(run));
        for (int n = 0; n < 12 && !TaskStore.terminal(store.read(T, S, run).getJSONObject("snapshot").getString("state")); n++)
            coordinator.step(identity, run);
        check(store.read(T, S, run).getJSONObject("snapshot").getString("state").equals("failed"), "Repeated error stops child");
        advance(id);
        check(tasks.read(T, S, id).getJSONObject("lastError").getString("errorCode").equals("TASK_NO_PROGRESS"), "Child diagnostic retained for replanning");
        JSONObject job = poll();
        check(job != null && job.getString("purpose").equals("task.replan"), "Repeated error schedules durable replan");
        return job.toString();
    }

    private static void recoveryAndBudgets() throws Exception {
        JSONObject noSummary = new JSONObject().put("summaryCalls", 0);
        String id = create("Recover after repeated bad query", noSummary);
        JSONObject job = new JSONObject(repeatedFailure(id));
        JSONObject changed = goal("a");
        changed.getJSONObject("objective").put("instruction", "Read guide using a corrected query route");
        respond(job, replan(1, changed));
        String run = starts(advance(id)).get(0);
        check(tasks.read(T, S, id).getInt("recoveryAttempts") == 1, "Recovery persisted across child runs");
        succeed(run); advance(id); advance(id);
        JSONObject review = poll();
        JSONArray refs = tasks.completionContext(T, S, id).getJSONObject("task").getJSONArray("evidence");
        JSONArray exact = new JSONArray();
        for (Object raw : refs) {
            JSONObject ref = (JSONObject) raw;
            exact.put(new JSONObject().put("runId", ref.getString("runId")).put("intent", ref.getString("intent")).put("resultHash", ref.getString("resultHash")));
        }
        respond(review, new JSONObject().put("verdict", "satisfied").put("satisfiedConditions", new JSONArray().put("Corrected source read"))
                .put("missingEvidence", new JSONArray()).put("evidence", exact).put("nextAction", "complete"));
        JSONObject work = advance(id);
        check(tasks.complete(T, S, id, work.getLong("fence"), new JSONObject().put("satisfied", true)).getString("state").equals("succeeded"), "Recovery reaches final acceptance");

        id = create("Repeated plan is bounded", noSummary);
        job = new JSONObject(repeatedFailure(id));
        respond(job, replan(1, goal("a")));
        check(advance(id).getString("state").equals("blocked"), "Unchanged normalized strategy is blocked");

        String budgetTask = create("Accumulate child budgets", new JSONObject().put("summaryCalls", 0).put("rounds", 6));
        JSONObject proposal = plan(goal("a"), goal("b", "a"), goal("c", "b"), goal("d", "c"));
        proposal.getJSONObject("budget").put("rounds", 6);
        List<String> pending = begin(budgetTask, proposal);
        for (int n = 0; n < 3; n++) {
            check(pending.size() == 1, "Sequential budget fixture");
            succeed(pending.get(0)); pending = starts(advance(budgetTask));
        }
        JSONObject exhausted = tasks.read(T, S, budgetTask);
        check(pending.isEmpty() && exhausted.getString("state").equals("failed") && exhausted.getJSONObject("usage").getLong("rounds") == 6,
                "Three child runs share the task round ceiling");
        pass("Three-repeat replan, changed strategy completion, repeated-plan block and cross-run budget ceiling");
    }

    private static void fallbackAndRevision() throws Exception {
        String id = create("Fallback after invalid semantic summary", new JSONObject().put("inputBytes", 65536));
        advance(id); respond(poll(), plan(goal("a"), goal("b", "a")));
        advance(id);
        JSONObject job = poll();
        respond(job, new JSONObject().put("sourceDigest", String.join("", Collections.nCopies(64, "0"))).put("progress", "Invalid source")
                .put("decisions", new JSONArray()).put("openItems", new JSONArray()).put("evidence", new JSONArray()));
        String first = starts(advance(id)).get(0);
        JSONObject pin = catalog.pinned(T, S, first);
        check(!pin.getJSONObject("taskContext").has("summary") && ExecutionProfiles.execution(pin).getJSONObject("contextPolicy").getInt("maxInputBytes") == 65536,
                "Invalid summary uses deterministic continuity and task input ceiling");
        succeed(first); advance(id); summary();
        String second = starts(advance(id)).get(0);
        check(catalog.pinned(T, S, second).getJSONObject("taskContext").getJSONArray("evidence").length() == 1, "Raw references survive summary fallback");
        JSONObject message = RuntimeTest.request("Recheck both sources under the revised requirement");
        tasks.message(T, S, id, "revision-1", message);
        tasks.message(T, S, id, "revision-1", message);
        coordinator.step(identity, second);
        JSONObject work = advance(id);
        check(work.getLong("inputRevision") == 1, "Input revision replay is idempotent");
        check(work.getInt("recoveryAttempts") == 0, "User revision checkpoint does not consume recovery");
        job = poll();
        check(job != null && job.getString("purpose").equals("task.replan"), "Safe checkpoint resumes replan");
        JSONObject replacement = goal("a");
        replacement.getJSONObject("objective").put("instruction", "Recheck revised evidence");
        respond(job, replan(1, replacement));
        work = advance(id);
        summary();
        work = advance(id);
        check(work.getLong("plannedInputRevision") == 1 && work.getJSONArray("subgoals").getJSONObject(0).getString("state").equals("starting"),
                "Prior accepted goal requires acceptance under revised input");
        tasks.cancel(T, S, id);
        pass("Summary digest rejection, original evidence, input ceiling and revised-input safe checkpoint");
    }

    private static void untrustedCompletion() throws Exception {
        String id = create("Require physical evidence", new JSONObject().put("summaryCalls", 0));
        String run = begin(id, plan(goal("a"))).get(0);
        coordinator.step(identity, run);
        respond(pollUntil(), new JSONObject().put("kind", "final").put("text", "Everything has been completed"));
        coordinator.step(identity, run);
        JSONObject work = advance(id);
        check(!work.getString("state").equals("succeeded") && tasks.completionContext(T, S, id).getJSONArray("evidence").length() == 0,
                "Model assertion cannot accept a goal without trusted evidence");
        tasks.cancel(T, S, id);
        pass("Model-only completion cannot satisfy task acceptance");
    }

    private static void failChild(String run) {
        JdbcRunStore.Lease lease = running(run, 60000);
        store.finish(lease, version(run), "failed", "confirmed", new JSONObject().put("errorCode", "TASK_NO_PROGRESS"), new JSONArray());
        store.release(lease, version(run));
    }

    private static void recoveryBounds() throws Exception {
        String id = create("Bound per-goal recoveries", new JSONObject().put("summaryCalls", 0));
        List<String> runs = begin(id, plan(goal("a")));
        for (int attempt = 0; attempt < 4; attempt++) {
            failChild(runs.get(0));
            JSONObject work = advance(id);
            if (attempt == 3) {
                check(work.getString("state").equals("blocked") && work.getInt("recoveryAttempts") == 3,
                        "Per-goal recovery never exceeds three");
                check(work.getJSONArray("subgoals").getJSONObject(0).getInt("recoveryAttempts") == 3, "Per-goal persisted count capped");
                String sibling = runs.get(1);
                check(tasks.checkpoint(T, S, sibling).equals("TASK_BLOCKED"), "Blocked sibling reaches a safe stop");
                JdbcRunStore.Lease lease = running(sibling, 60000);
                fail("TASK_BLOCKED", () -> store.intent(lease, version(sibling), "round", "blocked-round", 1,
                        new JSONObject().put("request", new JSONObject()), 0, 0));
                store.release(lease, version(sibling));
                coordinator.step(identity, sibling);
                check(advance(id).getInt("recoveryAttempts") == 3 && poll() == null, "Blocked children cannot reopen planning");
            } else {
                JSONObject replacement = goal("a");
                replacement.getJSONObject("objective").put("instruction", "Recovery route " + attempt);
                JSONObject decision = replan(attempt + 1, replacement);
                if (attempt == 2) decision.getJSONArray("changes").put(new JSONObject().put("operation", "upsert")
                        .put("subgoalId", "b").put("subgoal", goal("b")));
                respond(poll(), decision);
                runs = starts(advance(id));
            }
        }
        tasks.cancel(T, S, id);

        id = create("Bound global recoveries across replacement goals", new JSONObject().put("summaryCalls", 0));
        runs = begin(id, plan(goal("g0")));
        for (int attempt = 0; attempt < 9; attempt++) {
            failChild(runs.get(0));
            JSONObject work = advance(id);
            if (attempt == 8) {
                check(work.getString("state").equals("blocked") && work.getInt("recoveryAttempts") == 8,
                        "Task recovery never exceeds eight across new goal identities");
            } else {
                JSONObject decision = replan(attempt + 1, goal("g" + (attempt + 1)));
                decision.getJSONArray("changes").put(new JSONObject().put("operation", "remove").put("subgoalId", "g" + attempt));
                respond(poll(), decision);
                runs = starts(advance(id));
            }
        }
        tasks.cancel(T, S, id);
        pass("Recovery ceilings, blocked sibling checkpoints and global recovery identity boundaries");
    }

    public static final class TaskGuard implements CompletionGuard {
        static boolean satisfied;
        static int calls;
        public TaskGuard(Properties properties) {}
        public void validate(Resources resources) throws Exception { resources.json(FILE); }
        public JSONObject check(Resources resources, JSONArray evidence) {
            return new JSONObject().put("satisfied", true).put("maxRepairs", 0).put("missing", new JSONArray());
        }
        public JSONObject checkTask(Resources resources, JSONArray evidence, JSONObject task) throws Exception {
            RuntimeTest.check(resources.json(FILE).getString("version").equals("1"), "Task guard reads pinned requirements");
            RuntimeTest.check(resources.taskInput().getLong("inputRevision") == task.getLong("inputRevision"), "Task guard input revision");
            RuntimeTest.check(task.getJSONArray("evidence").length() > 0, "Task guard receives source-bound references");
            calls++;
            return new JSONObject().put("satisfied", satisfied).put("missing", satisfied ? new JSONArray()
                    : new JSONArray().put(new JSONObject().put("code", "BUSINESS_ACCEPTANCE_REQUIRED")));
        }
    }

    private static JSONObject acceptedReview(String id) {
        JSONArray refs = new JSONArray();
        for (Object raw : tasks.completionContext(T, S, id).getJSONArray("evidence")) {
            JSONObject fact = (JSONObject) raw;
            refs.put(new JSONObject().put("runId", fact.getString("runId")).put("intent", fact.getString("intent"))
                    .put("resultHash", fact.getString("resultHash")));
        }
        return new JSONObject().put("verdict", "satisfied").put("satisfiedConditions", new JSONArray().put("Source confirmed"))
                .put("missingEvidence", new JSONArray()).put("evidence", refs).put("nextAction", "complete");
    }

    private static String runtimeReview(ExecutionRuntime runtime, boolean satisfied) throws Exception {
        TaskGuard.satisfied = satisfied;
        JSONObject request = RuntimeTest.request("Check the overall business goal").put("skills", new JSONArray().put("test/guide"))
                .put("budget", new JSONObject().put("summaryCalls", 0));
        String id = runtime.createTask(identity, key(), request).getString("taskId");
        runtime.taskCoordinator.scan();
        JSONObject job = poll();
        check(job != null && job.getString("purpose").equals("task.plan"), "Runtime initial planner");
        respond(job, plan(goal("a")));
        runtime.taskCoordinator.scan();
        String run = tasks.read(T, S, id).getJSONArray("subgoals").getJSONObject(0).getString("runId");
        succeed(run);
        runtime.taskCoordinator.scan();
        runtime.taskCoordinator.scan();
        job = poll();
        check(job != null && job.getString("purpose").equals("task.review"), "Runtime final reviewer");
        respond(job, acceptedReview(id));
        runtime.taskCoordinator.scan();
        check(tasks.read(T, S, id).getString("state").equals(satisfied ? "succeeded" : "blocked"), "Host guard owns final task decision");
        return id;
    }

    private static void runtimeGuardAndSuccessors() throws Exception {
        coordinator.close();
        Map<String, byte[]> files = entries("Task guard fixture");
        files.put(CompletionGuard.FILE, bytes("{\"version\":\"1\"}"));
        release = upload(zip(manifest(files).put("version", "2"), files)).getString("digest");
        catalog.lifecycle(T, release, 1, "ready");
        JSONObject policy = catalog.tenantPolicy(T).put("skillReleases", new JSONArray().put(release));
        policy.put("version", JdbcRunStore.hash(policy));
        new ProfileRegistry(catalog).publish(T, policy);
        catalog.bind(T, "policy", "default", "default@" + policy.getString("version"), catalog.active(T, "policy", "default").getLong("version"));
        settings.setProperty("execution.repository", root.resolve("repository").toString());
        settings.setProperty("execution.repository.namespace", "runtime-test-repo");
        settings.setProperty("execution.repository.max.bytes", "8000000");
        settings.setProperty("execution.tools.enabled", "true");
        settings.setProperty("runner.grant.key", key() + key());
        settings.setProperty("broker.node.id", "task-runtime-node");
        Path guardConfig = root.resolve("task-guard.properties");
        Files.write(guardConfig, bytes(""));
        settings.setProperty("broker.completion.guard.class", TaskGuard.class.getName());
        settings.setProperty("broker.completion.guard.config", guardConfig.toString());
        try (ExecutionRuntime runtime = new ExecutionRuntime(store, settings, 60000)) {
            dispatcher = runtime.workers;
            session = null;
            session = dispatcher.apply(envelope("describe").put("descriptor", ExecutionTest.descriptor("task-backend")
                    .put("capacity", 2).put("maxInputBytes", 262144).put("maxWireBytes", 262144)), 1, () -> true).getString("sessionId");
            coordinator = runtime.coordinator;
            tasks = runtime.tasks;
            registry = runtime.profiles;
            int before = TaskGuard.calls;
            String parent = runtimeReview(runtime, true);
            String rejected = runtimeReview(runtime, false);
            check(TaskGuard.calls == before + 2, "Task-scope guard invoked through scheduler");
            check(tasks.read(T, S, rejected).getJSONObject("completion").getJSONObject("guard").getJSONArray("checks")
                    .getJSONObject(0).getJSONArray("missing").getJSONObject(0).getString("code").equals("BUSINESS_ACCEPTANCE_REQUIRED"), "Guard gap persisted");
            runtime.cancelTask(identity, rejected, key());

            JSONObject message = RuntimeTest.request("Continue with a new overall goal");
            String successorKey = key();
            JSONObject successor = runtime.taskMessage(identity, parent, successorKey, message);
            String successorId = successor.getString("taskId");
            check(successor.getString("parentTaskId").equals(parent) && successor.getInt("planVersion") == 0
                    && successor.getInt("inputRevision") == 0, "Terminal input creates a fresh linked Task");
            check(runtime.taskMessage(identity, parent, successorKey, message).getString("taskId").equals(successorId), "Successor message replay");
            check(tasks.completionContext(T, S, successorId).getJSONArray("evidence").length() == 0
                    && successor.getJSONArray("subgoals").length() == 0, "No implicit evidence or execution inheritance");
            runtime.cancelTask(identity, successorId, key());
            JSONArray refs = acceptedReview(parent).getJSONArray("evidence");
            JSONObject explicit = new JSONObject(message.toString()).put("evidenceReferences", refs);
            JSONObject inherited = runtime.taskMessage(identity, parent, key(), explicit);
            check(tasks.completionContext(T, S, inherited.getString("taskId")).getJSONArray("evidence").length() == 1,
                    "Only explicit confirmed evidence inherited");
            runtime.cancelTask(identity, inherited.getString("taskId"), key());
            refs.getJSONObject(0).put("resultHash", String.join("", Collections.nCopies(64, "0")));
            fail("TASK_EVIDENCE_REFERENCE_INVALID", () -> runtime.taskMessage(identity, parent, key(), explicit));

            String forged = create("Reject forged reviewer evidence", new JSONObject().put("summaryCalls", 0));
            String run = begin(forged, plan(goal("a"))).get(0);
            succeed(run); advance(forged); advance(forged);
            JSONObject decision = acceptedReview(forged);
            decision.getJSONArray("evidence").getJSONObject(0).put("resultHash", String.join("", Collections.nCopies(64, "0")));
            respond(poll(), decision);
            JSONObject work = advance(forged);
            check(!work.getString("state").equals("succeeded") && work.getJSONObject("lastError").getString("errorCode")
                    .equals("TASK_EVIDENCE_REFERENCE_INVALID"), "Reviewer cannot manufacture trusted evidence");
            tasks.cancel(T, S, forged);
        }
        pass("Runtime scheduler, task-scope guard veto, terminal successors, explicit evidence and forged review rejection");
    }

    public static void main(String[] args) throws Exception {
        prepare(); validation(); graphAndReview(); childCreationRecovery(); recoveryAndBudgets(); fallbackAndRevision(); untrustedCompletion(); recoveryBounds();
        runtimeGuardAndSuccessors(); coordinator.close();
    }
}
