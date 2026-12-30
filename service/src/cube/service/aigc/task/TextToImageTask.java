package cube.service.aigc.task;

import cell.core.cellet.Cellet;
import cell.core.talk.Primitive;
import cell.core.talk.TalkContext;
import cell.core.talk.dialect.ActionDialect;
import cube.aigc.usage.UsageContext;
import cube.auth.AuthToken;
import cube.benchmark.ResponseTime;
import cube.common.Language;
import cube.common.Packet;
import cube.common.entity.AIGCChannel;
import cube.common.entity.GeneratingRecord;
import cube.common.entity.TextToImageInput;
import cube.common.state.AIGCStateCode;
import cube.service.ServiceTask;
import cube.service.aigc.AIGCCellet;
import cube.service.aigc.AIGCService;
import cube.service.aigc.channel.ChannelManager.ChannelAccessException;
import cube.service.aigc.listener.TextToImageListener;
import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;

/** 通过监听器回传文生图结果，顶层序号关联 dispatcher 请求。 */
public class TextToImageTask extends ServiceTask {

    private final AtomicBoolean responded = new AtomicBoolean();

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
            Object sn = packet.data.get("sn");
            if (!(sn instanceof Integer || sn instanceof Long)
                    || ((Number) sn).longValue() <= 0 || ((Number) sn).longValue() != packet.sn) {
                throw new IllegalArgumentException("Invalid operation SN");
            }
            channelCode = packet.data.getString("channel");
            input = new TextToImageInput(packet.data);
            if (channelCode.trim().isEmpty()) {
                throw new IllegalArgumentException("Empty channel");
            }
        } catch (RuntimeException invalid) {
            reply(dialect, packet, AIGCStateCode.InvalidParameter, new JSONObject());
            return;
        }
        AIGCChannel channel;
        try {
            channel = service.getOrCreateChannel(authToken, channelCode, Language.Chinese);
        } catch (ChannelAccessException denied) {
            reply(dialect, packet, denied.state, new JSONObject());
            return;
        }
        AIGCStateCode state;
        try {
            UsageContext usage = UsageContext.visitor(authToken, "AIGC", Long.toString(packet.sn));
            state = service.submitTextToImage(usage, channel, input, new TextToImageListener() {
                @Override
                public void onProcessing(AIGCChannel channel) {
                }

                @Override
                public void onCompleted(GeneratingRecord result) {
                    reply(dialect, packet, AIGCStateCode.Ok, new JSONObject().put("result", result.toJSON()));
                }

                @Override
                public void onFailed(AIGCChannel channel, AIGCStateCode stateCode) {
                    reply(dialect, packet, stateCode, new JSONObject());
                }
            });
        } catch (IllegalArgumentException invalid) {
            state = AIGCStateCode.InvalidParameter;
        } catch (RuntimeException unavailable) {
            state = AIGCStateCode.UnitNoReady;
        }
        if (state != AIGCStateCode.Ok) {
            reply(dialect, packet, state, new JSONObject());
        }
    }

    private void reply(ActionDialect dialect, Packet packet, AIGCStateCode state, JSONObject data) {
        if (!this.responded.compareAndSet(false, true)) {
            return;
        }
        data.put("sn", packet.sn);
        this.cellet.speak(this.talkContext, this.makeResponse(dialect, packet, state.code, data));
        markResponseTime();
    }
}
