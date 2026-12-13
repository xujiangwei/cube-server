/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.service.aigc.task;

import cell.core.cellet.Cellet;
import cell.core.talk.Primitive;
import cell.core.talk.TalkContext;
import cell.core.talk.dialect.ActionDialect;
import cube.benchmark.ResponseTime;
import cube.aigc.ModelConfig;
import cube.auth.AuthToken;
import cube.common.Packet;
import cube.common.entity.AIGCChannel;
import cube.common.state.AIGCStateCode;
import cube.service.ServiceTask;
import cube.service.aigc.AIGCCellet;
import cube.service.aigc.AIGCService;
import cube.service.aigc.channel.ChannelManager;
import org.json.JSONObject;

/**
 * 请求通道。
 */
public class RequestChannelTask extends ServiceTask {

    /** 构造任务实例，参数由单元统一注入。 */
    public RequestChannelTask(Cellet cellet, TalkContext talkContext, Primitive primitive, ResponseTime responseTime) {
        super(cellet, talkContext, primitive, responseTime);
    }

    /**
     * 执行任务。
     *
     * <p>解析请求载荷后转交服务层处理，并把结果回写客户端。</p>
     */
    @Override
    public void run() {
        ActionDialect dialect = new ActionDialect(this.primitive);
        Packet packet = new Packet(dialect);

        String participant;
        String token;
        String unit;
        try {
            participant = packet.data.getString("participant").trim();
            token = packet.data.getString("token");
            unit = packet.data.has("unit") ? packet.data.getString("unit").trim() : ModelConfig.BAIZE_UNIT;
            if (participant.isEmpty() || unit.isEmpty()) {
                throw new IllegalArgumentException("Empty participant or unit");
            }
        } catch (RuntimeException invalid) {
            reply(dialect, packet, AIGCStateCode.InvalidParameter, new JSONObject());
            return;
        }

        AIGCService service = ((AIGCCellet) this.cellet).getService();
        AuthToken authToken = service.getToken(token);
        if (authToken == null || authToken.getExpiry() <= System.currentTimeMillis()) {
            reply(dialect, packet, AIGCStateCode.NoToken, new JSONObject());
            return;
        }
        if (!service.isStarted()) {
            reply(dialect, packet, AIGCStateCode.UnitNoReady, new JSONObject());
            return;
        }

        AIGCStateCode state = AIGCStateCode.Ok;
        JSONObject data = new JSONObject();
        try {
            AIGCChannel channel = service.requestChannel(token, participant, unit);
            if (channel != null) {
                data = channel.toJSON();
            } else if (ModelConfig.isTextToImageUnit(unit) && service.selectUnitByName(unit) == null) {
                state = AIGCStateCode.UnitNoReady;
            } else {
                AIGCChannel previous = service.getChannelByToken(token);
                state = (previous != null && previous.isProcessing())
                        || service.getAllChannels().size() >= ChannelManager.MAX_CHANNEL
                        ? AIGCStateCode.Busy : AIGCStateCode.InvalidParameter;
            }
        } catch (RuntimeException unavailable) {
            state = AIGCStateCode.UnitNoReady;
        }
        reply(dialect, packet, state, data);
    }

    private void reply(ActionDialect dialect, Packet packet, AIGCStateCode state, JSONObject data) {
        this.cellet.speak(this.talkContext,
                this.makeResponse(dialect, packet, state.code, data));
        markResponseTime();
    }
}
