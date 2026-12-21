package cube.service.harness.test;

import cube.service.harness.execution.*;
import cube.service.harness.protocol.Contract;
import cube.service.harness.runtime.*;
import cube.service.harness.store.*;
import org.json.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static cube.service.harness.test.RuntimeTest.*;

/** Durable external jobs and sessions, including restart and ambiguous commit windows. */
public final class ExternalExecutionTest {
    public static final class Jobs implements ExternalExecutionProvider {
        static final Map<String, JSONObject> receipts = new ConcurrentHashMap<>();
        static final Map<String, Consumer<JSONObject>> callbacks = new ConcurrentHashMap<>();
        static final AtomicInteger submits = new AtomicInteger();
        static final AtomicInteger queries = new AtomicInteger();
        private final String mode;

        public Jobs(Properties properties) { mode = properties.getProperty("mode"); }
        public String operation() { return "test.external." + mode; }
        public String executionMode() { return mode; }
        public String permission() { return "console.status.read"; }
        public JSONObject inputSchema() { return schema("value"); }
        public JSONObject resultSchema() { return schema("outcome"); }
        public void validate(JSONObject arguments) { Contract.validate(arguments, inputSchema()); }
        public void validateResult(JSONObject arguments, JSONObject result) { Contract.validate(result, resultSchema()); }
        public void submit(ProviderInvocation invocation, String ref, String hash, long deadline,
                           JSONObject arguments, Consumer<JSONObject> callback) {
            submits.incrementAndGet();
            JSONObject receipt = receipt(ref, hash, "running");
            check(receipts.putIfAbsent(ref, receipt) == null, "Provider was submitted twice");
            callbacks.put(ref, callback);
            callback.accept(receipt);
        }
        public JSONObject queryExecution(ProviderInvocation invocation, String ref, String hash) {
            queries.incrementAndGet();
            return new JSONObject(receipts.get(ref).toString());
        }
        public JSONObject cancelExecution(ProviderInvocation invocation, String ref, String hash) {
            return receipt(ref, hash, "cancelled");
        }
        public JSONObject readEvents(ProviderInvocation invocation, String ref, String cursor) {
            return new JSONObject().put("events", cursor.equals("event-1") ? new JSONArray() : new JSONArray().put(new JSONObject().put("message", "working")))
                    .put("nextCursor", "event-1");
        }
        public void close() { }
    }

    private static ToolJobStore jobs;
    private static Properties properties;
    private static final class Case {
        String run, ref, job;
        JdbcRunStore.Lease lease;
        JSONObject intent;
    }

    private static JSONObject schema(String field) {
        return new JSONObject().put("type", "object").put("properties", new JSONObject().put(field,
                new JSONObject().put("type", "string").put("maxLength", 64)))
                .put("required", new JSONArray().put(field)).put("additionalProperties", false);
    }

    private static JSONObject receipt(String ref, String hash, String state) {
        JSONObject result = new JSONObject().put("executionRef", ref).put("requestHash", hash)
                .put("incarnation", "external-instance-1").put("state", state);
        if (state.equals("completed")) result.put("result", new JSONObject().put("outcome", "done"));
        return result;
    }

