/*
 * This source file is part of Cube.
 * Copyright (c) 2023-2026 Ambrose Xu.
 */
package cube.service.test;

import cell.core.talk.TalkContext;
import cell.core.talk.dialect.ActionDialect;
import cube.auth.AuthToken;
import cube.common.Language;
import cube.common.Packet;
import cube.common.entity.AICapability;
import cube.common.entity.AIGCChannel;
import cube.common.entity.AIGCUnit;
import cube.common.entity.Contact;
import cube.common.entity.FileLabel;
import cube.common.entity.MultimodalInput;
import cube.common.entity.MultimodalOutput;
import cube.common.state.AIGCStateCode;
import cube.service.aigc.AIGCCellet;
import cube.service.aigc.AIGCService;
import cube.service.aigc.channel.ChannelManager;
import cube.service.aigc.event.Event;
import cube.service.aigc.event.EventCenter;
import cube.service.aigc.event.MultimodalHandler;
import cube.service.aigc.listener.MultimodalListener;
import cube.service.aigc.unit.AIGCTaskExecutor;
import cube.service.aigc.unit.MultimodalUnitMeta;
import cube.service.aigc.unit.UnitScheduler;
import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * JDK 8 下运行的无网络回归验证，覆盖真实服务入口、单元队列和应答处理。
 * classpath 包含 service/classes、common/classes 及第三方依赖。
 */
public class MultimodalStreamRoutingTest {

    private static final EventCenter CENTER = EventCenter.getInstance();
    private static final String IMAGE_CODE = "814560f2cbc9e178b20efa67aa5329098823651e22ba5412b29b4bc71daa8042";
    private static final String IMAGE_URL = "HTTPS://media.example.com/inspection.jpg";
    private static int assertions;

    public static void main(String[] args) throws Exception {
        FakeCellet cellet = new FakeCellet();
        FakeService service = new FakeService(cellet);
        try {
            testOmniProtocol(service, cellet);
            testOmniVLImages(service, cellet);
            testControlRouting(service, cellet);
            testImmediateFollowup(service, cellet);
            testResponseRegistration(service, cellet);
            testRetentionAndCleanup(service);
            testUnitReconnect(service, cellet);
            testStreamDeadlineAndRecovery(service, cellet);
            System.out.println("MultimodalStreamRoutingTest: " + assertions + " assertions passed");
        }
        finally {
            CENTER.stop();
            service.executor.shutdown();
            service.accounting.close();
        }
    }

    private static void testOmniProtocol(FakeService service, FakeCellet cellet) throws Exception {
        MultimodalInput control = new MultimodalInput(new JSONObject().put("unit", "OmniVL")
                .put("option", new JSONObject().put("operation", "status").put("streamId", "session")));
        check("".equals(control.content), "omitted content defaults to an empty string");
        check(control.toUnitJson().getJSONArray("files").length() == 0, "omitted files stay empty");
        check(!control.toUnitJson().has("recordable"), "Java-only fields never reach Python");
        for (String key : new String[] {"task", "operation", "image"}) {
            try {
                new MultimodalInput(new JSONObject().put(key, "legacy"));
                throw new AssertionError("legacy top-level field was silently discarded: " + key);
            } catch (IllegalArgumentException expected) {
                check(true, "legacy top-level field rejected");
            }
        }
        try {
            new MultimodalInput(new JSONObject().put("content", JSONObject.NULL));
            throw new AssertionError("explicit null content accepted");
        } catch (RuntimeException expected) {
            check(true, "null differs from omitted content");
        }

        JSONObject option = new JSONObject().put("operation", "start").put("task", "detection")
                .put("output", new JSONObject().put("url", "rtsp://output/live"));
        JSONObject source = new JSONObject().put("unit", "OmniGround").put("content", "https://example.com/prompt")
                .put("files", new JSONArray().put("RTSP://camera/live")).put("option", option);
        MultimodalInput start = new MultimodalInput(source);
        cellet.reset("new-contract", "starting");
        Reply reply = new Reply();
        new MultimodalUnitMeta(service, unit(100000L), service.channel, start, reply).process();
        reply.await();
        check(cellet.request.getJSONObject("option").toString().equals(option.toString()),
                "nested output is forwarded without rewriting");
        check("RTSP://camera/live".equals(cellet.request.getJSONArray("files").getString(0)),
                "uppercase RTSP source survives file resolution");
        check("https://example.com/prompt".equals(cellet.request.getString("content")),
                "Omni content is a prompt and is not downloaded");
        check(source.getJSONObject("option").toString().equals(option.toString()), "request options are unchanged");

        for (AIGCStateCode code : new AIGCStateCode[] {AIGCStateCode.InvalidParameter,
                AIGCStateCode.NotFound, AIGCStateCode.Processing, AIGCStateCode.UnitNoReady}) {
            cellet.reset("error", "running");
            cellet.responseCode = code.code;
            Reply failure = new Reply() {
                @Override
                public void onFailed(AIGCChannel channel, AIGCStateCode actual) {
                    check(actual == code, "Python error code preserved: " + code);
                    done.countDown();
                }
            };
            meta(service, unit(100000L), failure).process();
            failure.await();
            check(!service.channel.isProcessing(), "failed request releases channel");
        }
        CENTER.stop();
    }

