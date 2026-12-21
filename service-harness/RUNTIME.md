# Harness 技能包、配置与上下文

运行时把租户的技能、权限、业务配额与请求选择的服务器模型、执行器分别解析，然后固定到每个 run。请求省略模型或执行器时使用服务器默认值，模型、执行器和工具白名单不属于租户配置。资源包、配置及任务账本共用专用数据库；模型执行见 [EXECUTION.md](EXECUTION.md)，租户默认 JSON 的全部字段见[配置文档](config/harness-tenant/README.md)。

## 仓库与工作区

先按 [STORE.md](STORE.md) 启用存储。资源仓库和工作区使用独立根目录，分别绑定 identity 与总字节配额，路径按服务工作目录解析。首次初始化要求空目录或匹配的身份标记；拒绝符号链接、越界真实路径及无标记的非空目录。

每个根使用 JVM 锁和 OS 文件锁，写入采用临时文件、force 和原子移动。失败遗留内容计入配额。包仓库当前保守保留内容及引用，不自动 GC；输入、产物和 Runner 过程文件另按 [CONTROL-FILES.md](CONTROL-FILES.md) 清理。unknown 工作区、journal 和未决证据不能手工清空。

## 技能包与发布

作者示例位于工作区 `skill/harness-packages/`。包包含 `manifest.json`、`SKILL.md`、`dependencies.lock.json` 及完整文件白名单；manifest 使用 `schemaVersion=6`，固定文件 SHA256、长度、role 和媒体类型。release digest 为规范化 manifest 的 SHA256。只接受声明的本地 schema、锁定的 ready 依赖；可执行工具在创建任务时核对服务器的协议能力，不下载远程依赖或读取未声明文件。

资源包默认 `resources-only`，不执行脚本。ZIP 最多 65 项、每项 256 KiB、总解压 2 MiB、压缩包 8 MiB，超过 1 KiB 的项压缩比不超过 100。拒绝路径穿越、绝对路径、反斜线、重复/大小写冲突、设备名、symlink/special attrs、目录项、加密及不支持的格式。可信可执行工具另受 64 KiB 包上限与显式授权约束，见 [TOOLS.md](TOOLS.md)。

仅 `SKILL.md` 正文作为技能说明加载，旁边的脚本或引用文件不会自动读取、执行。资源须由工具显式读取；模型输出代码也不自动运行。

## 离线管理 CLI

管理命令使用 JDK 8。先启动服务完成建表，管理配置填入同一数据库的 `store.*`，再增加以下配置：

```properties
runtime.tenant=tenant-a
runtime.actor=release-admin
runtime.repository.root=C:/private/harness-packages
runtime.repository.identity=tenant-a-package-root
runtime.repository.maxBytes=104857600
runtime.allowUnsignedLocal=false
runtime.source=private-registry
runtime.signer.author-key=REPLACE_WITH_PUBLIC_KEY_BASE64
```

`runtime.tenant` 必须对应业务用户 token.domain；仓库路径、identity 应与服务运行时使用的仓库一致。signer 值为 X.509 DER 公钥的 Base64，来源由管理员提供。

```powershell
# Windows classpath 分隔符为 ;，Linux 改用 :。profile 命令只发布 kind=policy 的租户业务策略。模型/运行时直接配置在服务器 harness-execution 目录。
java -cp '<harness.jar>;<dependencies/*>' cube.service.harness.runtime.RuntimeAdmin C:/private/admin.properties profile C:/author/tenant-policy.json
java -cp '<harness.jar>;<dependencies/*>' cube.service.harness.runtime.RuntimeAdmin C:/private/admin.properties validate C:/author/package.zip
java -cp '<harness.jar>;<dependencies/*>' cube.service.harness.runtime.RuntimeAdmin C:/private/admin.properties upload C:/author/package.zip author-key C:/author/signature.txt
java -cp '<harness.jar>;<dependencies/*>' cube.service.harness.runtime.RuntimeAdmin C:/private/admin.properties bind skill example/resource-guide <digest> 0
java -cp '<harness.jar>;<dependencies/*>' cube.service.harness.runtime.RuntimeAdmin C:/private/admin.properties bind policy default default@2 1
```

