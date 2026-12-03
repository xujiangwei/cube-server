package cube.dispatcher.test;

import cell.api.Nucleus;
import cell.core.talk.dialect.ActionDialect;
import cube.auth.AuthToken;
import cube.common.Packet;
import cube.common.action.AIGCAction;
import cube.common.entity.Contact;
import cube.common.state.AIGCStateCode;
import cube.dispatcher.Performer;
import cube.dispatcher.aigc.Manager;
import cube.dispatcher.aigc.handler.AutomaticSpeechRecognition;
import cube.dispatcher.aigc.handler.Channel;
import cube.dispatcher.aigc.handler.Chat;
import cube.dispatcher.aigc.handler.MultimodalBase;
import cube.dispatcher.aigc.handler.MultimodalStream;
import cube.dispatcher.aigc.handler.SpeechDiarization;
import cube.util.HttpServer;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.ContextHandlerCollection;
import org.json.JSONObject;
import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 能力端点 HTTP 测试。
 *
 * <p>验证能力不可用响应和多模态端点的 HTTP 状态及业务码。</p>
 */
public final class CapabilityHttpTest {
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static int assertions;

    public static void main(String[] args) throws Exception {
        Performer performer = new Performer(new Nucleus()) {
            final HttpServer http = new HttpServer();
            @Override public HttpServer getHttpServer() { return http; }
            @Override public ActionDialect syncTransmit(String cellet, ActionDialect request) {
                if (!AIGCAction.CheckToken.name.equals(request.getName())) return super.syncTransmit(cellet, request);
                long now = System.currentTimeMillis();
                JSONObject data = new JSONObject().put("token", new AuthToken(TOKEN, "test", "app", 42L,
                        now, now + 3600000, false).toJSON()).put("contact", new Contact(42L, "test", "Tester").toJSON());
                return new Packet(request.getParamAsLong("sn"), request.getName(),
                        new JSONObject().put("code", 0).put("data", data)).toDialect();
            }
            @Override public ActionDialect syncTransmit(String cellet, ActionDialect request, long timeout) {
                if (!AIGCAction.Multimodal.name.equals(request.getName())) {
                    return super.syncTransmit(cellet, request, timeout);
                }
                Packet packet = new Packet(request);
                String channel = packet.data.getString("channel");
                String unit = packet.data.getJSONObject("input").getString("unit");
                if ("OmniMultimodal".equals(unit) && (timeout != 180000
                        || packet.data.has("streamDeadline") || packet.data.has("reservedStreamId"))) {
                    throw new AssertionError("Expected the base endpoint's ordinary multimodal request");
                }
                if ("NoResponse".equals(channel)) {
                    return null;
                }
                if ("InvalidReply".equals(channel)) {
                    return new Packet(packet.sn, packet.name, new JSONObject()
                            .put("code", AIGCStateCode.Ok.code)).toDialect();
                }
                AIGCStateCode state = AIGCStateCode.valueOf(channel);
                if (state == AIGCStateCode.Timeout && "OmniVL".equals(unit)) {
                    if (timeout > 20000 || packet.data.getLong("streamDeadline") <= System.currentTimeMillis()) {
                        throw new AssertionError("Expected an end-to-end stream deadline");
                    }
                    UUID.fromString(packet.data.getString("reservedStreamId"));
                    return null;
                }
                JSONObject data = new JSONObject();
                if (state == AIGCStateCode.Ok) {
                    data.put("sn", 123L).put("unit", unit).put("answer", "Multimodal result");
                }
                return new Packet(packet.sn, packet.name, new JSONObject().put("code", state.code)
                        .put("data", data)).toDialect();
            }
        };
        Manager manager = Manager.getInstance();
        Server server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1"); connector.setPort(0); server.addConnector(connector);
        ContextHandlerCollection handlers = new ContextHandlerCollection();
        handlers.setHandlers(new Handler[]{new AutomaticSpeechRecognition(), new SpeechDiarization(), new Channel(),
                new Chat(), new MultimodalBase(), new MultimodalStream()});
        server.setHandler(handlers);
        try {
            manager.start(performer);
            server.start();
            String root = "http://127.0.0.1:" + connector.getLocalPort();
            expectUnavailable(root + "/aigc/speech/recognition/" + TOKEN, new JSONObject().put("fileCode", "sync").put("sync", true));
            expectUnavailable(root + "/aigc/speech/recognition/" + TOKEN, new JSONObject().put("fileCode", "async"));
            expectUnavailable(root + "/aigc/speech/diarization/" + TOKEN, new JSONObject().put("fileCode", "diarization"));
            expectUnavailable(root + "/aigc/channel/" + TOKEN, new JSONObject().put("participant", "user"));
            expectUnavailable(root + "/aigc/chat/" + TOKEN, new JSONObject().put("channel", "unknown").put("content", "hello"));
            testMultimodalBase(root + "/multimodal/base/");
            String stream = root + "/multimodal/stream/" + TOKEN;
            expectStreamError(stream, AIGCStateCode.InvalidParameter, 400);
            expectStreamError(stream, AIGCStateCode.NotFound, 404);
            expectStreamError(stream, AIGCStateCode.UnitError, 502);
            expectStreamError(stream, AIGCStateCode.UnitNoReady, 503);
            expectStreamError(stream, AIGCStateCode.Processing, 503);
            expectStreamError(stream, AIGCStateCode.Timeout, 504);
            System.out.println("CapabilityHttpTest: " + assertions + " assertions passed");
        } finally {
            server.stop(); manager.stop();
        }
    }

