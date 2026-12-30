package cube.service.test;

import cell.api.Nucleus;
import cell.core.talk.Primitive;
import cell.core.talk.TalkContext;
import cell.core.talk.dialect.ActionDialect;
import cube.aigc.usage.UsageContext;
import cube.aigc.usage.UsageLedger;
import cube.aigc.usage.UsageWriter;
import cube.auth.AuthToken;
import cube.common.Language;
import cube.common.Packet;
import cube.common.action.AIGCAction;
import cube.common.entity.*;
import cube.common.state.AIGCStateCode;
import cube.service.aigc.AIGCCellet;
import cube.service.aigc.AIGCService;
import cube.service.aigc.AIGCStorage;
import cube.service.aigc.Responder;
import cube.service.aigc.channel.ChannelManager;
import cube.service.aigc.listener.TextToImageListener;
import cube.service.aigc.task.ChatTask;
import cube.service.aigc.task.GetChannelTask;
import cube.service.aigc.task.RequestChannelTask;
import cube.service.aigc.task.StopChannelTask;
import cube.service.aigc.task.TextToImageTask;
import cube.service.aigc.unit.*;
import cube.storage.StorageType;
import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** 文生图协议、真实队列、应答匹配和频道生命周期回归，无需 Python/GPU。 */
public final class TextToImageServiceTest {
    private static int assertions;

    public static void main(String[] args) throws Exception {
        testInput();
        testFileTokens();
        testResultsAndFailures();
        testUnitBusyReply();
        testQueueAndCancellation();
        testCancellationBeforeResponderRegistration();
        testMultipleUnits();
        testQueueRejection();
        testTaskQueueRejection();
        testChannelCreation();
        testAutomaticChannelCreation();
        testTaskRepliesAndOwnership();
        testConsecutiveReplies();
        testShutdown();
        testGenerateImageEntryPoints();
        System.out.println("TextToImageServiceTest: " + assertions + " assertions passed");
    }

    private static void testInput() {
        TextToImageInput defaults = input("prompt");
        check(defaults.unit.equals("GeneratingImage") && defaults.toJSON().getJSONObject("option").length() == 0,
                "omitted options remain empty for Python defaults");
        JSONObject wire = defaults.toUnitJson();
        check(wire.getJSONArray("history").length() == 0 && wire.getJSONArray("files").length() == 0
                && wire.getString("content").equals("prompt") && !wire.has("text"), "GeneratingImage wire shape");
        JSONObject options = new JSONObject().put("width", 1024).put("height", 768)
                .put("numInferenceSteps", 8).put("seed", 4294967295L);
        TextToImageInput typed = new TextToImageInput(new JSONObject().put("content", "prompt").put("option", options));
        check(typed.toUnitJson().getJSONObject("option").getLong("seed") == 4294967295L, "unsigned maximum seed preserved");
        options.put("width", 32);
        check(typed.toJSON().getJSONObject("option").getInt("width") == 1024, "input snapshots options");
        for (Object value : new Object[]{true, "1024", 1024.0, JSONObject.NULL, -16, 0, 17,
                new BigInteger("9223372036854775808")}) {
            invalid(new JSONObject().put("content", "prompt").put("option", new JSONObject().put("width", value)));
        }
        for (Object value : new Object[]{-1, 4294967296L, "42", 42.5, true}) {
            invalid(new JSONObject().put("content", "prompt").put("option", new JSONObject().put("seed", value)));
        }
        invalid(new JSONObject().put("content", "prompt").put("option", new JSONObject().put("guidanceScale", 1)));
        invalid(new JSONObject().put("content", "prompt").put("option", new JSONArray()));
        invalid(new JSONObject().put("content", "prompt").put("option", JSONObject.NULL));
        invalid(new JSONObject().put("content", " "));
        invalid(new JSONObject().put("content", "a\0b"));
        invalid(new JSONObject().put("content", "\0prompt"));
        invalid(new JSONObject().put("content", "prompt\0"));
        invalid(new JSONObject().put("content", 123));
        invalid(new JSONObject().put("unit", "Baize").put("content", "prompt"));
        check(new TextToImageInput(new JSONObject().put("content", "prompt").put("unit", " generatingimage "))
                .unit.equals("GeneratingImage"), "image unit name normalized");
    }

    private static void testFileTokens() {
        String[][] urls = {
                {"?fc=image&type=png&token=worker", "?fc=image&type=png&token=owner"},
                {"?token=worker&fc=image&type=png", "?token=owner&fc=image&type=png"},
                {"?fc=image&token=worker&type=png", "?fc=image&token=owner&type=png"},
                {"?fc=image&type=png", "?fc=image&type=png&token=owner"},
                {"", "?token=owner"},
                {"?", "?token=owner"},
                {"?fc=image&", "?fc=image&token=owner"},
                {"?fc=image&token=worker#preview", "?fc=image&token=owner#preview"},
                {"?fc=image#preview", "?fc=image&token=owner#preview"},
                {"?other_token=worker&fc=image", "?other_token=worker&fc=image&token=owner"},
                {"?token=worker&fc=image&token=old", "?token=owner&fc=image&token=owner"},
                {"#preview", "?token=owner#preview"}
        };
        for (String[] url : urls) {
            FileLabel label = new FileLabel("domain", "image", 100L, "image.png", 128, 1, 1, Long.MAX_VALUE);
            label.setFileURLs("http://files/file/" + url[0], "https://files/file/" + url[0]);
            label.resetURLsToken("owner");
            check(label.getFileURL().equals("http://files/file/" + url[1]), "HTTP file token preserves URL components");
            check(label.getFileSecureURL().equals("https://files/file/" + url[1]), "HTTPS file token preserves URL components");
        }
    }

