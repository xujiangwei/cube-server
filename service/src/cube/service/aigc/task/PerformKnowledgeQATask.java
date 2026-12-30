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
import cell.util.log.Logger;
import cube.aigc.usage.UsageContext;
import cube.auth.AuthToken;
import cube.benchmark.ResponseTime;
import cube.common.Language;
import cube.common.Packet;
import cube.common.entity.AIGCChannel;
import cube.common.entity.KnowledgeQAProgress;
import cube.common.entity.KnowledgeQAResult;
import cube.common.state.AIGCStateCode;
import cube.service.ServiceTask;
import cube.service.aigc.AIGCCellet;
import cube.service.aigc.AIGCService;
import cube.service.aigc.channel.ChannelManager.ChannelAccessException;
import cube.service.aigc.knowledge.KnowledgeBase;
import cube.service.aigc.knowledge.KnowledgeFramework;
import cube.service.aigc.listener.KnowledgeQAListener;
import org.json.JSONObject;

/**
 * 执行知识库文档问答任务。
 */
public class PerformKnowledgeQATask extends ServiceTask {

    /**
     * 构造任务实例，参数由单元统一注入。
     */
    public PerformKnowledgeQATask(Cellet cellet, TalkContext talkContext, Primitive primitive, ResponseTime responseTime) {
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

        String tokenCode = this.getTokenCode(dialect);
        if (null == tokenCode) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.InvalidParameter.code, new JSONObject()));
            markResponseTime();
            return;
        }

        try {
            String channelCode = packet.data.getString("channel");
            String query = packet.data.getString("query");
            int topK = packet.data.getInt("topK");
            boolean sync = packet.data.getBoolean("sync");
            String baseName = packet.data.has("baseName")
                    ? packet.data.getString("baseName") : KnowledgeFramework.DefaultName;

            AIGCService service = ((AIGCCellet) this.cellet).getService();
            AuthToken caller = service.getToken(tokenCode);
            UsageContext accounting;
            try {
                accounting = UsageContext.visitor(caller, "Knowledge", Long.toString(packet.sn));
            } catch (IllegalArgumentException invalidToken) {
                this.cellet.speak(this.talkContext,
                        this.makeResponse(dialect, packet, AIGCStateCode.NoToken.code, new JSONObject()));
                markResponseTime();
                return;
            }

            // TODO 从 category 关键词匹配知识库

            KnowledgeBase base = service.getKnowledgeBase(tokenCode, baseName);
            if (null == base) {
                this.cellet.speak(this.talkContext,
                        this.makeResponse(dialect, packet, AIGCStateCode.IllegalOperation.code, new JSONObject()));
                markResponseTime();
                return;
            }

            // 执行知识库问答
            AIGCChannel channel = service.getOrCreateChannel(caller, channelCode, Language.Chinese);
            KnowledgeQAProgress progress = null;
            if (sync) {
                progress = base.performKnowledgeQA(accounting, channel, query, topK);
            } else {
                progress = base.asyncPerformKnowledgeQA(accounting, channel, query, topK,
                        new KnowledgeQAListener() {
                            @Override
                            public void onCompleted(AIGCChannel channel, KnowledgeQAResult result) {
                                // Nothing
                            }

                            @Override
                            public void onFailed(AIGCChannel channel, AIGCStateCode stateCode) {
                                // Nothing
                            }
                        });
            }

            if (null != progress) {
                this.cellet.speak(this.talkContext,
                        this.makeResponse(dialect, packet, AIGCStateCode.Ok.code, progress.toJSON()));
                markResponseTime();
            } else {
                this.cellet.speak(this.talkContext,
                        this.makeResponse(dialect, packet, AIGCStateCode.Failure.code, packet.data));
                markResponseTime();
            }
        } catch (ChannelAccessException denied) {
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, denied.state.code, new JSONObject()));
            markResponseTime();
        } catch (Exception e) {
            Logger.e(this.getClass(), "#run", e);
            this.cellet.speak(this.talkContext,
                    this.makeResponse(dialect, packet, AIGCStateCode.InvalidParameter.code, new JSONObject()));
            markResponseTime();
        }
    }
}
