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
import cube.common.Packet;
import cube.common.entity.AIGCChannel;
import cube.auth.AuthToken;
import cube.common.state.AIGCStateCode;
import cube.service.ServiceTask;
import cube.service.aigc.AIGCCellet;
import cube.service.aigc.AIGCService;
import org.json.JSONObject;

/**
 * 获取通道信息。
 */
public class GetChannelTask extends ServiceTask {

    /** 构造任务实例，参数由单元统一注入。 */
    public GetChannelTask(Cellet cellet, TalkContext talkContext, Primitive primitive, ResponseTime responseTime) {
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

        String token = getTokenCode(dialect);

        if (null == token) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.NoToken.code, new JSONObject()));
            markResponseTime();
            return;
        }

        AIGCService service = ((AIGCCellet) this.cellet).getService();
        AuthToken authToken = service.getToken(token);
        if (authToken == null || authToken.getExpiry() <= System.currentTimeMillis()) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.NoToken.code, new JSONObject()));
            markResponseTime();
            return;
        }
        String code;
        long imageTaskSn = 0;
        try {
            code = packet.data.getString("code");
            if (code.trim().isEmpty()) {
                throw new IllegalArgumentException("Empty channel");
            }
            if (packet.data.has("imageTaskSn")) {
                Object value = packet.data.get("imageTaskSn");
                if (!(value instanceof Long || value instanceof Integer) || ((Number) value).longValue() <= 0) {
                    throw new IllegalArgumentException("Invalid image task SN");
                }
                imageTaskSn = ((Number) value).longValue();
            }
        } catch (RuntimeException invalid) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.InvalidParameter.code, new JSONObject()));
            markResponseTime();
            return;
        }
        AIGCChannel channel = service.getChannel(code);
        if (channel == null) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.NotFound.code, new JSONObject()));
            markResponseTime();
            return;
        }
        if (!channel.belongsTo(authToken)) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.InconsistentToken.code, new JSONObject()));
            markResponseTime();
            return;
        }

        JSONObject data = imageTaskSn == 0 ? channel.toInfo() : channel.toImageTaskInfo(imageTaskSn);
        if (data == null) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.NotFound.code, new JSONObject()));
            markResponseTime();
            return;
        }
        data.remove("authToken");
        this.cellet.speak(this.talkContext,
                this.makeResponse(dialect, packet, AIGCStateCode.Ok.code, data));
        markResponseTime();
    }
}
