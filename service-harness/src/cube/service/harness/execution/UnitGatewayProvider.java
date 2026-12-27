/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.service.harness.execution;

import cube.aigc.unit.UnitExecutionContext;
import cube.aigc.unit.UnitExecutionReceipt;
import cube.aigc.unit.UnitExecutionRequest;
import cube.aigc.unit.UnitGateway;
import org.json.JSONObject;

import java.util.function.Consumer;

/**
 * 将已安装的 {@link UnitGateway} 接入 Harness 持久外部执行账本的抽象桥接。
 *
 * <p>关键设计点：
 * <ul>
 *   <li>由业务适配器提供具体网关、请求转换、认证上下文与实例 incarnation，本类只做身份校验与回执转换；</li>
 *   <li>{@link #submit} 校验请求幂等键、参数摘要、operation 与调用身份一致，回调回执再核验 operation；</li>
 *   <li>网关状态 {@code succeeded} 映射为账本 {@code completed}、{@code stopping} 映射为 {@code running}，
 *       完成时从 {@code dataJson} 提取结果对象；查询、取消与事件读取均绑定原执行身份。</li>
 * </ul>
 */
public abstract class UnitGatewayProvider implements ExternalExecutionProvider {

    /**
     * 返回业务适配器绑定的 UnitGateway 实例。
     *
     * @return 网关实例。
     */
    protected abstract UnitGateway gateway();

    /**
     * 将可信调用上下文与工具参数转换为冻结的 Unit 执行请求。
     *
     * @param invocation   本次调用的可信上下文，含取消与授权判定
     * @param executionRef 宿主分配的持久外部执行引用，须作为请求的幂等键
     * @param arguments    已通过 inputSchema 与提供方校验的工具参数
     * @param deadlineAt   外部执行的最晚截止毫秒时间戳
     * @return 与调用身份、operation 及参数摘要绑定的执行请求
     */
    protected abstract UnitExecutionRequest request(ProviderInvocation invocation, String executionRef,
                                                   JSONObject arguments, long deadlineAt);

    /**
     * 构造供网关查询、取消与事件读取使用的认证上下文。
     *
     * @param invocation 本次调用的可信上下文，含取消与授权判定
     * @return 绑定租户、联系人与 run 的执行上下文
     */
    protected abstract UnitExecutionContext context(ProviderInvocation invocation);

    /**
     * 返回当前执行实例的 incarnation 标识，用于回执身份绑定。
     *
     * @return 实例 incarnation 标识。
     */
    protected abstract String incarnation();

    /**
     * 将公共 Unit 回执转换为 Harness 外部执行回执，并核验执行引用一致。
     *
     * @param value    网关返回的 Unit 执行回执
     * @param ref      宿主期望的执行引用
     * @param digest   本次请求参数的摘要
     * @param instance 实例 incarnation 标识
     * @return 含 {@code executionRef}、{@code requestHash}、{@code incarnation}、{@code state}
     *         及完成时 {@code result} 的回执对象
     * @throws IllegalArgumentException 回执执行引用与期望不一致时抛出 {@code EXTERNAL_REFERENCE_CONFLICT}
     */
    private JSONObject receipt(UnitExecutionReceipt value, String ref, String digest, String instance) {
        if (!ref.equals(value.executionRef)) {
            throw new IllegalArgumentException("EXTERNAL_REFERENCE_CONFLICT");
        }
        String state = value.state.equals("succeeded") ? "completed" : value.state.equals("stopping") ? "running" : value.state;
        JSONObject result = new JSONObject()
                .put("executionRef", ref)
                .put("requestHash", digest)
                .put("incarnation", instance)
                .put("state", state);
        if (state.equals("completed")) {
            result.put("result", new JSONObject(value.toJSON().getString("dataJson")));
        }
        return result;
    }

    /**
     * 校验请求身份后提交一次持久外部执行，并将网关回执转换后交付回调。
     *
     * @param invocation 本次调用的可信上下文，含取消与授权判定
     * @param ref        宿主分配的持久外部执行引用
     * @param digest     本次请求参数的摘要
     * @param deadlineAt 外部执行的最晚截止毫秒时间戳
     * @param arguments  已校验的工具参数
     * @param callback   进度或终态回执监听器
     * @throws IllegalArgumentException 请求身份或回调回执 operation 冲突时抛出对应错误码
     */
    @Override
    public void submit(ProviderInvocation invocation, String ref, String digest, long deadlineAt,
                       JSONObject arguments, Consumer<JSONObject> callback) {
        UnitExecutionRequest value = request(invocation, ref, arguments, deadlineAt);
        if (!value.idempotencyKey.equals(ref) || !value.argumentsDigest.equals(digest) || !value.operationId.equals(operation())
                || !value.context.tenant.equals(invocation.tenant)
                || !value.context.subject.equals(invocation.subject) || !value.context.runId.equals(invocation.runId)) {
            throw new IllegalArgumentException("EXTERNAL_IDENTITY_CONFLICT");
        }
        String instance = incarnation();
        gateway().submit(value, result -> {
            if (!result.operationId.equals(value.operationId)) {
                throw new IllegalArgumentException("EXTERNAL_OPERATION_CONFLICT");
            }
            callback.accept(receipt(result, ref, digest, instance));
        });
    }

    /**
     * 按原执行引用查询网关回执并转换为账本回执，不得重新提交上游执行。
     *
     * @param invocation 本次调用的可信上下文，含取消与授权判定
     * @param ref        宿主分配的持久外部执行引用
     * @param digest     本次请求参数的摘要
     * @return 与原执行身份绑定的当前回执对象
     * @throws IllegalArgumentException 回执执行引用冲突时抛出 {@code EXTERNAL_REFERENCE_CONFLICT}
     */
    @Override
    public JSONObject queryExecution(ProviderInvocation invocation, String ref, String digest) {
        String instance = incarnation();
        return receipt(gateway().queryExecution(context(invocation), ref), ref, digest, instance);
    }

    /**
     * 请求网关取消原外部执行并转换物理取消回执。
     *
     * @param invocation 本次调用的可信上下文，含取消与授权判定
     * @param ref        宿主分配的持久外部执行引用
     * @param digest     本次请求参数的摘要
     * @return 与原执行身份绑定的取消回执对象
     * @throws IllegalArgumentException 回执执行引用冲突时抛出 {@code EXTERNAL_REFERENCE_CONFLICT}
     */
    @Override
    public JSONObject cancelExecution(ProviderInvocation invocation, String ref, String digest) {
        String instance = incarnation();
        return receipt(gateway().cancel(context(invocation), ref), ref, digest, instance);
    }

    /**
     * 按游标分页读取网关外部事件。
     *
     * @param invocation 本次调用的可信上下文，含取消与授权判定
     * @param ref        宿主分配的持久外部执行引用
     * @param cursor     上一次返回的 {@code nextCursor}，首次读取为空字符串
     * @return 含 {@code events} 数组与 {@code nextCursor} 的事件页对象
     */
    @Override
    public JSONObject readEvents(ProviderInvocation invocation, String ref, String cursor) {
        return gateway().readEvents(context(invocation), ref, cursor);
    }
}