签名算法为 `SHA256withRSA`，签署 64 字节 ASCII release digest；签名文件保存 Base64。首次 provenance 保存签名、公钥 ID、可信 actor/source 和依赖摘要，同 digest 再发布不覆盖。仅本地作者开发可设置 `runtime.allowUnsignedLocal=true` 且 `runtime.source=local-author`，upload 才可省略签名参数。

`bind <skill|policy> <name> <target> <expectedVersion>` 原子 CAS：首次 expectedVersion=0，已有绑定填写当前版本。`export <digest> <新ZIP路径>` 导出固定内容。`lifecycle <digest> <expectedVersion> <ready|draining|retired>` 管理生命周期；draining 阻止新 run，已有 run 可继续读取固定内容。run 引用、active skill 或未 retired 依赖会阻止 retirement；retired 不可恢复，内容不自动删除。回退可 bind 到仍 ready 的旧版本。

## 固定配置与权限

租户 policy 由封闭 schema 校验，同 kind/id/version 的异内容拒绝。新 run 在事务内解析 policy/default，固定获准技能、权限和业务限额；模型、运行时、工具集、上下文和执行参数从服务器 ExecutionProfiles 读取。服务器切换模型/执行器不修改任何租户记录。幂等重试即使服务器配置或租户策略已切换也返回原 run。

run 的权限是租户策略声明、可信身份授权和平台/固定 release 声明的交集；业务工具还须匹配部署端 provider 的权限、schema 和范围。`skill.activate` 仅激活已固定技能，不扩张权限；同名技能的多个 release 不可同时固定。包内工具名须处于技能命名空间。

资源能力为 `skill.list/activate`、`resource.list/read/search`。每次调用复查租户、用户、权限、激活状态和固定 release；自定义资源工具只读 manifest 固定路径，验证输出 schema，不运行代码。read 按 Unicode codepoint 分页，limit 最多 8192，返回 release/path/sha256/handle/nextOffset；search 为有界字面量检索。

模型输入中的 `platform:resource-directory` 列出本 run 固定且获准的 skill/release；只有已激活并具有读取权限的技能才显示资源路径。使用目录中的完整 release/path 配对；`resource.read` 在读取前校验配对。路径不属于所选 release 时，返回 `RESOURCE_NOT_FOUND` 及当前授权目录中同路径的候选，不自动重定向，也不扩张授权。

工作区租约绑定数据库时钟、owner/fence 和 run 租约，每次读写重验，受 RuntimeProfile 的字节/文件数与根总配额限制。只有 executionSettlement=confirmed 才可 release；unknown 保留工作区，旧 owner 不能在接管后继续写入。

## 上下文数据流与预算

启用 `contextPolicy.taskState` 时，每轮从同事务读取的事件、意图、已确认结果和模型修复回执导出 `task-state-v2`。其中 workingMemory 保存用户原输入/纠正的事件及摘要、确认字段、查询路线、同参数错误的后续修正、回读覆盖范围和未决分页依赖；不推断任务完成。事实视图有界且携带原 intent/resultHash，完整用户指令始终单独保留。预算、授权和执行元数据为平台事实，工具字段以 user 数据注入。生命周期仍由 Coordinator 按数据库时间执行。

可选 `historyWindow` 仅移除较早且完整确认的 assistant/tool 调用组，保留全部用户输入、待决执行和最后若干完整组。snapshot 的 `historySelection` 记录索引和摘要，完整 facts 与原账本不删改。索引只含 intent、工具名、状态和摘要，不能替代原始观测；`context.read_result(intent,offset,limit)` 按 Unicode codepoint 分页读取本 run 已确认工具结果的规范 JSON，返回原 resultHash、totalCodePoints、nextOffset；参数范围为 offset≥0、limit=1..8192。原结果中的引用、覆盖、cursor 和答案可完整恢复。此工具复用 resource.read 权限，校验租户、属主和固定工具选择，拒绝未确认结果与跨 run 句柄，不重执行工具。未获授权回读时保留原完整历史。

