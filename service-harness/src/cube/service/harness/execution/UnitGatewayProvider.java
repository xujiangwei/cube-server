package cube.service.harness.execution;

import cube.aigc.unit.*;
import org.json.JSONObject;
import java.util.function.Consumer;

/** Connects an installed UnitGateway to the durable Harness execution ledger. */
public abstract class UnitGatewayProvider implements ExternalExecutionProvider {
    protected abstract UnitGateway gateway();
    protected abstract UnitExecutionRequest request(ProviderInvocation invocation, String executionRef,
                                                   JSONObject arguments, long deadlineAt);
    protected abstract UnitExecutionContext context(ProviderInvocation invocation);
    protected abstract String incarnation();

    private JSONObject receipt(UnitExecutionReceipt value, String ref, String digest, String instance) {
        if (!ref.equals(value.executionRef)) throw new IllegalArgumentException("EXTERNAL_REFERENCE_CONFLICT");
        String state = value.state.equals("succeeded") ? "completed" : value.state.equals("stopping") ? "running" : value.state;
        JSONObject result = new JSONObject().put("executionRef", ref).put("requestHash", digest)
                .put("incarnation", instance).put("state", state);
        if (state.equals("completed")) result.put("result", new JSONObject(value.toJSON().getString("dataJson")));
        return result;
    }

    public void submit(ProviderInvocation invocation, String ref, String digest, long deadlineAt,
                       JSONObject arguments, Consumer<JSONObject> callback) {
        UnitExecutionRequest value = request(invocation, ref, arguments, deadlineAt);
        if (!value.idempotencyKey.equals(ref) || !value.argumentsDigest.equals(digest) || !value.operationId.equals(operation())
                || !value.context.tenant.equals(invocation.tenant)
                || !value.context.subject.equals(invocation.subject) || !value.context.runId.equals(invocation.runId))
            throw new IllegalArgumentException("EXTERNAL_IDENTITY_CONFLICT");
        String instance = incarnation();
        gateway().submit(value, result -> {
            if (!result.operationId.equals(value.operationId)) throw new IllegalArgumentException("EXTERNAL_OPERATION_CONFLICT");
            callback.accept(receipt(result, ref, digest, instance));
        });
    }
    public JSONObject queryExecution(ProviderInvocation invocation, String ref, String digest) {
        String instance = incarnation();
        return receipt(gateway().queryExecution(context(invocation), ref), ref, digest, instance);
    }
    public JSONObject cancelExecution(ProviderInvocation invocation, String ref, String digest) {
        String instance = incarnation();
        return receipt(gateway().cancel(context(invocation), ref), ref, digest, instance);
    }
    public JSONObject readEvents(ProviderInvocation invocation, String ref, String cursor) {
        return gateway().readEvents(context(invocation), ref, cursor);
    }
}
