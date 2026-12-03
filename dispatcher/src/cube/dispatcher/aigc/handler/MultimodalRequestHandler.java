/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2025 Ambrose Xu.
 */

package cube.dispatcher.aigc.handler;

import cube.common.Packet;
import cube.common.entity.MultimodalOutput;
import cube.common.state.AIGCStateCode;
import org.eclipse.jetty.http.HttpStatus;
import org.json.JSONObject;

import javax.servlet.http.HttpServletResponse;

/**
 * 多模态 POST 端点共用的应答处理。
 */
abstract class MultimodalRequestHandler extends AIGCHandler {

    protected void respondToMultimodal(HttpServletResponse response, Packet reply, String reservedStreamId) {
        AIGCStateCode code = reply == null ? AIGCStateCode.Timeout : AIGCStateCode.parse(Packet.extractCode(reply));
        if (code != AIGCStateCode.Ok) {
            this.respondError(response, code, reservedStreamId);
            return;
        }
        this.respondOk(response, new MultimodalOutput(Packet.extractDataPayload(reply)).toCompactJSON());
    }

    /**
     * 按业务状态下发 HTTP 错误。超时时附带已预留的流 ID，供客户端查询。
     */
    protected void respondError(HttpServletResponse response, AIGCStateCode code, String reservedStreamId) {
        int status;
        switch (code) {
            case NoToken:
                status = HttpStatus.UNAUTHORIZED_401;
                break;
            case InconsistentToken:
                status = HttpStatus.FORBIDDEN_403;
                break;
            case NotFound:
                status = HttpStatus.NOT_FOUND_404;
                break;
            case Processing:
            case Busy:
            case UnitNoReady:
            case UsageUnavailable:
                status = HttpStatus.SERVICE_UNAVAILABLE_503;
                break;
            case Timeout:
                status = HttpStatus.GATEWAY_TIMEOUT_504;
                break;
            case InvalidParameter:
            case DataStructureError:
            case InvalidData:
            case FileError:
            case IllegalOperation:
                status = HttpStatus.BAD_REQUEST_400;
                break;
            default:
                status = HttpStatus.BAD_GATEWAY_502;
        }
        JSONObject error = new JSONObject().put("state", status).put("code", code.code)
                .put("message", code.name());
        if (code == AIGCStateCode.Timeout && reservedStreamId != null) {
            error.put("streamId", reservedStreamId);
        }
        this.respond(response, status, new JSONObject().put("error", error));
    }
}