默认修订 3 启用 `adaptiveHistory`：预算充足时保留全部完整组，达到高水位后逐组归档，保留最新组、当前回读会话、未消费 nextCursor 和它们通过完整类型句柄引用的证据闭包。nextCursor 只表示分页执行顺序，不形成前页正文的递归依赖；成功消费后可归档前页，其他证据句柄的依赖继续保留。恢复同一 intent/resultHash 的回读时，即使中间穿插其他工具，也恢复并保留该来源的早期页；selector 选择与原文分页分别识别。`historySelection.pinned` 记录保留理由，system 账本元数据使用计数及完整 facts 摘要，避免重复装载。未决组与调用/结果配对不拆散。旧固定 historyWindow 行为仍可单独使用。

`workingMemory.readingSessions` 的 ranges/complete/nextOffset 表示账本中已经取回的原文覆盖；visibleRanges/visibleContiguousCodePoints/visibleComplete/visibleNextOffset 表示当前模型消息中可拼接的覆盖。历史读取完成不表示全部原文仍在当前上下文中。可见范围在每次选择历史后重新计入预算。

回读可增加 `selector`，按 RFC 6901 JSON Pointer 在原结果解码后的 dataJson 内选择完整字段或记录，例如 `{"intent":"p0/1","offset":0,"limit":1024,"selector":"/records/0"}`。返回 `encoding=tool-result-selection-json-v1`、原 resultHash、selector、selectedHash、complete=true 和完整 value。选择值超过 limit（codepoint）、路径无效或不存在时拒绝，不返回部分对象；可收窄 selector 或使用原有分页。两种回读编码在 Java/Python 的模型视图中均保持原值。

归档历史同时可附带有界的确定性字段摘录（如答案、覆盖、计数及分页句柄），最多八项、合计 4096 字节，明确标记 partialProjection。只保留原值，不生成事实结论，也不保留部分数组。摘录作为 user 数据消息注入，不提升为系统规则；完整观察仍以原 resultHash 对应账本为准。

可选 `skillWindow` 按最近账本访问优先选择 active SKILL 首页，固定资源目录仍提供全部获授权句柄，显式资料读取不受首页数量限制。配置字段、缺省行为与模型预算扩展见[执行配置](config/harness-execution/README.md)。

`context.read_result` 的页已由 limit 限定，dataJson 不再参与文本提取或预算对折；整页 text 与 nextOffset 保持一致。Python 适配器也保留 `encoding=tool-result-json-v1` 的 text 原始字符串，即使单页恰好可解析为 JSON，仍按原 codepoint 流续读拼接。建议 limit=1024；整页无法装入上下文时明确拒绝，不静默跳过原始证据。

`ContextEngine` 从 run 的固定配置、原始任务、已授权资源句柄和账本读取上下文，按执行意图顺序重建消息。proposalId、tool、argumentsJson 与结果必须配对；未决 round/proposal/call 记录到 snapshot，存在未决执行时拒绝发送新的模型输入。

system 消息来自固定平台规则、权限和账本事实；技能资料为 user 数据，工具输出为 tool 数据。实际工具权限由 Java 在调用前再次校验。

JSON 模型适配将已确认的 assistant 历史序列化为原决策 schema，不把资料来源的 data/provenance 包装示范成模型输出格式。权威账本保留来源，资料和工具数据仍按来源包装；新输出继续经过原严格决策与工具参数校验，不能用去壳解析接受无效决策。

原生工具使用稳定别名，description 始终带真实工具名以便与 SKILL 对应。JSON 适配只展示 name/description/parameters；工具结果的内嵌 `*Json` 和 JSON 资源正文在阅读视图中解析为结构，账本仍保存原始字符串。外层 calls[].argumentsJson 序列化整个工具参数对象；如该工具还有 argumentsJson，它只序列化连接器参数。有限修复反馈携带工具名、参数路径、校验类型和必需字段，继续严格拒绝坏参数。

显式启用 fixed-patrol-v1 的工作流可由安装的 guard 提供受约束规划视图；ContextEngine 只缩小已授权工具集合，并把固定连接器 schema、完整双层序列化示例纳入同一快照和预算。宿主提案持久记录为 workflow.binding，来源为 host:fixed-patrol-v1；它们复用普通 call intent、审批和回执。旧包及默认 CompletionGuard 不启用此路径。源授权撤销、配置不匹配、重复页、循环 cursor、无进展或越界均停止，不制造模型轮次或确认事实。