    private static void prepare() throws Exception {
        ToolTest.prepare(Files.createTempDirectory(Paths.get("D:/Xu/tmp"), "cube-external-test-"), "");
        Map<String, byte[]> files = entries("External execution fixture");
        files.put("input.schema.json", RuntimeSupport.bytes(schema("value")));
        files.put("output.schema.json", RuntimeSupport.bytes(schema("outcome")));
        files.put("main.py", bytes("# Durable provider fixture\n"));
        JSONObject manifest = manifest(files).put("schemaVersion", 6).put("name", "test/external").put("runtime", ref("cpu"));
        for (Object raw : manifest.getJSONArray("files")) {
            JSONObject file = (JSONObject) raw;
            if (file.getString("path").equals("main.py")) file.put("role", "entrypoint");
        }
        for (String mode : Arrays.asList("job", "session")) manifest.getJSONArray("tools").put(new JSONObject()
                .put("name", "test.external." + mode).put("kind", "executable").put("entrypoint", "main.py")
                .put("inputSchema", "input.schema.json").put("outputSchema", "output.schema.json").put("permission", "console.status.read")
                .put("effect", "read-only").put("brokerOperation", "test.external." + mode).put("runnerType", "tool").put("executionMode", mode));
        release = upload(zip(manifest, files)).getString("digest");
        catalog.lifecycle(T, release, 1, "ready");
        JSONObject execution = task("1", release, "scripted", 4096).put("id", "external").put("schemaVersion", 2)
                .put("runtime", ref("cpu")).put("toolSetVersion", "external-v1")
                .put("requiredCapabilities", new JSONArray().put("resources").put("tool.execute"))
                .put("executionLimits", new JSONObject().put("maxRounds", 8).put("maxTools", 16).put("maxRepairs", 1)
                        .put("maxLifetimeMillis", 900000).put("maxActiveMillis", 600000));
        profiles.publish(T, execution); profiles.bind(T, "task", "external", "external@1", 0);
        properties = new Properties();
        properties.setProperty("runner.grant.key", "external-test-key-1234567890123456");
        properties.setProperty("broker.node.id", "external-test-node");
        properties.setProperty("broker.providers", "job,session");
        for (String mode : Arrays.asList("job", "session")) {
            Path file = root.resolve(mode + ".properties");
            Files.write(file, bytes("mode=" + mode + "\n"));
            properties.setProperty("broker.provider." + mode + ".class", Jobs.class.getName());
            properties.setProperty("broker.provider." + mode + ".config", file.toString());
        }
        jobs = new ToolJobStore(store, config.mysql());
    }

    private static Case make(String mode, boolean enqueue) throws Exception {
        Case value = new Case();
        value.run = profiles.createRun(identity, key(), "external", request("Long external operation")).getString("runId");
        value.lease = running(value.run, 60000);
        resources.activate(identity, value.run, release);
        String tool = "test.external." + mode;
        intent(value.lease, "call", "external-call", new JSONObject().put("proposalId", "external-call").put("tool", tool)
                .put("argumentsJson", new JSONObject().put("value", "fixture").toString()));
        value.intent = row(value.run, "call", "external-call");
        value.job = JdbcRunStore.hash(new JSONArray().put(value.run).put("external-call").put(1));
        value.ref = "execution-" + value.job;
        if (enqueue) jobs.enqueue(value.lease, value.intent, resources.executable(identity, value.run, tool));
        return value;
    }

    private static JSONObject execution(String ref) throws Exception {
        try (Connection c = config.connect(); PreparedStatement s = c.prepareStatement("SELECT * FROM harness_external_execution WHERE execution_ref=?")) {
            s.setString(1, ref);
            try (ResultSet r = s.executeQuery()) {
                check(r.next(), "External reservation missing");
                JSONObject value = new JSONObject();
                for (int i = 1; i <= r.getMetaData().getColumnCount(); i++) value.put(r.getMetaData().getColumnLabel(i), r.getObject(i));
                return value;
            }
        }
    }

    private static void sql(String statement, Object... args) throws Exception {
        try (Connection c = config.connect(); PreparedStatement s = c.prepareStatement(statement)) {
            for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
            s.executeUpdate();
        }
    }

    private static long countEvents(Case value, String type) {
        long count = 0;
        JSONArray events = store.events(T, S, value.run, 0, 256);
        for (Object raw : events) if (((JSONObject) raw).getString("type").equals(type)) count++;
        return count;
    }

    private static void await(BooleanSupplier condition, String description) throws Exception {
        for (int attempt = 0; attempt < 200 && !condition.getAsBoolean(); attempt++) Thread.sleep(20);
        check(condition.getAsBoolean(), description);
    }

