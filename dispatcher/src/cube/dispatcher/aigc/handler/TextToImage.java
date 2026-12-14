/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.dispatcher.aigc.handler;

import cube.common.Packet;
import cube.common.entity.TextToImageInput;
import cube.common.state.AIGCStateCode;
import cube.dispatcher.aigc.Manager;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.json.JSONObject;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 文本生成图片的执行与查询接口。
 *
 * <p>执行接口提交任务并立即返回可查询句柄，查询接口按句柄序号读取任务状态与结果；
 * 两者共用同一路径，由 HTTP 方法区分。任务仍在服务单元队列中异步生成。</p>
 */
public class TextToImage extends ContextHandler {

    public TextToImage() {
        super("/aigc/text2image/");
        setHandler(new Handler());
    }

    private static class Handler extends AIGCHandler {

        @Override
        public void doGet(HttpServletRequest request, HttpServletResponse response) {
            Manager.ContactToken caller = Manager.getInstance().getContactToken(
                    this.getApiToken(request), this.getDevice(request));
            if (caller == null) {
                this.respondAIGCError(response, AIGCStateCode.NoToken);
                this.complete();
                return;
            }

            String snString = request.getParameter("sn");
            long sn;
            try {
                sn = Long.parseLong(snString);
            } catch (RuntimeException invalid) {
                this.respond(response, HttpStatus.FORBIDDEN_403, this.makeError(HttpStatus.FORBIDDEN_403));
                this.complete();
                return;
            }

            Manager.TextToImageFuture future = Manager.getInstance().getTextToImageFuture(sn);
            if (null == future) {
                this.respond(response, HttpStatus.NOT_FOUND_404, this.makeError(HttpStatus.NOT_FOUND_404));
                this.complete();
                return;
            }
            if (!future.belongsTo(caller.authToken)) {
                this.respondAIGCError(response, AIGCStateCode.InconsistentToken);
                this.complete();
                return;
            }

            AIGCStateCode state = Manager.getInstance().refreshTextToImageFuture(future, caller.authToken.getCode());
            if (state == AIGCStateCode.Ok) {
                this.respondOk(response, future.toJSON(caller.authToken.getCode()));
            } else {
                this.respondAIGCError(response, state);
            }
            this.complete();
        }

        @Override
        public void doPost(HttpServletRequest request, HttpServletResponse response) {
            Manager.ContactToken caller = Manager.getInstance().getContactToken(
                    this.getApiToken(request), this.getDevice(request));
            if (caller == null) {
                this.respondAIGCError(response, AIGCStateCode.NoToken);
                this.complete();
                return;
            }

            String channel;
            TextToImageInput input;
            try {
                JSONObject body = this.readBodyAsJSONObject(request);
                channel = body.getString("channel");
                if (channel.trim().isEmpty()) {
                    throw new IllegalArgumentException("Empty channel");
                }
                input = new TextToImageInput(body);
            } catch (java.io.IOException | RuntimeException invalid) {
                this.respondAIGCError(response, AIGCStateCode.InvalidParameter);
                this.complete();
                return;
            }

            Packet reply = Manager.getInstance().submitTextToImage(caller.authToken.getCode(), channel, input);
            if (null == reply) {
                this.respondAIGCError(response, AIGCStateCode.Timeout);
                this.complete();
                return;
            }
            int code = Packet.extractCode(reply);
            if (code != AIGCStateCode.Ok.code) {
                this.respondAIGCError(response, AIGCStateCode.parse(code));
                this.complete();
                return;
            }

            Manager.TextToImageFuture future;
            try {
                future = Manager.getInstance().trackTextToImage(caller.authToken, channel, input, reply);
            } catch (RuntimeException invalid) {
                future = null;
            }
            if (null == future) {
                this.respondAIGCError(response, AIGCStateCode.DataStructureError);
                this.complete();
                return;
            }

            this.respondOk(response, future.toJSON());
            this.complete();
        }
    }
}
