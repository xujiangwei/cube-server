package cube.dispatcher.aigc.handler;

import cube.common.entity.TextToImageInput;
import cube.common.state.AIGCStateCode;
import cube.dispatcher.aigc.Manager;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.json.JSONObject;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** 异步文生图接口。 */
public class TextToImage extends ContextHandler {

    public TextToImage() {
        super("/aigc/text2image/");
        setHandler(new Handler());
    }

    private static class Handler extends AIGCHandler {
        @Override
        public void doPost(HttpServletRequest request, HttpServletResponse response) {
            String token = getApiToken(request);
            if (!Manager.getInstance().checkToken(token, getDevice(request))) {
                respondAIGCError(response, AIGCStateCode.NoToken);
                complete();
                return;
            }
            String channel;
            TextToImageInput input;
            try {
                JSONObject body = readBodyAsJSONObject(request);
                channel = body.getString("channel");
                if (channel.trim().isEmpty()) {
                    throw new IllegalArgumentException("Empty channel");
                }
                input = new TextToImageInput(body);
            } catch (java.io.IOException | RuntimeException invalid) {
                respondAIGCError(response, AIGCStateCode.InvalidParameter);
                complete();
                return;
            }
            respondAIGCReply(response, Manager.getInstance().submitTextToImage(token, channel, input));
            complete();
        }
    }
}
