/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.dispatcher.aigc.handler;

import cell.util.log.Logger;
import cube.common.Packet;
import cube.common.entity.MultimodalInput;
import cube.common.state.AIGCStateCode;
import cube.dispatcher.aigc.Manager;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.json.JSONException;
import org.json.JSONObject;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 多模态调用。
 */
public class MultimodalBase extends ContextHandler {

    public MultimodalBase() {
        super("/multimodal/base/");
        setHandler(new Handler());
    }

    private static class Handler extends MultimodalRequestHandler {

        public Handler() {
            super();
        }

        @Override
        public void doPost(HttpServletRequest request, HttpServletResponse response) {
            Request.getBaseRequest(request).setHandled(true);
            String token = this.getApiToken(request);
            if (!Manager.getInstance().checkToken(token, this.getDevice(request))) {
                this.respondError(response, AIGCStateCode.NoToken, null);
                return;
            }

            String channelCode;
            MultimodalInput multimodalInput;
            try {
                JSONObject json = this.readBodyAsJSONObject(request);
                if (json == null) {
                    throw new JSONException("Missing request body");
                }
                channelCode = json.getString("channel");
                multimodalInput = new MultimodalInput(json.getJSONObject("input"));
            } catch (Exception e) {
                Logger.e(MultimodalBase.class, "#doPost - Read body failed", e);
                this.respondError(response, AIGCStateCode.InvalidParameter, null);
                return;
            }

            try {
                Packet reply = Manager.getInstance().executeMultimodal(token, channelCode, multimodalInput);
                this.respondToMultimodal(response, reply, null);
            } catch (JSONException invalidReply) {
                Logger.w(MultimodalBase.class, "#doPost - Invalid upstream response");
                this.respondError(response, AIGCStateCode.UnitError, null);
            }
        }
    }
}
