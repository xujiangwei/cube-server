# Harness 模型推理与任务执行

启用 `store.enabled=true`、`execution.enabled=true` 后，Harness 提供资源任务和 Java 推理网关。用户身份来自 Cube Auth 验证后的 token；每个 run 固定模型、运行时、权限和技能 release，执行状态以 Java 任务账本为准。

## 推理数据流

```text
客户端 → dispatcher REST → Cell SHM → Harness
  → 事务创建 run / 固定配置 / 组装上下文 / 保存 round intent
  → Python model worker 适配 messages、tools 和决策格式
  → Cell v3 → Java InferenceGateway
      → type=unit：同 JVM CompletionProvider / AIGCService → 模型 Unit
      → type=openai：Java 调用配置的 OpenAI 兼容 HTTP 服务
  → Java 保存推理结果、增量事件和实际 usage
  → Python 校验决策并写 journal → Java 提交轮次结果
  → 执行工具、等待输入/审批，或提交最终结果
```

Python model worker 不直接连接模型 HTTP、不加载模型权重；模型地址、密钥、超时和物理容量均由 Java 配置。Unit 负责实际硬件推理，和 Python 编排 worker 分开管理。每轮模型由已固定的 ModelProfile 决定。

默认使用 OpenAI Chat Completions，支持单 choice、messages、tools/tool_calls、finish_reason、usage 和工具参数增量。Java 外部适配支持 JSON/SSE，校验 UTF-8、消息大小、结束标记及 usage；不支持的参数明确拒绝。实际 usage 由 Java 推理账本结算，缺失时不推算实际 token。

| 模型定义 | adapter | 决策方式 |
| --- | --- | --- |
| Baize | `openai-json-v2` | 工具/schema 放入提示，模型输出严格 JSON |
| Baize2 | `openai-tools-v2` | 使用原生工具，校验函数别名、参数及配对历史 |

其他模型按 ModelProfile 的 adapter/nativeTools 和后端实际能力匹配。格式修复同时受模型单轮上限与 服务器累计修复预算限制。`transport-bytes-v1` 是传输字节预算，实际模型 token 用量另行记录；`offline-adapter` 表示离线适配验证。

模型名称不推断通用模型的工具能力。新增模型明确配置 nativeTools、adapter、上下文窗口及对应 Python 节点能力；不匹配时拒绝执行。模型计数扩展和估算标记见[执行配置](config/harness-execution/README.md)，当前发布模板仍为字节估算。

通用推进可启用账本派生任务状态和连续无进展检测。Coordinator 先对账所有物理执行与确认结果，再评估原有 final/报告门禁和待决输入，最后在新模型轮次前检查 `TASK_NO_PROGRESS`。相同不可变读取/参数错误达到固定阈值才停止；新输入、参数或证据打断连续重复。未知执行继续隔离并占用容量，不能通过更换 owner、重建上下文或触发循环检测获得自动重发。

`contextPolicy.evidenceAdjustment` 在单 run 决策循环内校正已确认参数与引用错误、回读缺失证据、核对冲突来源，无法判断时询问用户。该策略使用 final/tool_calls/need_input 和当前 run 的执行预算。跨 run 规划由下述持久 Task 协调器承担。

每轮 checkpoint 与 round intent 持久保存 decisionObservation：输入版本、账本依据摘要、此前模型行动、近期确认结果及剩余额度；Trace 导出仅暴露工具名、身份引用和摘要，不包含原始参数/正文。观测同时用于基线和候选，不依赖某个 Python 单元的内存，不记录模型私有推理，也不自行证明策略变化的原因或语义收益。错误纠正关联、可选开关及兼容性见[执行配置](config/harness-execution/README.md)，独立行为复核见[评测方案](TRACE.md)。

## 持久长任务

`POST /harness/v1/tasks` 创建 `mode=managed` 的 Task，固定总体目标、输入修订、模型、执行器、租户策略和技能 release。初始返回 `planning`，后台依次执行规划、依赖调度、证据验收和总体复核。原 `/runs` 接口继续独立执行，旧数据迁移为 `mode=single-run` 的 Task 投影，保留原有 `completion=not-inferred` 语义。

