# Harness 任务账本

`cube.service.harness.store` 是独立 JDBC 账本，兼容实际 JDK 8。SQLite 用于单实例开发；MySQL 使用专用数据库和具备本库建表权限的服务账号。任务账本涵盖任务执行、工具调度、交互与文件、轨迹与反馈。

同一 Harness 部署下，各租户共用一套数据库结构和同一组表；租户数据按 `tenant` 隔离，任务关联记录通过 `run_id` 归属任务。合法租户首次访问时自动初始化配置与绑定，不需要创建数据库或执行 Java 命令。

当前结构定义随 JAR 分发，SQLite 和 MySQL 分别使用 `resources/store/sqlite.sql`、`resources/store/mysql.sql`，服务启动时按当前结构自动初始化。

持续互动新增 harness_message，保存服务端有序消息、归一化输入、原请求和受理时间；run 保存 input_revision/applied_input_revision、wait_started_at/wait_accumulated_millis，round/tool intent 保存 input_revision，tool 保存 admitted_at。初始输入版本为 0，既有任务缺省值为 0；启动识别升级前 schema 后添加默认列及新表，不回填历史输入。普通消息、回答、旧 resume、问题消费和输入水位均在 run 行锁或 SQLite 写事务内提交。conversation.history 保存后续 run 的受控历史快照，不复制工具执行事实或权限。语义及边界见 [互动契约](INTERACTION.md)。

## 配置与启动建表

默认 `store.enabled=false`。不回退到其他模块的数据库配置或环境凭据，不修改旧表。设置为 true 后，HarnessService 在接受请求前连接数据库，自动检查并补齐必要表、索引和可安全补建的列。数据库身份、当前结构摘要及已有结构须匹配；失败时仅停止 Harness 自身启动。doctor 和存储校验 API 只读检查，不执行 DDL。

SQLite 私有配置示例（路径可为相对服务工作目录的路径；缺失目录在加载配置时创建）：

```properties
store.enabled=true
store.dialect=sqlite
store.database=harness_development
store.identity=replace-with-private-random-store-identity
store.sqlite.root=C:/private/harness-store
store.sqlite.file=C:/private/harness-store/harness_development.db
```

文件名必须等于 `store.database + .db`，真实父目录必须位于指定 root 内，拒绝数据库文件符号链接。SQLite 使用独立连接、BEGIN IMMEDIATE、foreign_keys、busy_timeout 和 synchronous=FULL；部署范围为单实例开发。

MySQL 由数据库管理员一次性创建专用数据库并配置可访问它的账号。数据库名不要求固定前缀，只允许 1～56 位小写字母、数字和下划线，例如 `lens_harness`；账户名不限制前缀或格式，用户名与密码均不能为空。`store.identity` 是部署级数据库身份，首次初始化自动写入库，之后继续匹配校验。服务需要在本库执行 SELECT/INSERT/UPDATE/DELETE/CREATE/INDEX/REFERENCES/ALTER。Harness 不查询 `SHOW GRANTS`，也不因账号具备全局、跨库或角色授权而拒绝连接；实际操作权限由 MySQL 校验。账号配置在同一个 `harness.properties` 中，由服务完成建表和结构自检。

```properties
store.enabled=true
store.dialect=mysql
store.database=lens_harness
store.identity=replace-with-private-random-store-identity
store.mysql.host=db.example.internal
store.mysql.port=3306
store.mysql.user=harness_runtime
store.mysql.password=replace-in-private-properties-only
```

MySQL 统一使用 `common` 的 `MySQLStorage` 连接池，连接参数与其他服务模块一致（当前为 `useSSL=false`、`allowPublicKeyRetrieval=true`），Harness 不再单独拼装 JDBC URL 或强制 `VERIFY_IDENTITY`，无需配置 `store.mysql.loopbackDevelopment`。每次操作借用池内连接，在同一连接上执行账本事务，关闭逻辑连接时回滚未完成的事务、恢复连接状态并归还池；清理失败的连接直接丢弃。服务停止或启动失败时关闭当前实例的连接池。凭据仍保存在实例私有配置中，不交给 Python worker。

Harness 专用池以 READ COMMITTED、手动提交为默认状态，借还连接时保留该默认值，避免每个短事务重复切换隔离级别和自动提交。JDBC 驱动使用本地会话/事务状态跳过重复状态查询和已提交事务的空回滚；会话状态变更须通过 JDBC 方法，禁止用原始 SET 语句绕过驱动状态。事务连接关闭自动重连，断线直接失败并由账本保留提交结果未知语义。其他服务未设置这些连接默认值时沿用原行为。