    private static void durableStore() throws Exception {
        Case value = make("session", true);
        JSONObject claimed = jobs.external.claim(value.ref, "first-jvm");
        check(claimed.getBoolean("submit"), "Only initial reservation submits");
        long[] delays = {1000, 5000, 30000, 300000};
        for (long delay : delays) {
            long before = System.currentTimeMillis();
            jobs.external.defer(value.ref, claimed.getLong("lease_fence"), false);
            long remaining = execution(value.ref).getLong("next_poll_at") - before;
            check(remaining >= delay - 100 && remaining < delay + 2000, "Bounded poll delay " + delay);
            claimed = jobs.external.claim(value.ref, "restarted-jvm");
            check(!claimed.getBoolean("submit"), "Restart queries original executionRef");
        }
        long fence = claimed.getLong("lease_fence");
        String hash = claimed.getString("request_hash");
        jobs.external.receive("test.external.session", receipt(value.ref, hash, "running"), fence);
        jobs.external.cursor(value.ref, fence, "event-1", new JSONArray().put(new JSONObject().put("message", "working")));
        jobs.external.cursor(value.ref, fence, "event-1", new JSONArray().put(new JSONObject().put("message", "working")));
        check(countEvents(value, "external.events") == 1, "Session cursor replay deduplicated");
        fail("EXTERNAL_REFERENCE_CONFLICT", () -> jobs.external.receive("test.external.session", receipt(value.ref, "0", "completed"), null));
        fail("EXTERNAL_INCARNATION_CONFLICT", () -> jobs.external.receive("test.external.session",
                receipt(value.ref, hash, "completed").put("incarnation", "different-instance"), null));
        jobs.external.receive("test.external.session", receipt(value.ref, hash, "completed"), fence);
        jobs.external.receive("test.external.session", receipt(value.ref, hash, "completed"), null);
        check(countEvents(value, "external.completed") == 1 && jobs.job(value.job).getInt("actual_finished") == 1, "Callback and poll settle once");
        fail("EXTERNAL_RESULT_CONFLICT", () -> jobs.external.receive("test.external.session",
                receipt(value.ref, hash, "completed").put("result", new JSONObject().put("outcome", "different")), null));
        store.release(value.lease, version(value.run));

        Case pending = make("job", true);
        jobs.cancel(pending.lease, pending.job);
        check(jobs.external.claim(pending.ref, "cancel-jvm") == null && execution(pending.ref).getString("status").equals("cancelled"), "Cancel before submit has no provider effect");
        store.release(pending.lease, version(pending.run));

        Case unknown = make("job", true);
        claimed = jobs.external.claim(unknown.ref, "lost-jvm");
        jobs.external.defer(unknown.ref, claimed.getLong("lease_fence"), true);
        claimed = jobs.external.claim(unknown.ref, "new-jvm");
        check(!claimed.getBoolean("submit") && jobs.job(unknown.job).getString("effect_status").equals("unknown"), "Unknown effect stays isolated without resubmit");
        jobs.cancel(unknown.lease, unknown.job);
        jobs.external.defer(unknown.ref, claimed.getLong("lease_fence"), false);
        claimed = jobs.external.claim(unknown.ref, "cancel-jvm");
        check(claimed.getBoolean("cancel"), "Unknown execution cancellation is reconciled");
        jobs.external.receive("test.external.job", receipt(unknown.ref, claimed.getString("request_hash"), "completed"), claimed.getLong("lease_fence"));
        check(jobs.job(unknown.job).getString("effect_status").equals("completed"), "Late completion preserves physical evidence after cancellation request");
        store.release(unknown.lease, version(unknown.run));
        pass("External ref replay, bounded polling, session cursors, cancellation, unknown isolation and late results");
    }