    private static void testOmniVLImages(FakeService service, FakeCellet cellet) throws Exception {
        service.selected = new AIGCUnit(new Contact(100009L, "domain"),
                new AICapability("OmniVL", "Multimodal", "1.0",
                        Collections.singletonList("understanding"), "test"), new FakeContext());
        cellet.reset("offline", "running");
        cellet.omitPayload = true;
        MultimodalInput images = new MultimodalInput(new JSONObject().put("unit", "OmniVL")
                .put("content", "Compare image 1 and image 2")
                .put("files", new JSONArray().put(IMAGE_CODE).put(IMAGE_URL)));
        Reply reply = new Reply();
        check(service.submitMultimodal("token", "channel", images, 0L, null, reply) == AIGCStateCode.Ok,
                "OmniVL accepts multiple images for synchronous analysis");
        reply.await();
        JSONArray forwarded = cellet.request.getJSONArray("files");
        check(forwarded.length() == 2, "both image references reach the unit");
        check(IMAGE_CODE.equals(forwarded.getJSONObject(0).getString("fileCode")),
                "the uploaded image is resolved by file code");
        check("inspection.jpg".equals(forwarded.getJSONObject(1).getString("fileName")),
                "the HTTPS image is resolved to a file label in its original position");

        MultimodalInput empty = new MultimodalInput(new JSONObject().put("unit", "OmniVL"));
        check(service.submitMultimodal("token", "channel", empty, 0L, null, new Reply())
                        == AIGCStateCode.InvalidParameter,
                "OmniVL synchronous analysis requires media");
        MultimodalInput mixedStream = new MultimodalInput(new JSONObject().put("unit", "OmniVL")
                .put("files", new JSONArray().put("rtsp://camera/live").put(IMAGE_CODE)));
        check(service.submitMultimodal("token", "channel", mixedStream, 0L, null, new Reply())
                        == AIGCStateCode.InvalidParameter,
                "OmniVL stream start takes exactly one RTSP source");
    }

