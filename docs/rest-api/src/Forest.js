/**
 * @apiDefine Forest 森林场景
 */


/**
 * @apiDefine ForestAnalysisErrors
 * @apiError (错误响应) {Number} code 非零状态码，表示本次推理失败。
 * @apiError (错误响应) {Object} data 错误信息。
 * @apiError (错误响应) {String} data.message 错误原因。
 * @apiError (错误响应) {Number} [data.httpStatus] 部分错误附带的 HTTP 状态码，以响应的实际 HTTP 状态码为准。
 *
 * @apiError 400 参数错误。检查文件码、JSON 格式和阈值范围。请求体只接收 <code>fileCode</code> 和 <code>scoreThreshold</code>。图片须为 JPEG 或 PNG。
 * @apiError 401 令牌或设备信息无效。检查令牌及设备请求头。
 * @apiError 403 无权访问图片。使用当前用户上传的图片。
 * @apiError 404 图片或推理能力不存在。先确认图片已经上传，再查询能力。
 * @apiError 405 请求方法错误。使用 POST。
 * @apiError 413 图片字节数、像素数或请求体超过限制。按能力接口返回的限制压缩或缩小图片后重新上传。请求体上限为 <code>16 KiB</code>。
 * @apiError 422 无法读取或解码图片。确认图片完整且可以打开，必要时重新导出为 JPEG 或 PNG 后上传。
 * @apiError 429 服务繁忙。降低并发，间隔一段时间后重试。
 * @apiError 502 推理失败或结果异常。可稍后重试，持续失败时联系服务提供方。
 * @apiError 503 森林服务或所选动作暂不可用。查询森林能力，检查对应实例的动作、就绪状态和可用容量。
 * @apiError 504 请求超时。可稍后重试，避免立即重复提交同一图片。
 */


