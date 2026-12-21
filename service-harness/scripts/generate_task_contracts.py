"""Generate shared managed-task schemas and capability-routed worker v4 contracts."""
import argparse
import hashlib
import json
from pathlib import Path

from generate_execution_contracts import ID, enum, integer, obj

ROOT = Path(__file__).resolve().parents[1]
PURPOSES = ("task.plan", "task.replan", "task.review", "task.summary")
CAPABILITIES = ("model.round", "model.task-plan-v1", "model.task-replan-v1",
                "model.task-review-v1", "model.task-summary-v1")


def raw(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode()


def generate(python_root):
    digest = dict(type="string", pattern="^[a-f0-9]{64}$")
    text = lambda size: dict(type="string", minLength=1, maxLength=size)
    array = lambda item, size=64: dict(type="array", items=item, maxItems=size)
    acceptance = obj(dict(description=text(2048), evidenceTypes=array(ID), minEvidence=integer(1, 64)))
    objective = json.loads((ROOT / "contracts/schemas/create-run.json").read_text())["properties"]["input"]
    subgoal = obj(dict(id=ID, title=text(256), objective=objective, dependencies=array(ID),
                       acceptance=acceptance, capabilities=array(ID), required=dict(type="boolean")))
    budget = obj(dict(rounds=integer(1, 256), toolCalls=integer(1, 1024), activeMillis=integer(1, 21600000)))
    schemas = {}
    schemas["task-plan"] = obj(dict(planVersion=integer(1, 10**9), strategy=text(4096),
        subgoals=dict(type="array", items=subgoal, minItems=1, maxItems=64), budget=budget))
    change = obj(dict(operation=enum("upsert", "remove"), subgoalId=ID, subgoal=subgoal),
                 ["operation", "subgoalId"])
    recovery = obj(dict(subgoalId=ID, action=enum("retry", "split", "change_route", "wait_user"), reason=text(2048)))
    schemas["task-replan"] = obj(dict(basePlanVersion=integer(1, 10**9), planVersion=integer(2, 10**9),
        reason=text(4096), changes=array(change), nextSubgoals=array(ID), recoveryActions=array(recovery), budget=budget))
    reference = obj(dict(runId=ID, intent=ID, resultHash=digest))
    schemas["task-review"] = obj(dict(verdict=enum("satisfied", "incomplete", "blocked"),
        satisfiedConditions=array(text(2048)), missingEvidence=array(text(2048)),
        evidence=array(reference, 128), nextAction=enum("complete", "replan", "wait_user")))
    schemas["task-summary"] = obj(dict(sourceDigest=digest, progress=text(8192),
        decisions=array(text(1024), 32), openItems=array(text(1024), 32), evidence=array(reference, 128)))
    model_schema = json.loads((ROOT / "resources/runtime/schemas/model-profile.json").read_text(encoding="utf-8"))
    generation = next(branch["properties"]["generation"] for branch in model_schema["oneOf"]
                      if "generation" in branch["properties"])
    generation = json.loads(json.dumps(generation))
    generation["required"] = ["maxRepairs"]
    generation["properties"]["maxRepairs"] = integer(0, 0)
    for purpose in PURPOSES:
        schemas[purpose.replace(".", "-") + "-request"] = obj(dict(
            purpose=enum(purpose), taskId=ID, planVersion=integer(0 if purpose == "task.plan" else 1, 10**9),
            phaseSequence=integer(1, 32), inputRevision=integer(0, 9007199254740991), sourceDigest=digest,
            taskContext=dict(type="object"), responseSchema=dict(type="object"), generation=generation,
            maxRepairs=integer(0, 0), outputReserve=integer(0, 1048576)))
    create = json.loads((ROOT / "contracts/schemas/create-run.json").read_text())
    for name in ("parentRunId", "taskId", "subgoalId", "conversationId", "conversationSequence", "newConversation", "conversationInstructions"):
        create["properties"].pop(name, None)
    create["properties"].update(maxParallel=integer(1, 2), deadlineMillis=integer(60000, 86400000),
        budget=obj(dict(rounds=integer(1, 256), toolCalls=integer(1, 1024), planningCalls=integer(1, 16),
            summaryCalls=integer(0, 32), activeMillis=integer(1, 21600000), inputBytes=integer(4096, 262144)), []),
        parentTaskId=ID, evidenceReferences=array(reference, 128))
    schemas["task-create"] = create
    schemas["task-message"] = obj(dict(input=objective, evidenceReferences=array(reference, 128)), ["input"])
    schemas["task-cancel"] = obj({})
    schemas["task-event"] = obj(dict(taskId=ID, eventSeq=integer(1, 9007199254740991),
        taskVersion=integer(1, 9007199254740991), type=ID, occurredAt=integer(0, 9007199254740991),
        schemaVersion=integer(1, 1), data=dict(type="object")))
    task_goal = obj(dict(id=ID, title=text(256), state=enum("pending", "starting", "running", "accepted", "needs_recovery", "superseded"),
        dependencies=array(ID), acceptance=acceptance, capabilities=array(ID), required=dict(type="boolean"),
        generation=integer(0, 10**9), recoveryAttempts=integer(0, 10**9), runId=ID,
        planVersion=integer(0, 10**9), evidence=array(dict(type="object"), 1024)),
        ["id", "title", "state", "dependencies", "acceptance", "capabilities", "required", "generation", "recoveryAttempts", "planVersion", "evidence"])
    schemas["task-snapshot"] = obj(dict(taskId=ID, state=enum("planning", "running", "replanning", "reviewing", "blocked", "succeeded", "failed", "cancelled", "timed_out"),
        mode=enum("managed", "single-run"), version=integer(0, 9007199254740991), eventSeq=integer(0, 9007199254740991),
        goal=objective, inputRevision=integer(0, 9007199254740991), plannedInputRevision=integer(0, 9007199254740991), planVersion=integer(0, 10**9), plan=dict(type="object"),
        subgoals=array(task_goal), runs=array(dict(type="object"), 1024), budget=dict(type="object"), usage=dict(type="object"),
        waiting=array(dict(type="object"), 1024), activeChildren=integer(0, 2), maxParallel=integer(1, 2),
        recoveryAttempts=integer(0, 10**9), deadlineAt=integer(0, 9007199254740991), completion=dict(type="object"),
        lastError=dict(type="object"), parentTaskId=ID, createdAt=integer(0, 9007199254740991), updatedAt=integer(0, 9007199254740991)),
        ["taskId", "state", "mode", "version", "eventSeq", "goal", "inputRevision", "plannedInputRevision", "planVersion", "plan", "subgoals", "runs", "budget", "usage", "waiting", "activeChildren", "maxParallel", "recoveryAttempts", "deadlineAt", "completion", "createdAt", "updatedAt"])
    # Existing inference v3 remains byte-for-byte compatible.
    v3 = ROOT / "contracts/inference/schemas"
    request = json.loads((v3 / "model-worker-v3-request.json").read_text())
    response = json.loads((v3 / "model-worker-v3-response.json").read_text())
    job = json.loads((v3 / "model-v3-job.json").read_text())
    descriptor = json.loads((v3 / "model-v3-descriptor.json").read_text())
    descriptor["properties"]["adapter"] = enum("scripted-v1", "openai-json-v2", "openai-tools-v2")
    descriptor["properties"].update(backendId=ID, capacity=integer(1, 32), maxInputBytes=integer(4096, 262144),
                                      maxWireBytes=integer(4096, 262144))
    descriptor["required"] += ["maxInputBytes", "maxWireBytes"]
    job["properties"].update(purpose=enum("model.round", *PURPOSES),
        requiredCapability=enum(*CAPABILITIES), requestJson=dict(type="string", maxLength=262144))
    job["required"] += ["purpose", "requiredCapability"]
    for branch in request["oneOf"]:
        p = branch["properties"]
        p["protocolVersion"] = dict(type="integer", enum=[4])
        p["capabilities"] = dict(type="array", items=enum(*CAPABILITIES), minItems=1, maxItems=5, uniqueItems=True)
        if "descriptor" in p:
            p["descriptor"] = descriptor
        if "requestJson" in p:
            p["requestJson"]["maxLength"] = 262144
    for branch in response["oneOf"]:
        branch["properties"]["protocolVersion"] = dict(type="integer", enum=[4])
        if "job" in branch["properties"]:
            branch["properties"]["job"] = job
    phase_outcome = json.loads((ROOT / "contracts/execution/schemas/model-outcome.json").read_text())
    phase_outcome["properties"]["decision"] = dict(type="object")
    extra = {"model-worker-v4-request": request, "model-worker-v4-response": response,
             "model-v4-job": job, "model-v4-descriptor": descriptor, "model-v4-outcome": phase_outcome}
    base_schemas = {}
    for name in ("create-run", "run-snapshot", "tenant-policy", "execution-profile"):
        path = ROOT / "contracts/schemas" / (name + ".json")
        if path.exists(): base_schemas[name] = json.loads(path.read_text())
    base_schemas["create-run"]["properties"].update(taskId=ID, subgoalId=ID)
    if "run-snapshot" in base_schemas:
        base_schemas["run-snapshot"]["properties"].update(taskId=ID, subgoalId=ID, planVersion=integer(0, 10**9))
        states = base_schemas["run-snapshot"]["properties"]["state"]["enum"]
        for state in ("waiting_external", "task_control"):
            if state not in states: states.append(state)
    if "tenant-policy" in base_schemas:
        base_schemas["tenant-policy"]["properties"]["taskLimits"] = obj(dict(wallMillis=integer(60000,86400000), activeMillis=integer(1,21600000), rounds=integer(1,256), toolCalls=integer(1,1024), planningCalls=integer(1,16), summaryCalls=integer(0,32), inputBytes=integer(4096,262144)))
    if "execution-profile" in base_schemas:
        properties = base_schemas["execution-profile"]["properties"]
        properties["contextPolicy"]["properties"]["maxInputBytes"]["maximum"] = 2097152
        properties["executionLimits"]["properties"]["maxActiveMillis"] = integer(1000,86400000)
    schemas.update(base_schemas)
    for base in (ROOT / "contracts", python_root / "harness/contracts"):
        (base / "schemas").mkdir(parents=True, exist_ok=True)
        for name, value in schemas.items():
            (base / "schemas" / (name + ".json")).write_bytes(raw(value))
        manifest_path = base / "inference/manifest.json"
        manifest = json.loads(manifest_path.read_text())
        for name, value in extra.items():
            filename = "schemas/" + name + ".json"
            content = raw(value)
            (base / "inference" / filename).write_bytes(content)
            manifest[filename] = hashlib.sha256(content).hexdigest()
        manifest_path.write_bytes(raw(manifest))
        root_manifest = json.loads((base / "manifest.json").read_text())
        for path in sorted((base / "schemas").glob("*.json")):
            filename = "schemas/" + path.name
            root_manifest[filename] = hashlib.sha256(path.read_bytes()).hexdigest()
        (base / "manifest.json").write_bytes(raw(root_manifest))
        api_path = base / "openapi.json"
        api = json.loads(api_path.read_text(encoding="utf-8"))
        api["components"]["schemas"].update(schemas)
        for method, path, body, result, status in (
                ("post", "/tasks", "task-create", "task-snapshot", "202"),
                ("get", "/tasks/{taskId}", None, "task-snapshot", "200"),
                ("get", "/tasks/{taskId}/events", None, None, "200"),
                ("post", "/tasks/{taskId}/messages", "task-message", "task-snapshot", "202"),
                ("post", "/tasks/{taskId}/cancel", "task-cancel", "task-snapshot", "202")):
            parameters = [dict(name="taskId", **{"in": "path"}, required=True, schema=ID)] if "{taskId}" in path else []
            if method == "post":
                parameters.append(dict(name="Idempotency-Key", **{"in": "header"}, required=True, schema=ID))
            content = {"application/json": dict(schema={"$ref": "#/components/schemas/" + result})} if result else {
                "application/json": dict(schema=dict(type="object")), "text/event-stream": dict(schema=dict(type="string"))}
            if path.endswith("/events"):
                parameters += [dict(name="after", **{"in": "query"}, schema=integer(0, 9007199254740991)),
                    dict(name="limit", **{"in": "query"}, schema=integer(1, 1000)),
                    dict(name="Last-Event-ID", **{"in": "header"}, schema=dict(type="string"))]
            operation = dict(summary="Managed task " + path, security=[dict(HarnessBearer=[])], parameters=parameters,
                responses={status: dict(description="Success", content=content), "409": dict(description="Version, idempotency or capability conflict"),
                    "400": dict(description="Invalid request"), "503": dict(description="Required task phase capability unavailable")})
            if body:
                operation["requestBody"] = dict(required=True, content={"application/json": dict(schema={"$ref": "#/components/schemas/" + body})})
            api["paths"].setdefault("/harness/v1" + path, {})[method] = operation
        api_path.write_bytes(raw(api))
        root_manifest["openapi.json"] = hashlib.sha256(api_path.read_bytes()).hexdigest()
        (base / "manifest.json").write_bytes(raw(root_manifest))
    runtime = ROOT / "resources/runtime/schemas"
    package_path = runtime / "package-manifest.json"
    package = json.loads(package_path.read_text(encoding="utf-8"))
    for branch in package["properties"]["tools"]["items"]["oneOf"]:
        if branch["properties"]["kind"].get("enum") == ["executable"] and branch["properties"].get("runnerType", {}).get("enum") == ["tool"]:
            branch["properties"]["executionMode"] = enum("sync", "job", "session")
    package_path.write_bytes(raw(package))
    execution_path = runtime / "execution-profile.json"
    execution = json.loads(execution_path.read_text(encoding="utf-8"))
    execution["properties"]["executionLimits"]["properties"]["maxActiveMillis"] = integer(1000,86400000)
    execution_path.write_bytes(raw(execution))
    (runtime / "manifest.json").write_bytes(raw({path.name: hashlib.sha256(path.read_bytes()).hexdigest()
        for path in sorted(runtime.glob("*.json")) if path.name != "manifest.json"}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--python-root", required=True, type=Path)
    generate(parser.parse_args().python_root)