```mermaid
flowchart LR
    Goal[目标和输入修订] --> Plan[task.plan / task.replan]
    Plan --> DAG[持久依赖图]
    DAG --> A[child run A]
    DAG --> B[child run B]
    A --> Evidence[宿主确认的证据]
    B --> Evidence
    Evidence --> Review[task.review]
    Review --> Guard[CompletionGuard 与物理账本]
    Guard --> Result[总体结果或验收缺口]
```

每个计划版本保存规范化指纹、来源输入修订和证据摘要。Java 校验 schema、DAG 无环、能力、预算及版本。最多同时执行两个依赖已验收的子目标。子目标先通过受信工具证据验收，再解锁后继。child run 终止后，Task 根据剩余目标和预算决定接续或重规划，创建键绑定 task、subgoal、planVersion 和 generation。租约、fence、唯一约束和原子绑定保障重复扫描与崩溃后的幂等恢复。

| 阶段 | worker 能力 | 输出 |
| --- | --- | --- |
| `task.plan` | `model.task-plan-v1` | 版本、子目标、依赖、验收条件、能力和预算建议 |
| `task.replan` | `model.task-replan-v1` | 基础版本、变更操作、原因、下一批子目标和恢复动作 |
| `task.review` | `model.task-review-v1` | 满足条件、缺失证据、引用及下一动作 |
| `task.summary` | `model.task-summary-v1` | 来源 digest、进展、决策、未决事项和原始证据引用 |

阶段调用复用 `InferenceGateway`、模型 profile、backend 容量和 worker 调度。模型 worker v4 支持这些阶段和 `model.round`，同一 JVM 可以接入多个同角色单元。v3 worker 保留单 run 执行能力。managed Task 准入要求匹配模型具备全部任务阶段能力，缺少时返回 `TASK_PLANNING_CAPABILITY_UNAVAILABLE`。

### 预算与有界恢复

| 范围 | 默认上限 |
| --- | --- |
| child run | 16 轮、64 次工具、15 分钟墙钟、10 分钟活动时间 |
| Task | 24 小时墙钟、6 小时累计活动时间、256 轮、1024 次工具 |
| 规划类调用 | 共 16 次，其中初始规划最多 4 次、重规划最多 8 次、最终复核最多 4 次 |
| 语义摘要 | 32 次检查点调用 |
| 输入 | 默认 128 KiB、最大 256 KiB，并受模型、worker 和完整传输 envelope 约束 |

租户 `taskLimits` 和请求 `budget` 可收紧总体预算。执行轮次、工具和未知执行预留在同一 Task 账本内累计，child run 接续保留已用量。模型 token 用量独立记录估算和实际值。活动时间扣除持久等待，Task 墙钟期限持续推进。新建关联 successor Task 具有独立的总体目标与预算。

同一读取或参数错误指纹连续三次触发 child run 的 `TASK_NO_PROGRESS`，Task 进入重规划。重规划必须改变规范化策略，指纹同时绑定计划、输入修订、证据摘要和未解决错误。单子目标最多三次恢复，Task 总计最多八次。策略未变化或恢复耗尽进入 `blocked` 并保存缺失条件。期限到达进入 `timed_out`，无法确认物理效果进入 `failed` 并保留 unknown 隔离记录。

### 外部执行与上下文

长工具在 manifest 声明 `executionMode=job` 或 `session`，由已安装的 `ExternalExecutionProvider` 或 `UnitGatewayProvider` 接入。Broker 先保存 executionRef、请求摘要、provider 和实例 incarnation，再提交操作。run 进入 `waiting_external` 后释放 run 租约、模型和工具处理槽。优先接受回调，兜底轮询间隔为 1 秒、5 秒、30 秒和 5 分钟。回调、轮询、取消和晚到回执按原引用去重。重启对账原 executionRef，unknown 持续隔离。接口和适配要求见 [TOOLS.md](TOOLS.md)。