/**
 * @api {post} /aigc/forest/detect/:token 检测树冠
 * @apiName ForestDetect
 * @apiGroup Forest
 * @apiVersion 1.0.0
 *
 * @apiDescription 使用 OmniForest 的 <code>detection</code> 动作检测单张图片中的树冠，返回树冠数量和矩形位置。URL 固定选择该动作。
 *                 <p>调用前先使用<a href="#api-File_Processing-上传文件数据">上传文件数据</a>接口上传 JPEG 或 PNG 图片，再使用<a href="#api-File_Processing-查找已上传的文件">查找已上传的文件</a>接口确认文件可用，最后将上传得到的文件码填入 <code>fileCode</code>。文件须属于当前令牌对应的用户和域。</p>
 *                 <p>单张图片默认不超过 <code>20 MiB</code>、<code>2000 万像素</code>。实际限制和默认阈值可通过<a href="#api-Forest-ForestCapability">查询森林能力</a>接口获取。请求体仅支持 <code>fileCode</code> 和 <code>scoreThreshold</code>，图片通过文件接口单独上传。</p>
 *                 <p>首次接入建议省略 <code>scoreThreshold</code>，使用服务默认值。需要减少低置信度结果时提高阈值，需要保留更多候选树冠时降低阈值。比较不同图片的检测数量时，建议使用相同阈值。</p>
 *                 <p>该接口在本次请求中返回检测结果，客户端应在等待期间显示处理状态，避免重复提交。默认检测超时为 <code>60 秒</code>，客户端和代理的请求超时应留出余量。</p>
 *                 <p>读取 <code>data.resultPayload.count</code> 显示树冠数量，遍历 <code>data.resultPayload.refs[].boxes[]</code> 绘制检测框。坐标以按 EXIF 方向校正后的图片为准，单位为像素，左上角为原点，X 向右、Y 向下；缩放显示时按返回的 <code>width</code>、<code>height</code> 换算坐标。<code>count=0</code> 且 <code>refs=[]</code> 表示本次未检出树冠，仍是成功结果。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/aigc/forest/detect/{token}
 *
 * @apiExample {json} 使用 OmniForest detection 获取树冠检测框（使用默认阈值）
 *     {
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx"
 *     }
 *
 * @apiParamExample {json} 使用 OmniForest detection 获取树冠检测框（指定置信度阈值）
 *     {
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *         "scoreThreshold": 0.5
 *     }
 *
 * @apiParam {String} token 授权令牌。
 *
 * @apiHeader {String} Content-Type application/json
 * @apiHeader {String} [x-baize-api-device] 客户端设备名，使用获取令牌时的设备信息。
 * @apiHeader {String} [x-baize-api-platform] 客户端平台，使用获取令牌时的平台信息。
 *
 * @apiBody {String} fileCode 已上传图片的文件码，由 64 位大小写字母或数字组成。使用上传接口返回的实际值。
 * @apiBody {Number{0-1}} [scoreThreshold] 树冠置信度阈值，取值范围为 <code>0</code> 至 <code>1</code>（含边界）。省略时使用服务默认值，通常为 <code>0.3</code>。必须传数值类型。
 *
 * @apiSuccess {Number} code 状态码，<code>0</code> 表示成功。
 * @apiSuccess {Object} data 检测结果。
 * @apiSuccess {String} data.response 检测结果的文字说明，可直接展示。
 * @apiSuccess {String} data.thought 保留字段，当前为空字符串。
 * @apiSuccess {Object} data.resultPayload 树冠数量和位置数据。
 * @apiSuccess {Number} data.resultPayload.width 方向校正后的图片宽度，单位：像素。
 * @apiSuccess {Number} data.resultPayload.height 方向校正后的图片高度，单位：像素。
 * @apiSuccess {Number} data.resultPayload.count 检测到的树冠数量，等于所有 <code>refs[].boxes</code> 中检测框的总数。
 * @apiSuccess {Object[]} data.resultPayload.refs 树冠区域列表。未检出树冠时为空数组。
 * @apiSuccess {String} data.resultPayload.refs.content 区域类别，当前为 <code>tree</code>。
 * @apiSuccess {Object[]} data.resultPayload.refs.boxes 该类别的矩形检测框列表。每个检测框对应一个树冠。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.x1 检测框左上角 X 坐标。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.y1 检测框左上角 Y 坐标。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.x2 检测框右下角 X 坐标。框宽为 <code>x2-x1</code>。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.y2 检测框右下角 Y 坐标。框高为 <code>y2-y1</code>。
 * @apiSuccess {Array} data.resultPayload.refs.points 保留字段，当前为空数组。
 * @apiSuccess {Object} data.performance 本次检测的耗时等信息。
 * @apiSuccess {Number} data.performance.inputTokens 当前为 <code>0</code>。
 * @apiSuccess {Number} data.performance.outputTokens 当前为 <code>0</code>。
 * @apiSuccess {String} data.performance.elapsed 检测处理耗时，单位：毫秒，以字符串形式返回。
 *
 * @apiSuccessExample {json} 检出树冠（HTTP 200）
 *     {
 *         "code": 0,
 *         "data": {
 *             "response": "检测到 2 个树冠",
 *             "thought": "",
 *             "resultPayload": {
 *                 "width": 2048,
 *                 "height": 1536,
 *                 "count": 2,
 *                 "refs": [{
 *                     "content": "tree",
 *                     "boxes": [{
 *                         "x1": 120.5,
 *                         "y1": 96.0,
 *                         "x2": 308.0,
 *                         "y2": 284.5
 *                     }, {
 *                         "x1": 460.0,
 *                         "y1": 320.5,
 *                         "x2": 650.5,
 *                         "y2": 512.0
 *                     }],
 *                     "points": []
 *                 }]
 *             },
 *             "performance": {
 *                 "inputTokens": 0,
 *                 "outputTokens": 0,
 *                 "elapsed": "1280"
 *             }
 *         }
 *     }
 *
 * @apiSuccessExample {json} 未检出树冠（HTTP 200）
 *     {
 *         "code": 0,
 *         "data": {
 *             "response": "检测到 0 个树冠",
 *             "thought": "",
 *             "resultPayload": {
 *                 "width": 2048,
 *                 "height": 1536,
 *                 "count": 0,
 *                 "refs": []
 *             },
 *             "performance": {
 *                 "inputTokens": 0,
 *                 "outputTokens": 0,
 *                 "elapsed": "1250"
 *             }
 *         }
 *     }
 *
 * @apiUse ForestAnalysisErrors
 *
 * @apiErrorExample {json} 参数错误（HTTP 400）
 *     {
 *         "code": 1,
 *         "data": {
 *             "message": "scoreThreshold must be between 0 and 1",
 *             "httpStatus": 400
 *         }
 *     }
 *
 * @apiErrorExample {json} 服务繁忙（HTTP 429）
 *     {
 *         "code": 7,
 *         "data": {
 *             "message": "Forest request queue is full or stopping"
 *         }
 *     }
 *
 * @apiExample {javascript} 将检测框换算为图片展示区域的坐标
 *     // result 为接口响应 JSON，displayWidth 为页面上的图片宽度（等比缩放）。
 *     function getTreeBoxes(result, displayWidth) {
 *         const payload = result.data.resultPayload;
 *         const scale = displayWidth / payload.width;
 *         return payload.refs.flatMap(region => region.boxes.map(box => ({
 *             x: box.x1 * scale,
 *             y: box.y1 * scale,
 *             width: (box.x2 - box.x1) * scale,
 *             height: (box.y2 - box.y1) * scale
 *         })));
 *     }
 *     // 若图片容器有留白，再给 x、y 加上图片在容器内的偏移。
 */


