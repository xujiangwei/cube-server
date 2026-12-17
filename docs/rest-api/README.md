# 文档说明

本文档说明 Cube REST API 的用途、请求参数、返回数据和错误处理。业务接口示例的基地址为 `http://211.157.179.37:7010`，调用时替换为服务提供方分配的实际地址。

## HTTPS 调用

公网和内网优先使用 `7017`。调用时将示例中的基地址换成服务提供方分配的 HTTPS 地址，例如公网的 `https://api.example.com:7017` 或内网的 `https://cube.intra.example.com:7017`。路径、查询参数、请求体和认证方式按各接口说明填写。

服务启用兼容接口后，可用 `GET /v1/models` 检查 HTTPS 和认证。服务端证书已受客户端信任时，直接使用系统信任库。企业 CA 或自签场景下，用 `--cacert` 指定服务提供方提供的根 CA 证书或已核验指纹的自签服务器证书。URL 中的域名或 IP 应匹配证书的主题备用名称（SAN）。

```sh
curl -i https://api.example.com:7017/v1/models
curl -i --cacert ./root.pem https://cube.intra.example.com:7017/v1/models
```

以上无令牌请求应返回 HTTP `401`，响应的 `error.code` 为 `authentication_error`。TLS 证书校验失败时，先核对证书信任及访问地址。

将有效的 Cube Token 设置为环境变量 `CUBE_TOKEN`，再查询模型列表。使用私有 CA 或自签证书时，带令牌的命令也需要指定相应的 `--cacert`。

```sh
curl -i -H "Authorization: Bearer $CUBE_TOKEN" https://api.example.com:7017/v1/models
```

成功时返回 HTTP `200`，模型列表位于 `data` 数组。文件或媒体响应含有 `fileSecureURL` 时，优先使用该地址下载。