    private static void expectUnavailable(String url, JSONObject body) throws Exception {
        expectError(url, body.toString(), 503, AIGCStateCode.UnitNoReady);
    }

    private static void testMultimodalBase(String path) throws Exception {
        String url = path + TOKEN;
        expectMultimodalError(path, baseBody(AIGCStateCode.Ok.name()), 401, AIGCStateCode.NoToken);
        expectMultimodalError(url, "", 400, AIGCStateCode.InvalidParameter);
        expectMultimodalError(url, "{", 400, AIGCStateCode.InvalidParameter);
        expectMultimodalError(url, "{}", 400, AIGCStateCode.InvalidParameter);
        expectMultimodalError(url, "{\"channel\":\"Ok\"}", 400, AIGCStateCode.InvalidParameter);
        expectMultimodalError(url, "{\"channel\":\"Ok\",\"input\":{\"content\":1}}", 400,
                AIGCStateCode.InvalidParameter);
        expectBaseError(url, AIGCStateCode.InvalidParameter, 400);
        expectBaseError(url, AIGCStateCode.NoToken, 401);
        expectBaseError(url, AIGCStateCode.InconsistentToken, 403);
        expectBaseError(url, AIGCStateCode.NotFound, 404);
        expectBaseError(url, AIGCStateCode.UnitError, 502);
        expectBaseError(url, AIGCStateCode.UnitNoReady, 503);
        expectBaseError(url, AIGCStateCode.Processing, 503);
        expectBaseError(url, AIGCStateCode.Timeout, 504);
        expectMultimodalError(url, baseBody("InvalidReply"), 502, AIGCStateCode.UnitError);
        JSONObject timeout = expectMultimodalError(url, baseBody("NoResponse"), 504, AIGCStateCode.Timeout);
        if (timeout.has("streamId")) {
            throw new AssertionError("The base endpoint must not reserve a stream ID: " + timeout);
        }
        assertions++;

        JSONObject result = post(url, baseBody(AIGCStateCode.Ok.name()), 200);
        if (result.getLong("sn") != 123L || !"Multimodal result".equals(result.getString("answer"))
                || !"OmniMultimodal".equals(result.getString("unit"))) {
            throw new AssertionError("Unexpected multimodal result: " + result);
        }
        assertions++;
    }

    private static String baseBody(String channel) {
        JSONObject input = new JSONObject().put("unit", "OmniMultimodal").put("content", "Describe the input");
        return new JSONObject().put("channel", channel).put("input", input).toString();
    }

    private static void expectBaseError(String url, AIGCStateCode code, int status) throws Exception {
        expectMultimodalError(url, baseBody(code.name()), status, code);
    }

    private static void expectStreamError(String url, AIGCStateCode code, int status) throws Exception {
        JSONObject input = new JSONObject().put("unit", "OmniVL")
                .put("files", new JSONArray().put("rtsp://camera/live"));
        String body = new JSONObject().put("channel", code.name()).put("input", input).toString();
        JSONObject error = expectMultimodalError(url, body, status, code);
        if (code == AIGCStateCode.Timeout) {
            UUID.fromString(error.getString("streamId"));
            assertions++;
        }
    }

    private static JSONObject expectMultimodalError(String url, String body, int status, AIGCStateCode code)
            throws Exception {
        JSONObject error = expectError(url, body, status, code);
        if (!code.name().equals(error.getString("message"))) {
            throw new AssertionError("Unexpected multimodal error message: " + error);
        }
        assertions++;
        return error;
    }

    private static JSONObject expectError(String url, String body, int status, AIGCStateCode code) throws Exception {
        JSONObject error = post(url, body, status).getJSONObject("error");
        if (error.getInt("code") != code.code || error.getInt("state") != status) {
            throw new AssertionError("Unexpected error response: " + error);
        }
        assertions++;
        return error;
    }

    private static JSONObject post(String url, String body, int status) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(3000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int actualStatus = connection.getResponseCode();
            if (actualStatus != status) {
                throw new AssertionError("Expected " + status + " for " + url + ": " + actualStatus);
            }
            assertions++;
            try (InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                }
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }
}