    private static void testResultsAndFailures() throws Exception {
        try (Fixture f = new Fixture()) {
            AIGCChannel channel = f.channel("results");
            JSONObject options = new JSONObject().put("width", 1024).put("height", 768)
                    .put("numInferenceSteps", 8).put("seed", 4294967295L);
            TextToImageUnitMeta success = f.meta(channel, new TextToImageInput(new JSONObject()
                    .put("content", "success").put("option", options)), null);
            success.process();
            terminal(f, channel, AIGCStateCode.Ok);
            Packet sent = new Packet(f.cellet.requests.get(0));
            check(sent.sn == success.getSn() && sent.data.getJSONObject("option").getLong("seed") == 4294967295L,
                    "task SN and full options reach Python");
            GeneratingRecord record = f.listeners.get(channel).record;
            check(record.sn == success.getSn() && record.answer.equals("generated") && record.thought.equals("thought"),
                    "answer and task correlation retained");
            check(record.answerFileLabels.size() == 2 && record.resultPayload.getBoolean("dummy"), "all nested images retained");
            JSONObject image = record.resultPayload.getJSONArray("images").getJSONObject(0);
            check(image.getLong("seed") == 4294967295L && image.getInt("width") == 1024
                    && image.getInt("height") == 768, "actual dimensions and seed retained");
            check(record.resultPayload.getJSONObject("parameters").getInt("maxSequenceLength") == 512
                    && record.resultPayload.getJSONObject("parameters").getDouble("guidanceScale") == 1.0,
                    "all generation parameters retained");
            for (FileLabel label : record.answerFileLabels) {
                String query = "?token=owner&fc=" + label.getFileCode() + "&type=png";
                check(label.getFileURL().equals("http://files/file/" + query)
                                && label.getFileSecureURL().equals("https://files/file/" + query),
                        "attachments use channel token");
            }
            check(image.getJSONObject("fileLabel").getString("fileURL")
                    .equals("http://files/file/?token=owner&fc=image-0&type=png"), "nested label uses channel token");

            String[] modes = {"python-error", "python-busy", "python-file-error", "inferencing",
                    "timeout", "interrupt", "thread-interrupt", "exception",
                    "missing-result", "flat-result", "bad-file", "bad-seed", "wrong-sn", "wrong-name", "bad-packet"};
            AIGCStateCode[] states = {AIGCStateCode.InvalidParameter, AIGCStateCode.Busy,
                    AIGCStateCode.FileError, AIGCStateCode.DataStructureError, AIGCStateCode.Timeout, AIGCStateCode.Interrupted,
                    AIGCStateCode.Interrupted, AIGCStateCode.UnitError, AIGCStateCode.DataStructureError,
                    AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError,
                    AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError};
            for (int i = 0; i < modes.length; ++i) {
                f.cellet.mode = modes[i];
                Listener listener = new Listener();
                TextToImageUnitMeta meta = f.meta(channel, input(modes[i]), listener);
                meta.process();
                Thread.interrupted();
                terminal(f, channel, states[i]);
                check(listener.failed.get() == 1 && listener.completed.get() == 0, "failure listener once for " + modes[i]);
                check(channel.getLastRecord() == null, "image results are returned only through listener");
                meta.onRejected();
                check(listener.failed.get() == 1, "duplicate rejection does not notify twice");
            }
            f.cellet.mode = "success";
            TextToImageUnitMeta next = f.meta(channel, input("after failures"), null);
            next.process();
            terminal(f, channel, AIGCStateCode.Ok);
            check(f.listeners.get(channel).record.sn == next.getSn(), "channel reusable after every failure");
            JSONObject counts = f.service.storage.accounting.ledger.transaction(c -> UsageLedger.one(c,
                    "SELECT SUM(CASE WHEN status='succeeded' THEN 1 ELSE 0 END) AS succeeded, "
                            + "SUM(CASE WHEN status='failed' THEN 1 ELSE 0 END) AS failed FROM aigc_ai_usage_call"));
            check(counts.getLong("succeeded") == 2,
                    "only validated successes are accounted as succeeded");
            check(counts.getLong("failed") == modes.length,
                    "Python errors, malformed results and runtime failures accounted as failed");
        }
    }

