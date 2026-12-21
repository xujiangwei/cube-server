package cube.service.harness.execution;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.function.Consumer;

/** Installed durable job/session provider. Query and cancellation must never resubmit work. */
public interface ExternalExecutionProvider extends QueryProvider {
    String executionMode();

    /** Receipt fields are executionRef, requestHash, incarnation, state and optional result/cursor. */
    void submit(ProviderInvocation invocation, String executionRef, String requestHash, long deadlineAt,
                JSONObject arguments, Consumer<JSONObject> callback) throws Exception;
    JSONObject queryExecution(ProviderInvocation invocation, String executionRef, String requestHash) throws Exception;
    JSONObject cancelExecution(ProviderInvocation invocation, String executionRef, String requestHash) throws Exception;
    default JSONObject readEvents(ProviderInvocation invocation, String executionRef, String cursor) throws Exception {
        return new JSONObject().put("events", new JSONArray()).put("nextCursor", cursor);
    }
    @Override
    default JSONObject query(JSONObject arguments) {
        throw new IllegalStateException("EXTERNAL_SUBMISSION_REQUIRED");
    }
    @Override
    default boolean independentExecution() { return true; }
}