    private static void testControlRouting(FakeService service, FakeCellet cellet) throws Exception {
        CENTER.stop();
        AIGCUnit owner = unit(100001L);
        service.selected = unit(100002L);
        MultimodalUnitMeta start = meta(service, owner, new Reply());
        CENTER.putUnitMeta("stream-a", start);
        cellet.reset("stream-a", "running");
        int selections = service.selections.get();
        for (String operation : new String[] {"status", "update", "stop", " STATUS "}) {
            Reply reply = new Reply();
            MultimodalInput input = input(operation, "stream-a");
            input.unit = "OmniVL";
            check(service.executeMultimodal("token", "channel", input, reply), "control accepted: " + operation);
            reply.await();
            check(cellet.context == owner.getContext(), "control sent to stream owner: " + operation);
            check("OmniGround".equals(cellet.request.getString("unit")), "owner capability forwarded");
            check("stream-a".equals(cellet.request.getJSONObject("option").getString("streamId")),
                    "streamId forwarded");
            check(CENTER.getUnitMeta("stream-a") == start, "control preserves original metadata");
        }
        check(service.selections.get() == selections, "controls bypass capacity scheduler");

        cellet.status = "stopping";
        Reply stop = new Reply();
        check(service.executeMultimodal("token", "channel", input("stop", "stream-a"), stop), "stop accepted");
        stop.await();
        check(CENTER.searchMultimodalUnitMeta(owner) == start, "stopping keeps stream occupied");
        new MultimodalHandler(service).onEvent(CENTER, new Event(new JSONObject()
                .put("name", "streamStopped").put("source", "OmniGround")
                .put("payload", new JSONObject().put("streamId", "stream-a"))));
        check(CENTER.searchMultimodalUnitMeta(owner) == null, "terminal event releases occupancy");
        cellet.status = "stopped";
        Reply terminal = new Reply();
        check(service.executeMultimodal("token", "channel", input("status", "stream-a"), terminal),
                "terminal status query accepted");
        terminal.await();
        check(cellet.context == owner.getContext(), "terminal query retains owner route");
        Reply repeatedStop = new Reply();
        check(service.executeMultimodal("token", "channel", input("stop", "stream-a"), repeatedStop),
                "repeated stop accepted");
        repeatedStop.await();
        check(cellet.context == owner.getContext(), "repeated stop retains owner route");

        int sent = cellet.calls.get();
        for (String operation : new String[] {"status", "stop", "update"}) {
            check(!service.executeMultimodal("token", "channel", input(operation, "unknown"), new Reply()),
                    "unknown stream rejected");
            check(!service.executeMultimodal("token", "channel", input(operation, null), new Reply()),
                    "missing streamId rejected");
        }
        ((FakeContext) owner.getContext()).valid = false;
        check(!service.executeMultimodal("token", "channel", input("stop", "stream-a"), new Reply()),
                "offline owner rejected");
        check(cellet.calls.get() == sent, "invalid controls never reach another Unit");
        check(service.selections.get() == selections, "invalid controls never fall back to scheduler");
        check(!service.channel.isProcessing(), "rejected requests leave channel available");
    }

    private static void testImmediateFollowup(FakeService service, FakeCellet cellet) throws Exception {
        CENTER.stop();
        service.selected = unit(100003L);
        AIGCUnit owner = service.selected;
        cellet.reset("immediate", "starting");
        Reply followup = new Reply();
        Reply start = new Reply() {
            @Override
            public void onResponse(AIGCChannel channel, MultimodalOutput output) {
                if (CENTER.getUnitMeta("immediate") == null
                        || !service.executeMultimodal("token", "channel", input("status", "immediate"), followup)) {
                    error = new AssertionError("immediate followup was rejected");
                }
                super.onResponse(channel, output);
            }
        };
        int selections = service.selections.get();
        check(service.executeMultimodal("token", "channel", input("start", null), start), "start accepted");
        start.await();
        followup.await();
        check(service.selections.get() == selections + 1, "only start uses capacity scheduler");
        check(cellet.context == owner.getContext(), "immediate followup reaches starting Unit");
    }

    private static void testResponseRegistration(FakeService service, FakeCellet cellet) throws Exception {
        for (String status : new String[] {"starting", "running", "reconnecting", "failed"}) {
            CENTER.stop();
            AIGCUnit owner = unit(100004L);
            cellet.reset("response-" + status, status);
            Reply reply = new Reply();
            MultimodalUnitMeta start = meta(service, owner, reply);
            service.channel.setProcessing(true);
            start.process();
            reply.await();
            check(CENTER.getUnitMeta(cellet.streamId) == start, "response registers route without usage: " + status);
            check((CENTER.searchMultimodalUnitMeta(owner) == null) == "failed".equals(status),
                    "response occupancy follows terminal status");
        }

        CENTER.stop();
        AIGCUnit owner = unit(100005L);
        cellet.reset("early-stop", "starting");
        cellet.stopBeforeResponse = true;
        Reply early = new Reply();
        MultimodalUnitMeta start = meta(service, owner, early);
        start.process();
        early.await();
        check(CENTER.getUnitMeta("early-stop") == start, "early stop still retains route");
        check(CENTER.searchMultimodalUnitMeta(owner) == null, "late start response cannot restore stopped occupancy");

        cellet.reset("channel-release", "running");
        Reply reentrant = new Reply() {
            @Override
            public void onResponse(AIGCChannel channel, MultimodalOutput output) {
                check(!channel.isProcessing(), "channel released before response callback");
                channel.setProcessing(true);
                super.onResponse(channel, output);
            }
        };
        meta(service, owner, reentrant).process();
        reentrant.await();
        check(service.channel.isProcessing(), "previous request does not release next request's channel");
        service.channel.setProcessing(false);

        cellet.reset("no-payload", "running");
        cellet.omitPayload = true;
        cellet.withUsage = true;
        Reply noPayload = new Reply();
        meta(service, owner, noPayload).process();
        noPayload.await();
        check(CENTER.getUnitMeta("no-payload") == null, "non-stream response registers no route");
    }