    private static void testQueueAndCancellation() throws Exception {
        try (Fixture f = new Fixture()) {
            f.cellet.mode = "hold";
            AIGCChannel first = f.channel("running"), queued = f.channel("queued");
            check(f.submit(first, "first") == AIGCStateCode.Ok, "first task accepted");
            until(() -> f.cellet.requests.size() == 1, "first reaches actual responder");
            check(f.service.queue.hasActiveTextToImage(first), "running task indexed before unit call");
            check(f.submit(queued, "queued") == AIGCStateCode.Ok, "busy unit admits queue");
            check(f.service.queue.hasActiveTextToImage(queued) && queued.getLastUnitMetaSn() > 0,
                    "queue publishes SN before execution");
            ExecutorService submitters = Executors.newFixedThreadPool(8);
            try {
                List<Future<AIGCStateCode>> attempts = new ArrayList<>();
                for (int i = 0; i < 16; ++i) attempts.add(submitters.submit(() -> f.submit(queued, "duplicate")));
                for (Future<AIGCStateCode> attempt : attempts) check(attempt.get() == AIGCStateCode.Busy,
                        "same channel rejects concurrent submissions");
            } finally {
                submitters.shutdownNow();
            }
            f.channels.onTick(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(6));
            check(first.isProcessing() && queued.isProcessing(), "five-minute maintenance retains running and queued tasks");
            f.channels.onTick(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(31));
            check(f.channels.get(first.getCode()) == first && f.channels.get(queued.getCode()) == queued,
                    "idle maintenance retains active channels beyond thirty minutes");
            long oldSn = queued.getLastUnitMetaSn();
            f.channels.stopProcessing(queued.getCode());
            terminal(f, queued, AIGCStateCode.Interrupted);
            check(f.submit(queued, "replacement") == AIGCStateCode.Ok, "canceled queued channel immediately reusable");
            long newSn = queued.getLastUnitMetaSn();
            check(oldSn != newSn, "replacement has its own SN");
            f.cellet.respond(0);
            until(() -> f.cellet.requests.size() == 2, "replacement starts after old queued task skipped");
            check(new Packet(f.cellet.requests.get(1)).sn == newSn, "canceled queue entry never sent");
            f.cellet.respond(1);
            until(() -> !queued.isProcessing(), "replacement completes");
            terminal(f, queued, AIGCStateCode.Ok);
            check(f.listeners.get(queued).record.sn == newSn, "old queued task cannot overwrite replacement");

            AIGCChannel stale = f.channel("stale");
            Listener listener = new Listener();
            TextToImageUnitMeta old = f.meta(stale, input("old"), listener);
            ExecutorService runner = Executors.newSingleThreadExecutor();
            try {
                Future<?> pending = runner.submit(old::process);
                until(() -> f.cellet.requests.size() == 3, "old task waiting");
                f.channels.stopProcessing(stale.getCode());
                pending.get(3, TimeUnit.SECONDS);
                terminal(f, stale, AIGCStateCode.Interrupted);
                TextToImageUnitMeta replacement = f.meta(stale, input("replacement"), null);
                old.onRejected();
                check(stale.getLastUnitMetaSn() == replacement.getSn() && stale.isProcessing(),
                        "late old completion cannot release new task");
                check(listener.failed.get() == 1, "interrupted running task notifies legacy listener");
                f.cellet.respond(2);
                check(stale.getLastUnitMetaSn() == replacement.getSn() && stale.isProcessing(),
                        "late unit reply cannot change new task");
                replacement.cancel(AIGCStateCode.Interrupted);
            } finally {
                runner.shutdownNow();
            }

            Listener canceled = new Listener();
            TextToImageUnitMeta beforeRegistration = f.meta(stale, input("cancel-before-wait"), canceled);
            f.channels.stopProcessing(stale.getCode());
            beforeRegistration.process();
            check(canceled.failed.get() == 1 && f.cellet.requests.size() == 3,
                    "cancel before responder registration skips Python and notifies listener");
        }
    }

    private static void testCancellationBeforeResponderRegistration() throws Exception {
        try (Fixture f = new Fixture()) {
            f.cellet.mode = "before-responder";
            AIGCChannel channel = f.channel("cancel-before-responder");
            Listener listener = new Listener();
            TextToImageUnitMeta meta = f.meta(channel, input("cancel running task"), listener);
            ExecutorService runner = Executors.newSingleThreadExecutor();
            try {
                Future<?> pending = runner.submit(meta::process);
                check(f.cellet.beforeResponder.await(3, TimeUnit.SECONDS), "running task reaches responder registration boundary");
                f.channels.stopProcessing(channel.getCode());
                check(channel.isProcessing() && f.service.queue.hasActiveTextToImage(channel),
                        "running cancellation retains channel until execution unwinds");
                f.cellet.allowResponder.countDown();
                pending.get(3, TimeUnit.SECONDS);
                terminal(f, channel, AIGCStateCode.Interrupted);
                check(f.cellet.requests.isEmpty(), "cancellation before registration sends no unit request");
                Collection<?> responders = (Collection<?>) field(AIGCCellet.class, "responderList").get(f.cellet);
                check(responders.isEmpty(), "cancellation leaves no registered response wait");
                check(!runner.submit(() -> Thread.currentThread().isInterrupted()).get(3, TimeUnit.SECONDS),
                        "cancellation clears worker interruption after cleanup");
                f.cellet.mode = "success";
                check(f.submit(channel, "after cancellation") == AIGCStateCode.Ok, "canceled running channel accepts next task");
                until(() -> f.listeners.get(channel).completed.get() == 1, "next task completes after running cancellation");
                check(listener.failed.get() == 1 && listener.completed.get() == 0, "canceled listener receives one failure");
            } finally {
                f.cellet.allowResponder.countDown();
                runner.shutdownNow();
            }
        }
    }

    private static void testMultipleUnits() throws Exception {
        try (Fixture f = new Fixture()) {
            f.service.register(101L, "GeneratingImage");
            f.cellet.mode = "hold";
            AIGCChannel a = f.channel("unit-a"), b = f.channel("unit-b");
            check(f.submit(a, "a") == AIGCStateCode.Ok, "first unit admitted");
            until(() -> f.cellet.requests.size() == 1, "first unit active");
            check(f.submit(b, "b") == AIGCStateCode.Ok, "second unit admitted");
            until(() -> f.cellet.requests.size() == 2, "second unit runs independently");
            check(f.cellet.contexts.get(0) != f.cellet.contexts.get(1), "existing scheduler uses separate unit queues");
            f.cellet.respond(0);
            f.cellet.respond(1);
            until(() -> !a.isProcessing() && !b.isProcessing(), "both unit results published");
        }
    }

    private static void testQueueRejection() throws Exception {
        try (Fixture f = new Fixture()) {
            UnitQueueExecutor queue = f.service.queue.getUnitQueueExecutor();
            Field pool = field(UnitQueueExecutor.class, "unitExecutor");
            ExecutorService original = (ExecutorService) pool.get(queue);
            original.shutdown();
            RejectingExecutor rejected = new RejectingExecutor();
            pool.set(queue, rejected);
            AIGCChannel first = f.channel("reject-first"), second = f.channel("reject-second");
            ExecutorService caller = Executors.newSingleThreadExecutor();
            try {
                Future<AIGCStateCode> pending = caller.submit(() -> f.submit(first, "first"));
                check(rejected.entered.await(3, TimeUnit.SECONDS), "drain startup blocked for concurrent submission");
                check(f.submit(second, "second") == AIGCStateCode.Ok, "concurrent entry joins pending drain");
                rejected.release.countDown();
                check(pending.get(3, TimeUnit.SECONDS) == AIGCStateCode.UnitNoReady, "starter receives queue rejection");
                terminal(f, first, AIGCStateCode.UnitNoReady);
                terminal(f, second, AIGCStateCode.UnitNoReady);
                check(f.unit("GeneratingImage").toJSON().getInt("runningCounter") == 0, "rejection releases unit");
                pool.set(queue, Executors.newSingleThreadExecutor());
                check(f.submit(first, "retry") == AIGCStateCode.Ok, "rejected channel accepts retry");
                until(() -> !first.isProcessing(), "retry completes through restarted drain");
                terminal(f, first, AIGCStateCode.Ok);
            } finally {
                rejected.release.countDown();
                caller.shutdownNow();
            }
        }
    }