/**
 * @api {post} /aigc/forest/segment/:token 分割树冠
 * @apiName ForestSegment
 * @apiGroup Forest
 * @apiVersion 1.0.0
 *
 * @apiDescription 使用 OmniForest 的 <code>segment</code> 动作对单张 JPEG 或 PNG 图片执行树冠实例分割，返回每个树冠的多边形和检测框。URL 固定选择该动作，请求体只接受 <code>fileCode</code> 和可选的 <code>scoreThreshold</code>。
 *                 <p>先<a href="#api-File_Processing-上传文件数据">上传图片</a>，再使用上传得到的文件码。文件须属于当前令牌对应的用户和域。提交前可<a href="#api-Forest-ForestCapability">查询森林能力</a>，检查图片限制，以及是否有实例支持 <code>segment</code>、已就绪且有可用容量。</p>
 *                 <p>接口在本次请求中返回结果。默认处理时限为 <code>60 秒</code>，客户端和代理的超时应留出余量。</p>
 *                 <p>同一区域的 <code>polygons</code> 与 <code>boxes</code> 按下标一一对应。外环和内环都是首尾坐标相同的 <code>[x, y]</code> 序列。坐标单位为像素，以 EXIF 方向校正后的图像左上角为原点。<code>count=0</code> 且 <code>refs=[]</code> 表示未检出树冠，仍是成功结果。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/aigc/forest/segment/{token}
 *
 * @apiExample {json} 使用 OmniForest segment 获取树冠轮廓（指定置信度阈值）
 *     {
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *         "scoreThreshold": 0.3
 *     }
 *
 * @apiParam {String} token 授权令牌。
 *
 * @apiHeader {String} Content-Type application/json
 * @apiHeader {String} [x-baize-api-device] 客户端设备名，使用获取令牌时的设备信息。
 * @apiHeader {String} [x-baize-api-platform] 客户端平台，使用获取令牌时的平台信息。
 *
 * @apiBody {String} fileCode 已上传图片的文件码，由 64 位大小写字母或数字组成。使用上传接口返回的实际值。
 * @apiBody {Number{0-1}} [scoreThreshold] 分割置信度阈值，取值范围为 <code>0</code> 至 <code>1</code>（含边界）。省略时使用分割模型的默认值。必须传数值类型。
 *
 * @apiSuccess {Number} code 状态码，<code>0</code> 表示成功。
 * @apiSuccess {Object} data 分割结果。
 * @apiSuccess {String} data.response 分割结果的文字说明。
 * @apiSuccess {String} data.thought 保留字段，当前为空字符串。
 * @apiSuccess {Object} data.resultPayload 树冠数量、位置和轮廓。
 * @apiSuccess {Number} data.resultPayload.width 方向校正后的图像宽度，单位为像素。
 * @apiSuccess {Number} data.resultPayload.height 方向校正后的图像高度，单位为像素。
 * @apiSuccess {Number} data.resultPayload.count 分割出的树冠数，等于所有 <code>refs[].polygons</code> 中多边形的总数。
 * @apiSuccess {Object[]} data.resultPayload.refs 树冠区域列表。未检出树冠时为空数组。
 * @apiSuccess {String} data.resultPayload.refs.content 区域类别，当前为 <code>tree</code>。
 * @apiSuccess {Object[]} data.resultPayload.refs.boxes 树冠检测框列表。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.x1 检测框左上角 X 坐标。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.y1 检测框左上角 Y 坐标。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.x2 检测框右下角 X 坐标。
 * @apiSuccess {Number} data.resultPayload.refs.boxes.y2 检测框右下角 Y 坐标。
 * @apiSuccess {Array} data.resultPayload.refs.points 保留字段，当前为空数组。
 * @apiSuccess {Object[]} data.resultPayload.refs.polygons 树冠多边形列表，与 <code>boxes</code> 按下标一一对应。
 * @apiSuccess {Number[][]} data.resultPayload.refs.polygons.exterior 外环，为闭合的 <code>[x, y]</code> 坐标序列。
 * @apiSuccess {Number[][][]} data.resultPayload.refs.polygons.holes 内环列表，每个内环是闭合的坐标序列。无内环时为空数组。
 * @apiSuccess {Object} data.performance 本次分割的耗时等信息。
 * @apiSuccess {Number} data.performance.inputTokens 当前为 <code>0</code>。
 * @apiSuccess {Number} data.performance.outputTokens 当前为 <code>0</code>。
 * @apiSuccess {String} data.performance.elapsed 分割处理耗时，单位为毫秒，以字符串形式返回。
 *
 * @apiSuccessExample {json} 返回一个树冠实例（HTTP 200）
 *     {
 *         "code": 0,
 *         "data": {
 *             "response": "分割出 1 个树冠",
 *             "thought": "",
 *             "resultPayload": {
 *                 "width": 400,
 *                 "height": 400,
 *                 "count": 1,
 *                 "refs": [{
 *                     "content": "tree",
 *                     "boxes": [{"x1": 120, "y1": 90, "x2": 210, "y2": 162}],
 *                     "points": [],
 *                     "polygons": [{
 *                         "exterior": [[120, 96], [180, 90], [210, 140], [175, 162], [125, 148], [120, 96]],
 *                         "holes": []
 *                     }]
 *                 }]
 *             },
 *             "performance": {"inputTokens": 0, "outputTokens": 0, "elapsed": "530"}
 *         }
 *     }
 *
 * @apiUse ForestAnalysisErrors
 */


