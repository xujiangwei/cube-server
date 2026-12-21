package cube.aigc.unit;

import org.json.JSONArray;
import java.util.function.Consumer;

/** Platform-owned execution boundary. Implementations own durable dispatch and physical reservations. */
public interface UnitGateway {
    /** Logical operation readiness for the caller; never exposes instances or transport diagnostics. */
    JSONArray availability(UnitExecutionContext context);

    /** Submit once per identity/idempotencyKey; a duplicate must return the existing execution. */
    void execute(UnitExecutionRequest request, Consumer<UnitExecutionReceipt> listener);

    /** Durable submission uses the host's stable idempotency key as executionRef. */
    default void submit(UnitExecutionRequest request, Consumer<UnitExecutionReceipt> listener) {
        execute(request, listener);
    }

    /** Query/cancel only executions owned by the authenticated context. Unknown is never replayed. */
    UnitExecutionReceipt inspect(UnitExecutionContext context, String executionRef);
    default UnitExecutionReceipt queryExecution(UnitExecutionContext context, String executionRef) {
        return inspect(context, executionRef);
    }
    /** Bounded event page with events and nextCursor. */
    default org.json.JSONObject readEvents(UnitExecutionContext context, String executionRef, String cursor) {
        return new org.json.JSONObject().put("events", new JSONArray()).put("nextCursor", cursor);
    }
    UnitExecutionReceipt cancel(UnitExecutionContext context, String executionRef);
}
