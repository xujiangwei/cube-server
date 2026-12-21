package cube.service.harness.test;

import cube.service.harness.*;
import cube.service.harness.execution.DefaultProfiles;
import cube.service.harness.execution.ModelProfiles;
import cube.service.harness.runtime.*;
import cube.service.harness.store.*;
import org.json.*;

import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Integration tests against a fresh disposable SQLite or MySQL database. */
public final class StoreBootstrapTest {
    private static Properties properties;
    private static StoreConfig config;
    private static Path root;

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static void sql(String text) throws Exception {
        try (Connection c = config.connect(); Statement s = c.createStatement()) { s.execute(text); }
    }
    private static long count(String table, String tenant) throws Exception {
        try (Connection c = config.connect(); PreparedStatement s = c.prepareStatement("SELECT COUNT(*) FROM " + table + " WHERE tenant=?")) {
            s.setString(1, tenant);
            try (ResultSet r = s.executeQuery()) { r.next(); return r.getLong(1); }
        }
    }
    public static Path writeTemplates(Path path, String version) throws Exception {
        Files.createDirectories(path);
        JSONObject policy = new JSONObject(new String(Files.readAllBytes(RuntimeTest.templateDirectory().resolve("default.json")), "UTF-8"));
        policy.put("version", version);
        Files.write(path.resolve("default.json"), RuntimeSupport.bytes(policy));
        return path;
    }
    private static void startup() throws Exception {
        // A reader must never initialize an empty database.
        try { new JdbcRunStore(config); throw new AssertionError("Reader initialized empty store"); }
        catch (StoreException expected) { }
        Path privateConfig = root.resolve("startup.properties");
        try (OutputStream out = Files.newOutputStream(privateConfig)) { properties.store(out, "Disposable test"); }
        if (config.mysql()) {
            Process crash = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"), Child.class.getName(), privateConfig.toString(), "--crash")
                    .redirectErrorStream(true).redirectOutput(root.resolve("ddl-crash.log").toFile()).start();
            check(crash.waitFor(30, TimeUnit.SECONDS) && crash.exitValue() == 73, "DDL interruption child failed");
        }
        List<Process> startups = new ArrayList<>();
        for (int i = 0; i < 2; i++) startups.add(new ProcessBuilder(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), privateConfig.toString(), "--startup")
                .redirectErrorStream(true).redirectOutput(root.resolve("startup-child-" + i + ".log").toFile()).start());
        for (Process child : startups) check(child.waitFor(90, TimeUnit.SECONDS) && child.exitValue() == 0,
                "Concurrent JVM startup failed");
        for (int i = 0; i < 2; i++) {
            HarnessService service = new HarnessService(new HarnessConfig(properties));
            try { service.start(); check(service.isStarted() && service.runStore() != null, "Automatic startup failed"); }
            finally { service.stop(); }
        }
        JdbcRunStore store = new JdbcRunStore(config);
        String run = store.create("retained", "user", "startup", "profile", new JSONObject()).getString("runId");
        sql("DROP TABLE harness_tenant");
        sql("DROP INDEX harness_recovery" + (config.mysql() ? " ON harness_run" : ""));
        if (config.mysql()) sql("ALTER TABLE harness_model_job DROP COLUMN finished_at");
        StoreBootstrap.selfCheck(config);
        check(store.read("retained", "user", run).getJSONObject("snapshot").getString("state").equals("queued"), "Repair lost run data");
        // An unrecognized column is a conflict, never automatically rewritten.
        sql("ALTER TABLE harness_tenant ADD COLUMN unexpected INTEGER");
        try { StoreBootstrap.selfCheck(config); throw new AssertionError("Conflicting table accepted"); }
        catch (StoreException e) { check(e.code.equals("STORE_SCHEMA_MISMATCH"), e.code); }
        sql("DROP TABLE harness_tenant");
        ExecutorService threads = Executors.newFixedThreadPool(3);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int i = 0; i < 3; i++) work.add(threads.submit(() -> {
                try { StoreBootstrap.selfCheck(config); } catch (Exception e) { throw new RuntimeException(e); }
            }));
            for (Future<?> future : work) future.get(90, TimeUnit.SECONDS);
        } finally { threads.shutdownNow(); }
        System.out.println("PASS: empty/repeated service startup, concurrent JVM construction, missing objects, conflicts and retained data");
    }
    private static void tenantInitialization() throws Exception {
        Path directory = writeTemplates(root.resolve("templates"), "1");
        TenantTemplates templates = TenantTemplates.load(directory);
        JdbcRunStore store = new JdbcRunStore(config);
        CatalogStore catalog = new CatalogStore(store, config.mysql());
        ExecutorService threads = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int i = 0; i < 6; i++) work.add(threads.submit(() -> catalog.ensureTenant("new.example.com", templates)));
            for (Future<?> future : work) future.get(30, TimeUnit.SECONDS);
        } finally { threads.shutdownNow(); }
        check(count("harness_tenant", "new.example.com") == 1 && count("harness_profile", "new.example.com") == 1
                && count("harness_binding", "new.example.com") == 1, "Concurrent first access duplicated tenant data");
        ProfileRegistry.Identity user = new ProfileRegistry.Identity("new.example.com", "10001", ProfileRegistry.PLATFORM_PERMISSIONS);
        JSONObject request = new JSONObject().put("input", new JSONObject().put("instruction", "hello").put("attachmentIds", new JSONArray()));
        Properties deployment = new Properties(); deployment.setProperty("execution.profiles", RuntimeTest.deploymentDirectory().toString());
        new ProfileRegistry(catalog, null, ExecutionProfiles.load(deployment)).createRun(user, "first", request);
        check(count("harness_profile", "new.example.com") == 1, "Creating a run copied server models into the tenant");
        AtomicBoolean fail = new AtomicBoolean(true);
        CatalogStore faulty = new CatalogStore(new JdbcRunStore(config, boundary -> {
            if (boundary.equals("beforeCommit") && fail.getAndSet(false)) throw new StoreException("STORE_UNAVAILABLE");
        }), config.mysql());
        try { faulty.ensureTenant("retry.example.com", templates); throw new AssertionError("Fault was lost"); }
        catch (StoreException expected) { }
        check(count("harness_tenant", "retry.example.com") == 0 && count("harness_profile", "retry.example.com") == 0
                && count("harness_binding", "retry.example.com") == 0, "Partial tenant committed");
        faulty.ensureTenant("retry.example.com", templates);
        TenantTemplates updated = TenantTemplates.load(writeTemplates(directory, "2"));
        catalog.ensureTenant("new.example.com", updated);
        catalog.ensureTenant("other.example.com", updated);
        check(catalog.tenantPolicy("new.example.com").getString("version").equals("1"), "Existing tenant followed template change");
        check(catalog.tenantPolicy("other.example.com").getString("version").equals("2"), "New tenant did not use new template");
        catalog.ensureTenant("snapshot.example.com", templates);
        check(catalog.tenantPolicy("snapshot.example.com").getString("version").equals("1"), "Startup snapshot was mutable");
        // Cross-JVM first access uses the database's unique row and transaction lock.
        Path privateConfig = root.resolve("bootstrap.properties");
        try (OutputStream out = Files.newOutputStream(privateConfig)) { properties.store(out, "Disposable bootstrap fixture"); }
        List<Process> children = new ArrayList<>();
        for (int i = 0; i < 2; i++) children.add(new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), privateConfig.toString(), directory.toString())
                .redirectErrorStream(true).redirectOutput(root.resolve("tenant-child-" + i + ".log").toFile()).start());
        for (Process child : children) check(child.waitFor(30, TimeUnit.SECONDS) && child.exitValue() == 0, "Cross-JVM initialization failed");
        check(count("harness_profile", "process.example.com") == 1 && count("harness_tenant", "process.example.com") == 1,
                "Cross-JVM initialization duplicated data");
        System.out.println("PASS: atomic tenant defaults, direct run, concurrency across JVMs, rollback/retry, tenant-only policy, isolation and template snapshots");
    }
    private static void invalidTemplates() throws Exception {
        Path path = writeTemplates(root.resolve("invalid-templates"), "1");
        JSONObject policy = new JSONObject(new String(Files.readAllBytes(path.resolve("default.json")), "UTF-8"));
        Files.write(path.resolve("default.json"), RuntimeSupport.bytes(RuntimeSupport.copy(policy).put("model", "Baize")));
        try { TenantTemplates.load(path); throw new AssertionError("Tenant model selector accepted"); } catch (IOException expected) { }
        writeTemplates(path, "1");
        Files.copy(path.resolve("default.json"), path.resolve("duplicate.json"));
        try { TenantTemplates.load(path); throw new AssertionError("Duplicate policy accepted"); } catch (IOException expected) { }
        Files.delete(path.resolve("duplicate.json"));
        Files.write(path.resolve("model.json"), RuntimeSupport.bytes(ModelProfiles.model("Baize", false, 40960)));
        try { TenantTemplates.load(path); throw new AssertionError("Execution profile in tenant directory accepted"); } catch (IOException expected) { }
        Files.delete(path.resolve("model.json"));
        Files.write(path.resolve("default.json"), RuntimeSupport.bytes(RuntimeSupport.copy(policy).put("skillReleases", new JSONArray().put(String.join("", Collections.nCopies(64, "a"))))));
        try { TenantTemplates.load(path); throw new AssertionError("Unpublished skill reference accepted"); } catch (IOException expected) { }
        Properties invalid = new Properties(); invalid.putAll(properties);
        invalid.setProperty("execution.enabled", "true");
        invalid.setProperty("execution.profiles", RuntimeTest.deploymentDirectory().toString());
        invalid.setProperty("execution.repository", Files.createDirectory(root.resolve("invalid-repository")).toString());
        invalid.setProperty("execution.tenant.templates", path.toString());
        HarnessService service = new HarnessService(new HarnessConfig(invalid));
        try { service.start(); check(!service.isStarted() && service.runStore() == null, "Invalid templates did not fail startup"); }
        finally { service.stop(); }
        System.out.println("PASS: tenant execution fields, duplicates and uninitialized skill references rejected before readiness");
    }
    public static final class Child {
        public static void main(String[] args) throws Exception {
            Properties p = new Properties();
            try (InputStream in = Files.newInputStream(Paths.get(args[0]))) { p.load(in); }
            StoreConfig sc = new StoreConfig(p);
            if (args[1].equals("--startup")) {
                HarnessService service = new HarnessService(new HarnessConfig(p));
                try { service.start(); check(service.isStarted() && service.runStore() != null, "Child service startup failed"); }
                finally { service.stop(); }
                return;
            }
            if (args[1].equals("--crash")) {
                try (Connection c = sc.connect(); Statement s = c.createStatement();
                     InputStream in = StoreBootstrapTest.class.getResourceAsStream("/store/mysql.sql")) {
                    String[] ddl = new String(RuntimeSupport.read(in, 262144), "UTF-8").split(";");
                    s.execute(ddl[0]);
                    try (PreparedStatement q = c.prepareStatement("INSERT INTO harness_store_identity VALUES (1,?,?)")) {
                        q.setString(1, sc.identity); q.setString(2, StoreBootstrap.digest(sc)); q.executeUpdate();
                    }
                    s.execute(ddl[1]); s.execute(ddl[2]);
                    Runtime.getRuntime().halt(73);
                }
            }
            new CatalogStore(new JdbcRunStore(sc), sc.mysql()).ensureTenant("process.example.com", TenantTemplates.load(Paths.get(args[1])));
        }
    }
    private static void usageMigration() throws Exception {
        // Simulate the exact pre-accounting release while retaining all run data.
        for(String table:Arrays.asList("revision","hourly","call","store")) sql("DROP TABLE harness_ai_usage_"+table);
        String previous=config.mysql()?"dcda116b812ddb9ecc491e81e5614e72ce8b2e2ca134a39ef2ba3bf3424ce61b":"e722e01d82aeaff998fc45783308f8c2cb6ef923b48f04b32f402ce3cd9ee021";
        sql("UPDATE harness_store_identity SET schema_hash='"+previous+"' WHERE singleton=1");
        long before=count("harness_run","retained");
        StoreBootstrap.selfCheck(config);
        try(Connection c=config.connect()) {
            StoreBootstrap.verify(c,config);
            check(cube.aigc.usage.UsageLedger.one(c,"SELECT COUNT(*) AS n FROM harness_ai_usage_call").getLong("n")==0,"Migration invented historical calls");
        }
        check(count("harness_run","retained")==before,"Accounting migration lost existing runs");
        System.out.println("PASS: known previous schema upgraded with retained runs and no historical backfill");
    }

    private static void conversationMigration() throws Exception {
        if (config.mysql()) {
            sql("DROP INDEX harness_conversation_history ON harness_run");
            sql("DROP TABLE harness_conversation");
            sql("ALTER TABLE harness_run DROP COLUMN conversation_seq");
            sql("ALTER TABLE harness_run DROP COLUMN conversation_id");
            sql("UPDATE harness_store_identity SET schema_hash='f5715e1ce3857e3e88a4dd90075f0d31948fa137ee3a5aa127e6e8afa37468ee' WHERE singleton=1");
            long before = count("harness_run", "retained");
            StoreBootstrap.selfCheck(config);
            check(count("harness_run", "retained") == before, "Conversation migration lost existing runs");
        } else {
            Properties prior = new Properties();
            prior.putAll(properties);
            prior.setProperty("store.database", "harness_preconversation");
            prior.setProperty("store.sqlite.file", root.resolve("harness_preconversation.db").toString());
            StoreConfig legacy = new StoreConfig(prior);
            try (Connection c = legacy.connect(); Statement ddl = c.createStatement();
                 InputStream in = StoreBootstrapTest.class.getResourceAsStream("/store/sqlite.sql")) {
                String schema = new String(RuntimeSupport.read(in, 262144), "UTF-8");
                for (String statement : schema.split(";")) {
                    String sql = statement.trim();
                    if (!sql.isEmpty() && !sql.startsWith("CREATE TABLE harness_conversation ")
                            && !sql.startsWith("CREATE INDEX harness_conversation_history ")) {
                        ddl.execute(sql.replace("\r\n", "\n").replace(",\n    conversation_id VARCHAR(128),\n    conversation_seq BIGINT", "")
                                .replace(",\n    task_id VARCHAR(128),\n    subgoal_id VARCHAR(128),\n    plan_version BIGINT", ""));
                    }
                }
                try (PreparedStatement insert = c.prepareStatement("INSERT INTO harness_store_identity VALUES(1,?,?)")) {
                    insert.setString(1, legacy.identity);
                    insert.setString(2, "f32696b17e0e0d039772df63f61773cb788c909f1cbc4f539fcac6b3dd4f6e78");
                    insert.executeUpdate();
                }
                ddl.execute("INSERT INTO harness_run (run_id,tenant,subject_id,profile_version,state,version,event_seq,fence,lease_until,"
                        + "execution_settlement,usage_settlement,created_at,updated_at)"
                        + " VALUES('legacy','retained','user','profile','queued',0,0,0,0,'pending','settled',0,0)");
            }
            StoreBootstrap.selfCheck(legacy);
            JSONObject snapshot = new JdbcRunStore(legacy).read("retained", "user", "legacy").getJSONObject("snapshot");
            check(snapshot.getString("state").equals("queued") && !snapshot.has("conversationId"),
                    "Conversation migration lost the legacy run or assigned it a conversation");
        }
        System.out.println("PASS: conversation schema upgrade preserves preexisting run data");
    }

    private static void providerMigration() throws Exception {
        for (String table : Arrays.asList("data_source", "source_grant", "provider_fact", "admin_request")) sql("DROP TABLE harness_" + table);
        String previous = config.mysql() ? "23708b9e87686f3c0cc9d42afbff6add4a0b508a7ac73aecfb343f201a49e3d8" : "5369b969ed2bd18fb85d223df7ef2aa29e0f8d1299648795efc875a828afb838";
        sql("UPDATE harness_store_identity SET schema_hash='" + previous + "' WHERE singleton=1");
        long before = count("harness_run", "retained");
        StoreBootstrap.selfCheck(config);
        ProviderStore metadata = new ProviderStore(new JdbcRunStore(config), config.mysql());
        metadata.putSource("fixture", "source", "1", new JSONObject().put("fixture", true));
        StoreBootstrap.selfCheck(config);
        check(new ProviderStore(new JdbcRunStore(config), config.mysql()).source("fixture", "source@1").getBoolean("fixture"), "Restart lost source version");
        check(count("harness_run", "retained") == before, "Provider migration lost existing runs");
        System.out.println("PASS: legacy schema upgraded through startup; source versions and run data survive strict re-open");
    }

    public static void main(String[] args) throws Exception {
        root = Files.createTempDirectory("harness-bootstrap-");
        properties = new Properties();
        String file = System.getProperty("bootstrap.test.config", "");
        if (!file.isEmpty() && !file.startsWith("${")) {
            try (InputStream in = Files.newInputStream(Paths.get(file))) { properties.load(in); }
            check("true".equals(properties.getProperty("store.test.disposable")), "Disposable database required");
        } else {
            properties.setProperty("store.dialect", "sqlite");
            properties.setProperty("store.database", "harness_bootstrap");
            properties.setProperty("store.identity", "bootstrap-test-identity-123456");
            properties.setProperty("store.sqlite.root", root.toString());
            properties.setProperty("store.sqlite.file", root.resolve("harness_bootstrap.db").toString());
        }
        properties.setProperty("store.enabled", "true");
        properties.setProperty("http.port", "0");
        properties.setProperty("worker.credential", "private-bootstrap-test-worker-1234");
        config = new StoreConfig(properties);
        startup(); usageMigration(); providerMigration(); conversationMigration(); tenantInitialization(); invalidTemplates();
        System.out.println("PASS: automatic store and tenant initialization on " + config.dialect);
    }
}
