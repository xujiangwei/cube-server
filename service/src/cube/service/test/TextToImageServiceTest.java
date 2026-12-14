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
        testQueueAndCancellation();
        testMultipleUnits();
        testQueueRejection();
        testChannelCreation();
        testTaskRepliesAndOwnership();
        testTaskSpecificQueries();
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
            terminal(channel, AIGCStateCode.Ok);
            Packet sent = new Packet(f.cellet.requests.get(0));
            check(sent.sn == success.getSn() && sent.data.getJSONObject("option").getLong("seed") == 4294967295L,
                    "task SN and full options reach Python");
            GeneratingRecord record = channel.getLastRecord();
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

            String[] modes = {"python-error", "timeout", "interrupt", "thread-interrupt", "exception",
                    "missing-result", "flat-result", "bad-file", "bad-seed", "wrong-sn", "wrong-name", "bad-packet"};
            AIGCStateCode[] states = {AIGCStateCode.InvalidParameter, AIGCStateCode.Timeout, AIGCStateCode.Interrupted,
                    AIGCStateCode.Interrupted, AIGCStateCode.UnitError, AIGCStateCode.DataStructureError,
                    AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError,
                    AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError, AIGCStateCode.DataStructureError};
            for (int i = 0; i < modes.length; ++i) {
                f.cellet.mode = modes[i];
                Listener listener = new Listener();
                TextToImageUnitMeta meta = f.meta(channel, input(modes[i]), listener);
                meta.process();
                Thread.interrupted();
                terminal(channel, states[i]);
                check(listener.failed.get() == 1 && listener.completed.get() == 0, "failure listener once for " + modes[i]);
                check(channel.getLastRecord().sn == success.getSn(), "failed task does not replace previous successful record");
                meta.onRejected();
                check(listener.failed.get() == 1, "duplicate rejection does not notify twice");
            }
            f.cellet.mode = "success";
            TextToImageUnitMeta next = f.meta(channel, input("after failures"), null);
            next.process();
            terminal(channel, AIGCStateCode.Ok);
            check(channel.getLastRecord().sn == next.getSn(), "channel reusable after every failure");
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
            check(task(first).getString("status").equals("running"), "running published before Python call");
            check(f.submit(queued, "queued") == AIGCStateCode.Ok, "busy unit admits queue");
            check(task(queued).getString("status").equals("queued") && queued.getLastUnitMetaSn() > 0,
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
            long oldSn = queued.getLastUnitMetaSn();
            f.channels.stopProcessing(queued.getCode());
            terminal(queued, AIGCStateCode.Interrupted);
            check(f.submit(queued, "replacement") == AIGCStateCode.Ok, "canceled queued channel immediately reusable");
            long newSn = queued.getLastUnitMetaSn();
            check(oldSn != newSn, "replacement has its own SN");
            f.cellet.respond(0);
            until(() -> f.cellet.requests.size() == 2, "replacement starts after old queued task skipped");
            check(new Packet(f.cellet.requests.get(1)).sn == newSn, "canceled queue entry never sent");
            f.cellet.respond(1);
            until(() -> !queued.isProcessing(), "replacement completes");
            check(queued.getLastRecord().sn == newSn, "old queued task cannot overwrite replacement");

            AIGCChannel stale = f.channel("stale");
            Listener listener = new Listener();
            TextToImageUnitMeta old = f.meta(stale, input("old"), listener);
            ExecutorService runner = Executors.newSingleThreadExecutor();
            try {
                Future<?> pending = runner.submit(old::process);
                until(() -> f.cellet.requests.size() == 3, "old task waiting");
                f.channels.stopProcessing(stale.getCode());
                terminal(stale, AIGCStateCode.Interrupted);
                check(stale.beginImageTask(777L, "GeneratingImage"), "new task can occupy canceled channel");
                pending.get(3, TimeUnit.SECONDS);
                check(task(stale).getLong("sn") == 777L && stale.isProcessing(), "late old completion cannot release new task");
                check(listener.failed.get() == 1, "interrupted running task notifies legacy listener");
                f.cellet.respond(2);
                check(task(stale).getLong("sn") == 777L && stale.isProcessing(), "late Python reply cannot change new task");
                stale.finishImageTask(777L, AIGCStateCode.Interrupted, null);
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
                terminal(first, AIGCStateCode.UnitNoReady);
                terminal(second, AIGCStateCode.UnitNoReady);
                check(f.unit("GeneratingImage").toJSON().getInt("runningCounter") == 0, "rejection releases unit");
                pool.set(queue, Executors.newSingleThreadExecutor());
                check(f.submit(first, "retry") == AIGCStateCode.Ok, "rejected channel accepts retry");
                until(() -> !first.isProcessing(), "retry completes through restarted drain");
                terminal(first, AIGCStateCode.Ok);
            } finally {
                rejected.release.countDown();
                caller.shutdownNow();
            }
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
            check(f.runTask(AIGCAction.TextToImage, "owner", new JSONObject().put("channel", "lost").put("content", "p"))
                    .data.getInt("code") == AIGCStateCode.NotFound.code, "missing channel explicit");
            check(f.runTask(AIGCAction.TextToImage, "owner", new JSONObject().put("channel", "owned").put("content", "p")
                    .put("option", new JSONObject().put("seed", -1))).data.getInt("code") == AIGCStateCode.InvalidParameter.code,
                    "service validates raw options");
            Packet admission = f.runTask(AIGCAction.Chat, "owner", new JSONObject().put("channel", "owned")
                    .put("unit", "GeneratingImage").put("content", "prompt")
                    .put("option", new JSONObject().put("seed", 4294967295L)));
            JSONObject data = Packet.extractDataPayload(admission);
            check(admission.data.getInt("code") == 0 && data.getBoolean("processing") && data.getLong("lastMetaSn") > 0
                    && data.getJSONObject("imageTask").getString("status").equals("queued"), "chat routes image before text options");
            check(!data.has("authToken") && !data.has("lastRecord"), "admission returns task snapshot");
            until(() -> f.cellet.requests.size() == 1, "chat dispatched image");
            check(f.runTask(AIGCAction.TextToImage, "owner", new JSONObject().put("channel", "owned").put("content", "p"))
                    .data.getInt("code") == AIGCStateCode.Busy.code, "busy admission explicit");
            check(f.runTask(AIGCAction.StopChannel, "other", new JSONObject().put("code", "owned"))
                    .data.getInt("code") == AIGCStateCode.InconsistentToken.code && channel.isProcessing(), "other user cannot interrupt");
            f.cellet.respond(0);
            until(() -> !channel.isProcessing(), "task finishes after admission");
            JSONObject polled = Packet.extractDataPayload(f.runTask(AIGCAction.GetChannelInfo, "owner", new JSONObject().put("code", "owned")));
            check(polled.getJSONObject("lastRecord").getLong("sn") == data.getLong("lastMetaSn") && !polled.has("authToken"),
                    "owner polls full record with matching submission SN");
            check(polled.getJSONObject("lastRecord").getString("query").equals("prompt"),
                    "image channel polling retains complete generation record");
            check(f.cellet.replies.size() == 16, "completion sends no second HTTP admission response");
        }
    }

    private static void testTaskSpecificQueries() throws Exception {
        try (Fixture f = new Fixture()) {
            f.cellet.mode = "hold";
            AIGCChannel channel = f.channel("consecutive");
            check(f.submit(channel, "first") == AIGCStateCode.Ok, "first task admitted");
            until(() -> f.cellet.requests.size() == 1, "first task dispatched");
            long firstSn = channel.getLastUnitMetaSn();
            f.cellet.respond(0);
            until(() -> !channel.isProcessing(), "first task finished before querying");
            check(f.submit(channel, "second") == AIGCStateCode.Ok, "second task admitted before first query");
            until(() -> f.cellet.requests.size() == 2, "second task dispatched");
            long secondSn = channel.getLastUnitMetaSn();
            JSONObject firstQuery = new JSONObject().put("code", channel.getCode()).put("imageTaskSn", firstSn);
            JSONObject first = Packet.extractDataPayload(f.runTask(AIGCAction.GetChannelInfo, "owner", firstQuery));
            check(first.getJSONObject("imageTask").getLong("sn") == firstSn
                    && first.getJSONObject("imageTask").getInt("stateCode") == 0
                    && first.getJSONObject("lastRecord").getString("query").equals("first"),
                    "previous success is queryable while next task runs");
            first.getJSONObject("imageTask").put("stateCode", 99);
            check(channel.toImageTaskInfo(firstSn).getJSONObject("imageTask").getInt("stateCode") == 0,
                    "query status is a detached snapshot");
            for (String token : new String[]{"other", "foreign-domain"}) {
                check(Packet.extractCode(f.runTask(AIGCAction.GetChannelInfo, token, firstQuery))
                        == AIGCStateCode.InconsistentToken.code, "task-specific query checks " + token);
            }
            JSONObject secondQuery = new JSONObject().put("code", channel.getCode()).put("imageTaskSn", secondSn);
            JSONObject second = Packet.extractDataPayload(f.runTask(AIGCAction.GetChannelInfo, "owner", secondQuery));
            check(second.getJSONObject("imageTask").getString("status").equals("running") && !second.has("lastRecord"),
                    "running task cannot expose prior record");
            f.cellet.mode = "python-error";
            f.cellet.respond(1);
            until(() -> !channel.isProcessing(), "second task failed");
            f.cellet.mode = "hold";
            check(f.submit(channel, "third") == AIGCStateCode.Ok, "third task admitted after failure");
            until(() -> f.cellet.requests.size() == 3, "third task dispatched");
            second = Packet.extractDataPayload(f.runTask(AIGCAction.GetChannelInfo, "owner", secondQuery));
            check(second.getJSONObject("imageTask").getString("status").equals("failed")
                    && second.getJSONObject("imageTask").getInt("stateCode") == AIGCStateCode.InvalidParameter.code
                    && !second.has("lastRecord"), "previous failure remains queryable during subsequent task");
            check(Packet.extractCode(f.runTask(AIGCAction.GetChannelInfo, "owner",
                    new JSONObject().put("code", channel.getCode()).put("imageTaskSn", Long.MAX_VALUE)))
                    == AIGCStateCode.NotFound.code, "unknown task returns NotFound");
            for (Object invalid : new Object[]{"123", 1.5, 0, -1, JSONObject.NULL}) {
                check(Packet.extractCode(f.runTask(AIGCAction.GetChannelInfo, "owner",
                        new JSONObject().put("code", channel.getCode()).put("imageTaskSn", invalid)))
                        == AIGCStateCode.InvalidParameter.code, "invalid task SN rejected");
            }
            f.cellet.respond(2);
            until(() -> !channel.isProcessing(), "third task finished");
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
                check(accepted, "generateImage overload accepts GeneratingImage");
                until(() -> listener.completed.get() == 1, "generateImage listener receives completion");
                terminal(channel, AIGCStateCode.Ok);
                Packet request = new Packet(f.cellet.requests.get(entryPoint));
                check(request.name.equals(AIGCAction.TextToImage.name)
                        && request.sn == channel.getLastRecord().sn, "generateImage preserves action and task SN");
                check(request.data.getString("unit").equals("GeneratingImage")
                        && request.data.getString("content").equals("prompt")
                        && request.data.getJSONObject("option").length() == 0
                        && request.data.getJSONArray("history").length() == 0
                        && request.data.getJSONArray("files").length() == 0, "generateImage uses image protocol and Python defaults");
                check(listener.failed.get() == 0 && channel.getLastRecord().answerFileLabels.size() == 2,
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

    private static JSONObject task(AIGCChannel channel) {
        return channel.toInfo().getJSONObject("imageTask");
    }

    private static void terminal(AIGCChannel channel, AIGCStateCode state) {
        check(!channel.isProcessing() && task(channel).getInt("stateCode") == state.code
                && task(channel).getString("status").equals(state == AIGCStateCode.Ok ? "succeeded" : "failed"),
                "queryable terminal " + state + ": " + channel.toInfo());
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
        @Override public boolean equals(Object other) { return this == other; }
        @Override public int hashCode() { return System.identityHashCode(this); }
    }

    private static class Listener implements TextToImageListener {
        final AtomicInteger completed = new AtomicInteger(), failed = new AtomicInteger();
        public void onProcessing(AIGCChannel channel) { }
        public void onCompleted(GeneratingRecord record) { completed.incrementAndGet(); }
        public void onFailed(AIGCChannel channel, AIGCStateCode state) { failed.incrementAndGet(); }
    }

    private static final class FakeCellet extends AIGCCellet {
        final Nucleus testNucleus = new Nucleus();
        final List<ActionDialect> requests = new CopyOnWriteArrayList<>(), replies = new CopyOnWriteArrayList<>();
        final List<TalkContext> contexts = new CopyOnWriteArrayList<>();
        volatile String mode = "success";
        FakeService service;

        @Override public Nucleus getNucleus() { return testNucleus; }
        @Override public AIGCService getService() { return service; }
        @Override public ActionDialect transmit(TalkContext context, ActionDialect request, long timeout, long sn, AIGCChannel channel) {
            check(timeout == 240000L && sn == new Packet(request).sn, "240-second wait and stable SN");
            if (mode.equals("timeout")) return null;
            if (mode.equals("interrupt")) return new ActionDialect("interrupt");
            if (mode.equals("thread-interrupt")) { Thread.currentThread().interrupt(); return null; }
            if (mode.equals("exception")) throw new IllegalStateException("controlled runtime failure");
            return super.transmit(context, request, timeout, sn, channel);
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
            int state = mode.equals("python-error") ? AIGCStateCode.InvalidParameter.code : 0;
            ActionDialect response = mode.equals("bad-packet") ? new ActionDialect(packet.name)
                    : new Packet(mode.equals("wrong-sn") ? packet.sn + 1 : packet.sn,
                    mode.equals("wrong-name") ? "wrong" : packet.name, new JSONObject().put("code", state).put("data", payload)).toDialect();
            response.addParam(Responder.NotifierKey, request.getParamAsJson(Responder.NotifierKey));
            onListened(contexts.get(index), response);
        }
    }

    private static final class FakeStorage extends AIGCStorage {
        final UsageWriter accounting;
        FakeStorage() throws Exception {
            super(StorageType.Other, new JSONObject());
            Path directory = Files.createTempDirectory("image-accounting-");
            UsageLedger ledger = new UsageLedger(() -> DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("usage.db")),
                    "aigc_ai_usage_", false);
            ledger.initialize();
            accounting = new UsageWriter(ledger, directory.resolve("outbox"));
        }
        @Override public UsageWriter getUsageWriter() { return accounting; }
        @Override public void writeHistory(AIGCChatHistory history) { }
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
            return service.submitTextToImage(UsageContext.visitor(service.tokens.get("owner"), "AIGC", content), channel, input(content), null);
        }
        TextToImageUnitMeta meta(AIGCChannel channel, TextToImageInput input, TextToImageListener listener) {
            TextToImageUnitMeta meta = new TextToImageUnitMeta(service, unit(input.unit), channel, input, listener);
            meta.usageContext = UsageContext.visitor(service.tokens.get("owner"), "AIGC", input.content);
            check(channel.beginImageTask(meta.getSn(), input.unit), "task atomically occupies channel");
            return meta;
        }
        Packet runTask(AIGCAction action, String token, JSONObject body) {
            ActionDialect request = new Packet(action.name, body).toDialect();
            request.addParam("token", token);
            int before = cellet.replies.size();
            switch (action) {
                case RequestChannel: new RequestChannelTask(cellet, origin, request, null).run(); break;
                case TextToImage: new TextToImageTask(cellet, origin, request, null).run(); break;
                case Chat: new ChatTask(cellet, origin, request, null).run(); break;
                case GetChannelInfo: new GetChannelTask(cellet, origin, request, null).run(); break;
                case StopChannel: new StopChannelTask(cellet, origin, request, null).run(); break;
                default: throw new AssertionError(action);
            }
            check(cellet.replies.size() == before + 1, "one correlated task reply");
            Packet response = new Packet(cellet.replies.get(before));
            check(response.sn.equals(new Packet(request).sn), "reply preserves dispatcher SN");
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