上下文策略使用 `context-v1` / `extractive-v1`；java-inference 的预算版本为 `transport-bytes`，scripted 为 `full-json-bytes-v1`。模型按 tokenizer/template 的 ID、版本及 adapter/nativeTools 匹配，adapter 摘要由安装契约计算；model profile 的 tokenizer/template 只填写 ID 和版本。渲染为 `harness-json-template-v1` 前缀加完整规范化请求；预算包含 messages、工具完整 schema、响应 schema、模板开销和 outputReserve，并另检查 maxInputBytes。字节计数不等于远端模型真实 token 用量。

在线模型另用共享 `openai-wire-v1` 渲染器计量 Python 最终发送的 messages/tools、工具说明和参数示例，通过 wireDigest 校验两端一致性。默认模型输入上限为 128 KiB，最高 256 KiB；实际派发同时受 model profile、worker 声明、完整信封和 Java/Python 传输上限约束，组装时预留 Coordinator 增补空间。默认从扣除输出/修复预留的可用预算的 80% 提前触发，尽量压到 60%；检查点保存 sourceLimits 与归档证据，下一轮不自动重新扩张。探测低水位时保存首个满足硬预算的候选；最低可达视图仍超过软目标时恢复该候选并记录 targetUnreachable=true，避免耗尽正文额度。恢复同时还原资源游标。硬限制无法满足则拒绝。

先按 maxSourceChars 提取资源与工具文本，压力下归档可移除的完整组，再确定性缩短保留来源的正文。合法工具 dataJson 使用 `structured-json-v1`：保留 JSON 结构、数组覆盖、完整 Ref/Id/cursor/version/hash、URL/URI、source/location/fileCode、release/path、answer/response 和未知字段字符串，递归处理内嵌 JSON；只缩短 text/content/snippet/description 等显式正文。只有已确认来源为 resource.read 且 offset/nextOffset 为有效整数的根结果，才在可见 text 变化时修正 nextOffset，并保留非空正文至少一个 codepoint。普通业务对象及嵌套对象不因同名字段而改写游标。原任务、权限、调用参数、schema、pending 与原始账本不改写。审计记录实际 retainedCodePoints 和正文额度 textAllowanceCodePoints。

可选 `semanticSummary` 默认关闭。启用后从已归档原始证据的有界视图生成 progress/decisions/constraints/nextSteps 与证据引用；原用户输入、事件范围、来源清单和模型版本绑定在摘要中。仅实际安排摘要请求时，按完整来源包装上限的双重 JSON 转义开销及消息外壳预留注入空间；实际响应加入最终请求后仍经 Java 准入复核。摘要走现有持久推理队列，最多每 run 一次（可配置 1..2），独立计 usage；Java 以实际响应重建并核验引用，不接受 worker 自报来源。恢复时只复用用户输入及证据仍匹配的摘要，并以 user 数据注入；不连续总结旧摘要。摘要失败可回退确定性状态，未知执行不继续发起决策。原文、权限和完成检查继续来自各自权威入口。

snapshot 保存 configDigest、固定任务/权限、执行事实、pending、压缩记录、模型 request、精确 rendered、模板及预算。checkpoint 在同一事务中校验 owner、CAS、basisVersion 和配置绑定，并提交事件/Outbox。restore 重验授权、摘要及模板，重建相同输入字节；是否允许再次执行仍由 Coordinator 根据当前状态和 fence 判断。

snapshot 的 `budgetMeasurement` 区分字节估算和服务器已注册计数器；`inputTokens` 在字节模式下不代表远端实际 token。实际请求由 `InferenceStore` 在身份、固定 profile 和幂等校验后、入队前复核，包括摘要注入及格式修复。超限持久保存 `INFERENCE_CONTEXT_BUDGET_EXCEEDED`、actual_finished=1 和未派发证据；原 attempt 同摘要幂等回放，不同摘要拒绝。只有这类预算拒绝允许最多两次新 attempt：先撤掉本轮可选摘要，后续再缩短正文，保留引用、参数和完整回读；两次仍失败则结束。本地 maxWireBytes 超限时可在首次派发前省略摘要。预算拒绝零 usage，摘要和正常请求按实际响应累计，摘要及预算拒绝均不计格式修复。unknown 不重试。