    private static void testTaskQueueRejection() throws Exception {
        try (Fixture f = new Fixture()) {
            UnitQueueExecutor queue = f.service.queue.getUnitQueueExecutor();
            Field pool = field(UnitQueueExecutor.class, "unitExecutor");
            ((ExecutorService) pool.get(queue)).shutdown();
            RejectingExecutor rejected = new RejectingExecutor();
            rejected.release.countDown();
            pool.set(queue, rejected);
            AIGCChannel channel = f.channel("task-rejected");
            Packet response = f.runTask(AIGCAction.TextToImage, "owner", new JSONObject()
                    .put("channel", channel.getCode()).put("content", "rejected"));
            check(Packet.extractCode(response) == AIGCStateCode.UnitNoReady.code,
                    "service task reports queue rejection with its operation SN");
            check(f.cellet.replies.size() == 1, "rejection callback and admission failure send one reply");
            check(!channel.isProcessing() && !f.service.queue.hasActiveTextToImage(channel),
                    "rejected service task releases channel and active index");
            pool.set(queue, Executors.newSingleThreadExecutor());
            Packet retry = f.runTask(AIGCAction.TextToImage, "owner", new JSONObject()
                    .put("channel", channel.getCode()).put("content", "retry"));
            check(Packet.extractCode(retry) == 0 && f.cellet.replies.size() == 2,
                    "service task accepts one successful retry after rejection");
        }
    }

    private static void testChannelCreation() throws Exception {
        try (Fixture f = new Fixture()) {
            JSONObject body = new JSONObject().put("participant", "image-user").put("unit", "GeneratingImage");
            for (String token : new String[]{"missing", "expired"}) {
                check(Packet.extractCode(f.runTask(AIGCAction.RequestChannel, token,
                        new JSONObject(body.toString()).put("token", token))) == AIGCStateCode.NoToken.code,
                        "channel creation rejects " + token);
            }
            body.put("token", "owner");
            check(Packet.extractCode(f.runTask(AIGCAction.RequestChannel, "owner",
                    new JSONObject(body.toString()).put("participant", " "))) == AIGCStateCode.InvalidParameter.code,
                    "channel creation rejects empty participant");
            check(Packet.extractCode(f.runTask(AIGCAction.RequestChannel, "owner",
                    new JSONObject(body.toString()).put("unit", 123))) == AIGCStateCode.InvalidParameter.code,
                    "channel creation rejects malformed unit");
            Packet created = f.runTask(AIGCAction.RequestChannel, "owner", body);
            check(Packet.extractCode(created) == AIGCStateCode.Ok.code, "image channel created on ready service");
            AIGCChannel channel = f.service.getChannel(Packet.extractDataPayload(created).getString("code"));
            check(channel != null && channel.belongsTo(f.service.tokens.get("owner")), "created channel retains user ownership");
            channel.tryStartProcessing();
            check(Packet.extractCode(f.runTask(AIGCAction.RequestChannel, "owner", body)) == AIGCStateCode.Busy.code,
                    "channel creation preserves busy state");
            channel.setProcessing(false);
            f.service.scheduler.teardown(f.unit("GeneratingImage").getContact());
            check(Packet.extractCode(f.runTask(AIGCAction.RequestChannel, "owner", body)) == AIGCStateCode.UnitNoReady.code,
                    "unit lost after dispatcher selection reports unavailable");
        }
    }