每个 child run 获得目标、约束、计划、已完成子目标、输入修订、未解决事项及证据引用。交接、外部执行完成和计划检查点可生成 `task.summary`，来源仅取原始状态与证据并校验 digest。摘要失败回退确定性工作记忆。`context.read_result` 支持按连续性中精确的 runId、intent、resultHash 回读已授权原始证据，继续执行权限和资源校验。Task 摘要使用总体摘要预算，原 `contextPolicy.semanticSummary` 开关控制单 run 内摘要。

### 总体验收与用户控制

Task 成功要求所有必需子目标已验收、所有物理执行可确认、活动等待清空，并通过任务范围 `CompletionGuard.checkTask`。模型复核提供建议，最终状态由 Java guard 与账本共同决定。旧 guard 继承默认实现，任务适配器向其提供带来源的聚合证据和当前输入修订。任务 guard 可读取固定需求资源，来源引用继续重新授权。

`GET /tasks/{id}` 返回计划版本、子目标、子 run、预算、外部等待、恢复次数和验收缺口。`GET /tasks/{id}/events` 支持 `after` 或 `Last-Event-ID` 续读。`POST /tasks/{id}/messages` 在下一安全检查点触发新输入修订的重规划。终态后相同入口创建关联 successor Task，仅继承显式列入 `evidenceReferences` 的已确认父任务证据。审批、授权和未确认效果保持各自归属。`POST /tasks/{id}/cancel` 级联取消模型、child run、工具和外部执行。

输入与产物引用固定至 Task 期限后 24 小时，终态时至少保留至终态后 24 小时，访问继续执行原权限和内容校验。部署、已有租户启用与人工操作顺序见 [BUSINESS-DEPLOYMENT.md](BUSINESS-DEPLOYMENT.md)。

## 部署配置

1. 按 [STORE.md](STORE.md) 配置专用数据库并启用存储、执行。服务启动自动检查并建立当前结构。
2. 部署 `config/harness-execution/`，设置 `execution.profiles`，以 `execution.model=Baize@1` 和 `execution.runtime=resources@1` 设置默认模型和运行时，请求可分别覆盖。另部署只包含 `default.json` 的 `config/harness-tenant/`。新租户仅初始化技能、权限和业务配额，服务器配置不写入租户。见[执行配置](config/harness-execution/README.md)和[租户策略](config/harness-tenant/README.md)。
3. 逐个配置 Java `worker.<id>.role/model/backend` 及 `backend.<id>.*`，Python 使用配套 `harness/config/model-baize*.template.json`；workerCredential 与 Java worker 密钥一致。
4. 默认 `type=unit` 要求 Harness 与 AIGCService 同 Kernel/JVM，并有对应模型 Unit。独立 Cell 不具备默认 Unit 推理能力。外部模型须显式配置 `type=openai`、`baseUrl`、`model`、`token`、`capacity`、`timeoutSeconds`；字段示例见[主配置模板](config/harness.properties.template)。
5. 修改模型或执行器时更新服务端配置并重启，新任务按请求选择或采用新的默认值；在途任务保留原快照。`RuntimeAdmin` 只管理租户技能和业务策略。`ExecutionAdmin <新目录>` 导出分离的 `harness-execution/` 与 `harness-tenant/`，不写数据库。

新租户模板的 `skillReleases` 必须为空。技能包、业务 provider 和可执行工具需要单独安装、发布及授权，见 [RUNTIME.md](RUNTIME.md)、[TOOLS.md](TOOLS.md)。

## 多单元与容量

一个 JVM 可连接多个 model/runner，同角色可有多个单元。每个 Python 进程独占 workerId、runtimeDir、实例身份、journal 和租约。模型 worker 每进程一个处理槽，Java 按模型/profile、能力、健康、未 drain 状态和可用处理槽分配；Runner 容量见 [TOOLS.md](TOOLS.md)。

共享同一物理引擎的模型、Unit 和 worker 使用相同 backendId 与可信 `backend.<id>.capacity`。Java 通过数据库 backend 行锁认领物理推理槽，先持久化 dispatched 再调用提供方。Python 处理阶段与物理推理分别计容；capabilities 报告 processingSlots、processingAvailable、occupied、inferenceAvailable。Unit 忙时留在持久队列，不阻塞 Cell 和心跳线程。