    private static void brokerRestartAndWait() throws Exception {
        ToolBroker broker = new ToolBroker(jobs, identity, properties);
        RunCoordinator coordinator = new RunCoordinator(store, new ModelJobStore(store, config.mysql()), catalog, identity, resources, broker);
        Case value = make("job", false);
        store.release(value.lease, version(value.run));
        coordinator.step(identity, value.run);
        coordinator.step(identity, value.run);
        await(() -> Jobs.callbacks.containsKey(value.ref), "External provider submission");
        check(store.read(T, S, value.run).getJSONObject("snapshot").getString("state").equals("waiting_external"), "Normal run path suspends durably");
        long now = System.currentTimeMillis();
        sql("UPDATE harness_run SET created_at=?,wait_started_at=?,external_wait_started_at=? WHERE run_id=?", now - 360010, now - 360000, now - 360000, value.run);
        check(!new ModelJobStore(store, config.mysql()).activeExpired(T, S, value.run, 60000), "Six-minute external wait excluded from active time");
        JdbcRunStore.Lease other = store.acquire(T, S, value.run, "slot-probe", version(value.run), 10000);
        store.release(other, version(value.run));
        jobs.identity("external-runner", "cpu", 1);
        check(jobs.poll("external-runner", "cpu", "runner-instance", true, broker::wire) == null, "External wait occupies no tool runner slot");
        int submits = Jobs.submits.get();
        coordinator.close(); broker.close();
        jobs = new ToolJobStore(new JdbcRunStore(config), config.mysql());
        ToolBroker restarted = new ToolBroker(jobs, identity, properties);
        int queries = Jobs.queries.get();
        sql("UPDATE harness_external_execution SET next_poll_at=0,lease_until=0 WHERE execution_ref=?", value.ref);
        restarted.advanceExternalExecutions();
        await(() -> Jobs.queries.get() > queries, "Restart reconciles original ref");
        check(Jobs.submits.get() == submits, "Restart never repeats provider submission");
        JSONObject complete = receipt(value.ref, execution(value.ref).getString("request_hash"), "completed");
        Jobs.callbacks.get(value.ref).accept(complete);
        Jobs.callbacks.get(value.ref).accept(complete);
        check(countEvents(value, "external.completed") == 1, "Late duplicate callback is idempotent across broker restart");
        restarted.close();
        pass("External wait beyond five minutes releases run/runner slots and survives JVM ledger reopen");
    }

    private static void commitRetry() throws Exception {
        AtomicBoolean failCommit = new AtomicBoolean(false);
        Thread callbackThread = Thread.currentThread();
        JdbcRunStore injected = new JdbcRunStore(config, boundary -> {
            if (Thread.currentThread() == callbackThread && boundary.equals("beforeCommit")
                    && failCommit.compareAndSet(true, false)) throw new RuntimeException("receipt commit interrupted");
        });
        jobs = new ToolJobStore(injected, config.mysql());
        ToolBroker broker = new ToolBroker(jobs, identity, properties);
        Case value = make("job", true);
        await(() -> Jobs.callbacks.containsKey(value.ref), "Commit retry provider submission");
        int submits = Jobs.submits.get();
        JSONObject complete = receipt(value.ref, execution(value.ref).getString("request_hash"), "completed");
        failCommit.set(true);
        Jobs.callbacks.get(value.ref).accept(complete);
        check(!failCommit.get(), "Callback receipt transaction consumed the injected failure");
        await(() -> jobs.job(value.job).getInt("actual_finished") == 1, "Cached receipt retry after rollback");
        check(Jobs.submits.get() == submits && countEvents(value, "external.completed") == 1, "Receipt DB retry preserves exactly one external effect");
        store.release(value.lease, version(value.run));
        broker.close();
        pass("External callback commit rollback retries the receipt without replaying provider execution");
    }

    public static void main(String[] args) throws Exception {
        prepare(); durableStore(); brokerRestartAndWait(); commitRetry();
    }
}
