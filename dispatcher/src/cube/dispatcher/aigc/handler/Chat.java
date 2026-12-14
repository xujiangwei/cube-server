/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.dispatcher.aigc.handler;

import cell.util.log.Logger;
import cube.aigc.Consts;
import cube.aigc.ModelConfig;
import cube.common.entity.AIGCChannel;
import cube.common.entity.GeneratingOption;
import cube.common.entity.GeneratingRecord;
import cube.common.entity.TextToImageInput;
import cube.common.state.AIGCStateCode;
import cube.dispatcher.aigc.Manager;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 对话。
 */
public class Chat extends ContextHandler {

    private final static String AI_NAME = "Baize";

    public Chat() {
        super("/aigc/chat/");
        setHandler(new Handler());
    }

    private static class Handler extends AIGCHandler {

        public Handler() {
            super();
        }

        @Override
        public void doPost(HttpServletRequest request, HttpServletResponse response) {
            String token = this.getApiToken(request);
            if (!Manager.getInstance().checkToken(token, this.getDevice(request))) {
                this.respondAIGCError(response, AIGCStateCode.NoToken);
                this.complete();
                return;
            }

            String channelCode = null;
            String content = null;
            String pattern = Consts.PATTERN_CHAT;
            String unit = ModelConfig.BAIZE_UNIT;
            GeneratingOption option = new GeneratingOption();
            int histories = 0;
            JSONArray records = null;
            boolean recordable = true;
            boolean networking = false;
            JSONArray categories = null;
            TextToImageInput imageInput = null;
            try {
                JSONObject json = this.readBodyAsJSONObject(request);
                channelCode = json.has("channel") ? json.getString("channel") : json.getString("code");
                content = json.getString("content");

                if (json.has("unit")) {
                    unit = json.getString("unit");
                }

                pattern = json.optString("pattern", Consts.PATTERN_CHAT);
                if (ModelConfig.GENERATING_IMAGE_UNIT.equalsIgnoreCase(unit.trim())
                        && Consts.PATTERN_CHAT.equalsIgnoreCase(pattern)) {
                    if (channelCode.trim().isEmpty()) {
                        throw new IllegalArgumentException("Empty channel");
                    }
                    imageInput = new TextToImageInput(json);
                } else if (json.has("option")) {
                    option = new GeneratingOption(json.getJSONObject("option"));
                }

                if (json.has("histories")) {
                    histories = json.getInt("histories");
                }

                if (json.has("records")) {
                    records = json.getJSONArray("records");
                }

                if (json.has("recordable")) {
                    recordable = json.getBoolean("recordable");
                }

                if (json.has("pattern")) {
                    pattern = json.getString("pattern");
                }

                if (json.has("categories")) {
                    categories = json.getJSONArray("categories");
                }

                if (json.has("networking")) {
                    networking = json.getBoolean("networking");
                }
            } catch (Exception e) {
                Logger.e(Chat.class, "#doPost - Read body failed", e);
                this.respondAIGCError(response, AIGCStateCode.InvalidParameter);
                this.complete();
                return;
            }

            if (imageInput != null) {
                Manager.ContactToken caller = Manager.getInstance().getContactToken(token, this.getDevice(request));
                if (caller == null) {
                    this.respondAIGCError(response, AIGCStateCode.NoToken);
                    this.complete();
                    return;
                }
                Manager.TextToImageFuture future = Manager.getInstance()
                        .submitTextToImage(caller.authToken, channelCode, imageInput);
                if (future == null) {
                    this.respondAIGCError(response, AIGCStateCode.UnitNoReady);
                } else {
                    this.respondOk(response, future.toJSON(caller.authToken.getCode()));
                }
                complete();
                return;
            }

            if (null == channelCode || null == content) {
                // 参数错误
                this.respond(response, HttpStatus.NOT_FOUND_404, this.makeError(HttpStatus.NOT_FOUND_404));
                this.complete();
                return;
            }

            // Chat
            Manager.ChatFuture future = Manager.getInstance().chat(token, channelCode, pattern, content, unit, option,
                    histories, records, recordable, networking, categories);
            if (null == future) {
                // 发生错误
                this.respond(response, HttpStatus.NOT_ACCEPTABLE_406, this.makeError(HttpStatus.NOT_ACCEPTABLE_406));
                this.complete();
            }
            else if (future.end) {
                // 已结束
                if (null != future.record) {
                    // Record 转结果
                    GeneratingRecord record = future.record;
                    JSONObject responseData = new JSONObject();
                    responseData.put("sn", record.sn);
                    responseData.put("participant", unit);
                    responseData.put("timestamp", record.timestamp);
                    responseData.put("pattern", pattern);
                    responseData.put("content", null != record.answer ? record.answer : "");
                    responseData.put("thought", null != record.thought ? record.thought : "");
                    if (null != record.context) {
                        responseData.put("context", record.context.toJSON());
                    }
                    if (null != record.answerFileLabels) {
                        responseData.put("fileLabels", record.outputAnswerFileLabelArray());
                    }
                    if (record.resultPayload != null) {
                        responseData.put("resultPayload", record.resultPayload);
                    }

                    this.respondOk(response, responseData);
                    this.complete();
                }
                else if (null != future.knowledgeResult) {
                    // Knowledge Result 转结果
                    JSONObject responseData = new JSONObject();
                    responseData.put("sn", future.knowledgeResult.record.sn);
                    responseData.put("participant", AI_NAME);
                    responseData.put("timestamp", future.knowledgeResult.record.timestamp);
                    responseData.put("pattern", pattern);
                    responseData.put("content", null != future.knowledgeResult.record.answer ? future.knowledgeResult.record.answer : "");
                    responseData.put("knowledgeSources", future.knowledgeResult.sourcesToArray());

                    this.respondOk(response, responseData);
                    this.complete();
                }
                else {
                    // 发生错误
                    this.respond(response, HttpStatus.BAD_REQUEST_400, this.makeError(HttpStatus.BAD_REQUEST_400));
                    this.complete();
                }
            }
            else {
                // 正在处理
                AIGCChannel channel = future.channel;

                // Channel 转结果
                JSONObject responseData = channel.toInfo();
                if (responseData.has("authToken")) {
                    responseData.remove("authToken");
                }
                if (responseData.has("lastRecord")) {
                    responseData.remove("lastRecord");
                }

                responseData.put("message", "正在思考中，请稍作等待……");

                this.respondOk(response, responseData);
                this.complete();
            }
        }
    }
}
