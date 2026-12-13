/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.dispatcher.aigc.handler;

import cube.aigc.ModelConfig;
import cube.common.entity.AIGCChannel;
import cube.common.state.AIGCStateCode;
import cube.dispatcher.aigc.AccessController;
import cube.dispatcher.aigc.Manager;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.json.JSONObject;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 对话频道操作。
 */
public class Channel extends ContextHandler {

    public Channel() {
        super("/aigc/channel/");
        setHandler(new Handler());
    }

    private static class Handler extends AIGCHandler {

        private final AccessController controller;

        public Handler() {
            super();
            this.controller = new AccessController();
            this.controller.setEachIPInterval(50);
        }

        @Override
        public void doPost(HttpServletRequest request, HttpServletResponse response) {
            if (!this.controller.filter(request)) {
                this.respondAIGCError(response, AIGCStateCode.Busy);
                this.complete();
                return;
            }

            String token = this.getApiToken(request);
            if (!Manager.getInstance().checkToken(token, this.getDevice(request))) {
                this.respondAIGCError(response, AIGCStateCode.NoToken);
                this.complete();
                return;
            }

            String participant;
            String unit;
            try {
                JSONObject json = this.readBodyAsJSONObject(request);
                participant = json.getString("participant").trim();
                unit = json.has("unit") ? json.getString("unit").trim() : ModelConfig.BAIZE_UNIT;
                if (participant.isEmpty() || unit.isEmpty()) {
                    throw new IllegalArgumentException("Empty participant or unit");
                }
            } catch (Exception e) {
                this.respondAIGCError(response, AIGCStateCode.InvalidParameter);
                this.complete();
                return;
            }

            if (ModelConfig.isTextToImageUnit(unit)) {
                this.respondAIGCReply(response,
                        Manager.getInstance().requestChannelResponse(token, participant, unit));
                this.complete();
                return;
            }

            // 请求频道
            AIGCChannel channel = Manager.getInstance().requestChannel(token, participant, unit);
            if (null == channel) {
                // 不允许该参与者申请或者服务故障
                this.respond(response, HttpStatus.BAD_REQUEST_400, this.makeError(HttpStatus.BAD_REQUEST_400));
                this.complete();
                return;
            }

            this.respondOk(response, channel.toJSON());
            this.complete();
        }

        @Override
        public void doGet(HttpServletRequest request, HttpServletResponse response) {
            String token = this.getApiToken(request);
            if (!Manager.getInstance().checkToken(token, this.getDevice(request))) {
                this.respondAIGCError(response, AIGCStateCode.NoToken);
                this.complete();
                return;
            }

            String channelCode = request.getParameter("cc");
            if (null == channelCode || channelCode.trim().isEmpty()) {
                this.respondAIGCError(response, AIGCStateCode.InvalidParameter);
                this.complete();
                return;
            }

            this.respondAIGCReply(response, Manager.getInstance().getChannelResponse(token, channelCode));
            this.complete();
        }
    }
}
