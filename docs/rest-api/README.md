# 文档说明

REST API 文档中的 dispatcher 业务请求示例统一使用 `http://211.157.179.37:7010`；其他服务地址的主机统一使用 `211.157.179.37`，协议、端口和路径按实际服务保留。新增或更新示例时遵循此约定。

## 认证与响应格式

接入前先取得 Cube 用户令牌。各接口的路径参数或请求头说明了令牌的传递方式；频道、文件和任务 ID 使用接口返回的实际值。

- AIGC、触点、CV、风控及专项检测等接口直接返回业务 JSON。例如 `POST /aigc/channel/:token` 返回的 `code` 是频道码；专项检测的目标信息位于 `resultPayload`。失败时先判断 HTTP 状态码，再按具体接口读取错误信息；部分接口的响应体可能为空。
- 森林接口 `/aigc/forest/*` 返回 `{"code":0,"data":{...}}`，从 `data.resultPayload` 读取检测或分割结果，能力查询的数据位于 `data`。失败时读取 HTTP 状态码、非零 `code` 和 `data.message`。
- Harness `/harness/v1/*` 使用 `Authorization: Bearer <Cube Token>`，成功直接返回任务、文件等 JSON 对象，失败返回 `errorCode`、`requestId` 和 `retryable`；下载和 SSE 按对应内容类型读取。
- 兼容接口 `/v1/*` 使用 OpenAI 或 Claude 的认证、响应及错误格式，具体见 [兼容接口](output/index.html#api-Compatibility)。

### 文件接口的响应外壳

`/filestorage/operation/*` 与文件上传接口默认返回 `{sn,name,data}` 外壳（`data` 内才是业务数据）。请求头 `x-baize-api-version: v1` 时改为直接返回业务数据；令牌可通过请求头 `x-baize-api-token` 传入而不写在请求体里。文件下载直接返回二进制内容。`/filestorage/operation/` 下的操作按 URL 后缀区分：`/list`、`/find`、`/delete`、`/modify`。

### 用量查询的用户归属

`GET /aigc/usage/:token?cid=<Contact ID>` 只允许查询当前 Token 自身触点的旧累计用量，`cid` 必须为正整数且与 Token 关联的 Contact ID 一致。可先调用 `GET /contact/get/:token?code=<同一个 Token>`，将响应的 `id` 用作 `cid`；查询其他触点时使用该触点自己的 Token，管理员跨用户查询使用 Console「AI 用量」。

当前 Token 与 `cid` 不匹配也会返回 HTTP 400 和 `SERVER_FAILURE`，应先核对归属及令牌有效期，再排查服务故障。HTTP 200 且 `total=0`、`usages=[]` 是正常的空结果。完整参数和错误示例见 [查询用户用量](output/index.html#api-Data_Management-查询用户用量)，Console 账单与旧累计用量的区别见 [AI 用量说明](../ai-usage.md#业务-rest-用量查询)。

## 常见接入流程

接口中的令牌、频道码、文件码和任务序号均为示例值，调用时使用实际返回值。已上传的 Cube 文件使用 64 字符文件码。支持媒体 URL 的接口也可使用服务端能访问的 URL。请求体为 JSON 时设置 `Content-Type: application/json`。URL 查询值中的中文、空格等字符应编码。若令牌关联了设备，后续请求携带相同的 `x-baize-api-device` 与 `x-baize-api-platform`。

| 场景 | 建议调用顺序 | 读取结果 |
| --- | --- | --- |
| 语音转写或说话者分析 | 上传音频 → 提交任务 → 保存 `queryCode` → 以 `qc` 查询 | `stateCode=0` 后读取 `result`；`7` 时继续等待。 |
| 语音情绪识别 | 上传音频 → 提交文件码 → 使用原文件码 `fc` 查询 | `result.emotion` 与 `result.score`。 |
| 文件处理 | 二进制上传 → 保存 `data.fileCode` → 提交自然语言处理指令 → 以任务 `sn` 查询 → 下载生成文件 | `state=0` 后读取 `result.answerFileLabels`；下载响应按二进制保存。 |
| 知识库问答 | 查询库名 → 上传并导入资料 → 等待导入完成 → 创建频道 → 提问 | 异步模式用相同 `channel` 与 `base` 查询，`code=0` 后读取 `result.record.answer` 与 `result.sources`。 |
| 量表测评 | 查询量表清单 → 生成量表实例 → 展示全部题目 → 提交作答 → 生成报告 → 查询报告 | 量表实例 `sn` 用于答题；生成报告返回的报告 `sn` 用于报告查询。 |
| 模板或综合测评 | 上传绘画 → 提交对应主题与受测信息 → 保存生成任务 `sn` → 调用同类型查询接口 | `state=0` 后展示返回的段落、章节等内容。 |
| 条形码与风控 | 条码识别先上传图片；风控修改先查询当前 `mask` | 条码遍历 `result[].barcodes[]`；风控把查询值作为 `originalMask`，按需设置或解除布尔限制项。 |

异步接口返回 HTTP 200 可能仅表示受理成功。请使用各接口规定的业务状态字段判断是否完成，处理中间隔数秒重查，失败后按接口的错误说明处理。不同模块的 `code`、`state`、`stateCode` 含义以各自文档为准，不共用一套判断规则。

## GeneratingImage 文生图

文生图统一由 `GeneratingImage` 单元处理，使用频道保存异步任务状态。先创建指定单元的频道，再提交提示词。下面示例使用 dispatcher 地址和占位 Token，调用时替换为实际值。

```bash
BASE='http://211.157.179.37:7010'
TOKEN='<Cube Token>'

curl -sS -X POST "$BASE/aigc/channel/$TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"participant":"image-client","unit":"GeneratingImage"}'
```

保存返回的 `code` 作为频道码。提交可以省略图片选项，让 Python 单元使用配置默认值，也可以显式指定四个整数选项。

```bash
CHANNEL='<channel code>'
curl -sS -X POST "$BASE/aigc/text2image/$TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "channel":"'"$CHANNEL"'",
    "content":"一座被晨雾包围的山间木屋，电影感光线",
    "option":{"width":1024,"height":1024,"numInferenceSteps":8,"seed":4294967295}
  }'
```

成功受理返回 HTTP 200，并包含 `code`、`processing`、`lastMetaSn` 和 `imageTask`。`imageTask.status` 依次可能为 `queued`、`running`、`succeeded` 或 `failed`。保存 `imageTask.sn`，每隔数秒查询频道。

```bash
curl -sS "$BASE/aigc/channel/$TOKEN?cc=$CHANNEL"
```

`succeeded` 时，只有 `lastRecord.sn` 与提交返回的 SN 相同才是本次结果。图片从 `lastRecord.resultPayload.images[].fileLabel` 读取。文件标签中的 `fileURL` 或 `fileSecureURL` 可直接下载图片，服务端也支持 `/filestorage/file/?token=<Token>&fc=<fileCode>`。`resultPayload.parameters` 保存 Python 返回的完整生效参数，图片项保存实际宽度、高度和 seed。

完整的受理和生成成功 JSON 示例见 [文生图异步任务](output/index.html#api-Natural_Language_Processing-文生图异步任务)。顶层 `code` 是频道码，`imageTask.stateCode=0` 和 `imageTask.status="succeeded"` 表示生成成功。`lastRecord.answerFileLabels` 与兼容字段 `lastRecord.fileLabels` 同步包含生成图片的文件标签。

`failed` 时读取 `imageTask.stateCode`。失败任务仍保留在频道内存中，频道释放后或 Java service 重启后不能继续查询。频道只展示最近一次图像任务，连续任务必须用各自提交返回的 SN 区分结果。调用停止频道会结束 Java 等待并发布失败终态，Python 推理仍遵循自己的执行和超时机制。

HTTP 错误按以下规则处理。400 表示参数或图片选项非法，401 表示 Token 缺失、无效或过期，403 表示 Token 不属于频道，404 表示频道不存在，429 表示频道正忙，503 表示 service 或 GeneratingImage 单元未就绪，504 表示 Java 在受理窗口内未收到 service 应答。错误 JSON 的 `error.code` 保留 AIGC 状态码。宽高必须是 16 的倍数，seed 必须为 `0..4294967295` 的整数，像素总量和模型限制由 Python 单元校验。

部署时需要同步更新 Java 产物 `cube-common-3.0.jar`、`cube-service-3.0.jar` 和 `cube-dispatcher-3.0.jar`，以及 Python 工程的 GeneratingImage 单元、模型运行库、模型文件和配置。Python 配置至少包括 `unit.generating_image=True`、模型路径、原生运行库路径、`width`、`height`、`num_inference_steps`、`max_pixels`、`timeout_seconds` 和可写的 `tmp_path`。Unit 目录必须包含 `generating-image.generate.v1`。Java service 与 Python Harness 可以多单元部署，dispatcher 会按能力和频道归属选择 service。

每个接口在「请求示例」的第一项提供一个完整的示例 URL。HTTP 方法见条目标题。将 URL 中的 `{token}`、`{runId}` 等占位符替换为实际值。路径、查询、请求体和请求头参数分别说明。根据能力选择对应的 JSON 示例，保留该场景所需的字段。GET 查询使用 URL 参数，上传文件使用原始字节。长报告和量表的响应示例保留代表性条目，实际界面应遍历全部返回数据。

## Harness 方案与接入

任务接口见 [Harness 任务 API](src/Harness.md)及生成站点；执行中补充、主动问答、游标恢复与后续任务见[互动方案](../../service-harness/INTERACTION.md)。配置和安装见[部署指南](../../service-harness/BUSINESS-DEPLOYMENT.md)，可直接运行的对话界面见[客户端](../../../harness/client/README.md)。接口源码以 `src/Harness.js` 为准，方案文档维护完整语义和使用边界。

PDF、图片、表格、报告、OCR 和音频转写复用 Input、任务和 Artifact 接口。参数和限制见[文件处理能力](../../service-harness/FILE-PROCESSING.md)，接入步骤见[教程](../../../tutorials/src/content/docs/reference/file-processing.md)。

## 专项检测 SpecializedDetection

专项检测用于识别图片、视频及实时画面中的火烟、通用物体和热成像目标。创建频道后，上传图片和视频文件以取得 64 位文件码，实时视频使用 RTSP(S) 地址。图片请求直接返回检测区域。视频会话在类别过滤后命中目标时向指定地址推送带检测框的 PNG 图片。

| 接口 | 用途 | 生成页面 |
| --- | --- | --- |
| `POST /specialized-detection/base/{token}` | 火烟、通用物体或热成像目标的图片检测 | [专项图片检测](output/index.html#api-SpecializedDetection-SpecializedDetectionImage) |
| `POST /specialized-detection/stream/{token}` | 视频文件或 RTSP(S) 后台检测，支持 `start/status/stop` | [专项视频后台会话](output/index.html#api-SpecializedDetection-SpecializedDetectionStream) |

图片检测和视频 `start` 请求都用 `input.option.profile` 选择检测方案。检测地面画面中的火焰和烟雾时用 `fire-smoke`，检测航拍画面时用 `uav-fire-smoke`。两种方案的类别均为 `fire`（0）和 `smoke`（1）。仅检测烟雾时可在 `input.option` 中传入 `"classes": ["smoke"]`。`thing` 检测通用物体。使用热成像方案前，向服务提供方确认可用范围。

| 热成像 profile | 适用画面 | 规范类别与编号 | 切片检测 |
| --- | --- | --- | --- |
| `thermal-imagery` | 地面灰度或伪彩热图 | 与 `thing` 共用基础类别表，例如 `person`（0）、`car`（2） | 整帧 |
| `uav-thermal-imagery` | 航拍热像 | `person`（0）、`car`（1）、`bicycle`（2）、`other vehicle`（3） | 服务支持时可设 `sliced=true` |

`classes` 是可选的类别过滤数组，元素使用规范英文类别名，例如 `["person","car"]`，重复项按首次出现顺序去重。省略 `classes` 时检测所选方案的全部可识别类别。null、空数组、错误类型及未知类别返回 400。类别过滤保留所选方案的原始编号，空 `refs` 表示未检出所选目标。 [完整类别表和图片请求示例](output/index.html#api-SpecializedDetection-SpecializedDetectionImage)

从图片响应或视频 PNG 元数据的 `resultPayload.refs` 读取检测结果。用 `content` 和 `classId` 区分类别，用 `boxes` 读取各个检测框及置信度。视频快照的 `parameters` 记录生效的置信度阈值、切片选项和类别过滤条件。参数或检测方案不受支持时返回 HTTP 400，服务繁忙时返回 429，服务暂不可用时返回 503。收到 429 或 503 时可稍后重试。

准备可接收 PNG 二进制的回调地址后，用 `start` 创建会话，保存 `streamId`。用 `status` 查询状态和进度，用 `stop` 结束会话。更改检测参数需停止后重新启动。回调使用 `X-VLM-Event-Id` 去重，从 PNG 的 `vlm_meta` 读取检测元数据。未收到回调时，可查询会话状态和回调统计。

`inferenceFps` 设置候选帧采样率上限，录像按播放时间推进。处理或等待期间可能跳过候选帧。`intervalSeconds` 从每次检测和相应回调投递结束后开始计时，投递包含可能的重试。单帧检测或回调失败后，会话继续处理后续候选帧。

完整图片请求、视频文件与 RTSP 请求、状态响应及回调解析示例见 [专项检测接口](output/index.html#api-SpecializedDetection)。

## 覆盖范围

本文档覆盖 dispatcher 的 AIGC 业务面，以及触点、文件、风控、CV、Forest、Harness 与 `/v1` 兼容层。

以下端点已在 dispatcher 注册，但**不在本文档范围内**（内部或半内部使用，无对外承诺）：`/hub/*`、`/robodroid/*`、`/ferry/gnosis/`、`/file/media/`、`/file/source/`、`/file/steganographic/`、`/sharing/`、`/doc/api/`、`/static/`、`/aigc/module/*`（`module.rest.enabled` 控制的兜底通道，默认关闭）。

以下端点属于业务面但尚未编写条目，需要时按源码补：`/aigc/chart/`（说话人视图）、`/aigc/cot/`、`/aigc/painting/label`、`/aigc/psychology/painting`、`/aigc/psychology/report/page`、`/aigc/psychology/report/remark`、`/aigc/psychology/report/state`、`/aigc/copilot/{apply,dispose,sheet}`、`/aigc/stream/{apply,stop,caption,strategy}`、`/aigc/speech/analysis`、`/aigc/speech/diarization/opt/`、`/aigc/facial/expression`、`/aigc/context/inference`、`/aigc/component/event`、`/aigc/queue/`、`/aigc/search/result/`、`/aigc/stop/`、`/aigc/knowledge/{doc,segment,backup,article,article/category,generate}`、`/app/{chat,change,config,customer,schedule,session,evaluate,inject,keepalive,membership,user/modify,user/profile,user/signout,verify,version,asciiart,emotion,wordcloud}`、`/cv/{object/detect,estimation/pose,estimation/hand,clippaper}`。

## 多模态图片与实时视频

单次图片、视频分析使用 [多模态数据推理](output/index.html#api-Multimodal-多模态数据推理)，实时 RTSP(S) 分析使用 [流式多模态推理](output/index.html#api-Multimodal-流式多模态推理)。先创建频道。单次分析可提供已上传的文件码或服务端可访问的 HTTP(S) 媒体 URL。实时分析直接提供 RTSP(S) 视频源地址。

| 模型 | 建议使用场景 | 读取结果 |
| --- | --- | --- |
| `OmniGround` | 在图片或实时监控画面上标出目标位置，例如定位截图里的按钮，或在出入口画面中标出行人和车辆。 | 图片的框和点从 `resultPayload.refs` 读取。实时画面从 `option.output.url` 查看。 |
| `OmniPerception` | 按描述查找或清点目标、读取指定区域的文字，或在监控命中后发送画面供复核。例如找屋顶水箱或读取设备铭牌。 | 单图读取 `answer` 和目标框。计数结果在 `answer` 中。实时命中通过 HTTP(S) 回调发送图片。 |
| `OmniVL` | 围绕一张或多张图片问答、对比巡检照片，也可梳理录像或分段记录出入口活动。 | 图片和录像分析读取 `answer`。实时片段通过 JSON 回调返回文字 `response`。 |
| `OmniMultimodal` | 根据照片回答问题、对比变化或整理记录，例如比较同一区域的基准图和待检图，找疑似新增的地面液渍。 | 读取 `answer`。 |

实时会话全部使用 POST：`start` → 保存字符串 `streamId` → `status` 确认状态 → 接收结果 → 按需 `update` → `stop` → `status` 确认 `stopped` 或 `failed`。查询和停止时 `input.content` 可省略或传 `""`，`input.files/history` 可省略或传 `[]`；控制请求的 `option` 仅接受 `operation`、`streamId`。沿用创建会话的用户身份、频道和模型，同一频道顺序发送控制请求。`sn` 是请求流水号，不能用来代替 `streamId`。

Omni 请求统一使用 `option.operation/task/parameters/output`，旧的平铺 `lang/mode/bboxList`、`callbackUrl/outputUrl` 以及 `detect/ground_gui` 等旧任务名不再支持。REST 的 `files` 接受已上传的文件码或服务端可访问的 HTTP(S) 媒体 URL。`content` 中的 URL 按提示词原样传递。

用 `OmniVL` 或 `OmniMultimodal` 做图片问答时，将一张或多张图片的文件码或 URL 放入 `input.files`。两种来源可混用，图片按数组顺序提供给模型。`OmniVL` 的单次请求可分析一组图片或一个视频。图片默认每个文件不超过 512 MiB，单次请求合计不超过 33177600 源像素。URL 下载还受文件存储的 50 MiB 上限约束。

OmniVL 视频文件默认不超过 512 MiB、3600 秒及 33177600 源像素，须有可用视频轨道和有限正时长。服务端默认最多抽取 32 帧，按比例缩小至不超过 1280×720；探测与解码共用默认 30 秒时限。实际限额由服务提供方配置，不能通过请求参数修改。视频不符时压缩、裁剪或转码后重新上传；繁忙时延迟重试。

OmniVL 与 OmniPerception 的 HTTP 回调在结果准备完成后异步发送，每个会话最多一个在途请求，并保留最新待发送结果。新结果会取消旧请求及其重试，中间结果可能被覆盖；`stop` 取消未完成回调，Perception 的 `update` 也使旧版本回调失效。回调不保证逐条送达或重启后补发；取消连接不能撤回接收端已执行的业务。按 OmniVL 的 `(streamId, sequence)` 或 Perception 的 `eventId` 持久化去重，保存成功后返回 2xx。默认每次尝试总时限 10 秒、最多 3 次（含首次），仅网络错误、408、429、5xx 重试，不跟随重定向；实际策略由服务提供方配置。

OmniPerception 只有命中目标时才发送 PNG，从 PNG 的 `vlm_meta` 读取 JSON。PNG 是按预算缩放后的分析画面，默认不超过 1920×1080，框坐标相对于该 PNG；默认超过 20 MiB 不推送。未命中时推理结束后至少等待 1 秒，命中后至少等待 `intervalSeconds` 秒再检测，HTTP 耗时不延长间隔。OmniVL 的回调包含实际推理使用的 `queryVersion`；非空短回答仍会发送，空回答按失败处理，不能视为“无变化”。

成功查询会话时返回 HTTP 200。用 `resultPayload.status` 判断会话状态。`starting` 表示会话已创建，`stopping` 仍需继续查询。OmniVL 的 `paused` 也是可恢复状态：`pauseReason=accountingUnavailable` 时暂停新的推理并重试用量处理；无 HTTP 回调且服务事件投递失败时为 `deliveryUnavailable`，保留一个已计算结果重试，不重复推理。继续查询 `status`，检查 `lastError`、`pendingResults`、`accountingFailures` 与 `eventFailures`。

未收到回调时结合 `pendingCallbacks`、`supersededCallbacks`（新结果替代或 Perception 更新失效）、`cancelledCallbacks`（停止取消）与 `callbackFailures` 判断；成功投递读取 OmniVL 的 `successfulCallbacks` 或 Perception 的 `postedFrames`。视频会因预算或积压丢帧，OmniVL 另提供 `bufferedBytes`、`peakBufferedBytes`、`droppedSegments` 和 `droppedFrames`。启动和控制请求应按各模型的字段限制分别构造，不要直接复用整份启动选项。

`idleTimeoutSeconds` 是实际生效的无画面时限，取节点配置与两个有效采样间隔的较大值。OmniGround、OmniPerception 和 OmniVL 从会话创建开始计时，包含探测和首帧等待。收到完整帧后从最近一次收帧时间起算，重连期间沿用当前的起算时间。`lastDataAt` 在首帧到达前为 `null`。

接口条目包含计数、区域描述、OCR、问答、未检出目标的应答，以及实时会话、暂停状态、回调统计和 PNG 元数据读取示例。单次推理接口的执行失败返回 HTTP 400，请求体解析失败返回 403，认证失败返回 401，响应体可能为空。实时接口的 POST 错误详情位于 `error`。HTTP 503 表示繁忙或服务暂不可用。OmniVL 启动返回 504 且带 `error.streamId` 时，用该 ID 查询状态再决定是否重新启动。

### 对比两张地面图片

对比地面水渍、油渍时，使用 `POST /multimodal/base/{token}`，将同一区域的干净基准图和待检图依次放入 `input.files`，并指定 `input.unit="OmniMultimodal"` 与 `input.option.task="understanding"`。如果原图是上下拼图，先裁成两张图片。示例提示词要求区分 `clean`、`suspected` 和 `uncertain`，返回内容是 `answer` 中的模型文本。客户端可尝试将这段文本解析为 JSON。双图请求、URL 示例及应答见 [多模态数据推理](output/index.html#api-Multimodal-多模态数据推理)。

## GUI 元素定位 OmniGround

使用 dispatcher 的 `POST /multimodal/base/{token}` 调用 `gui_grounding`，可在界面截图中定位按钮、输入框、图标等元素。先创建频道并取得频道码，将截图上传后的文件码或服务端可访问的图片 URL 放入 `input.files`，用 `input.content` 描述目标元素，指定 `input.unit="OmniGround"`、`input.option.task="gui_grounding"`。

`input.option.parameters.outputType` 默认为 `box`，从 `resultPayload.refs[].boxes` 读取边界框；设为 `point` 时，从 `resultPayload.refs[].points` 读取定位点。结果使用原图像素坐标，图片尺寸见 `resultPayload.width`、`resultPayload.height`。该接口直接返回业务 JSON；GUI 定位只返回位置，不执行点击或输入操作。

两种模式的完整请求及应答示例见 [多模态数据推理](output/index.html#api-Multimodal-多模态数据推理)。示例中的令牌、频道码和截图地址应替换为实际值。

## 森林场景 OmniForest

OmniForest 支持树冠检测和实例分割。选择下表中的 URL，等待本次请求直接返回结果。

| 接口 | OmniForest 动作 | 返回结果 |
| --- | --- | --- |
| `POST /aigc/forest/detect/{token}` | `detection` | 树冠数量和检测框。 [检测树冠](output/index.html#api-Forest-ForestDetect) |
| `POST /aigc/forest/segment/{token}` | `segment` | 树冠数量、检测框和多边形轮廓。 [分割树冠](output/index.html#api-Forest-ForestSegment) |

下列请求均使用 dispatcher 的业务 REST 地址。将示例中的地址和 `{token}` 替换为实际值。如果获取令牌时指定了设备信息，森林接口应携带对应的 `x-baize-api-device` 和 `x-baize-api-platform` 请求头。

### 第一步 - 查询森林能力

提交图片前，可查询当前的图片限制和可用状态。 [查询森林能力](output/index.html#api-Forest-ForestCapability)

森林接口统一返回 `{code,data}`。能力查询返回 HTTP `200` 且 `code=0` 时，从 `data` 读取以下字段。

| 字段 | 调用建议 |
| --- | --- |
| `providerStatuses` | 查找 `actions` 包含所选动作、`ready=true` 且 `availableCapacity>0` 的 OmniForest 实例。 |
| `formats`、`maxFiles` | 当前支持 JPEG、PNG。每次提交一张图片，多张图片分别处理。 |
| `maxBytes` | 单张图片的字节上限，默认 `20971520`（20 MiB）。 |
| `maxPixels` | 单张图片宽度乘以高度的上限，默认 `20000000`。 |
| `scoreThreshold` | 检测接口省略阈值时使用的默认值，通常为 `0.3`。分割接口使用分割模型配置的默认值。 |

查询结果反映收到响应时的状态。提交请求时仍需处理繁忙或暂不可用的应答。

### 第二步 - 上传并确认图片

以原始二进制流上传图片。 [上传文件数据](output/index.html#api-File_Processing-上传文件数据)

上传时将 `filename` 填为图片文件名，使用 `Content-Type: application/octet-stream`，正文发送图片字节。

上传接口默认使用 `{sn,name,data}` 外壳，从 `data.fileCode` 读取 64 位文件码。确认图片可查询后再提交。上传和推理使用同一用户、同一域的令牌。 [查找已上传的文件](output/index.html#api-File_Processing-查找已上传的文件)

### 第三步 - 提交树冠检测或分割

两个请求体只接受必填的 `fileCode` 和可选的 `scoreThreshold`。下面的示例使用同一张图片。调用时将示例文件码替换为上传接口返回的值。

检测树冠并使用默认阈值。

```json
{
    "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"
}
```

分割树冠并指定阈值。

```json
{
    "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
    "scoreThreshold": 0.3
}
```

阈值必须是 `0` 到 `1` 之间的数值，包含边界。首次调用可省略，使用对应动作的默认阈值。两条接口默认处理时限均为 60 秒。客户端和代理的超时应留出余量。

### 第四步 - 显示结果与处理失败

推理成功后，从 `data.resultPayload` 读取结果。

| 字段 | 用法 |
| --- | --- |
| `count` | 树冠数量。`count=0` 且 `refs=[]` 表示未检出树冠，仍是成功结果。 |
| `width`、`height` | 按 EXIF 方向校正后的图片宽高，单位为像素。显示图片时采用相同方向。 |
| `refs[].boxes[]` | 矩形框的 `(x1,y1)` 是左上角，`(x2,y2)` 是右下角。绘制时按图片的显示比例换算坐标。 |
| `refs[].polygons[]` | 分割返回的多边形，与同一区域的 `boxes[]` 按下标对应。`exterior` 是外环，`holes` 是内环列表，各环的首尾坐标相同。 |

失败时读取 HTTP 状态码和 `data.message`。`400` 检查请求参数。`401` 检查令牌和设备信息。`403` 检查图片归属。`404` 先确认图片上传状态。`413` 按图片限制压缩或缩小后重新上传。`422` 检查图片能否正常打开。`429` 降低并发并延迟重试。`503` 稍后查询所选动作的可用状态。`502` 或 `504` 时稍后重试，避免连续重复提交。 [完整错误说明](output/index.html#api-Forest-ForestSegment)

## Harness 任务服务

Harness 支持异步任务、补充输入、审批及文件交付。全部业务接口使用 `http://211.157.179.37:7010/harness/v1` 和 Cube 用户令牌，参数与示例见 [Harness 接口文档](output/index.html#api-Harness)。

推荐接入流程：

1. 查询任务能力目录，确定可用模型、执行器及技能；省略选择时使用默认值。
2. 有附件时依次创建输入文件会话、上传内容、确认就绪，保存 `inputId`。
3. 创建任务，保存返回的 `runId`。HTTP `202` 表示已受理，后续查询任务或事件获取结果。
4. 遇到 `waiting_input` 时展示问题并补充输入；遇到 `waiting_approval` 时交由有权限的审批人处理。
5. 任务成功后读取 `result.result.text`，通过产物接口下载生成文件。调用者可按需取消任务或提交反馈。

POST/PUT 请求必须带 `Idempotency-Key`；同一次操作重试时保持键和内容一致。取消、恢复、审批前先查询任务，使用最新 `snapshot.version`。文件、反馈和诊断能力是否开放以服务提供方开通情况为准。

### 生成 API 文档

接口说明面向应用开发者，先说明用途、调用前提、参数选择、结果读取和错误处理。每个方法与路径只维护一个完整的 `@apiExample {url} 示例 URL`，放在请求示例的第一项。常用能力的完整请求体使用 `@apiExample {json}`，其他能力使用 `@apiParamExample {json}`。标题写明用途。标记为 JSON 的请求与响应示例必须可直接解析。服务端选用的模型与权重、部署配置、内部通信、调度和存储机制写入相应工程的维护文档。

维护字段说明时，固定结构的 `Object` 应逐项声明 `parent.child`，对象数组使用 `Object[]` 并声明数组元素的子字段；同时说明条件返回、可空值及计量单位。开放的键值对象应写明字段由谁定义、值类型和 JSON 示例，不能仅写“对象”或“扩展数据”。字段以 Java/Python 的实际序列化结果为准，复用注释时需保留正确的嵌套路径。

只需安装 **Node.js 18 或更新版本（含 npm）**，然后在本目录执行一个脚本：

```powershell
# Windows PowerShell
./build.ps1
```

```bash
# Linux / macOS
./build.sh
```

脚本自动安装锁定的构建依赖（首次运行需要联网，依赖未变时复用），解析 `src/*.js` 中的 apiDoc 注释，生成 `output/`，并同步到 `dispatcher/assets/doc/`。无需全局安装 apiDoc，也无需手工复制。运行 dispatcher 后，继续通过 **`/doc/api/`** 或 **`/doc/api/index.html`** 阅读；也可以直接打开 `output/index.html`。

页面提供分组概览和单接口详情，只加载当前接口正文。左侧搜索覆盖名称、路径、方法、摘要与参数名，支持组合查询（如 `POST detection`、`callbackUrl specialized`）、方法和分组筛选、中文输入、`↑/↓` 选择与 `Enter` 打开；`/` 或 `Ctrl/Cmd+K` 聚焦搜索，`Esc` 返回目录。已有 `#api-分组-接口名` 链接保持可用，浏览器前进、后退及刷新均可定位。

所有接口的「请求示例」都先显示可复制的「示例 URL」。在 URL 下方可展开各场景的请求示例。页面右上角可打印当前接口，`output/print.html` 提供完整静态打印视图。跨接口查找请使用全局搜索，浏览器自带查找覆盖当前加载的正文。专项检测与其他接口统一从阅读器的分组目录进入。

仅生成预览而不更新 dispatcher 时，Windows 使用 `./build.ps1 -NoSync`，Linux/macOS 使用 `./build.sh --no-sync`。`npm run build` 与默认脚本相同，生成并同步；`npm test` 验证搜索与内容完整性，`npm run test:browser` 验证浏览器交互（默认使用本机 Chrome/Edge；其他环境可先运行 `npx playwright install chromium`，或通过 `CUBE_DOCS_BROWSER` 指定浏览器可执行文件）。

目录用途如下：

| 目录 / 文件 | 用途 |
| --- | --- |
| `src/` | 当前接口说明的 apiDoc 注释源码 |
| `reader/` | 新版阅读器、构建器与验证脚本 |
| `README.md` | 仓库内的文档说明与构建指南 |
| `apidoc.json`、`package.json`、`package-lock.json` | 当前文档元信息和锁定的构建依赖 |
| `build.ps1`、`build.sh` | 新版一键构建入口 |
| `output/` | 生成好的可发布文件，可将整个目录直接部署到静态站点 |
| `old/` | 旧版页面、主题、配置与构建脚本归档，默认构建不使用也不发布 |

`output/` 和 `dispatcher/assets/doc/` 均由构建脚本管理，每次构建会清理过期及非产物文件，确保两个目录只包含统一阅读器、接口内容、浏览器资源和完整打印页。`README.md` 仅在仓库内阅读，不构建独立 HTML。接口注释源码、构建脚本、依赖与构建清单均不复制到发布目录。请在上述源码目录中修改文档，再执行构建；不要手工编辑发布目录或在其中存放其他文件。

## OpenAI 与 Claude SDK 兼容

兼容接口提供 `/v1/chat/completions`、`/v1/messages`、`/v1/models` 与 `/v1/models/:model`。使用 Cube 用户令牌，先查询模型列表，再以返回的模型 ID 发起生成请求，无需创建频道。图片、函数工具和流式输出的可用性以所选模型能力为准。

每次请求提交完整的对话上下文。函数工具由应用执行，并将执行结果回传给模型以生成最终回答；流式调用按对应协议的结束标识判断完成。完整的文本、多轮对话、图片、函数工具往返、SSE 及两种模型列表格式示例见 [OpenAI 与 Claude 兼容接口](output/index.html#api-Compatibility)。

## 以对话方式进行绘画解读

该文档用于说明如何开发基于对话的方式进行心理学绘画测试。

以下步骤是一个标准的数据处理流程：

1. 上传绘画文件；
2. 调用 `/aigc/psychology/converse` 接口，使用该接口提交提示词和上传文件的文件码；
3. 如果提示词信息不足，`AiXinLi模型`会引导补全信息，这个过程是一个正常的对话交互过程，使用 `/aigc/psychology/converse` 接口；
4. 进入推理流程后，UI应该进入等待状态，UI程序轮询 `/aigc/psychology/report/part` 接口获取报告状态和数据。
5. 使用返回的报告内容数据填充到UI程序。


### 第一步 - 上传绘画文件

上传文件调用 [上传文件数据](output/index.html#api-File_Processing-%E4%B8%8A%E4%BC%A0%E6%96%87%E4%BB%B6%E6%95%B0%E6%8D%AE) 接口。

上传文件后使用 [查找已上传的文件](output/index.html#api-File_Processing-%E6%9F%A5%E6%89%BE%E5%B7%B2%E4%B8%8A%E4%BC%A0%E7%9A%84%E6%96%87%E4%BB%B6) 接口查询文件状态，确保文件已正确上传到服务器。


### 第二步 - 提交提示词和文件码

使用 [互动对话](output/index.html#api-Psychology-%E4%BA%92%E5%8A%A8%E5%AF%B9%E8%AF%9D) 同时提交用户的提示词和文件的文件码。

请求数据如下所示：

``` json
{
    "channelCode": "mnxRSaLdPuHEVaKA",
    "context": {
        "fileCode": "yEryPsWMYphCHatmTRmoPMvlSKqyfJCFkchtgjgFYVfKQaAzmnbVHHboRYwquJJY"
    },
    "relation": {},
    "query": "画里能看出什么心理状态"
}
```

通用对话路径使用 `context` 和 `relation`。省略旧版的 `relations` 数组时必须提交 `relation`。仅携带绘画文件时可传空对象 `{}`。

**提示 2**：频道码 `channelCode` 是管理对话和查询对话记录的唯一标识，因此 UI 程序应当有统一的管理机制。另推荐频道码如示例所示采用 **16 位**随机字符串。（请求体同时接受 `channel` 作为 `channelCode` 的别名。）


### 第三步 - 根据模型返回数据判断如何进行交互

经过第二步调用，`AiXinLi模型`会根据提示词推理是否开始进行绘画心理学推理任务。

进行绘画心理学推理时，模型需要知道被测人的年龄和性别等信息，因此在返回数据的`answer`字段会提示用户告知这些必要信息。

在程序中，应当通过判断返回数据是否有`context`字段，同时`context.inferring`的值是否为`true`，依此判断模型是否开始进行子任务推理。如果没有进入子任务推理，则按照正常的对话交互流程进行相关UI操作。


### 第四步 - 获取子任务推理数据

如果`context.inferring`为`true`值，表示模型开始进行子任务推理，此时UI应当进入等待状态，这时如果UI程序继续提交对话会被服务器拒收。

进入推理后，遍历 `context.resources[].payload.attachments[]`，取 `type="PsychologyReport"` 的附件 `id` 作为 `sn`，设置 `content=true` 查询报告内容。 [获取报告指定部分信息](output/index.html#api-Psychology-%E8%8E%B7%E5%8F%96%E6%8A%A5%E5%91%8A%E6%8C%87%E5%AE%9A%E9%83%A8%E5%88%86%E4%BF%A1%E6%81%AF)

接口返回的数据中，`state`表示推理状态。当状态为`0`值时，字段`content`即为推理后的内容，该内容格式为**Markdown**格式。


### 第五步 - 显示报告数据

通过 [获取报告指定部分信息](output/index.html#api-Psychology-%E8%8E%B7%E5%8F%96%E6%8A%A5%E5%91%8A%E6%8C%87%E5%AE%9A%E9%83%A8%E5%88%86%E4%BF%A1%E6%81%AF) 接口获取到`content`数据，进行**Markdown**渲染显示。

至此对话方式推理报告就完成了。