[兼容模型列表](output/index.html#api-Compatibility-CompatibilityModels) · [HTTPS 部署与证书管理](../dispatcher-https.md)

## 认证与响应格式

接入前先取得 Cube 用户令牌。各接口的路径参数或请求头说明了令牌的传递方式；频道、文件和任务 ID 使用接口返回的实际值。

- AIGC、触点、CV、风控及专项检测等接口直接返回业务 JSON。例如 `POST /aigc/channel/:token` 返回的 `code` 是频道码；专项检测的目标信息位于 `resultPayload`。失败时先判断 HTTP 状态码，再按具体接口读取错误信息；部分接口的响应体可能为空。
- 森林接口 `/aigc/forest/*` 返回 `{"code":0,"data":{...}}`，从 `data.resultPayload` 读取检测或分割结果，能力查询的数据位于 `data`。失败时读取 HTTP 状态码、非零 `code` 和 `data.message`。
- Harness `/harness/v1/*` 使用 `Authorization: Bearer <Cube Token>`，成功直接返回任务、文件等 JSON 对象，失败返回 `errorCode`、`requestId` 和 `retryable`；下载和 SSE 按对应内容类型读取。
- 兼容接口 `/v1/*` 使用 OpenAI 或 Claude 的认证、响应及错误格式，具体见 [兼容接口](output/index.html#api-Compatibility)。

### 文件接口的响应外壳

`/filestorage/operation/*` 与文件上传接口默认返回 `{sn,name,data}` 外壳（`data` 内才是业务数据）。请求头 `x-baize-api-version: v1` 时改为直接返回业务数据；令牌可通过请求头 `x-baize-api-token` 传入而不写在请求体里。文件下载直接返回二进制内容。`/filestorage/operation/` 下的操作按 URL 后缀区分：`/list`、`/find`、`/delete`、`/modify`。

### 用量查询的用户归属

`GET /aigc/usage/:token?cid=<Contact ID>` 用于查询当前用户的累计用量。`cid` 必须为正整数，并与 Token 关联的 Contact ID 一致。可先调用 `GET /contact/get/:token?code=<同一个 Token>`，将响应的 `id` 用作 `cid`。查询其他用户时使用该用户自己的 Token，管理员跨用户查询使用 Console「AI 用量」。

Token 与 `cid` 不匹配时返回 HTTP 400 和 `SERVER_FAILURE`。请核对用户归属及令牌有效期，确认后仍失败时联系服务提供方。HTTP 200 且 `total=0`、`usages=[]` 是正常的空结果。完整参数和错误示例见 [查询用户用量](output/index.html#api-Data_Management-查询用户用量)。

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

## 文本推理生成图片

文生图分为「执行」和「查询」两个接口，共用路径 `/aigc/text2image/`，由 HTTP 方法区分。执行接口提交任务后立即返回操作序号，查询接口按序号返回状态与图片结果。先创建频道并指定 `unit=GeneratingImage`，再提交图片描述。下面示例中的基地址和 Token 应替换为实际值。

```bash
BASE='http://211.157.179.37:7010'
TOKEN='<Cube Token>'

curl -sS -X POST "$BASE/aigc/channel/$TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"participant":"image-client","unit":"GeneratingImage"}'
```

保存返回的 `code` 作为频道码。提交时可以省略图片选项以使用服务默认值，也可以显式指定四个整数选项。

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

提交成功返回 HTTP 200，应答包含 `sn`、`state` 和 `timestamp`。初始应答如下，`state=7` 表示正在处理，保存 `sn` 后每隔数秒查询。快速完成或失败的任务可能在提交应答中返回终态，成功时同时返回 `result`。

```json
{
  "sn": 1884444000000000001,
  "state": 7,
  "timestamp": 1797134401000
}
```

```bash
SN='<sn from execute response>'
curl -sS "$BASE/aigc/text2image/$TOKEN?sn=$SN"
```

查询应答同样包含 `sn`、`state` 和 `timestamp`。`state=7`（正在处理）时继续等待。`state=0` 时在 `result` 中读取生成结果，其他值按接口的状态码说明处理。

`result` 包含 `sn`、`content`、`answer`、`unit`、`images`、`parameters` 和 `timestamp`。其中 `result.sn` 为生成记录序号，顶层 `sn` 为查询任务使用的操作序号。`result.images[]` 给出每张图片的实际 `width`、`height`、`seed` 和 `fileLabel`。文件标签中的 `fileURL` 或 `fileSecureURL` 可直接下载图片。`result.parameters` 保存本次实际生效的全部生成参数。

也可使用文件码下载，`FILE_CODE` 填写 `result.images[].fileLabel.fileCode`。

```bash
FILE_CODE='<fileCode from result.images[0].fileLabel>'
curl -L "$BASE/filestorage/file/?token=$TOKEN&fc=$FILE_CODE&type=png" -o generated.png
```

每次任务使用独立的 `sn`，同一频道开始后续任务后仍可用此前的 `sn` 查询对应结果。任务完成后，多次查询返回相同的生成内容，文件地址使用当前查询者的有效令牌。查询者必须与提交者属于同一域、同一用户。同一时间一个频道只处理一个任务，频道正忙时应答或查询的 `state=26`，稍后重新提交。

```json
{
  "sn": 1884444000000000004,
  "state": 26,
  "timestamp": 1797134402000
}
```

任务自创建起可查询一小时，请在有效期内获取结果并保存需要的图片。服务重启可能使任务查询失效。通过 `POST /aigc/chat/{token}` 并指定 `unit=GeneratingImage` 提交的任务，也使用上述查询接口和返回格式。

完整的受理和生成成功 JSON 示例见 [文本推理生成图片（执行）](output/index.html#api-Natural_Language_Processing-文本推理生成图片（执行）)与 [文本推理生成图片（查询）](output/index.html#api-Natural_Language_Processing-文本推理生成图片（查询）)。

提交接口的 HTTP 400 表示请求参数或图片选项非法，401 表示 Token 缺失、无效或过期，404 表示频道路由已失效，503 表示提交时服务暂不可用。查询接口的 HTTP 403 表示任务属于其他用户或域、缺少查询序号或序号格式错误，404 表示任务不存在或已过期。HTTP 错误体中存在 `error.code` 时，该字段为 AIGC 状态码。

HTTP 200 时按 `state` 判断生成结果。提交后的参数校验、频道归属及生成错误均通过任务状态返回，常见值包括 `1`（参数不受支持）、`3`（频道不存在）、`21`（提交者不属于频道）、`22`（提交令牌无效）、`26`（频道正忙）、`30`（服务暂不可用）、`35`（处理超时）。宽高必须是 16 的倍数，seed 必须为 `0..4294967295` 的整数，像素总量和其他取值限制以服务提供方公布的范围为准。

每个接口在「请求示例」的第一项提供一个完整的示例 URL。HTTP 方法见条目标题。将 URL 中的 `{token}`、`{runId}` 等占位符替换为实际值。路径、查询、请求体和请求头参数分别说明。根据能力选择对应的 JSON 示例，保留该场景所需的字段。GET 查询使用 URL 参数，上传文件使用原始字节。长报告和量表的响应示例保留代表性条目，实际界面应遍历全部返回数据。

## Harness 接入

Harness 支持创建异步任务、补充输入、回答问题、审批和获取生成文件。完整参数与示例见 [Harness 任务 API](output/index.html#api-Harness)，业务接入步骤见[智能体接入开发教程](../../../tutorials/README.md)。

处理 PDF、图片、表格、报告、OCR 和音频转写时，先上传输入文件，再创建任务，最后通过产物接口获取生成文件。完整流程见[文件处理教程](../../../tutorials/src/content/docs/reference/file-processing.md)。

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

本文档提供自然语言处理、文生图、多模态分析、语音处理、知识库、心理测评、专项检测、森林分析、Harness 任务、用户与文件管理、风控、计算机视觉以及 OpenAI 和 Claude 兼容接口的调用说明。可从阅读器首页按分组浏览，或按接口名称、路径和参数搜索。

## 多模态图片与实时视频

单次图片、视频分析使用 [多模态数据推理](output/index.html#api-Multimodal-多模态数据推理)，实时 RTSP(S) 分析使用 [流式多模态推理](output/index.html#api-Multimodal-流式多模态推理)。先创建频道。单次分析可提供已上传的文件码或服务端可访问的 HTTP(S) 媒体 URL。实时分析直接提供 RTSP(S) 视频源地址。

| 模型 | 建议使用场景 | 读取结果 |
| --- | --- | --- |
| `OmniGround` | 在图片或实时监控画面上标出目标位置，例如定位截图里的按钮，或在出入口画面中标出行人和车辆。 | 图片的框和点从 `resultPayload.refs` 读取。实时画面从 `option.output.url` 查看。 |
| `OmniPerception` | 按描述查找或清点目标、读取指定区域的文字，或在监控命中后发送画面供复核。例如找屋顶水箱或读取设备铭牌。 | 单图读取 `answer` 和目标框。计数结果在 `answer` 中。实时命中通过 HTTP(S) 回调发送图片。 |
| `OmniVL` | 围绕一张或多张图片问答、对比巡检照片，也可梳理录像或分段记录出入口活动。 | 图片和录像分析读取 `answer`。实时片段通过 JSON 回调返回文字 `response`。 |
| `OmniMultimodal` | 根据照片回答问题、对比变化或整理记录，例如比较同一区域的基准图和待检图，找疑似新增的地面液渍。 | 读取 `answer`。 |

实时会话全部使用 POST：`start` → 保存字符串 `streamId` → `status` 确认状态 → 接收结果 → 按需 `update` → `stop` → `status` 确认 `stopped` 或 `failed`。查询和停止时 `input.content` 可省略或传 `""`，`input.files/history` 可省略或传 `[]`；控制请求的 `option` 仅接受 `operation`、`streamId`。沿用创建会话的用户身份、频道和模型，同一频道顺序发送控制请求。`sn` 是请求流水号，不能用来代替 `streamId`。

Omni 请求通过 `input.option.operation` 选择操作，通过 `task` 选择分析任务，将扩展参数放入 `parameters`，将结果接收配置放入 `output`。`input.files` 接受已上传的文件码或服务端可访问的 HTTP(S) 媒体 URL，`input.content` 用于填写问题或目标描述。

用 `OmniVL` 或 `OmniMultimodal` 做图片问答时，将一张或多张图片的文件码或 URL 放入 `input.files`。两种来源可混用，图片按数组顺序提供给模型。`OmniVL` 的单次请求可分析一组图片或一个视频。图片默认每个文件不超过 512 MiB，单次请求合计不超过 33177600 源像素。URL 下载还受文件存储的 50 MiB 上限约束。

OmniVL 视频文件默认不超过 512 MiB、3600 秒及 33177600 源像素，须有可播放的视频轨道且时长大于零。分析画面默认不超过 1280×720，视频分析覆盖选取的画面。实际限制以服务提供方公布的范围为准。视频超出限制时压缩、裁剪或转码后重新上传，繁忙时延迟重试。

OmniVL 与 OmniPerception 通过 HTTP 回调异步发送结果。发送期间优先保留最新结果，中间结果可能被替代，回调序号可能不连续。`stop` 后尚未完成的回调会取消，Perception 的 `update` 也会使此前提示词对应的待发送结果失效。回调可能重复投递，服务重启后不补发。按 OmniVL 的 `(streamId, sequence)` 或 Perception 的 `eventId` 去重，保存成功后返回 2xx。默认每次尝试总时限 10 秒、最多 3 次（含首次），仅网络错误、408、429、5xx 重试。接收地址应直接返回响应，避免重定向。实际策略以服务提供方公布的值为准。停止或更新会话后，接收端已处理的回调仍然有效。

OmniPerception 只有命中目标时才发送 PNG，从 PNG 的 `vlm_meta` 读取 JSON。PNG 为分析画面，默认不超过 1920×1080，框坐标相对于该 PNG，默认超过 20 MiB 时无法推送。未命中时分析结束后至少等待 1 秒，命中后至少等待 `intervalSeconds` 秒再检测，HTTP 耗时不延长间隔。OmniVL 的回调包含分析时使用的 `queryVersion`。空回答表示分析失败。

成功查询会话时返回 HTTP 200。用 `resultPayload.status` 判断会话状态。`starting` 表示会话已创建，`stopping` 仍需继续查询。OmniVL 返回 `paused` 时会自动尝试恢复，`pauseReason=accountingUnavailable` 表示用量处理暂不可用，`deliveryUnavailable` 表示结果暂时无法送达。继续查询 `status` 并检查 `lastError`，持续未恢复时联系服务提供方。

未收到回调时查看 `pendingCallbacks`、`supersededCallbacks`、`cancelledCallbacks` 与 `callbackFailures`，分别了解等待发送、被替代、被取消和失败的结果数量。成功投递数读取 OmniVL 的 `successfulCallbacks` 或 Perception 的 `postedFrames`。视频分析可能跳过部分画面，可通过 `droppedSegments` 和 `droppedFrames` 查看数量。启动和控制请求应按各模型的字段要求构造。

`idleTimeoutSeconds` 是实际生效的无画面超时秒数。OmniGround、OmniPerception 和 OmniVL 从会话创建开始计时，包含首次画面等待时间。收到完整帧后从最近一次收帧时间起算，重连期间沿用当前的起算时间。`lastDataAt` 在首帧到达前为 `null`。

接口条目包含计数、区域描述、OCR、问答、未检出目标的应答，以及实时会话、暂停状态、回调统计和 PNG 元数据读取示例。多模态接口的错误详情位于 `error`。HTTP 400 表示请求格式、参数或文件无效，401 表示认证失败，403 表示资源授权信息不匹配，404 表示资源不存在，502 表示分析失败或返回的数据无效，503 表示繁忙或服务暂不可用，504 表示请求超时。OmniVL 启动返回 504 且带 `error.streamId` 时，用该 ID 查询状态再决定是否重新启动。

### 对比两张地面图片

对比地面水渍、油渍时，使用 `POST /multimodal/base/{token}`，将同一区域的干净基准图和待检图依次放入 `input.files`，并指定 `input.unit="OmniMultimodal"` 与 `input.option.task="understanding"`。如果原图是上下拼图，先裁成两张图片。示例提示词要求区分 `clean`、`suspected` 和 `uncertain`，返回内容是 `answer` 中的模型文本。客户端可尝试将这段文本解析为 JSON。双图请求、URL 示例及应答见 [多模态数据推理](output/index.html#api-Multimodal-多模态数据推理)。

## GUI 元素定位 OmniGround

使用 `POST /multimodal/base/{token}` 调用 `gui_grounding`，可在界面截图中定位按钮、输入框、图标等元素。先创建频道并取得频道码，将截图上传后的文件码或服务端可访问的图片 URL 放入 `input.files`，用 `input.content` 描述目标元素，指定 `input.unit="OmniGround"`、`input.option.task="gui_grounding"`。

`input.option.parameters.outputType` 默认为 `box`，从 `resultPayload.refs[].boxes` 读取边界框；设为 `point` 时，从 `resultPayload.refs[].points` 读取定位点。结果使用原图像素坐标，图片尺寸见 `resultPayload.width`、`resultPayload.height`。该接口直接返回业务 JSON；GUI 定位只返回位置，不执行点击或输入操作。

两种模式的完整请求及应答示例见 [多模态数据推理](output/index.html#api-Multimodal-多模态数据推理)。示例中的令牌、频道码和截图地址应替换为实际值。

## 森林场景 OmniForest

OmniForest 支持树冠检测和实例分割。选择下表中的 URL，等待本次请求直接返回结果。

| 接口 | OmniForest 动作 | 返回结果 |
| --- | --- | --- |
| `POST /aigc/forest/detect/{token}` | `detection` | 树冠数量和检测框。 [检测树冠](output/index.html#api-Forest-ForestDetect) |
| `POST /aigc/forest/segment/{token}` | `segment` | 树冠数量、检测框和多边形轮廓。 [分割树冠](output/index.html#api-Forest-ForestSegment) |

下列请求均使用业务基地址。将示例中的地址和 `{token}` 替换为实际值。如果获取令牌时指定了设备信息，森林接口应携带对应的 `x-baize-api-device` 和 `x-baize-api-platform` 请求头。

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

Harness 支持异步任务、补充输入、审批及文件交付。业务接口位于服务提供方分配的业务基地址下的 `/harness/v1`，调用时使用 Cube 用户令牌。 [Harness 接口文档](output/index.html#api-Harness)

按以下步骤接入。

1. 查询任务能力目录，确定可用模型、执行器及技能；省略选择时使用默认值。
2. 有附件时依次创建输入文件会话、上传内容、确认就绪，保存 `inputId`。
3. 创建任务，保存返回的 `runId`。HTTP `202` 表示已受理，后续查询任务或事件获取结果。
4. 遇到 `waiting_input` 时展示问题并补充输入；遇到 `waiting_approval` 时交由有权限的审批人处理。
5. 任务成功后读取 `result.result.text`，通过产物接口下载生成文件。调用者可按需取消任务或提交反馈。

POST/PUT 请求必须带 `Idempotency-Key`；同一次操作重试时保持键和内容一致。取消、恢复、审批前先查询任务，使用最新 `snapshot.version`。文件、反馈和诊断能力是否开放以服务提供方开通情况为准。

### 阅读与本地预览

在线文档通过业务基地址下的 `/doc/api/` 或 `/doc/api/index.html` 访问。页面支持按分组浏览、搜索接口以及查看完整请求和响应示例。

需要本地预览时，安装 **Node.js 18 或更新版本（含 npm）**，然后在本目录执行对应脚本。

```powershell
# Windows PowerShell
./build.ps1
```

```bash
# Linux / macOS
./build.sh
```

首次构建需要联网安装依赖。构建完成后打开 `output/index.html` 阅读。

左侧搜索支持名称、路径、方法和参数名，可组合查询（如 `POST detection`），也可按方法和分组筛选。按 `/` 或 `Ctrl/Cmd+K` 聚焦搜索，使用 `↑/↓` 选择结果，按 `Enter` 打开，按 `Esc` 返回目录。接口页面可通过地址栏中的 `#api-分组-接口名` 收藏和分享。

各接口的「请求示例」首先提供可复制的「示例 URL」，下方可展开不同场景的请求体。页面右上角可打印当前接口，`output/print.html` 提供全部接口的打印视图。跨接口查找请使用文档搜索。

## OpenAI 与 Claude SDK 兼容

兼容接口提供 `/v1/chat/completions`、`/v1/messages`、`/v1/models` 与 `/v1/models/:model`。使用 Cube 用户令牌，先查询模型列表，再以返回的模型 ID 发起生成请求，无需创建频道。图片、函数工具和流式输出的可用性以所选模型能力为准。

每次请求提交完整的对话上下文。函数工具由应用执行，并将执行结果回传给模型以生成最终回答；流式调用按对应协议的结束标识判断完成。完整的文本、多轮对话、图片、函数工具往返、SSE 及两种模型列表格式示例见 [OpenAI 与 Claude 兼容接口](output/index.html#api-Compatibility)。

## 以对话方式进行绘画解读

通过互动对话收集受测信息，并生成绘画心理分析报告。

1. 上传绘画文件，保存文件码。
2. 调用 `/aigc/psychology/converse/{token}`，提交提示词和文件码。
3. 需要补充信息时，向用户展示回答，并通过同一对话接口继续提交用户输入。
4. 开始生成报告后，在界面显示等待状态，并轮询 `/aigc/psychology/report/part/{token}` 获取报告状态和内容。
5. 使用返回的报告内容更新界面。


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

提交绘画进行对话时，使用 `context` 指定文件，并填写 `relation`。尚未关联报告或用户资料时，`relation` 可传空对象 `{}`。

保存 `channelCode` 以关联后续对话和查询记录。频道码建议使用与示例相同的 **16 位**随机字符串，也可在请求体中使用 `channel` 作为参数名。


### 第三步 - 根据模型返回数据判断如何进行交互

读取 `answer` 并展示给用户。需要受测人的年龄、性别等信息时，回答会提示补充，应用通过同一对话接口继续提交用户输入。

当响应包含 `context` 且 `context.inferring=true` 时，表示已开始生成报告，界面应显示等待状态。其余情况继续对话。


### 第四步 - 查询分析报告

`context.inferring=true` 时，应用应等待报告生成。生成期间继续提交对话会被拒绝。

遍历 `context.resources[].payload.attachments[]`，取 `type="PsychologyReport"` 的附件 `id` 作为 `sn`，设置 `content=true` 查询报告内容。 [获取报告指定部分信息](output/index.html#api-Psychology-%E8%8E%B7%E5%8F%96%E6%8A%A5%E5%91%8A%E6%8C%87%E5%AE%9A%E9%83%A8%E5%88%86%E4%BF%A1%E6%81%AF)

查询响应中的 `state=0` 表示报告已完成，`content` 为 **Markdown** 格式的报告内容。


### 第五步 - 显示报告数据

通过 [获取报告指定部分信息](output/index.html#api-Psychology-%E8%8E%B7%E5%8F%96%E6%8A%A5%E5%91%8A%E6%8C%87%E5%AE%9A%E9%83%A8%E5%88%86%E4%BF%A1%E6%81%AF) 接口获取到的 `content` 数据，以 **Markdown** 格式渲染显示。