    private static void testRetentionAndCleanup(FakeService service) {
        CENTER.stop();
        AIGCUnit owner = unit(100006L);
        AIGCUnit other = unit(100007L);
        MultimodalUnitMeta otherMeta = meta(service, other, new Reply());
        CENTER.putUnitMeta("other", otherMeta);
        CENTER.markStreamStopped("other");
        for (int i = 0; i < 22; ++i) {
            String id = "retained-" + i;
            CENTER.putUnitMeta(id, meta(service, owner, new Reply()));
            CENTER.markStreamStopped(id);
        }
        check(CENTER.getUnitMeta("retained-0") == null && CENTER.getUnitMeta("retained-1") == null,
                "old terminal routes evicted");
        for (int i = 2; i < 22; ++i) {
            check(CENTER.getUnitMeta("retained-" + i) != null, "recent terminal route retained");
        }
        CENTER.putUnitMeta("active-1", meta(service, owner, new Reply()));
        CENTER.putUnitMeta("active-2", meta(service, owner, new Reply()));
        CENTER.removeUnitMeta(owner);
        check(CENTER.getUnitMeta("active-1") == null && CENTER.getUnitMeta("active-2") == null,
                "disconnect removes every active stream");
        check(CENTER.getUnitMeta("retained-21") == null, "disconnect removes terminal routes");
        check(CENTER.getUnitMeta("other") == otherMeta, "cleanup preserves other Unit's routes");
        CENTER.stop();
        check(CENTER.getUnitMeta("other") == null, "service shutdown clears routes");
    }

    private static MultimodalInput input(String operation, String streamId) {
        JSONObject option = new JSONObject().put("operation", operation);
        if (streamId != null) {
            option.put("streamId", streamId);
        }
        return new MultimodalInput(new JSONObject().put("unit", "OmniGround").put("content", "")
                .put("files", new JSONArray()).put("option", option));
    }

    private static void testUnitReconnect(FakeService service, FakeCellet cellet) throws Exception {
        CENTER.stop();
        UnitScheduler scheduler = new UnitScheduler();
        Contact contact = new Contact(100008L, "domain");
        AICapability capability = unit(100008L).getCapability();
        String processId = UUID.randomUUID().toString();
        FakeContext previous = new FakeContext();
        AIGCUnit unit = scheduler.setup(contact, Collections.singletonList(capability), previous, processId).get(0);
        MultimodalUnitMeta route = meta(service, unit, new Reply());
        CENTER.putUnitMeta("reconnect", route);
        previous.valid = false;
        long now = System.currentTimeMillis();
        scheduler.onTick(now);
        check(scheduler.select("OmniGround") == null, "offline unit is excluded from scheduling");
        check(CENTER.getUnitMeta("reconnect") == route, "temporary disconnect retains active route");
        check(service.submitMultimodal("token", "channel", input("status", "reconnect"), 0, null, new Reply())
                == AIGCStateCode.UnitNoReady, "offline route maps to unavailable");
        FakeContext replacement = new FakeContext();
        check(scheduler.setup(contact, Collections.singletonList(capability), replacement, processId).get(0) == unit,
                "same process reconnects to the original Unit object");
        cellet.reset("reconnect", "running");
        Reply status = new Reply();
        check(service.executeMultimodal("token", "channel", input("status", "reconnect"), status),
                "status can use restored route");
        status.await();
        check(cellet.context == replacement && CENTER.getUnitMeta("reconnect") == route,
                "control uses new SHM connection with original route metadata");
        check(scheduler.setup(contact, Collections.singletonList(capability), new FakeContext(),
                UUID.randomUUID().toString()).get(0) != unit, "different process gets a new Unit object");
        CENTER.putUnitMeta("late-old-response", route);
        check(CENTER.getUnitMeta("reconnect") == null && CENTER.getUnitMeta("late-old-response") == null,
                "new process and late old response cannot inherit old routes");
    }

