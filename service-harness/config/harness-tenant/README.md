# 租户业务策略

本目录由 `execution.tenant.templates=./config/harness-tenant` 加载，只接受一份 `default.json`。模型、运行时、执行器和工具集配置统一位于相邻的 `harness-execution/`，放入本目录会在启动校验时被拒绝。

策略初始化、不可变发布和 CAS 见[运行时方案](../../RUNTIME.md)，安装与授权步骤见[部署指南](../../BUSINESS-DEPLOYMENT.md)。用户后续补充不会扩大本策略权限、技能范围或业务配额，语义见[互动方案](../../INTERACTION.md)。

```json
{
  "schemaVersion": 1,
  "kind": "policy",
  "id": "default",
  "version": "1",
  "skillReleases": [],
  "permissions": ["skill.list", "skill.activate", "resource.list", "resource.read", "resource.search", "input.read_text", "artifact.write_text"],
  "businessLimits": {"maxActiveRuns": 128, "maxLifetimeMillis": 900000},
  "taskLimits": {
    "wallMillis": 86400000,
    "activeMillis": 21600000,
    "rounds": 256,
    "toolCalls": 1024,
    "planningCalls": 16,
    "summaryCalls": 32,
    "inputBytes": 262144
  }
}
```

| 字段 | 含义 |
| --- | --- |
| `skillReleases` | 租户已授权的技能 release 摘要，包括其固定依赖。初始化模板必须为空；发布技能后通过租户策略版本更新。 |
| `permissions` | 业务授权。实际权限还取决于可信用户身份、服务器授权及平台/技能声明。声明文件权限不等于启用文件服务。 |
| `businessLimits.maxActiveRuns` | 租户活跃任务配额，1～256，并受服务器 `execution.max.active` 上限约束。 |
| `businessLimits.maxLifetimeMillis` | 租户单任务最长生命周期，1000～86400000 毫秒，并受服务器执行上限约束。 |
| `taskLimits` | managed Task 的墙钟、活动时间、轮次、工具、规划、摘要和输入上限。请求可进一步收紧，跨 child run 累计。 |

配置不含模型、运行时、工具列表、工具集版本或 worker 身份。服务器更换模型、后端或执行器不需要更新本文件，也不需要逐租户发布。

认证通过后，服务按 Cube token 的 domain 原子初始化租户：保存一份 policy、建立 `policy/default` active 绑定及初始化记录。不会向租户复制 model/runtime/task。已有业务策略保留，修改此模板只影响未初始化的租户；已有租户的权限、技能和配额通过 `RuntimeAdmin profile` 发布 `kind=policy` 的新版本，再执行 `bind policy default default@<版本> <当前绑定版本>`。策略中不接受执行配置字段。

任务创建时同时固定租户策略、获准技能、有效权限和服务器当时的执行配置。配置修改只影响新任务；同一 Idempotency-Key 和相同输入始终重放原受理回执。

已有租户原策略在结构升级后继续生效。创建 managed Task 要求策略含 `taskLimits`，缺少时返回 `TASK_POLICY_MIGRATION_REQUIRED`。管理员在配置了 `runtime.tenant`、`runtime.actor` 的私有属性文件上执行 `RuntimeAdmin <private.properties> enable-tasks <expectedPolicyBindingVersion>`，发布新策略并 CAS 切换绑定。此操作保留当前技能、权限、业务配额和已有 taskLimits，只为缺少 taskLimits 的策略添加默认值。需要更严格限制时按现有 profile/bind 流程发布收紧后的策略。旧 `/runs` 继续使用原策略与执行快照。

部署时配套提供 `harness-execution/`、本目录和 `harness.properties`。从混放执行配置的旧目录升级时，按执行配置目录的当前模板配置模型与 runtime，移除本目录原有的 `Baize2.json`、`resources.json`、`task-Baize2.json`，仅保留 `default.json`。旧测试库与当前格式不兼容时，按其数据保留与重建计划处理。