/**
 * @api {get} /aigc/forest/capability/:token 查询森林能力
 * @apiName ForestCapability
 * @apiGroup Forest
 * @apiVersion 1.0.0
 *
 * @apiDescription 查询 OmniForest 支持的动作、图片限制和当前可用状态。可在上传前检查图片限制，并据此决定何时提交检测或分割。
 *                 <p>检查 <code>formats</code>、<code>maxBytes</code> 和 <code>maxPixels</code>，超限图片应压缩或缩小后上传。<code>maxFiles=1</code> 表示每次请求处理一张图片。</p>
 *                 <p>在 <code>providerStatuses</code> 中查找 <code>actions</code> 包含所选动作、<code>ready=true</code> 且 <code>availableCapacity&gt;0</code> 的实例。提交时仍需处理 <code>429</code> 和 <code>503</code>。</p>
 *                 <p>本接口使用 GET。<code>code=0</code> 表示查询成功，是否能执行所选动作要看对应实例的状态。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/aigc/forest/capability/{token}
 *
 * @apiParam {String} token 授权令牌。
 *
 * @apiHeader {String} [x-baize-api-device] 客户端设备名，使用获取令牌时的设备信息。
 * @apiHeader {String} [x-baize-api-platform] 客户端平台，使用获取令牌时的平台信息。
 *
 * @apiSuccess {Number} code 状态码，<code>0</code> 表示查询成功。
 * @apiSuccess {Object} data 能力信息。
 * @apiSuccess {String} data.plugin 能力名称，当前为 <code>OmniForest</code>。
 * @apiSuccess {String} data.unit 服务单元名称，当前为 <code>OmniForest</code>。
 * @apiSuccess {String[]} data.actions 森林模块支持 <code>detection</code>。有实例报告分割能力时，列表也包含 <code>segment</code>。就绪情况见 <code>providerStatuses</code>。
 * @apiSuccess {String[]} data.formats 支持的图片格式，当前为 <code>["jpeg","png"]</code>。
 * @apiSuccess {Number} data.maxFiles 单次请求允许的图片数量，当前为 <code>1</code>。多张图片应分别提交。
 * @apiSuccess {Number} data.maxBytes 单张图片的字节数上限，默认 <code>20971520</code>（20 MiB）。
 * @apiSuccess {Number} data.maxPixels 单张图片的像素数上限，即宽度乘以高度，默认 <code>20000000</code>。
 * @apiSuccess {Number} data.scoreThreshold 检测请求省略 <code>scoreThreshold</code> 时使用的阈值，默认 <code>0.3</code>。
 * @apiSuccess {Boolean} data.online 是否存在在线服务实例。
 * @apiSuccess {Number} data.providers 在线服务实例数。
 * @apiSuccess {Boolean} data.ready 是否存在已就绪的 OmniForest 实例。具体动作的就绪情况见实例明细。
 * @apiSuccess {Number} data.readyProviders 已就绪的服务实例数，包含正在处理请求的实例。
 * @apiSuccess {Number} data.availableCapacity 当前实例的可用容量之和。检测和分割共享同一实例的容量。
 * @apiSuccess {Object[]} data.providerStatuses OmniForest 实例状态明细。没有在线实例时为空数组。
 * @apiSuccess {String} [data.providerStatuses.unit] 服务单元名称，当前为 <code>OmniForest</code>。状态缺失或过期时省略。
 * @apiSuccess {String} [data.providerStatuses.plugin] 插件标识，当前为 <code>omniforest</code>。状态缺失或过期时省略。
 * @apiSuccess {Boolean} [data.providerStatuses.dummy] 实例是否以模拟模式运行。状态缺失或过期时省略。
 * @apiSuccess {Number} data.providerStatuses.contactId 服务节点的触点标识，仅供诊断关联。
 * @apiSuccess {String} data.providerStatuses.domain 实例所属域。
 * @apiSuccess {String} data.providerStatuses.state 实例报告的运行状态；缺失或过期时为 unknown。
 * @apiSuccess {String} data.providerStatuses.stage 初始化或运行阶段；缺失或过期时为 unknown。
 * @apiSuccess {Boolean} data.providerStatuses.ready 该实例是否已就绪。
 * @apiSuccess {String} data.providerStatuses.error 实例错误说明，无错误时为空字符串。
 * @apiSuccess {String[]} data.providerStatuses.actions 实例报告的操作列表。
 * @apiSuccess {Number} data.providerStatuses.maxConcurrency 实例报告的并发上限。
 * @apiSuccess {Number} data.providerStatuses.inFlight 该服务节点正在处理的请求数。
 * @apiSuccess {Number} data.providerStatuses.availableCapacity 该实例当前可接收的请求数。
 * @apiSuccess {Number[]} data.providerStatuses.activeRequests 实例报告的活动请求标识列表。
 * @apiSuccess {Number} data.providerStatuses.updatedAt 节点状态最近更新的 Unix 毫秒时间戳；尚无状态记录时为 0。
 * @apiSuccess {String} data.readiness 状态信息标识，当前为 <code>reported</code>。
 * @apiSuccess {String} data.mode 推理模式标识，当前为 <code>tile</code>。
 *
 * @apiSuccessExample {json} 检测与分割均可用（HTTP 200）
 *     {
 *         "code": 0,
 *         "data": {
 *             "plugin": "OmniForest",
 *             "unit": "OmniForest",
 *             "actions": ["detection", "segment"],
 *             "formats": ["jpeg", "png"],
 *             "maxFiles": 1,
 *             "maxBytes": 20971520,
 *             "maxPixels": 20000000,
 *             "scoreThreshold": 0.3,
 *             "online": true,
 *             "providers": 1,
 *             "ready": true,
 *             "readyProviders": 1,
 *             "availableCapacity": 1,
 *             "providerStatuses": [{
 *                 "unit": "OmniForest",
 *                 "plugin": "omniforest",
 *                 "contactId": 22003303,
 *                 "domain": "default_domain",
 *                 "state": "ready",
 *                 "stage": "ready",
 *                 "ready": true,
 *                 "error": "",
 *                 "dummy": false,
 *                 "actions": ["detection", "segment"],
 *                 "maxConcurrency": 1,
 *                 "inFlight": 0,
 *                 "activeRequests": [],
 *                 "availableCapacity": 1,
 *                 "updatedAt": 1792972800000
 *             }],
 *             "readiness": "reported",
 *             "mode": "tile"
 *         }
 *     }
 *
 * @apiError (错误响应) {Number} code 非零状态码，表示查询失败。
 * @apiError (错误响应) {Object} data 错误信息。
 * @apiError (错误响应) {String} data.message 错误原因。
 *
 * @apiError 401 令牌或设备信息无效。检查令牌及设备请求头。
 * @apiError 405 请求方法错误，能力接口应使用 GET。
 * @apiError 502 查询失败，可稍后重试。
 * @apiError 503 森林服务暂不可用，可稍后重试或联系服务提供方。
 *
 * @apiErrorExample {json} 森林服务暂不可用（HTTP 503）
 *     {
 *         "code": 30,
 *         "data": {
 *             "message": "Forest capability unavailable"
 *         }
 *     }
 *
 * @apiSuccessExample {json} 查询成功但没有在线实例（HTTP 200）
 *     {
 *         "code": 0,
 *         "data": {
 *             "plugin": "OmniForest",
 *             "unit": "OmniForest",
 *             "actions": [
 *                 "detection"
 *             ],
 *             "formats": [
 *                 "jpeg",
 *                 "png"
 *             ],
 *             "maxFiles": 1,
 *             "maxBytes": 20971520,
 *             "maxPixels": 20000000,
 *             "scoreThreshold": 0.3,
 *             "online": false,
 *             "providers": 0,
 *             "ready": false,
 *             "readyProviders": 0,
 *             "availableCapacity": 0,
 *             "providerStatuses": [],
 *             "readiness": "reported",
 *             "mode": "tile"
 *         }
 *     }
 *
 */