数据库构建统一由服务启动触发。启动自检在 SQLite 写事务或 MySQL GET_LOCK 下串行执行，防止多个 JVM 重复建表；已存在对象检查列类型、默认值、主键、唯一约束、外键和索引。`harness_store_identity` 保存部署身份及当前结构摘要，`harness_tenant` 保存租户初始化时间及模板摘要。外来表、结构冲突或身份/摘要不匹配会拒绝启动，不会删除或重建业务数据。

MySQL DDL 独立提交，启动先写入数据库身份，再逐项检查和创建缺失对象；中断后重启继续完成。SQLite 失败回滚整个结构事务。

MySQL 建表统一显式指定 `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin`，保证字符串外键两端的字符集和排序规则一致。旧版部分表继承数据库默认排序规则，可能在创建 `harness_inference` 等表时失败；升级后，启动仅兼容该已知旧版结构摘要，在核对部署身份和已有结构后继续补建，完整结构校验通过才更新摘要。已有表和数据保留，doctor 和存储校验 API 仍只接受当前结构摘要。

## 租户首次访问

在同一个 `harness.properties` 中配置：

```properties
execution.enabled=true
execution.tenant.templates=./config/harness-tenant
```

`harness-tenant/default.json` 只包含默认技能、权限和业务配额。模型、运行时、工具集和执行预算位于独立的 `harness-execution/`，不会写入租户配置表。两个目录在启动时分别校验并固定快照，混入模型或执行器配置的租户模板会拒绝启动。

通过 Cube token 和基本参数校验后，服务按 token.domain 检查租户，在同一事务内创建一份 policy、`policy/default` 绑定和初始化记录。唯一键和事务锁处理多请求、多 JVM 并发；失败全部回滚，可直接重试。无效 token 不初始化租户。

修改租户默认策略只影响尚未初始化的租户；已有租户的技能、权限和业务配额通过新 policy 版本及 CAS 绑定管理。修改服务器模型或执行器后重启，新任务按请求选择或采用新的默认值，已有 run 保留创建时的完整快照。`POST /runs` 可指定 model、runtime、skills，不支持 tools；skills 省略为全部获授权且兼容的技能，空数组表示禁用技能。有效工具由服务端计算并固定到 selection.tools。GET `/task-profiles` 查询当前用户可用目录，不再使用 taskProfileId。

## 权威数据和提交语义

- `harness_run/lease` 保存状态、version、eventSeq、owner、数据库时钟租约及递增 fencing。所有 owner 写入验证租约；CAS 检查 UPDATE 的 affectedRows。renew 不推进业务版本。接管不会自动重发旧 attempt。
- `harness_round/tool_call` 保存固定 intent、参数摘要、原 fence、attempt 和不可变结果。旧 owner 回调拒绝；新 owner 可核验原 intent/hash/fence 后对账历史证据。未确认 attempt 存在时拒绝盲目重试。
- `harness_request` 将 tenant、subject、operation、target、key 和载荷摘要绑定，保存原始回执。同载荷返回原回执，冲突拒绝。当前不清理幂等记录，保留不短于 run 生命周期和 24 小时。
- `harness_event/outbox` 与状态同事务；每次推进一条 event 和稳定 messageId 的发送意图。没有推送通知时仍能轮询恢复。Outbox claim 也有租约/fence，失败重试；成功发送后丢 ACK 允许重送。跨 run 不承诺全局顺序，消费者按 runVersion/eventSeq 处理顺序。
- `harness_inbox` 将接收去重与**同数据库**业务效果合并提交；外部效果需 Runner journal/Broker。`dispatch` 的 Sender 仅在接收方持久接收后成功返回；实际 model/runner 发送仍须由 Coordinator/Broker 做当前 fence、权限和状态准入。持久的旧 intent 不是重新执行授权。
- `harness_result` 每 run 唯一。终态结果、可选实际 usage、事件和 Outbox 同事务提交；不确定的提交结果必须按幂等键/intent 查询和重试，不能另建操作。存储方法在事务提交后才返回，HTTP 创建入口等待提交后返回 202。
- `harness_usage` 分列估算和实际；`harness_usage_adjustment` 以 round/attempt/evidenceId 去重，并用 expectedRevision 防止迟到修正覆盖新值。实际值替换该 attempt 的总量，汇总不重复累加；只有估算时为 provisional。终态后可由当前 owner 对账，不重开结果。

