/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.service.harness.execution;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.function.Consumer;

/**
 * 已安装的持久外部 job/session 提供方扩展，由管理员随部署安装，并由宿主持久执行账本直接驱动。
 *
 * <p>关键设计点：
 * <ul>
 *   <li>{@link #submit} 持久受理后经回调交付进度或终态，模型和 Runner 处理槽在等待期间释放；</li>
 *   <li>查询、取消与事件读取只绑定原执行身份，绝不重新提交上游作业；</li>
 *   <li>回执携带相同的 {@code executionRef}、{@code requestHash}、{@code incarnation} 与 {@code state}，
 *       完成回执另含 {@code result}，事件分页返回 {@code events} 与 {@code nextCursor}。</li>
 * </ul>
 */
public interface ExternalExecutionProvider extends QueryProvider {

    /**
     * 返回本提供方声明的外部执行模式，须与技能工具声明的 {@code executionMode} 一致。
     *
     * @return 执行模式标识，取值为 {@code job} 或 {@code session}。
     */
    String executionMode();

    /**
     * 提交一次持久外部执行，受理后通过回调持续交付进度或终态回执。
     *
     * <p>实现方必须按宿主分配的 {@code executionRef} 与 {@code requestHash} 绑定上游作业，
     * 保证回调、查询与取消都能结算到同一次执行；回调中的回执须包含
     * {@code executionRef}、{@code requestHash}、{@code incarnation}、{@code state}，
     * 完成状态另含 {@code result}，可选附带 {@code cursor}。</p>
     *
     * @param invocation    本次调用的可信上下文，含取消与授权判定
     * @param executionRef  宿主分配的持久外部执行引用，作为上游幂等键原样使用
     * @param requestHash   本次请求参数的摘要，用于回执身份绑定
     * @param deadlineAt    外部执行的最晚截止毫秒时间戳
     * @param arguments     已通过 inputSchema 与提供方校验的工具参数
     * @param callback      进度或终态回执监听器，由宿主幂等落库
     * @throws Exception 上游受理或参数校验失败时抛出，宿主将保留未知效果并稍后对账
     */
    void submit(ProviderInvocation invocation, String executionRef, String requestHash, long deadlineAt,
                JSONObject arguments, Consumer<JSONObject> callback) throws Exception;

    /**
     * 按原执行身份查询外部执行当前回执，不得产生第二次上游效果。
     *
     * @param invocation   本次调用的可信上下文，含取消与授权判定
     * @param executionRef 宿主分配的持久外部执行引用
     * @param requestHash  本次请求参数的摘要，须与受理时一致
     * @return 含 {@code executionRef}、{@code requestHash}、{@code incarnation}、{@code state}
     *         及可选 {@code result}/{@code cursor} 的回执对象
     * @throws Exception 查询失败或上游不可用时抛出，由宿主按未知效果延后重试
     */
    JSONObject queryExecution(ProviderInvocation invocation, String executionRef, String requestHash) throws Exception;

    /**
     * 请求取消原外部执行并返回物理取消回执，不得重新提交或伪造未观察到的终态。
     *
     * @param invocation   本次调用的可信上下文，含取消与授权判定
     * @param executionRef 宿主分配的持久外部执行引用
     * @param requestHash  本次请求参数的摘要，须与受理时一致
     * @return 与原执行身份绑定的取消回执对象
     * @throws Exception 取消请求失败时抛出，由宿主保留未知效果并稍后重试
     */
    JSONObject cancelExecution(ProviderInvocation invocation, String executionRef, String requestHash) throws Exception;

    /**
     * 按游标分页读取 session 模式外部执行的事件，默认返回空事件页并保持原游标。
     *
     * @param invocation   本次调用的可信上下文，含取消与授权判定
     * @param executionRef 宿主分配的持久外部执行引用
     * @param cursor       上一次返回的 {@code nextCursor}，首次读取为空字符串
     * @return 含 {@code events} 数组与 {@code nextCursor} 的事件页对象
     * @throws Exception 事件读取失败时抛出，由宿主延后重试并保留当前游标
     */
    default JSONObject readEvents(ProviderInvocation invocation, String executionRef, String cursor) throws Exception {
        return new JSONObject()
                .put("events", new JSONArray())
                .put("nextCursor", cursor);
    }

    /**
     * 拒绝同步查询入口；外部执行只能由 {@link #submit} 受理并经持久账本驱动。
     *
     * @param arguments 已校验的工具参数
     * @throws IllegalStateException 恒抛出，错误码为 {@code EXTERNAL_SUBMISSION_REQUIRED}
     */
    @Override
    default JSONObject query(JSONObject arguments) {
        throw new IllegalStateException("EXTERNAL_SUBMISSION_REQUIRED");
    }

    /**
     * 返回本提供方的执行是否独立于调用线程，默认 true，允许 Broker 在恢复窗口异步对账。
     *
     * @return true 表示执行独立于调用线程。
     */
    @Override
    default boolean independentExecution() {
        return true;
    }
}
