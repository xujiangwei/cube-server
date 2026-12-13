package cube.service.aigc.task;

import cell.core.cellet.Cellet;
import cell.core.talk.Primitive;
import cell.core.talk.TalkContext;
import cell.core.talk.dialect.ActionDialect;
import cube.aigc.usage.UsageContext;
import cube.benchmark.ResponseTime;
import cube.auth.AuthToken;
import cube.common.Packet;
import cube.common.entity.AIGCChannel;
import cube.common.entity.TextToImageInput;
import cube.common.state.AIGCStateCode;
import cube.service.ServiceTask;
import cube.service.aigc.AIGCCellet;
import cube.service.aigc.AIGCService;
import org.json.JSONObject;

/** 文生图异步受理入口。完成结果通过频道查询。 */
public class TextToImageTask extends ServiceTask {

    public TextToImageTask(Cellet cellet, TalkContext talkContext, Primitive primitive, ResponseTime responseTime) {
        super(cellet, talkContext, primitive, responseTime);
    }

    @Override
    public void run() {
        ActionDialect dialect = new ActionDialect(this.primitive);
        Packet packet = new Packet(dialect);
        String token = getTokenCode(dialect);
        if (token == null) {
            reply(dialect, packet, AIGCStateCode.NoToken, new JSONObject());
            return;
        }
        if (!packet.data.has("channel") || !packet.data.has("content")) {
            reply(dialect, packet, AIGCStateCode.InvalidParameter, new JSONObject());
            return;
        }
        AIGCService service = ((AIGCCellet) this.cellet).getService();
        AuthToken authToken = service.getToken(token);
        if (authToken == null || authToken.getExpiry() <= System.currentTimeMillis()) {
            reply(dialect, packet, AIGCStateCode.NoToken, new JSONObject());
            return;
        }
        String channelCode;
        TextToImageInput input;
        try {
            channelCode = packet.data.getString("channel");
            input = new TextToImageInput(packet.data);
            if (channelCode.trim().isEmpty()) {
                throw new IllegalArgumentException("Empty channel");
            }
        } catch (RuntimeException invalid) {
            reply(dialect, packet, AIGCStateCode.InvalidParameter, new JSONObject());
            return;
        }
        AIGCChannel channel = service.getChannel(channelCode);
        if (channel == null) {
            reply(dialect, packet, AIGCStateCode.NotFound, new JSONObject());
            return;
        }
        if (!channel.belongsTo(authToken)) {
            reply(dialect, packet, AIGCStateCode.InconsistentToken, new JSONObject());
            return;
        }
        AIGCStateCode state;
        JSONObject accepted = new JSONObject();
        try {
            UsageContext usage = UsageContext.visitor(authToken, "AIGC", Long.toString(packet.sn));
            synchronized (channel) {
                state = service.submitTextToImage(usage, channel, input, null);
                accepted = state == AIGCStateCode.Ok ? channel.toInfo() : new JSONObject();
            }
            if (state == AIGCStateCode.Ok) {
                accepted.remove("authToken");
                accepted.remove("lastRecord");
            }
        } catch (IllegalArgumentException invalid) {
            state = AIGCStateCode.InvalidParameter;
        } catch (RuntimeException unavailable) {
            state = AIGCStateCode.UnitNoReady;
        }
        reply(dialect, packet, state, state == AIGCStateCode.Ok ? accepted : new JSONObject());
    }

    private void reply(ActionDialect dialect, Packet packet, AIGCStateCode state, JSONObject data) {
        this.cellet.speak(this.talkContext, this.makeResponse(dialect, packet, state.code, data));
        markResponseTime();
    }
}