## 任务循环与恢复

Coordinator 使用数据库租约、fence 和 checkpoint 推进 run：持久化 round intent → 获取模型结果 → 校验 final/tool_calls/need_input → 写入工具 intent 或等待状态 → 提交结果。资源工具由 Java `ResourceTools` 执行；工具 Runner、文件与 sandbox 按配置启用。等待、审批、取消见 [CONTROL-FILES.md](CONTROL-FILES.md)。

round intent 提交后在同一步立即入队模型作业，不等待下一次扫描；两次提交之间崩溃仍由历史 intent 恢复。模型完成后，同一步确认轮次、结算用量并处理最终答案；final 不再重建没有后续推理用途的上下文或 checkpoint。内部只取状态/版本时不查询完整结果和用量汇总，所有修改仍在各自事务内校验 owner、fence 和 version。

run 受理、补充输入、恢复、审批、取消及主要模型和工具回执提交后，协调器在本 JVM 合并相同 run 的唤醒请求，串行推进受影响的 run。唤醒队列最多容纳 1024 个待处理 run，每次处理最多 32 个。兜底查询每批结束后等待 `execution.coordinator.scan.millis` 再扫描，默认 1000 ms（可设 100～10000 ms）。它负责启动恢复、等待到期、跨 JVM 变更及遗漏的本地唤醒。候选查询使用读连接，推进事务仍验证租约、围栏和输入版本。

run 租约为十秒；正在执行的步骤由独立线程每两秒续租，覆盖远程数据库访问、上下文组装和工具执行期间的等待。续租仍验证数据库时间、owner 和 fence，已过期或被其他 JVM 接管的租约不能复活。未执行步骤时不持续续租；扫描推进失败会记录限频的 runId/errorCode 诊断日志。此租约独立于 Python worker 的 `lease.millis`。

Cell v3 的 `inference_submit/poll/cancel` 绑定 job、原 worker 实例、wireAttempt 和请求摘要。同 attempt 同摘要复用已有记录，异摘要冲突；增量事件按 cursor 分页，追平后读取最终结果。此通道不提供独立推理 HTTP 接口。

超时、取消、断连或 Completion.fail/release 不能证明物理推理结束。无法确认时记录 unknown，保留物理容量并禁止自动发起替代推理。Java 重启时未确认的发送窗口同样隔离；`inference.node.id` 必须部署实例唯一且重启后稳定。未派发的 queued 推理可以安全取消。

Python 先写 journal 再报告，ACK 丢失可重送同一结果；重启后只能回放原 attempt 的既有 Java 证据，新实例不能代表旧实例新建推理。当前 Coordinator 校验原 intent/hash/fence 后对账，迟到证据结算一次，已提交的 run final 不改写。保留账本及原 journal，直至执行和用量结算。

## 业务接口

下列路径均以 dispatcher 的 `/harness/v1` 为前缀，使用用户自己的 Cube Bearer token。

| 方法与路径 | 行为 |
| --- | --- |
| `GET /capabilities` | worker 健康、处理/推理容量及 runsReady |
| `POST /runs` | 带 `Idempotency-Key`，事务提交后返回 202 |
| `GET /runs/{id}` | 状态、执行与用量结算、结果 |
| `GET /runs/{id}/events?after=0&limit=100` | 可回放事件，limit 为 1～100 |
| events 带 `Accept: text/event-stream` | 有限 SSE 页，按最后完整事件的 Last-Event-ID 续读 |

创建示例：

```json
{"input":{"instruction":"请简短介绍自己","attachmentIds":[]}}
```

同键异请求为 409，活跃/等待任务满额为 429，未来事件游标为 400，事件缺号为 409 `EVENT_GAP`。业务传输与认证见 [TRANSPORT.md](TRANSPORT.md)；完整 schema 位于 `contracts/` 和 [REST API 文档](../docs/rest-api/README.md)（生成页面 `output/index.html#api-Harness`）。
