package cube.dispatcher.test;

import cell.api.Nucleus;
import cell.core.net.Endpoint;
import cell.core.talk.dialect.ActionDialect;
import cube.auth.AuthToken;
import cube.common.Packet;
import cube.common.action.AIGCAction;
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
            ActionDialect firstImage = CapabilityRoutingTest.action(AIGCAction.TextToImage,
                    new JSONObject().put("channel", "client-image-channel").put("content", "p"));
            check(f.select(firstImage) != text.director && f.performer.syncTransmit("AIGC", firstImage) != null,
                    "first image request routes its supplied channel code to an image service");
            check(f.select(CapabilityRoutingTest.action(AIGCAction.GetChannelInfo,
                    new JSONObject().put("code", "client-image-channel"))) == f.select(firstImage),
                    "channel query follows the first image request's service");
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
        Manager manager = Manager.getInstance();
        Nucleus nucleus = new Nucleus();
        ImagePerformer performer = new ImagePerformer(nucleus, manager);
        Server server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        server.addConnector(connector);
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
            Packet sent = performer.last.get();
            check(sn == sent.sn && sn == sent.data.getLong("sn") && accepted.getInt("state") == 7
                    && accepted.getLong("timestamp") > 0 && !accepted.has("result"),
                    "operation SN registered before asynchronous send");
            check(sent.data.getString("unit").equals("GeneratingImage")
                    && sent.data.getJSONObject("option").length() == 0, "default options reach service");
            int sends = performer.requests.size();
            JSONObject pending = request(dedicated + "?sn=" + sn, null, 200);
            check(pending.getInt("state") == 7 && !pending.has("result"), "GET reads pending Future");
            for (String token : new String[]{OTHER_TOKEN, FOREIGN_TOKEN}) {
                error(root + "/aigc/text2image/" + token + "?sn=" + sn, null, 403, AIGCStateCode.InconsistentToken);
            }
            request(root + "/aigc/text2image/" + RENEWED_TOKEN + "?sn=" + sn, null, 200);
            check(sends == performer.requests.size() && performer.channelQueries.get() == 0,
                    "all Future queries read local cache without service requests");

            body.put("unit", "GeneratingImage").put("option", new JSONObject().put("width", 1024)
                    .put("height", 768).put("numInferenceSteps", 8).put("seed", 4294967295L));
            JSONObject chatFuture = request(chat, body.toString(), 200);
            Packet chatRequest = performer.last.get();
            check(chatRequest.name.equals(AIGCAction.TextToImage.name)
                    && chatRequest.data.getJSONObject("option").getLong("seed") == 4294967295L
                    && chatFuture.getLong("sn") == chatRequest.sn, "Chat uses same image Future and preserves options");
            performer.complete(chatRequest, 0, new JSONObject().put("sn", chatRequest.sn).put("result", completedRecord()));
            check(request(dedicated + "?sn=" + chatRequest.sn, null, 200).getInt("state") == 0,
                    "Chat result queried through image endpoint");
            JSONObject alias = new JSONObject(body.toString());
            alias.remove("channel");
            alias.put("code", "Ok");
            request(chat, alias.toString(), 200);
            check(performer.last.get().data.getString("channel").equals("Ok"), "Chat code alias preserved");

            error(root + "/aigc/text2image/", body.toString(), 401, AIGCStateCode.NoToken);
            for (String invalid : new String[]{"", "{", "{}", "{\"channel\":\"Ok\",\"content\":\"p\",\"option\":null}",
                    "{\"channel\":\"Ok\",\"content\":\"p\",\"unit\":\"Baize\"}",
                    "{\"channel\":\"Ok\",\"content\":\"p\",\"option\":{\"seed\":4294967296}}",
                    "{\"channel\":\"Ok\",\"content\":\"p\",\"option\":{\"width\":1024.0}}"}) {
                error(dedicated, invalid, 400, AIGCStateCode.InvalidParameter);
            }
            error(chat, new JSONObject(body.toString()).put("option", new JSONObject().put("seed", "42")).toString(),
                    400, AIGCStateCode.InvalidParameter);
            error(chat, new JSONObject().put("channel", " ").put("content", "p").toString(),
                    400, AIGCStateCode.InvalidParameter);
            for (String endpoint : new String[]{dedicated, chat}) {
                error(endpoint, body.put("channel", "Unavailable").toString(), 503, AIGCStateCode.UnitNoReady);
                for (AIGCStateCode code : new AIGCStateCode[]{AIGCStateCode.InvalidParameter, AIGCStateCode.NoToken,
                        AIGCStateCode.InconsistentToken, AIGCStateCode.NotFound, AIGCStateCode.Busy,
                        AIGCStateCode.UnitNoReady, AIGCStateCode.Timeout, AIGCStateCode.Interrupted,
                        AIGCStateCode.DataStructureError, AIGCStateCode.FileError, AIGCStateCode.UsageUnavailable}) {
                    JSONObject failed = request(endpoint, body.put("channel", code.name()).toString(), 200);
                    check(failed.getInt("state") == code.code && !failed.has("result"),
                            "immediate service error retained in POST Future " + code);
                    check(request(dedicated + "?sn=" + failed.getLong("sn"), null, 200).getInt("state") == code.code,
                            "service failure remains queryable");
                }
                check(request(endpoint, body.put("channel", "NoSend").toString(), 200).getInt("state")
                        == AIGCStateCode.Failure.code, "failed transmission terminates Future");
                check(request(endpoint, body.put("channel", "Success").toString(), 200).getInt("state") == 0,
                        "response arriving during send completes pre-registered Future");
            }

            JSONObject completeData = new JSONObject().put("sn", sn).put("result", completedRecord());
            performer.complete(sent, 0, completeData);
            JSONObject completed = request(dedicated + "?sn=" + sn, null, 200);
            JSONObject result = completed.getJSONObject("result");
            check(completed.getInt("state") == 0 && result.getLong("sn") == TASK_SN && sn != TASK_SN
                    && result.getString("content").equals("prompt") && result.getString("answer").equals("已生成图片。")
                    && result.getString("unit").equals("GeneratingImage") && result.getLong("timestamp") > 0,
                    "Future exposes full developer-facing image result with independent record SN");
            JSONObject image = result.getJSONArray("images").getJSONObject(0);
            check(image.getLong("seed") == 4294967295L && image.getInt("width") == 1024
                    && image.getInt("height") == 768 && result.getJSONObject("parameters").getInt("numInferenceSteps") == 8
                    && result.getJSONObject("parameters").getInt("maxSequenceLength") == 512,
                    "nested images and all generation parameters retained");
            String fileURL = "http://files/file/?token=" + TOKEN + "&fc=image&type=png";
            check(image.getJSONObject("fileLabel").getString("fileURL").equals(fileURL)
                    && !image.getJSONObject("fileLabel").has("directURL"), "download uses caller token");
            check(!result.has("resultPayload") && !result.has("authToken") && !completed.has("imageTask"),
                    "public response contains result and Future fields");
            performer.complete(sent, AIGCStateCode.Timeout.code, new JSONObject().put("sn", sn));
            check(request(dedicated + "?sn=" + sn, null, 200).toString().equals(completed.toString()),
                    "duplicate and late responses cannot overwrite terminal result");
            Manager.TextToImageFuture future = manager.getTextToImageFuture(sn);
            future.toJSON().getJSONObject("result").put("answer", "mutated");
            check(future.toJSON().getJSONObject("result").getString("answer").equals("已生成图片。"),
                    "serialized result is detached from Future");
            JSONObject renewed = request(root + "/aigc/text2image/" + RENEWED_TOKEN + "?sn=" + sn, null, 200);
            check(renewed.getJSONObject("result").getJSONArray("images").getJSONObject(0)
                    .getJSONObject("fileLabel").getString("fileURL").contains("token=" + RENEWED_TOKEN),
                    "same owner uses renewed access token for downloads");
            performer.config.setProperty("external.http.host", "public.example");
            performer.config.setProperty("external.http.port", "7010");
            check(request(dedicated + "?sn=" + sn, null, 200).getJSONObject("result").getJSONArray("images")
                    .getJSONObject(0).getJSONObject("fileLabel").getString("fileURL")
                    .startsWith("http://public.example:7010/filestorage/file/"), "external endpoint applied at query");
            performer.config.clear();

            for (String malformed : new String[]{"wrong-operation", "string-operation", "missing-operation", "missing-record",
                    "missing-images", "bad-image", "bad-envelope", "bad-error-operation"}) {
                JSONObject submitted = request(dedicated, body.put("channel", "Ok").toString(), 200);
                Packet packet = performer.last.get();
                JSONObject data = new JSONObject().put("sn", packet.sn).put("result", completedRecord());
                if (malformed.equals("wrong-operation") || malformed.equals("bad-error-operation")) data.put("sn", packet.sn + 1);
                if (malformed.equals("string-operation")) data.put("sn", packet.sn.toString());
                if (malformed.equals("missing-operation")) data.remove("sn");
                if (malformed.equals("missing-record")) data.remove("result");
                if (malformed.equals("missing-images")) data.getJSONObject("result").getJSONObject("resultPayload").remove("images");
                if (malformed.equals("bad-image")) data.getJSONObject("result").getJSONObject("resultPayload")
                        .getJSONArray("images").getJSONObject(0).remove("fileLabel");
                if (malformed.equals("bad-envelope")) {
                    manager.onReceived("AIGC", new Packet(packet.sn, packet.name, new JSONObject()).toDialect());
                } else {
                    performer.complete(packet, malformed.equals("bad-error-operation") ? AIGCStateCode.Busy.code : 0, data);
                }
                check(request(dedicated + "?sn=" + submitted.getLong("sn"), null, 200).getInt("state")
                        == AIGCStateCode.DataStructureError.code, "malformed response terminates Future " + malformed);
                performer.complete(packet, 0, new JSONObject().put("sn", packet.sn).put("result", completedRecord()));
                check(manager.getTextToImageFuture(packet.sn).toJSON().getInt("state") == AIGCStateCode.DataStructureError.code,
                        "late success cannot overwrite failed Future");
            }
            request(dedicated, body.put("channel", "Ok").toString(), 200);
            Packet unmatched = performer.last.get();
            manager.onReceived("AIGC", new Packet(unmatched.sn + 1, unmatched.name,
                    new JSONObject().put("code", 0).put("data", completeData)).toDialect());
            manager.onReceived("AIGC", new Packet(unmatched.sn, "wrong",
                    new JSONObject().put("code", 0).put("data", completeData)).toDialect());
            check(manager.getTextToImageFuture(unmatched.sn).toJSON().getInt("state") == 7,
                    "unrelated packet SN and action ignored");
            performer.complete(unmatched, 987, new JSONObject().put("sn", unmatched.sn));
            check(request(dedicated + "?sn=" + unmatched.sn, null, 200).getInt("state") == 987,
                    "unknown service error codes preserved");

            java.util.concurrent.ExecutorService queries = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                java.util.List<java.util.concurrent.Future<JSONObject>> results = new java.util.ArrayList<>();
                for (int i = 0; i < 4; ++i) results.add(queries.submit(() -> request(dedicated + "?sn=" + sn, null, 200)));
                for (java.util.concurrent.Future<JSONObject> item : results) {
                    check(item.get().getJSONObject("result").getLong("sn") == TASK_SN, "concurrent queries retain same result");
                }
            } finally {
                queries.shutdownNow();
            }
            check(performer.channelQueries.get() == 0, "Future queries never poll channel");
            statusError(dedicated, 403);
            statusError(dedicated + "?sn=invalid", 403);
            statusError(dedicated + "?sn=99999999", 404);
            String channelURL = root + "/aigc/channel/" + TOKEN;
            error(channelURL, null, 400, AIGCStateCode.InvalidParameter);
            JSONObject create = new JSONObject().put("participant", "Ok").put("unit", " GeneratingImage ");
            JSONObject created = request(channelURL, create.toString(), 200);
            check(created.getString("code").equals("created") && performer.last.get().data.getString("unit").equals("GeneratingImage"),
                    "channel creation keeps unit and service reply");
        } finally {
            server.stop();
            manager.stop();
            nucleus.destroy();
        }
    }

    static JSONObject completedRecord() {
        FileLabel file = new FileLabel("test", "image", 100L, "image.png", 128, 1, 1, Long.MAX_VALUE);
        file.setFileType(FileType.PNG);
        file.setFileURLs("http://files/file/?token=worker&fc=image&type=png", null);
        JSONObject image = new JSONObject().put("width", 1024).put("height", 768).put("seed", 4294967295L)
                .put("fileLabel", file.toJSON());
        JSONObject result = new JSONObject().put("model", "TextToImage").put("images", new JSONArray().put(image))
                .put("parameters", new JSONObject().put("numInferenceSteps", 8).put("guidanceScale", 1.0)
                        .put("maxSequenceLength", 512));
        GeneratingRecord record = new GeneratingRecord(TASK_SN, "GeneratingImage", "prompt", "已生成图片。", "",
                result, System.currentTimeMillis(), null);
        record.addAnswerFileLabel(file);
        return record.toJSON();
    }

    private static final class ImagePerformer extends Performer {
        final HttpServer http = new HttpServer();
        final java.util.Properties config = new java.util.Properties();
        final AtomicReference<Packet> last = new AtomicReference<>();
        final java.util.List<Packet> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        final AtomicInteger channelQueries = new AtomicInteger();
        final Manager manager;
        ImagePerformer(Nucleus nucleus, Manager manager) { super(nucleus); this.manager = manager; }
        @Override public HttpServer getHttpServer() { return http; }
        @Override public java.util.Properties getProperties() { return config; }
        @Override public Endpoint getExternalHttpEndpoint() {
            return new Endpoint(config.getProperty("external.http.host"), Integer.parseInt(config.getProperty("external.http.port", "7010")));
        }
        @Override public Endpoint getExternalHttpsEndpoint() { return new Endpoint("localhost", 7017); }
        @Override public ActionDialect syncTransmit(String cellet, ActionDialect request) {
            Packet packet = new Packet(request);
            if (AIGCAction.CheckToken.name.equals(packet.name)) {
                String token = packet.data.optString("token", TOKEN);
                long id = OTHER_TOKEN.equals(token) ? 43L : 42L;
                String domain = FOREIGN_TOKEN.equals(token) ? "foreign" : "test";
                JSONObject data = new JSONObject().put("token", new AuthToken(token, domain, "app", id,
                        0, Long.MAX_VALUE, false).toJSON()).put("contact", new Contact(id, domain, "Tester").toJSON());
                return reply(packet, AIGCStateCode.Ok, data);
            }
            if (AIGCAction.GetChannelInfo.name.equals(packet.name)) channelQueries.incrementAndGet();
            if (AIGCAction.RequestChannel.name.equals(packet.name)) {
                last.set(packet);
                return reply(packet, AIGCStateCode.Ok, new JSONObject().put("code", "created")
                        .put("creationTime", 1).put("participant", "user").put("language", "cn"));
            }
            throw new AssertionError("unexpected synchronous image request " + packet.name);
        }
        @Override public boolean tryTransmit(String cellet, ActionDialect request) {
            Packet packet = new Packet(request);
            requests.add(packet);
            last.set(packet);
            String channel = packet.data.getString("channel");
            if (channel.equals("Unavailable")) throw new CapabilityUnavailableException("Unit not ready");
            if (channel.equals("NoSend")) return false;
            if (channel.equals("Success")) complete(packet, 0, new JSONObject().put("sn", packet.sn).put("result", completedRecord()));
            else if (!channel.equals("Ok")) complete(packet, AIGCStateCode.valueOf(channel).code, new JSONObject().put("sn", packet.sn));
            return true;
        }
        void complete(Packet packet, int state, JSONObject data) {
            manager.onReceived("AIGC", new Packet(packet.sn, packet.name, new JSONObject().put("code", state).put("data", data)).toDialect());
        }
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