    private static void testStreamDeadlineAndRecovery(FakeService service, FakeCellet cellet) throws Exception {
        CENTER.stop();
        AICapability capability = new AICapability("OmniVL", "Multimodal", "1.0",
                Collections.singletonList("Understanding"), "test");
        capability.setUsageProtocol(1);
        AIGCUnit owner = new AIGCUnit(new Contact(100009L, "domain"), capability, new FakeContext(),
                UUID.randomUUID().toString());
        service.selected = owner;
        MultimodalInput start = new MultimodalInput(new JSONObject().put("unit", "OmniVL")
                .put("files", new JSONArray().put("rtsp://camera/live")));
        long now = System.currentTimeMillis();
        int sent = cellet.calls.get();
        check(service.submitMultimodal("token", "channel", start, now - 1, UUID.randomUUID().toString(),
                new Reply()) == AIGCStateCode.Timeout, "expired request is rejected without SHM send");
        Reply expiredInQueue = expecting(AIGCStateCode.Timeout);
        new MultimodalUnitMeta(service, owner, service.channel, start, expiredInQueue, false, now - 1, null).run();
        expiredInQueue.await();
        check(cellet.calls.get() == sent, "expired queued request never reaches Python");

        String streamId = UUID.randomUUID().toString();
        cellet.reset(streamId, "starting");
        cellet.dropResponse = true;
        Reply timeout = expecting(AIGCStateCode.Timeout);
        long deadline = System.currentTimeMillis() + 5000;
        // An ordinary request may occupy the same channel during stream admission and control.
        service.channel.setProcessing(true);
        try {
            check(service.submitMultimodal("token", "channel", start, deadline, streamId, timeout)
                    == AIGCStateCode.Ok, "stream start bypasses the ordinary channel gate");
            timeout.await();
            check(CENTER.getUnitMeta(streamId) != null && cellet.reservationAtSend,
                    "the reserved route exists before SHM and survives loss of the reply");
            check(cellet.deadline == deadline && cellet.waitMillis <= 6000,
                    "remaining absolute deadline is propagated and caps the unit wait");
            cellet.reset(streamId, "running");
            Reply recovery = new Reply();
            check(service.submitMultimodal("token", "channel", input("status", streamId),
                    deadline, null, recovery) == AIGCStateCode.Ok, "status recovers a stream whose start reply was lost");
            recovery.await();
            check(service.channel.isProcessing(), "stream calls preserve unrelated work on the same channel");
            CENTER.expireStreamReservations(deadline + 10 * 60 * 1000);
            check(CENTER.getUnitMeta(streamId) != null, "successful status confirms the reserved route");
        } finally {
            service.channel.setProcessing(false);
        }
    }

    private static Reply expecting(AIGCStateCode expected) {
        return new Reply() {
            @Override
            public void onFailed(AIGCChannel channel, AIGCStateCode actual) {
                if (actual != expected) {
                    error = new AssertionError("expected " + expected + ", got " + actual);
                }
                done.countDown();
            }

            @Override
            public void onResponse(AIGCChannel channel, MultimodalOutput response) {
                error = new AssertionError("expected " + expected + ", got a successful response");
                done.countDown();
            }
        };
    }

    private static AIGCUnit unit(long id) {
        return new AIGCUnit(new Contact(id, "domain"), new AICapability("OmniGround", "Multimodal", "1.0",
                Collections.singletonList("Grounding"), "test"), new FakeContext());
    }

    private static MultimodalUnitMeta meta(FakeService service, AIGCUnit unit, Reply reply) {
        MultimodalUnitMeta meta=new MultimodalUnitMeta(service, unit, service.channel, input("start", null), reply);
        meta.usageContext=cube.aigc.usage.UsageContext.visitor(service.channel.getAuthToken(),"AIGC","");return meta;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        ++assertions;
    }

