/*
 * This source file is part of Cube.
 *
 * Copyright (c) 2023-2026 Ambrose Xu.
 */

package cube.service.harness.execution;

import cube.service.harness.runtime.ProfileRegistry;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 共享的部署模板定义和可选的配置文件导出命令行工具。
 */
public final class DefaultProfiles {

    private DefaultProfiles() {
    }

    public static JSONObject runtime() {
        return new JSONObject().put("schemaVersion", 2)
                .put("id", "resources")
                .put("version", "1")
                .put("kind", "runtime")
                .put("mode", "resources-only")
                .put("toolSetVersion", "resource-tools-v1")
                .put("capabilities", new JSONArray().put("resources"))
                .put("maxWorkspaceBytes", 1048576)
                .put("maxWorkspaceFiles", 128)
                .put("certification", "offline-resources");
    }

    public static JSONObject tenantPolicy() {
        return new JSONObject().put("schemaVersion", 1)
                .put("kind", "policy")
                .put("id", "default")
                .put("version", "1")
                .put("skillReleases", new JSONArray())
                .put("permissions", new JSONArray(ProfileRegistry.PLATFORM_PERMISSIONS))
                .put("taskLimits", taskLimits())
                .put("businessLimits", new JSONObject()
                        .put("maxActiveRuns", 128)
                        .put("maxLifetimeMillis", 900000));
    }

    public static JSONObject taskLimits() {
        return new JSONObject().put("wallMillis", 86400000).put("activeMillis", 21600000)
                .put("rounds", 256).put("toolCalls", 1024).put("planningCalls", 16).put("summaryCalls", 32).put("inputBytes", 262144);
    }

    public static JSONObject execution(String model) {
        return new JSONObject().put("schemaVersion", 1)
                .put("id", "server-default")
                .put("version", "3")
                .put("kind", "execution")
                .put("model", new JSONObject()
                        .put("id", model)
                        .put("version", model.equals("Baize") ? "1" : "2"))
                .put("runtime", new JSONObject()
                        .put("id", "resources")
                        .put("version", "1"))
                .put("requiredCapabilities", new JSONArray()
                        .put("resources")
                        .put("resource_decisions"))
                .put("contextPolicy", new JSONObject()
                        .put("version", "context-v1")
                        .put("budgetVersion", "transport-bytes-v1")
                        .put("outputReserve", 2048)
                        .put("maxSourceChars", 4096)
                        .put("compaction", "extractive-v1")
                        .put("maxInputBytes", 131072)
                        .put("taskState", true)
                        .put("adaptiveHistory", true)
                        .put("skillWindow", 6)
                        .put("finalWireGuard", true)
                        .put("compressionTriggerPercent", 80)
                        .put("compressionTargetPercent", 60)
                        .put("repairReserveTokens", 1024)
                        .put("repairReserveBytes", 2048)
                        .put("semanticSummary", new JSONObject()
                                .put("enabled", false)
                                .put("maxCalls", 1)
                                .put("outputReserve", 512)
                                .put("maxSummaryBytes", 4096)))
                .put("executionLimits", new JSONObject()
                        .put("maxRounds", 16)
                        .put("maxTools", 64)
                        .put("maxRepairs", 2)
                        .put("maxLifetimeMillis", 900000).put("maxActiveMillis", 600000));
    }
}
