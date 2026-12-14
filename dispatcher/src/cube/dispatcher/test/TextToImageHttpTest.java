package cube.dispatcher.test;

import cell.api.Nucleus;
import cell.core.net.Endpoint;
import cell.core.talk.dialect.ActionDialect;
import cube.auth.AuthToken;
import cube.common.Language;
import cube.common.Packet;
import cube.common.action.AIGCAction;
import cube.common.entity.AIGCChannel;
import cube.common.entity.Contact;
import cube.common.entity.FileLabel;
import cube.common.entity.GeneratingRecord;
import cube.common.state.AIGCStateCode;
import cube.dispatcher.Performer;
import cube.dispatcher.aigc.CapabilityUnavailableException;
import cube.dispatcher.aigc.Manager;
import cube.dispatcher.aigc.handler.Channel;
import cube.dispatcher.aigc.handler.Chat;
import cube.dispatcher.aigc.handler.TextToImage;
import cube.util.HttpServer;
import cube.util.FileType;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.ContextHandlerCollection;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 经真实 HTTP handler 验证文生图受理、错误映射及能力归属路由。 */
public final class TextToImageHttpTest {
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static final String OTHER_TOKEN = "1123456789abcdef0123456789abcdef";
    private static final String FOREIGN_TOKEN = "2123456789abcdef0123456789abcdef";
    private static final String RENEWED_TOKEN = "3123456789abcdef0123456789abcdef";
    private static final long TASK_SN = 1884444000000000001L;
    private static final AtomicInteger assertions = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        testRouting();
        testHttp();
        System.out.println("TextToImageHttpTest: " + assertions.get() + " assertions passed");
    }

    private static void testRouting() throws Exception {
        try (CapabilityRoutingTest.Fixture f = new CapabilityRoutingTest.Fixture()) {
            CapabilityRoutingTest.Node text = f.add("text", CapabilityRoutingTest.unit("Baize", "Conversational", true, true));
            CapabilityRoutingTest.Node image = f.add("image", CapabilityRoutingTest.unit("GeneratingImage", "TextToImage", false, false));
            CapabilityRoutingTest.until(() -> f.performer.getCapabilityRouter().candidates().size() == 2);
            ActionDialect create = CapabilityRoutingTest.action(AIGCAction.RequestChannel,
                    new JSONObject().put("unit", "GeneratingImage").put("participant", "user"));
            JSONObject channel = Packet.extractDataPayload(new Packet(f.performer.syncTransmit("AIGC", create)));
            check(image.business.get() == 1 && text.business.get() == 0, "channel creation selects image service");
            String code = channel.getString("code");
            ActionDialect submit = CapabilityRoutingTest.action(AIGCAction.TextToImage,
                    new JSONObject().put("channel", code).put("content", "prompt"));
            check(f.select(submit) == image.director, "default GeneratingImage routed to owning service");
            f.performer.syncTransmit("AIGC", submit);
            check(image.business.get() == 2 && text.business.get() == 0, "textToImage uses owner on send");
            f.add("image-other", CapabilityRoutingTest.unit("GeneratingImage", "TextToImage", false, false));
            CapabilityRoutingTest.until(() -> f.performer.getCapabilityRouter().candidates().size() == 3);
            check(f.select(submit) == image.director, "new image node cannot move existing channel");
            check(f.select(CapabilityRoutingTest.action(AIGCAction.GetChannelInfo, new JSONObject().put("code", code)))
                    == image.director, "poll pinned to original service");
            try {
                f.select(CapabilityRoutingTest.action(AIGCAction.TextToImage,
                        new JSONObject().put("channel", "unknown").put("content", "p")));
                throw new AssertionError("missing owner routed");
            } catch (CapabilityUnavailableException expected) {
                check(expected.stateCode == AIGCStateCode.NotFound, "unknown image channel preserves NotFound");
            }
            f.performer.getCapabilityRouter().disconnected(image.speaker);
            try {
                f.select(submit);
                throw new AssertionError("disconnected owner routed");
            } catch (CapabilityUnavailableException expected) {
                check(expected.stateCode == AIGCStateCode.UnitNoReady, "lost owner returns unavailable");
            }
        }
    }

    private static void testHttp() throws Exception {
        AtomicReference<Packet> last = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean imageDone = new java.util.concurrent.atomic.AtomicBoolean(false);
        AtomicReference<String> queryMode = new AtomicReference<>("normal");
        AtomicReference<JSONObject> taskInfo = new AtomicReference<>();
        AtomicInteger imageQueries = new AtomicInteger();
        AtomicReference<String> queryToken = new AtomicReference<>();
        java.util.Properties config = new java.util.Properties();
        Performer performer = new Performer(new Nucleus()) {
            final HttpServer http = new HttpServer();
            @Override public HttpServer getHttpServer() { return http; }
            @Override public java.util.Properties getProperties() { return config; }
            @Override public Endpoint getExternalHttpEndpoint() {
                return new Endpoint(config.getProperty("external.http.host"),
                        Integer.parseInt(config.getProperty("external.http.port", "7010")));
            }
            @Override public Endpoint getExternalHttpsEndpoint() {
                return new Endpoint(config.getProperty("external.https.host"),
                        Integer.parseInt(config.getProperty("external.https.port", "7017")));
            }
            @Override public ActionDialect syncTransmit(String cellet, ActionDialect request) {
                if (AIGCAction.CheckToken.name.equals(request.getName())) {
                    long now = System.currentTimeMillis();
                    Packet packet = new Packet(request);
                    String token = packet.data.optString("token", TOKEN);
                    long contactId = OTHER_TOKEN.equals(token) ? 43L : 42L;
                    String domain = FOREIGN_TOKEN.equals(token) ? "foreign" : "test";
                    JSONObject data = new JSONObject().put("token", new AuthToken(token, domain, "app", contactId,
                            now, now + 3600000, false).toJSON())
                            .put("contact", new Contact(contactId, domain, "Tester").toJSON());
                    return reply(new Packet(request), AIGCStateCode.Ok, data);
                }
                if (AIGCAction.GetChannelInfo.name.equals(request.getName())) {
                    queryToken.set(request.getParamAsString("token"));
                    return simulate(new Packet(request));
                }
                if (AIGCAction.RequestChannel.name.equals(request.getName())) {
                    Packet packet = new Packet(request);
                    last.set(packet);
                    String participant = packet.data.getString("participant");
                    if (participant.equals("NoResponse")) return null;
                    return reply(packet, AIGCStateCode.valueOf(participant), new JSONObject().put("code", "created")
                            .put("creationTime", 1).put("participant", participant).put("language", "cn"));
                }
                return super.syncTransmit(cellet, request);
            }
            @Override public ActionDialect syncTransmit(String cellet, ActionDialect request, long timeout) {
                if (!AIGCAction.TextToImage.name.equals(request.getName())) return super.syncTransmit(cellet, request, timeout);
                check(timeout == 30000L, "submission waits only for admission");
                return simulate(new Packet(request));
            }
            private ActionDialect simulate(Packet packet) {
                last.set(packet);
                String channel = packet.data.optString("channel", packet.data.optString("code"));
                if (channel.equals("NoResponse")) return null;
                if (channel.equals("NoOwner")) throw new CapabilityUnavailableException(AIGCStateCode.NotFound, "Channel missing");
                if (channel.equals("Unavailable")) throw new CapabilityUnavailableException("Unit not ready");
                if (channel.equals("InvalidReply")) return new Packet(packet.sn, packet.name, new JSONObject().put("code", 0)).toDialect();
                if (channel.equals("MissingCode")) return new Packet(packet.sn, packet.name, new JSONObject()).toDialect();
                if (channel.equals("WrongReplySn")) return new Packet(packet.sn + 1, packet.name,
                        new JSONObject().put("code", 0).put("data", new JSONObject())).toDialect();
                if (channel.equals("WrongReplyName")) return new Packet(packet.sn, "wrong",
                        new JSONObject().put("code", 0).put("data", new JSONObject())).toDialect();
                AIGCStateCode state = AIGCStateCode.valueOf(channel);
                if (AIGCAction.GetChannelInfo.name.equals(packet.name) && state == AIGCStateCode.Ok) {
                    if (packet.data.has("imageTaskSn")) {
                        imageQueries.incrementAndGet();
                        check(packet.data.getLong("imageTaskSn") == TASK_SN, "handle query sends bound task SN");
                        if (queryMode.get().equals("timeout")) return null;
                        if (queryMode.get().equals("missing")) return reply(packet, AIGCStateCode.NotFound, new JSONObject());
                        if (queryMode.get().equals("malformed-envelope")) return new Packet(packet.sn, packet.name, new JSONObject()).toDialect();
                        if (taskInfo.get() != null) return reply(packet, state, taskInfo.get());
                    }
                    if (imageDone.get()) return reply(packet, state, completedChannel());
                    JSONObject pending = new JSONObject().put("code", "image-channel")
                            .put("imageTask", new JSONObject().put("sn", TASK_SN)
                                    .put("unit", "GeneratingImage").put("status", "running")
                                    .put("stateCode", AIGCStateCode.Processing.code));
                    return reply(packet, state, pending);
                }
                JSONObject data = new JSONObject().put("code", "image-channel").put("creationTime", 1).put("participant", "user")
                        .put("processing", true).put("lastMetaSn", TASK_SN).put("authToken", new JSONObject())
                        .put("imageTask", new JSONObject().put("sn", TASK_SN).put("unit", "GeneratingImage")
                                .put("status", "queued").put("stateCode", AIGCStateCode.Processing.code));
                return reply(packet, state, data);
            }
        };
        Manager manager = Manager.getInstance();
        Server server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1"); connector.setPort(0); server.addConnector(connector);
        ContextHandlerCollection handlers = new ContextHandlerCollection();
        handlers.setHandlers(new Handler[]{new TextToImage(), new Chat(), new Channel()});
        server.setHandler(handlers);
        try {
            manager.start(performer);
            server.start();
            String root = "http://127.0.0.1:" + connector.getLocalPort();
            String dedicated = root + "/aigc/text2image/" + TOKEN;
            String chat = root + "/aigc/chat/" + TOKEN;
            JSONObject body = new JSONObject().put("channel", "Ok").put("content", "prompt");
            JSONObject accepted = request(dedicated, body.toString(), 200);
            long sn = accepted.getLong("sn");
            check(sn > 0 && accepted.getInt("state") == AIGCStateCode.Processing.code
                    && accepted.getLong("timestamp") > 0 && !accepted.has("result")
                    && !accepted.has("imageTask") && !accepted.has("authToken"), "execution returns queryable handle");
            check(last.get().data.getString("unit").equals("GeneratingImage")
                    && last.get().data.getJSONObject("option").length() == 0, "default unit and omitted options reach service");

            JSONObject pendingQuery = request(dedicated + "?sn=" + sn, null, 200);
            check(pendingQuery.getLong("sn") == sn
                    && pendingQuery.getInt("state") == AIGCStateCode.Processing.code
                    && !pendingQuery.has("result"), "query while processing stays pending");
            int queriesBefore = imageQueries.get();
            for (String token : new String[]{OTHER_TOKEN, FOREIGN_TOKEN}) {
                error(root + "/aigc/text2image/" + token + "?sn=" + sn, null, 403, AIGCStateCode.InconsistentToken);
            }
            check(imageQueries.get() == queriesBefore, "unauthorized queries cannot refresh owner's future");
            queryMode.set("timeout");
            error(dedicated + "?sn=" + sn, null, 504, AIGCStateCode.Timeout);
            queryMode.set("missing");
            error(dedicated + "?sn=" + sn, null, 404, AIGCStateCode.NotFound);
            queryMode.set("malformed-envelope");
            error(dedicated + "?sn=" + sn, null, 502, AIGCStateCode.DataStructureError);
            queryMode.set("normal");
            check(request(dedicated + "?sn=" + sn, null, 200).getInt("state") == 7,
                    "transport query failures allow a later retry");
            body.put("unit", "GeneratingImage").put("option", new JSONObject().put("width", 1024)
                    .put("height", 768).put("numInferenceSteps", 8).put("seed", 4294967295L));
            request(chat, body.toString(), 200);
            check(last.get().name.equals(AIGCAction.TextToImage.name)
                    && last.get().data.getJSONObject("option").getLong("seed") == 4294967295L,
                    "chat preserves image options before GeneratingOption conversion");
            JSONObject alias = new JSONObject(body.toString());
            alias.remove("channel"); alias.put("code", "Ok");
            request(chat, alias.toString(), 200);
            check(last.get().data.getString("channel").equals("Ok"), "chat code alias preserved");
            error(root + "/aigc/text2image/", body.toString(), 401, AIGCStateCode.NoToken);
            for (String invalid : new String[]{"", "{", "{}", "{\"channel\":\"Ok\",\"content\":\"p\",\"option\":null}",
                    "{\"channel\":\"Ok\",\"content\":\"p\",\"unit\":\"Baize\"}",
                    "{\"channel\":\"Ok\",\"content\":\"p\",\"option\":{\"seed\":4294967296}}",
                    "{\"channel\":\"Ok\",\"content\":\"p\",\"option\":{\"width\":1024.0}}"}) {
                error(dedicated, invalid, 400, AIGCStateCode.InvalidParameter);
            }
            body.put("option", new JSONObject().put("seed", "42"));
            error(chat, body.toString(), 400, AIGCStateCode.InvalidParameter);
            body.remove("option");
            AIGCStateCode[] codes = {AIGCStateCode.InvalidParameter, AIGCStateCode.NoToken, AIGCStateCode.InconsistentToken,
                    AIGCStateCode.NotFound, AIGCStateCode.Busy, AIGCStateCode.Processing, AIGCStateCode.UnitNoReady,
                    AIGCStateCode.Timeout, AIGCStateCode.DataStructureError};
            int[] statuses = {400, 401, 403, 404, 429, 429, 503, 504, 502};
            for (int i = 0; i < codes.length; ++i) {
                body.put("channel", codes[i].name());
                error(dedicated, body.toString(), statuses[i], codes[i]);
                error(chat, body.toString(), statuses[i], codes[i]);
            }
            for (String endpoint : new String[]{dedicated, chat}) {
                error(endpoint, body.put("channel", "NoResponse").toString(), 504, AIGCStateCode.Timeout);
                error(endpoint, body.put("channel", "InvalidReply").toString(), 502, AIGCStateCode.DataStructureError);
                error(endpoint, body.put("channel", "NoOwner").toString(), 404, AIGCStateCode.NotFound);
                error(endpoint, body.put("channel", "Unavailable").toString(), 503, AIGCStateCode.UnitNoReady);
                for (String invalid : new String[]{"MissingCode", "WrongReplySn", "WrongReplyName"}) {
                    error(endpoint, body.put("channel", invalid).toString(), 502, AIGCStateCode.DataStructureError);
                }
            }
            imageDone.set(true);
            String query = root + "/aigc/channel/" + TOKEN;
            JSONObject completed = request(query + "?cc=Ok", null, 200);
            JSONObject record = completed.getJSONObject("lastRecord");
            check(!completed.getBoolean("processing") && completed.getString("code").equals("image-channel")
                    && completed.getJSONObject("imageTask").getString("status").equals("succeeded")
                    && completed.getJSONObject("imageTask").getInt("stateCode") == 0,
                    "completed HTTP response retains terminal state and channel code");
            check(record.getLong("sn") == completed.getLong("lastMetaSn")
                    && record.getLong("sn") == completed.getJSONObject("imageTask").getLong("sn")
                    && record.getString("query").equals("prompt") && !completed.has("authToken"),
                    "completed HTTP response retains full record and task correlation");
            JSONObject result = record.getJSONObject("resultPayload");
            JSONObject image = result.getJSONArray("images").getJSONObject(0);
            check(image.getLong("seed") == 4294967295L && image.getInt("width") == 1024
                    && image.getInt("height") == 768 && result.getJSONObject("parameters").getInt("numInferenceSteps") == 8,
                    "completed HTTP response retains actual image parameters");
            String fileURL = image.getJSONObject("fileLabel").getString("fileURL");
            check(fileURL.equals("http://files/file/?token=" + TOKEN + "&fc=image&type=png")
                    && record.getJSONArray("answerFileLabels").getJSONObject(0).getString("fileURL").equals(fileURL)
                    && record.getJSONArray("fileLabels").getJSONObject(0).getString("fileURL").equals(fileURL),
                    "completed HTTP response retains usable nested and attachment file URLs");

            JSONObject completedQuery = request(dedicated + "?sn=" + sn, null, 200);
            check(completedQuery.getLong("sn") == sn && completedQuery.getInt("state") == AIGCStateCode.Ok.code
                    && completedQuery.getLong("timestamp") > 0, "query resolves handle to terminal state");
            JSONObject queryResult = completedQuery.getJSONObject("result");
            check(queryResult.getLong("sn") == TASK_SN && queryResult.getString("content").equals("prompt")
                    && queryResult.getString("answer").equals("已生成图片。")
                    && queryResult.getString("unit").equals("GeneratingImage")
                    && queryResult.getLong("timestamp") > 0, "result exposes developer-facing task fields only");
            JSONObject queryImage = queryResult.getJSONArray("images").getJSONObject(0);
            check(queryImage.getLong("seed") == 4294967295L && queryImage.getInt("width") == 1024
                    && queryImage.getInt("height") == 768
                    && queryResult.getJSONObject("parameters").getInt("numInferenceSteps") == 8,
                    "result retains actual image parameters");
            check(!queryResult.has("processing") && !queryResult.has("lastMetaSn")
                    && !queryResult.has("imageTask") && !queryResult.has("resultPayload")
                    && !queryResult.has("authToken") && !queryResult.has("rounds"),
                    "result hides channel and backend fields");
            check(queryImage.getJSONObject("fileLabel").getString("fileURL").equals(fileURL),
                    "result file label keeps usable download URL");

            queriesBefore = imageQueries.get();
            check(request(dedicated + "?sn=" + sn, null, 200).toString().equals(completedQuery.toString()),
                    "terminal query is stable");
            check(imageQueries.get() == queriesBefore, "cached terminal query needs no service request");
            error(root + "/aigc/text2image/" + OTHER_TOKEN + "?sn=" + sn, null, 403, AIGCStateCode.InconsistentToken);
            Manager.TextToImageFuture future = manager.getTextToImageFuture(sn);
            future.toJSON().getJSONObject("result").put("answer", "mutated");
            check(future.toJSON().getJSONObject("result").getString("answer").equals("已生成图片。"),
                    "serialized result cannot mutate cached terminal result");
            JSONObject renewed = request(root + "/aigc/text2image/" + RENEWED_TOKEN + "?sn=" + sn, null, 200);
            check(renewed.getJSONObject("result").getJSONArray("images").getJSONObject(0)
                    .getJSONObject("fileLabel").getString("fileURL").contains("token=" + RENEWED_TOKEN),
                    "same owner can query cached result using renewed file access token");
            config.setProperty("external.http.host", "public.example");
            config.setProperty("external.http.port", "7010");
            JSONObject publicResult = request(dedicated + "?sn=" + sn, null, 200);
            check(publicResult.getJSONObject("result").getJSONArray("images").getJSONObject(0)
                    .getJSONObject("fileLabel").getString("fileURL").startsWith("http://public.example:7010/filestorage/file/"),
                    "configured external endpoint is used");
            config.clear();

            imageDone.set(false);
            long renewedSn = request(dedicated, new JSONObject().put("channel", "Ok").put("content", "renewed").toString(), 200).getLong("sn");
            request(root + "/aigc/text2image/" + RENEWED_TOKEN + "?sn=" + renewedSn, null, 200);
            check(RENEWED_TOKEN.equals(queryToken.get()), "renewed owner refreshes pending task using current token");
            taskInfo.set(completedChannel());
            taskInfo.get().getJSONObject("lastRecord").getJSONObject("resultPayload").getJSONArray("images")
                    .getJSONObject(0).getJSONObject("fileLabel").put("fileURL", "http://files/file/?token=worker&fc=image&type=png");
            JSONObject lateResult = request(dedicated + "?sn=" + renewedSn, null, 200);
            check(lateResult.getInt("state") == 0 && lateResult.getJSONObject("result").getJSONArray("images").getJSONObject(0)
                    .getJSONObject("fileLabel").getString("fileURL").equals(fileURL),
                    "task-specific result resolves even while channel reports a newer pending task");

            for (AIGCStateCode failure : new AIGCStateCode[]{AIGCStateCode.InvalidParameter, AIGCStateCode.Interrupted,
                    AIGCStateCode.Timeout, AIGCStateCode.UnitNoReady}) {
                long failedSn = request(dedicated, new JSONObject().put("channel", "Ok").put("content", "failure").toString(), 200).getLong("sn");
                taskInfo.set(new JSONObject().put("imageTask", new JSONObject().put("sn", TASK_SN)
                        .put("status", "failed").put("stateCode", failure.code)));
                JSONObject failed = request(dedicated + "?sn=" + failedSn, null, 200);
                check(failed.getInt("state") == failure.code && !failed.has("result"), "failed task preserves " + failure);
                check(request(dedicated + "?sn=" + failedSn, null, 200).getInt("state") == failure.code,
                        "failure remains terminal");
            }
            for (String malformed : new String[]{"wrong-task", "missing-record", "missing-images", "bad-image"}) {
                long invalidSn = request(dedicated, new JSONObject().put("channel", "Ok").put("content", "invalid").toString(), 200).getLong("sn");
                JSONObject invalid = completedChannel();
                if (malformed.equals("wrong-task")) invalid.getJSONObject("imageTask").put("sn", TASK_SN + 1);
                if (malformed.equals("missing-record")) invalid.remove("lastRecord");
                if (malformed.equals("missing-images")) invalid.getJSONObject("lastRecord").getJSONObject("resultPayload").remove("images");
                if (malformed.equals("bad-image")) invalid.getJSONObject("lastRecord").getJSONObject("resultPayload")
                        .getJSONArray("images").getJSONObject(0).remove("fileLabel");
                taskInfo.set(invalid);
                JSONObject failed = request(dedicated + "?sn=" + invalidSn, null, 200);
                check(failed.getInt("state") == AIGCStateCode.DataStructureError.code && !failed.has("result"),
                        "malformed task result reaches failure " + malformed);
            }
            taskInfo.set(null);

            long concurrentSn = request(dedicated, new JSONObject().put("channel", "Ok").put("content", "concurrent").toString(), 200).getLong("sn");
            imageDone.set(true);
            java.util.concurrent.ExecutorService queries = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                java.util.List<java.util.concurrent.Future<JSONObject>> results = new java.util.ArrayList<>();
                for (int i = 0; i < 4; ++i) {
                    results.add(queries.submit(() -> request(dedicated + "?sn=" + concurrentSn, null, 200)));
                }
                for (java.util.concurrent.Future<JSONObject> resultFuture : results) {
                    JSONObject concurrent = resultFuture.get();
                    check(concurrent.getInt("state") == 0 && concurrent.getJSONObject("result").getLong("sn") == TASK_SN,
                            "concurrent queries retain one correlated terminal result");
                }
            } finally {
                queries.shutdownNow();
            }

            error(query, null, 400, AIGCStateCode.InvalidParameter);
            error(query + "?cc=InconsistentToken", null, 403, AIGCStateCode.InconsistentToken);
            error(query + "?cc=NotFound", null, 404, AIGCStateCode.NotFound);
            statusError(dedicated, 403);
            statusError(dedicated + "?sn=not-a-number", 403);
            statusError(dedicated + "?sn=99999999", 404);
            JSONObject createBody = new JSONObject().put("participant", "Ok").put("unit", " GeneratingImage ");
            Thread.sleep(60);
            JSONObject created = request(query, createBody.toString(), 200);
            check(created.getString("code").equals("created") && last.get().data.getString("unit").equals("GeneratingImage"),
                    "image channel creation preserves service reply and normalizes unit");
            String[] creationStates = {"UnitNoReady", "Busy", "NoResponse"};
            int[] creationStatuses = {503, 429, 504};
            AIGCStateCode[] creationCodes = {AIGCStateCode.UnitNoReady, AIGCStateCode.Busy, AIGCStateCode.Timeout};
            for (int i = 0; i < creationStates.length; ++i) {
                Thread.sleep(60);
                error(query, createBody.put("participant", creationStates[i]).toString(), creationStatuses[i], creationCodes[i]);
            }
            Thread.sleep(60);
            error(query, createBody.put("participant", " ").toString(), 400, AIGCStateCode.InvalidParameter);
        } finally {
            server.stop();
            manager.stop();
        }
    }

    private static JSONObject completedChannel() {
        AIGCChannel channel = new AIGCChannel(new AuthToken(TOKEN, "test", "app", 42L,
                0, Long.MAX_VALUE, false), "user", "image-channel", Language.Chinese);
        FileLabel file = new FileLabel("test", "image", 100L, "image.png", 128, 1, 1, Long.MAX_VALUE);
        file.setFileType(FileType.PNG);
        file.setFileURLs("http://files/file/?token=worker&fc=image&type=png", null);
        file.resetURLsToken(TOKEN);
        JSONObject image = new JSONObject().put("width", 1024).put("height", 768).put("seed", 4294967295L)
                .put("fileLabel", file.toJSON());
        JSONObject result = new JSONObject().put("model", "TextToImage").put("images", new JSONArray().put(image))
                .put("parameters", new JSONObject().put("numInferenceSteps", 8).put("guidanceScale", 1.0)
                        .put("maxSequenceLength", 512));
        GeneratingRecord record = new GeneratingRecord(1884444000000000001L, "GeneratingImage", "prompt",
                "已生成图片。", "", result, System.currentTimeMillis(), null);
        record.addAnswerFileLabel(file);
        channel.beginImageTask(record.sn, record.unit);
        channel.startImageTask(record.sn);
        channel.finishImageTask(record.sn, AIGCStateCode.Ok, record);
        return channel.toInfo();
    }

    private static ActionDialect reply(Packet packet, AIGCStateCode state, JSONObject data) {
        return new Packet(packet.sn, packet.name, new JSONObject().put("code", state.code).put("data", data)).toDialect();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        assertions.incrementAndGet();
    }

    private static void error(String url, String body, int status, AIGCStateCode code) throws Exception {
        JSONObject error = request(url, body, status).getJSONObject("error");
        check(error.getInt("state") == status && error.getInt("code") == code.code, "HTTP preserves AIGC error " + code);
    }

    private static void statusError(String url, int status) throws Exception {
        JSONObject error = request(url, null, status).getJSONObject("error");
        check(error.getInt("state") == status, "HTTP error state matches " + status);
    }

    private static JSONObject request(String url, String body, int status) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(3000); connection.setReadTimeout(3000);
        if (body != null) {
            connection.setRequestMethod("POST"); connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream output = connection.getOutputStream()) { output.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        try {
            int actual = connection.getResponseCode();
            check(actual == status, "Expected HTTP " + status + " for " + url + ", got " + actual);
            try (InputStream input = actual >= 400 ? connection.getErrorStream() : connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }
}