    private static Object field(Object object, Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static class Reply implements MultimodalListener {
        final CountDownLatch done = new CountDownLatch(1);
        volatile AssertionError error;

        @Override
        public void onResponse(AIGCChannel channel, MultimodalOutput output) {
            done.countDown();
        }

        @Override
        public void onFailed(AIGCChannel channel, AIGCStateCode code) {
            error = new AssertionError("request failed: " + code);
            done.countDown();
        }

        void await() throws Exception {
            check(done.await(5, TimeUnit.SECONDS), "response completed");
            if (error != null) {
                throw error;
            }
        }
    }

    private static class FakeContext extends TalkContext {
        boolean valid = true;

        FakeContext() {
            super(null, null);
        }

        @Override
        public boolean isValid() {
            return valid;
        }
    }

    private static class FakeCellet extends AIGCCellet {
        String streamId;
        String status;
        boolean stopBeforeResponse;
        boolean omitPayload;
        boolean withUsage;
        boolean dropResponse;
        boolean reservationAtSend;
        long deadline;
        long waitMillis;
        int responseCode;
        volatile TalkContext context;
        volatile JSONObject request;
        final AtomicInteger calls = new AtomicInteger();

        void reset(String id, String state) {
            streamId = id;
            status = state;
            stopBeforeResponse = omitPayload = withUsage = dropResponse = reservationAtSend = false;
            responseCode = 0;
        }

        @Override
        public ActionDialect transmit(TalkContext context, ActionDialect request, long timeout, long sn) {
            this.context = context;
            this.request = new Packet(request).data;
            calls.incrementAndGet();
            if (request.containsParam("streamDeadline")) {
                this.deadline = request.getParamAsLong("streamDeadline");
                this.waitMillis = timeout;
            }
            if (request.containsParam("reservedStreamId")) {
                reservationAtSend = CENTER.getUnitMeta(request.getParamAsString("reservedStreamId")) != null;
            }
            if (dropResponse) {
                return null;
            }
            if (stopBeforeResponse) {
                CENTER.markStreamStopped(streamId);
            }
            JSONObject result = new JSONObject().put("response", "").put("thought", "");
            if (!omitPayload) {
                result.put("resultPayload", new JSONObject().put("streamId", streamId).put("status", status));
            }
            if (withUsage) {
                result.put("performance", new JSONObject().put("inputTokens", 0).put("outputTokens", 0));
            }
            return new Packet("multimodal", new JSONObject().put("code", responseCode).put("data", result)).toDialect();
        }
    }

    private static class FakeService extends AIGCService {
        final ChatCompletionServiceTest.FakeStorage accounting=new ChatCompletionServiceTest.FakeStorage();
        final AIGCChannel channel;
        final AIGCTaskExecutor executor;
        final AtomicInteger selections = new AtomicInteger();
        AIGCUnit selected;

        @SuppressWarnings("unchecked")
        FakeService(FakeCellet cellet) throws Exception {
            super(cellet);
            started.set(true);
            executor = (AIGCTaskExecutor) field(this, AIGCService.class, "taskExecutor");
            executor.createExecutor(1, "fixed");
            AuthToken token = new AuthToken("token", "domain", "app", 1L,
                    new Date(), new Date(Long.MAX_VALUE), null, false);
            channel = new AIGCChannel(token, "test", "channel", Language.Chinese);
            ChannelManager manager = (ChannelManager) field(this, AIGCService.class, "channelManager");
            ((Map<String, AIGCChannel>) field(manager, ChannelManager.class, "channelMap")).put("channel", channel);
        }

        @Override
        public AuthToken getToken(String code) { return "token".equals(code)?channel.getAuthToken():null; }

        @Override
        public cube.service.aigc.AIGCStorage getStorage() { return accounting; }

        @Override
        public FileLabel getFile(String domain, String fileCode) {
            return "domain".equals(domain) && IMAGE_CODE.equals(fileCode)
                    ? new FileLabel(domain, fileCode, 1L, "baseline.png", 50L, 0L, 0L, 0L) : null;
        }

        @Override
        public FileLabel downloadFile(AuthToken token, String url) {
            return channel.getAuthToken() == token && IMAGE_URL.equals(url)
                    ? new FileLabel("domain", "downloaded-image-code", 1L, "inspection.jpg", 50L, 0L, 0L, 0L)
                    : null;
        }

        @Override
        public AIGCUnit selectUnitByName(String name) {
            selections.incrementAndGet();
            return selected;
        }
    }
}