`submitControl` 仅记录 CAS 控制意图和幂等回执；`requestCompensation` 记录绑定原 intent 的补偿/对账义务。控制接口决定 wait/approval/取消策略，Broker 负责外部执行与对账。存储方法本身不会执行外部效果。

恢复使用 run、intents、事件、控制回执和未发送 Outbox，不依赖 Trace。`recover` 按 tenant 分页返回过期 owner 的非终态 run，以及执行/usage 未结算的终态 run；调用方通过 tenant+subject 继续读取。事件分页明确拒绝错误游标，缺失区间返回 EVENT_GAP；当前不自动删除事件。

普通持久化载荷的 UTF-8 JSON 上限为 64 KiB。用户输入和问题事件（run.created、message.accepted、control.resume、conversation.history、run.waiting_input、interaction.requested）及已确认 round 结果上限为 256 KiB，终态结果信封上限为 1 MiB，以容纳契约允许的中文输入、结构化问题和报告封装；工具结果保持原上限。Outbox 按事件上限另留 JSON 字符串转义与信封空间。HTTP 事件页与消息页按约 512 KiB 聚合，游标只推进实际返回的数据。这些边界不修改表结构，模型上下文仍受其独立预算约束。

## 持久 Task 与加性迁移

`harness_task` 保存总体目标、输入修订、计划版本、租约/fence、期限及验收结果。`harness_task_subgoal` 保存依赖、能力、验收条件、恢复次数及当前 run。`harness_task_plan` 保存各计划版本和规范化指纹，`harness_task_evidence` 保存来源 run、intent、resultHash、效果状态、输入修订与引用，`harness_task_usage` 累计全部 child run 的预算与实际用量。

`harness_task_stage` 固定任务阶段模型作业，`harness_task_run` 以 task/subgoal/planVersion/generation 绑定唯一 child run，`harness_task_event` 提供任务级有序事件及游标。`harness_run` 新增 task_id、subgoal_id、plan_version。创建 child run、固定配置和绑定 generation 在同一事务中提交，扫描恢复重放原创建键。

`harness_external_execution` 保存 job/session 的 executionRef、provider、实例 incarnation、请求摘要、事件游标、下次唤醒时间、租约及物理结论。取消与迟到结果继续对账原记录。未知效果保留隔离和预算预留。

StoreBootstrap 对 SQLite/MySQL 执行同一套加性结构升级，保留已有 run、事件和策略。已知旧结构在身份与结构校验通过后补列、补表，旧 run 回填为 `single-run` Task。回填沿用原 run 状态与 `not-inferred` 完成结论。已有 tenant policy 通过 `RuntimeAdmin enable-tasks <expectedPolicyBindingVersion>` 发布带 taskLimits 的新版本并 CAS 切换绑定，原权限、技能及配额继续保留。新租户从当前模板初始化。具体命令见[部署说明](BUSINESS-DEPLOYMENT.md#长任务部署与人工运行)。

Task 事件与状态在同一事务追加。总体预算预留随原 run intent 同事务提交，跨 child run 单调累计。任务文件 pin 覆盖执行期限及终态后 24 小时，文件根身份、来源权限、内容摘要和清理墓碑沿用原规则。

## 工具调度与执行证据

工具调度保存 runner identity、tool job、durable revocation 和 Broker exchange。unknown 执行不删除、不重执行；已保存结果可重放回执。部署和保留策略见 [TOOLS.md](TOOLS.md)。

## 交互控制与文件生命周期

等待、控制回执、文件/root 身份、pin、策略及删除墓碑均保存在任务账本中，启动自动建表。控制/文件接口和默认 TTL 见 [CONTROL-FILES.md](CONTROL-FILES.md)。

## 轨迹、反馈与扩展执行证据

任务账本保存追加式反馈、事件状态投影、模型/工具/推理阶段时间及物理完成证据。关闭 Trace 不删恢复账本。参见 [TRACE.md](TRACE.md) 及工作区 `skill/harness-extensions/README.md`。Python Firecracker 执行器与 Runner 分别记录物理完成，重启只对账或清理本单元 unknown 实例，不重发代码；物理证据齐全才释放容量。