    private static void testAutomaticChannelCreation() throws Exception {
        try (Fixture f = new Fixture()) {
            String code = "client-chosen-image";
            JSONObject body = new JSONObject().put("channel", code).put("content", "prompt");
            for (String token : new String[]{"missing", "expired", "unbound"}) {
                check(Packet.extractCode(f.runTask(AIGCAction.TextToImage, token, new JSONObject(body.toString())))
                        != AIGCStateCode.Ok.code && f.service.getChannel(code) == null, "invalid owner cannot create a channel");
            }
            JSONObject byCode = new JSONObject().put("code", code);
            check(Packet.extractCode(f.runTask(AIGCAction.GetChannelInfo, "owner", byCode))
                    == AIGCStateCode.NotFound.code, "channel query before its first use does not create a channel");
            check(Packet.extractCode(f.runTask(AIGCAction.TextToImage, "owner", body)) == AIGCStateCode.Ok.code,
                    "first image submission succeeds without an explicit channel request");
            AIGCChannel channel = f.service.getChannel(code);
            check(channel != null && code.equals(channel.getCode()) && channel.belongsTo(f.service.tokens.get("owner")),
                    "image submission stores the exact client code in the common service channel manager");
            JSONObject info = Packet.extractDataPayload(f.runTask(AIGCAction.GetChannelInfo, "owner", byCode));
            check(code.equals(info.getString("code")), "channel query returns the supplied code");
            check(f.service.getOrCreateChannel(f.service.tokens.get("owner"), code, Language.English) == channel,
                    "other business operations reuse the same channel object");
            check(f.channels.create(f.service.tokens.get("other"), "other", code, Language.Chinese) == null
                    && f.service.getChannel(code) == channel, "direct creation cannot overwrite an owned channel");

            String chatCode = "client-chosen-chat";
            f.dispatch(AIGCAction.Chat, "owner", new JSONObject().put("channel", chatCode).put("content", "Chat first"));
            AIGCChannel chatChannel = f.service.getChannel(chatCode);
            check(chatChannel != null, "first plain chat submission creates its exact channel code");
            check(Packet.extractCode(f.runTask(AIGCAction.TextToImage, "owner",
                    new JSONObject().put("channel", chatCode).put("content", "Image next"))) == AIGCStateCode.Ok.code
                    && f.service.getChannel(chatCode) == chatChannel, "image generation reuses a channel first created by chat");

            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                String concurrentCode = "concurrent-client-code";
                List<Future<AIGCChannel>> tasks = new ArrayList<>();
                for (int i = 0; i < 16; i++) {
                    tasks.add(pool.submit(() -> f.service.getOrCreateChannel(f.service.tokens.get("owner"),
                            concurrentCode, Language.Chinese)));
                }
                AIGCChannel created = tasks.get(0).get();
                for (Future<AIGCChannel> task : tasks) {
                    check(task.get() == created, "concurrent first uses reuse one service channel object");
                }
            } finally {
                pool.shutdownNow();
            }
            f.channels.onTick(System.currentTimeMillis() + ChannelManager.CHANNEL_TIMEOUT + 1000);
            check(f.service.getChannel(code) == null, "idle client code expires normally");
            AIGCChannel recreated = f.service.getOrCreateChannel(f.service.tokens.get("owner"), code, Language.Chinese);
            check(recreated != channel && f.service.getChannelByToken("owner") == recreated,
                    "an expired code can be recreated and reindexed");
        }
    }

    private static void testTaskRepliesAndOwnership() throws Exception {
        try (Fixture f = new Fixture()) {
            f.cellet.mode = "hold";
            AIGCChannel channel = f.channel("owned");
            for (String token : new String[]{"missing", "expired", "other", "foreign-domain", "unbound"}) {
                int code = token.equals("missing") || token.equals("expired") ? AIGCStateCode.NoToken.code
                        : AIGCStateCode.InconsistentToken.code;
                check(f.runTask(AIGCAction.TextToImage, token, new JSONObject().put("channel", "owned")
                        .put("content", "prompt")).data.getInt("code") == code, "submit rejects " + token);
                check(f.runTask(AIGCAction.GetChannelInfo, token, new JSONObject().put("code", "owned"))
                        .data.getInt("code") == code, "query rejects " + token);
            }
            check(f.runTask(AIGCAction.TextToImage, "owner", new JSONObject().put("channel", "owned").put("content", "p")
                    .put("option", new JSONObject().put("seed", -1))).data.getInt("code") == AIGCStateCode.InvalidParameter.code,
                    "service validates raw options");
            for (Object invalid : new Object[]{"123", 1.0, 0L, -1L, JSONObject.NULL}) {
                check(Packet.extractCode(f.runTask(AIGCAction.TextToImage, "owner", new JSONObject()
                        .put("channel", "owned").put("content", "p").put("sn", invalid)))
                        == AIGCStateCode.InvalidParameter.code, "operation SN strictly validated");
            }
            ActionDialect chat = f.dispatch(AIGCAction.Chat, "owner", new JSONObject().put("channel", "owned")
                    .put("unit", "GeneratingImage").put("content", "prompt")
                    .put("option", new JSONObject().put("seed", 4294967295L)));
            until(() -> f.cellet.requests.size() == 1, "chat dispatched image");
            check(f.replyFor(chat) == null, "service waits for listener before replying");
            check(new Packet(f.cellet.requests.get(0)).data.getJSONObject("option").getLong("seed") == 4294967295L,
                    "chat routes image before text option conversion");
            check(Packet.extractCode(f.runTask(AIGCAction.TextToImage, "owner",
                    new JSONObject().put("channel", "owned").put("content", "p"))) == AIGCStateCode.Busy.code,
                    "busy submission returns error with operation SN");
            check(Packet.extractCode(f.runTask(AIGCAction.StopChannel, "other", new JSONObject().put("code", "owned")))
                    == AIGCStateCode.InconsistentToken.code && channel.isProcessing(), "other user cannot interrupt");
            f.cellet.respond(0);
            until(() -> f.replyFor(chat) != null, "completion replies to original dispatcher request");
            Packet completed = f.replyFor(chat);
            JSONObject data = Packet.extractDataPayload(completed);
            check(Packet.extractCode(completed) == 0 && data.getLong("sn") == new Packet(chat).sn,
                    "listener preserves operation SN in envelope and payload");
            JSONObject record = data.getJSONObject("result");
            check(record.getLong("sn") == channel.getLastUnitMetaSn() && record.getLong("sn") != data.getLong("sn")
                    && record.getJSONObject("resultPayload").getJSONArray("images").length() == 2,
                    "record SN is independent and full image result returned");
            JSONObject polled = Packet.extractDataPayload(f.runTask(AIGCAction.GetChannelInfo, "owner",
                    new JSONObject().put("code", "owned")));
            check(!polled.has("imageTask") && !polled.has("lastRecord") && !polled.has("authToken"),
                    "channel query retains no image task or result data");
            int count = f.cellet.replies.size();
            f.cellet.respond(0);
            Thread.sleep(30);
            check(f.cellet.replies.size() == count, "duplicate unit response sends no second reply");

        }
    }

    private static void testUnitBusyReply() throws Exception {
        try (Fixture f = new Fixture()) {
            AIGCChannel channel = f.channel("unit-busy");
            for (AIGCAction action : new AIGCAction[]{AIGCAction.TextToImage, AIGCAction.Chat}) {
                f.cellet.mode = "python-busy";
                Packet busy = f.runTask(action, "owner", new JSONObject().put("channel", channel.getCode())
                        .put("unit", "GeneratingImage").put("content", "busy"));
                check(Packet.extractCode(busy) == AIGCStateCode.Busy.code,
                        "unit busy response becomes terminal Busy for " + action);
                check(!channel.isProcessing() && !f.service.queue.hasActiveTextToImage(channel),
                        "unit busy response releases channel and active task");
                int replies = f.cellet.replies.size();
                f.cellet.respond(f.cellet.requests.size() - 1);
                check(f.cellet.replies.size() == replies, "duplicate unit busy response does not send another reply");
                f.cellet.mode = "success";
                Packet retry = f.runTask(action, "owner", new JSONObject().put("channel", channel.getCode())
                        .put("unit", "GeneratingImage").put("content", "retry"));
                check(Packet.extractCode(retry) == AIGCStateCode.Ok.code,
                        "channel accepts another task after unit busy response");
            }
        }
    }

    private static void testConsecutiveReplies() throws Exception {
        try (Fixture f = new Fixture()) {
            f.cellet.mode = "hold";
            AIGCChannel channel = f.channel("consecutive");
            ActionDialect first = f.dispatch(AIGCAction.TextToImage, "owner", new JSONObject()
                    .put("channel", channel.getCode()).put("content", "first"));
            until(() -> f.cellet.requests.size() == 1, "first task dispatched");
            f.cellet.respond(0);
            until(() -> f.replyFor(first) != null, "first reply received");
            ActionDialect second = f.dispatch(AIGCAction.TextToImage, "owner", new JSONObject()
                    .put("channel", channel.getCode()).put("content", "second"));
            until(() -> f.cellet.requests.size() == 2, "second task dispatched");
            f.cellet.mode = "python-error";
            f.cellet.respond(1);
            until(() -> f.replyFor(second) != null, "failure reply received");
            check(Packet.extractCode(f.replyFor(second)) == AIGCStateCode.InvalidParameter.code,
                    "generation failure returned with its own operation SN");
            f.cellet.mode = "success";
            Packet third = f.runTask(AIGCAction.TextToImage, "owner", new JSONObject()
                    .put("channel", channel.getCode()).put("content", "third"));
            check(Packet.extractCode(third) == 0 && Packet.extractDataPayload(third).getJSONObject("result")
                    .getString("query").equals("third"), "channel accepts task after failure");
            check(Packet.extractDataPayload(f.replyFor(first)).getJSONObject("result").getString("query").equals("first"),
                    "successive replies retain independent results");
            check(channel.getHistories().isEmpty() && !f.service.queue.hasActiveTextToImage(channel),
                    "channel stores no image history and executor removes terminal task");
            until(() -> f.service.storage.histories.size() == 2, "successful records written to history storage");
        }
    }

    private static void testShutdown() throws Exception {
        try (Fixture f = new Fixture()) {
            f.cellet.mode = "hold";
            AIGCChannel running = f.channel("shutdown-running"), queued = f.channel("shutdown-queued");
            f.submit(running, "running");
            until(() -> f.cellet.requests.size() == 1, "shutdown task running");
            f.submit(queued, "queued");
            f.service.queue.shutdown();
            terminal(f, running, AIGCStateCode.UnitNoReady);
            terminal(f, queued, AIGCStateCode.UnitNoReady);
            check(!f.service.queue.hasActiveTextToImage(running) && !f.service.queue.hasActiveTextToImage(queued),
                    "shutdown removes all active task indexes");
            check(f.submit(queued, "closed") == AIGCStateCode.UnitNoReady, "shutdown rejects new submissions");
        }
    }

    private static void testGenerateImageEntryPoints() throws Exception {
        try (Fixture f = new Fixture()) {
            for (int entryPoint = 0; entryPoint < 3; ++entryPoint) {
                AIGCChannel channel = f.channel("image-api-" + entryPoint);
                Listener listener = new Listener();
                boolean accepted;
                switch (entryPoint) {
                    case 0:
                        accepted = f.service.generateImage(channel.getCode(), "prompt", "GeneratingImage", listener);
                        break;
                    case 1:
                        accepted = f.service.generateImage(channel, "prompt", "GeneratingImage", listener);
                        break;
                    default:
                        accepted = f.service.generateImage(UsageContext.visitor(f.service.tokens.get("owner"),
                                "AIGC", "image-api"), channel, "prompt", "GeneratingImage", listener);
                        break;
                }
                f.listeners.put(channel, listener);
                check(accepted, "generateImage overload accepts GeneratingImage");
                until(() -> listener.completed.get() == 1, "generateImage listener receives completion");
                terminal(f, channel, AIGCStateCode.Ok);
                Packet request = new Packet(f.cellet.requests.get(entryPoint));
                check(request.name.equals(AIGCAction.TextToImage.name)
                        && request.sn == listener.record.sn, "generateImage preserves action and task SN");
                check(request.data.getString("unit").equals("GeneratingImage")
                        && request.data.getString("content").equals("prompt")
                        && request.data.getJSONObject("option").length() == 0
                        && request.data.getJSONArray("history").length() == 0
                        && request.data.getJSONArray("files").length() == 0, "generateImage uses image protocol and Python defaults");
                check(listener.failed.get() == 0 && listener.record.answerFileLabels.size() == 2,
                        "generateImage listener receives validated image result");
            }
        }
    }

    private static void invalid(JSONObject json) {
        try {
            new TextToImageInput(json);
            throw new AssertionError("Invalid input accepted: " + json);
        } catch (IllegalArgumentException | org.json.JSONException expected) {
            assertions++;
        }
    }

    private static TextToImageInput input(String content) {
        return new TextToImageInput(new JSONObject().put("content", content));
    }

    private static void terminal(Fixture f, AIGCChannel channel, AIGCStateCode state) throws Exception {
        Listener listener = f.listeners.get(channel);
        until(() -> listener.completed.get() + listener.failed.get() == 1, "one terminal listener notification");
        check(!channel.isProcessing() && listener.state == state && !f.service.queue.hasActiveTextToImage(channel),
                "terminal callback releases channel and active index for " + state);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        assertions++;
    }

    private static void until(BooleanSupplier condition, String message) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(5);
        check(condition.getAsBoolean(), message);
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static JSONObject result() {
        JSONArray images = new JSONArray();
        for (int i = 0; i < 2; ++i) {
            FileLabel file = new FileLabel("domain", "image-" + i, 100L, "image.png", 128, 1, 1, Long.MAX_VALUE);
            String query = "?token=worker&fc=image-" + i + "&type=png";
            file.setFileURLs("http://files/file/" + query, "https://files/file/" + query);
            images.put(new JSONObject().put("width", 1024).put("height", 768).put("seed", 4294967295L).put("fileLabel", file.toJSON()));
        }
        return new JSONObject().put("response", "generated").put("thought", "thought").put("resultPayload",
                new JSONObject().put("model", "TextToImage").put("dummy", true).put("images", images)
                        .put("parameters", new JSONObject().put("numInferenceSteps", 8).put("guidanceScale", 1.0)
                                .put("maxSequenceLength", 512)));
    }

    private static class Context extends TalkContext {
        Context() { super(null, null); }
        @Override public boolean isValid() { return true; }
        @Override public String getSessionHost() { return "image-test"; }
        @Override public boolean equals(Object other) { return this == other; }
        @Override public int hashCode() { return System.identityHashCode(this); }
    }

    private static class Listener implements TextToImageListener {
        final AtomicInteger completed = new AtomicInteger(), failed = new AtomicInteger();
        public void onProcessing(AIGCChannel channel) { }
        volatile GeneratingRecord record;
        volatile AIGCStateCode state;
        public void onCompleted(GeneratingRecord record) { this.record = record; this.state = AIGCStateCode.Ok; completed.incrementAndGet(); }
        public void onFailed(AIGCChannel channel, AIGCStateCode state) { this.state = state; failed.incrementAndGet(); }
    }

    private static final class FakeCellet extends AIGCCellet {
        final Nucleus testNucleus = new Nucleus();
        final List<ActionDialect> requests = new CopyOnWriteArrayList<>(), replies = new CopyOnWriteArrayList<>();
        final List<TalkContext> contexts = new CopyOnWriteArrayList<>();
        final CountDownLatch beforeResponder = new CountDownLatch(1), allowResponder = new CountDownLatch(1);
        volatile String mode = "success";
        FakeService service;

        @Override public Nucleus getNucleus() { return testNucleus; }
        @Override public AIGCService getService() { return service; }
        @Override public ActionDialect transmit(TalkContext context, ActionDialect request, long timeout, long sn, TextToImageUnitMeta meta) {
            check(timeout == 240000L && sn == new Packet(request).sn, "240-second wait and stable SN");
            if (mode.equals("timeout")) return null;
            if (mode.equals("interrupt")) return new ActionDialect("interrupt");
            if (mode.equals("thread-interrupt")) { Thread.currentThread().interrupt(); return null; }
            if (mode.equals("exception")) throw new IllegalStateException("controlled runtime failure");
            if (mode.equals("before-responder")) {
                beforeResponder.countDown();
                boolean interrupted = false;
                while (true) {
                    try {
                        if (!allowResponder.await(3, TimeUnit.SECONDS)) throw new AssertionError("responder gate timed out");
                        break;
                    } catch (InterruptedException canceled) {
                        interrupted = true;
                    }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
            return super.transmit(context, request, timeout, sn, meta);
        }
        @Override public synchronized boolean speak(TalkContext context, Primitive primitive) {
            ActionDialect dialect = new ActionDialect(primitive);
            if (dialect.containsParam(Responder.NotifierKey)) {
                contexts.add(context);
                requests.add(dialect);
                if (!mode.equals("hold")) respond(requests.size() - 1);
            } else {
                replies.add(dialect);
            }
            return true;
        }
        void respond(int index) {
            ActionDialect request = requests.get(index);
            Packet packet = new Packet(request);
            JSONObject payload = result();
            if (mode.equals("flat-result")) {
                payload = new JSONObject().put("fileLabel", payload.getJSONObject("resultPayload")
                        .getJSONArray("images").getJSONObject(0).getJSONObject("fileLabel"));
            }
            if (mode.equals("missing-result")) payload.remove("resultPayload");
            if (mode.equals("bad-file")) payload.getJSONObject("resultPayload").getJSONArray("images").getJSONObject(0).remove("fileLabel");
            if (mode.equals("bad-seed")) payload.getJSONObject("resultPayload").getJSONArray("images").getJSONObject(0).put("seed", "42");
            int state = AIGCStateCode.Ok.code;
            if (mode.equals("python-error")) state = AIGCStateCode.InvalidParameter.code;
            if (mode.equals("python-busy")) state = AIGCStateCode.Processing.code;
            if (mode.equals("python-file-error")) state = AIGCStateCode.FileError.code;
            if (mode.equals("inferencing")) state = AIGCStateCode.Inferencing.code;
            ActionDialect response = mode.equals("bad-packet") ? new ActionDialect(packet.name)
                    : new Packet(mode.equals("wrong-sn") ? packet.sn + 1 : packet.sn,
                    mode.equals("wrong-name") ? "wrong" : packet.name, new JSONObject().put("code", state).put("data", payload)).toDialect();
            response.addParam(Responder.NotifierKey, request.getParamAsJson(Responder.NotifierKey));
            onListened(contexts.get(index), response);
        }
    }

    private static final class FakeStorage extends AIGCStorage {
        final UsageWriter accounting;
        final List<AIGCChatHistory> histories = new CopyOnWriteArrayList<>();
        FakeStorage() throws Exception {
            super(StorageType.Other, new JSONObject());
            Path directory = Files.createTempDirectory("image-accounting-");
            UsageLedger ledger = new UsageLedger(() -> DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("usage.db")),
                    "aigc_ai_usage_", false);
            ledger.initialize();
            accounting = new UsageWriter(ledger, directory.resolve("outbox"));
        }
        @Override public UsageWriter getUsageWriter() { return accounting; }
        @Override public void writeHistory(AIGCChatHistory history) { histories.add(history); }
        @Override public void close() { accounting.close(); }
    }

    private static final class FakeService extends AIGCService {
        final UnitScheduler scheduler = new UnitScheduler();
        final Map<String, AuthToken> tokens = new HashMap<>();
        final AIGCTaskExecutor queue;
        final FakeStorage storage = new FakeStorage();
        FakeService(FakeCellet cellet) throws Exception {
            super(cellet);
            started.set(true);
            for (String code : new String[]{"owner", "other", "foreign-domain", "expired", "unbound"}) {
                tokens.put(code, new AuthToken(code, code.equals("foreign-domain") ? "foreign" : "domain", "app",
                        code.equals("unbound") ? null : code.equals("other") ? 2L : 1L,
                        0, code.equals("expired") ? 1 : Long.MAX_VALUE, false));
            }
            queue = (AIGCTaskExecutor) field(AIGCService.class, "taskExecutor").get(this);
            queue.createExecutor(2, "fixed");
            register(100L, "GeneratingImage");
        }
        void register(long id, String name) {
            scheduler.setup(new Contact(id, "domain"), Collections.singletonList(new AICapability(name,
                    "Multimodal", "1.0", Collections.singletonList("TextToImage"), "image test")), new Context()).get(0).setTimestamp(0);
        }
        @Override public AuthToken getToken(String code) { return tokens.get(code); }
        @Override public AIGCUnit selectUnitByName(String name) { return scheduler.select(name); }
        @Override public AIGCStorage getStorage() { return storage; }
    }

    private static final class Fixture implements AutoCloseable {
        final FakeCellet cellet = new FakeCellet();
        final FakeService service;
        final ChannelManager channels;
        final Context origin = new Context();
        final Map<AIGCChannel, Listener> listeners = Collections.synchronizedMap(new IdentityHashMap<>());
        Fixture() throws Exception {
            service = new FakeService(cellet);
            cellet.service = service;
            field(AIGCCellet.class, "service").set(cellet, service);
            channels = (ChannelManager) field(AIGCService.class, "channelManager").get(service);
        }
        AIGCChannel channel(String code) { return channels.create(service.tokens.get("owner"), "user", code, Language.Chinese); }
        AIGCUnit unit(String name) {
            AIGCUnit unit = service.selectUnitByName(name);
            if (unit == null) { service.register(200L, name); unit = service.selectUnitByName(name); }
            return unit;
        }
        AIGCStateCode submit(AIGCChannel channel, String content) {
            Listener listener = new Listener();
            AIGCStateCode state = service.submitTextToImage(UsageContext.visitor(service.tokens.get("owner"), "AIGC", content),
                    channel, input(content), listener);
            if (state == AIGCStateCode.Ok || state == AIGCStateCode.UnitNoReady) listeners.put(channel, listener);
            return state;
        }
        TextToImageUnitMeta meta(AIGCChannel channel, TextToImageInput input, TextToImageListener listener) {
            Listener resultListener = listener == null ? new Listener() : (Listener) listener;
            listeners.put(channel, resultListener);
            TextToImageUnitMeta meta = new TextToImageUnitMeta(service, unit(input.unit), channel, input, resultListener);
            meta.usageContext = UsageContext.visitor(service.tokens.get("owner"), "AIGC", input.content);
            check(service.queue.registerTextToImage(meta) == AIGCStateCode.Ok, "task atomically occupies channel");
            return meta;
        }
        ActionDialect dispatch(AIGCAction action, String token, JSONObject body) {
            Packet packet = new Packet(action.name, body);
            if ((action == AIGCAction.TextToImage || action == AIGCAction.Chat) && !body.has("sn")) body.put("sn", packet.sn);
            ActionDialect request = packet.toDialect();
            request.addParam("token", token);
            switch (action) {
                case RequestChannel: new RequestChannelTask(cellet, origin, request, null).run(); break;
                case TextToImage: new TextToImageTask(cellet, origin, request, null).run(); break;
                case Chat: new ChatTask(cellet, origin, request, null).run(); break;
                case GetChannelInfo: new GetChannelTask(cellet, origin, request, null).run(); break;
                case StopChannel: new StopChannelTask(cellet, origin, request, null).run(); break;
                default: throw new AssertionError(action);
            }
            return request;
        }
        Packet replyFor(ActionDialect request) {
            long sn = new Packet(request).sn;
            for (ActionDialect response : cellet.replies) {
                Packet packet = new Packet(response);
                if (packet.sn == sn) return packet;
            }
            return null;
        }
        Packet runTask(AIGCAction action, String token, JSONObject body) throws Exception {
            ActionDialect request = dispatch(action, token, body);
            until(() -> replyFor(request) != null, "one correlated task reply");
            Packet response = replyFor(request);
            check(response.sn.equals(new Packet(request).sn), "reply preserves dispatcher SN");
            if (action == AIGCAction.TextToImage || action == AIGCAction.Chat) {
                check(Packet.extractDataPayload(response).getLong("sn") == response.sn, "payload preserves operation SN");
            }
            return response;
        }
        public void close() {
            service.queue.shutdown();
            service.storage.close();
            cellet.testNucleus.destroy();
        }
    }

    private static final class RejectingExecutor extends AbstractExecutorService {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        public void execute(Runnable command) {
            entered.countDown();
            try { release.await(3, TimeUnit.SECONDS); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            throw new RejectedExecutionException("controlled startup rejection");
        }
        public void shutdown() { }
        public List<Runnable> shutdownNow() { return Collections.emptyList(); }
        public boolean isShutdown() { return false; }
        public boolean isTerminated() { return false; }
        public boolean awaitTermination(long time, TimeUnit unit) { return true; }
    }
}
