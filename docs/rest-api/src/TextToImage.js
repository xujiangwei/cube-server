/**
 * @apiDefine ImageFileLabel
 * @apiSuccess {Object} result.images.fileLabel 生成图片的完整文件标签。
 * @apiSuccess {Number} result.images.fileLabel.id 文件标签 ID。
 * @apiSuccess {String} result.images.fileLabel.domain 文件所属域。
 * @apiSuccess {String} result.images.fileLabel.fileCode 上传完成的文件码，后续文件接口使用该值。
 * @apiSuccess {Number} result.images.fileLabel.ownerId 文件所有者的触点 ID。
 * @apiSuccess {String} result.images.fileLabel.fileName 原始文件名。
 * @apiSuccess {Number} result.images.fileLabel.fileSize 文件大小，单位：字节。
 * @apiSuccess {Number} result.images.fileLabel.lastModified 原文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} result.images.fileLabel.completedTime 上传完成时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} result.images.fileLabel.expiryTime 文件到期时间，Unix 毫秒时间戳。
 * @apiSuccess {String} result.images.fileLabel.fileType 文件类型的扩展名，如 png、jpg。
 * @apiSuccess {String} [result.images.fileLabel.md5] 文件内容的 MD5 摘要。
 * @apiSuccess {String} [result.images.fileLabel.sha1] 文件内容的 SHA-1 摘要。
 * @apiSuccess {String} [result.images.fileLabel.fileURL] HTTP 文件访问地址。
 * @apiSuccess {String} [result.images.fileLabel.fileSecureURL] HTTPS 文件访问地址。
 * @apiSuccess {String} [result.images.fileLabel.externalURL] 文件的外部来源地址。
 * @apiSuccess {Object} [result.images.fileLabel.context] 业务自定义键值对象，键为字符串，值可为任意 JSON 值；无固定子字段，例如 {"scene":"inspection"}。
 */


/**
 * @api {post} /aigc/text2image/:token 文本推理生成图片（执行）
 * @apiName 文本推理生成图片（执行）
 * @apiGroup Natural_Language_Processing
 * @apiVersion 1.0.0
 *
 * @apiDescription 根据文字描述生成图片。提交成功后返回操作序号，用查询接口获取状态与结果。
 *                 <p>先创建频道并指定 <code>unit=GeneratingImage</code>，再提交本接口。保存应答中的 <code>sn</code>，调用“文本推理生成图片（查询）”读取状态与图片结果。同一时间一个频道只处理一个任务，频道正忙时任务状态为 <code>26</code>。</p>
 *                 <p>HTTP 200 返回任务当前状态。初始 <code>state=7</code> 表示正在处理，快速完成的任务可能直接返回 <code>state=0</code> 和 <code>result</code>，快速失败的任务可能直接返回错误状态。提交后的频道归属、参数和生成错误也通过 <code>state</code> 返回。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/aigc/text2image/{token}
 *
 * @apiExample {json} 提交图片生成任务
 *     {
 *         "channel": "mnxRSaLdPuHEVaKA",
 *         "content": "一座被晨雾包围的山间木屋，电影感光线",
 *         "option": {
 *             "width": 1024,
 *             "height": 1024,
 *             "numInferenceSteps": 8,
 *             "seed": 4294967295
 *         }
 *     }
 *
 * @apiParam {String} token 授权令牌。
 *
 * @apiBody {String} channel 图片生成频道码。创建频道时指定 <code>unit=GeneratingImage</code>，填入返回的 <code>code</code>。
 * @apiBody {String} content 非空图片描述文本。
 * @apiBody {String} [unit] 图片生成模型名称，默认为 <code>GeneratingImage</code>。
 * @apiBody {Object} [option] 图片生成选项。省略的字段使用服务默认值，取值须在服务提供方公布的范围内。
 * @apiBody {Number} [option.width] 图片宽度，正整数且必须为 16 的倍数。
 * @apiBody {Number} [option.height] 图片高度，正整数且必须为 16 的倍数。
 * @apiBody {Number} [option.numInferenceSteps] 推理步数，正整数。
 * @apiBody {Number} [option.seed] 随机种子，整数范围为 0 到 4294967295。
 *
 * @apiSuccess {Number} sn 本次任务的操作序号，用于查询任务状态与结果。
 * @apiSuccess {Number} state 当前状态码，初始为 <code>7</code>（正在处理），成功为 <code>0</code>。错误状态见查询接口。
 * @apiSuccess {Number} timestamp 任务创建时间，Unix 毫秒时间戳。
 * @apiSuccess {Object} [result] 已完成任务的图片生成结果，字段与查询接口的 <code>result</code> 一致。
 *
 * @apiSuccessExample {json} 受理成功（HTTP 200）
 *     {
 *         "sn": 1884444000000000001,
 *         "state": 7,
 *         "timestamp": 1797134401000
 *     }
 *
 * @apiError 400 请求体、图片描述或图片选项非法。
 * @apiError 401 Token 无效、过期或缺失。
 * @apiError 404 提交时频道路由不存在或已失效，请重新申请频道。
 * @apiError 503 提交时图片生成服务暂不可用，可稍后重试。
 *
 */


/**
 * @api {get} /aigc/text2image/:token 文本推理生成图片（查询）
 * @apiName 文本推理生成图片（查询）
 * @apiGroup Natural_Language_Processing
 * @apiVersion 1.0.0
 *
 * @apiDescription 使用执行接口返回的 <code>sn</code> 查询图片生成任务。<code>state=7</code> 时稍后重查，<code>0</code> 时从 <code>result</code> 读取生成结果，其他值按下方状态说明处理。
 *                 <p>每次任务使用独立的操作序号，同一频道开始后续任务后仍可查询此前任务的成功或失败结果。任务完成后，多次查询返回相同的生成内容，文件地址使用当前查询者的有效令牌。</p>
 *                 <p>查询者须与提交者属于同一域、同一用户。任务自创建起可查询一小时，请及时获取结果并保存图片。服务重启可能使查询失效。</p>
 *                 <p><code>result.images[]</code> 给出每张图片的实际尺寸、随机种子与文件标签。通过文件标签的 <code>fileURL</code> 或 <code>fileSecureURL</code> 下载图片，也可使用文件下载接口并传入 <code>fileCode</code>。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/aigc/text2image/{token}?sn=1884444000000000001
 *
 * @apiParam {String} token 授权令牌。
 *
 * @apiQuery {Number} sn 执行接口返回的操作序号。
 *
 * @apiSuccess {Number} sn 本次任务的操作序号，与查询参数一致。
 * @apiSuccess {Number} state 当前状态的状态码。相关状态码如下：
 *                            <p><code>0</code>：<span class="default-value">已完成</span></p>
 *                            <p><code>1</code>：<span class="default-value">生成参数不受支持</span></p>
 *                            <p><code>3</code>：<span class="default-value">频道不存在或已失效</span></p>
 *                            <p><code>4</code>：<span class="default-value">结果结构错误</span></p>
 *                            <p><code>7</code>：<span class="default-value">正在处理</span></p>
 *                            <p><code>9</code>：<span class="default-value">发生故障</span></p>
 *                            <p><code>12</code>：<span class="default-value">操作已中断</span></p>
 *                            <p><code>21</code>：<span class="default-value">提交者不属于该频道</span></p>
 *                            <p><code>22</code>：<span class="default-value">提交令牌无效或已过期</span></p>
 *                            <p><code>24</code>：<span class="default-value">无效的数据</span></p>
 *                            <p><code>25</code>：<span class="default-value">无法进行的操作</span></p>
 *                            <p><code>26</code>：<span class="default-value">频道或图片生成服务正忙，请稍后重新提交</span></p>
 *                            <p><code>27</code>：<span class="default-value">操作已停止</span></p>
 *                            <p><code>30</code>：<span class="default-value">图片生成服务暂不可用</span></p>
 *                            <p><code>31</code>：<span class="default-value">图片生成服务故障</span></p>
 *                            <p><code>32</code>：<span class="default-value">图片文件处理失败</span></p>
 *                            <p><code>34</code>：<span class="default-value">用量服务暂不可用</span></p>
 *                            <p><code>35</code>：<span class="default-value">处理超时</span></p>
 * @apiSuccess {Number} timestamp 任务创建时间，Unix 毫秒时间戳。
 * @apiSuccess {Object} [result] 图片生成结果。仅 <code>state=0</code> 时返回。
 * @apiSuccess {Number} result.sn 生成记录序号。
 * @apiSuccess {String} result.content 本次任务提交的图片描述文本。
 * @apiSuccess {String} result.answer 结果说明文本。
 * @apiSuccess {String} result.unit 本次任务使用的图片生成模型名称。
 * @apiSuccess {Object[]} result.images 生成的图片列表，每项包含尺寸、随机种子与文件标签。
 * @apiSuccess {Number} result.images.width 图片宽度，单位：像素。
 * @apiSuccess {Number} result.images.height 图片高度，单位：像素。
 * @apiSuccess {Number} result.images.seed 本次生成使用的随机种子。
 * @apiUse ImageFileLabel
 * @apiSuccess {Object} result.parameters 本次生成实际生效的全部参数，具体字段取决于所用模型。
 * @apiSuccess {Number} result.parameters.numInferenceSteps 实际使用的推理步数。
 * @apiSuccess {Number} result.parameters.guidanceScale 实际使用的引导系数。
 * @apiSuccess {Number} result.parameters.maxSequenceLength 实际使用的最大序列长度。
 * @apiSuccess {Number} result.timestamp 结果生成时间，Unix 毫秒时间戳。
 *
 * @apiSuccessExample {json} 正在处理（HTTP 200）
 *     {
 *         "sn": 1884444000000000001,
 *         "state": 7,
 *         "timestamp": 1797134401000
 *     }
 *
 * @apiSuccessExample {json} 生成成功（HTTP 200）
 *     {
 *         "sn": 1884444000000000001,
 *         "state": 0,
 *         "timestamp": 1797134401000,
 *         "result": {
 *             "sn": 1884444000000000002,
 *             "content": "一座被晨雾包围的山间木屋，电影感光线",
 *             "answer": "已生成图片。",
 *             "unit": "GeneratingImage",
 *             "images": [
 *                 {
 *                     "width": 1024,
 *                     "height": 1024,
 *                     "seed": 4294967295,
 *                     "fileLabel": {
 *                         "id": 1884444000000000003,
 *                         "domain": "example.com",
 *                         "fileCode": "GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW",
 *                         "ownerId": 10001,
 *                         "fileName": "generated.png",
 *                         "fileSize": 1248392,
 *                         "lastModified": 1797134423500,
 *                         "completedTime": 1797134424000,
 *                         "expiryTime": 1797220824000,
 *                         "fileType": "png",
 *                         "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}",
 *                         "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}"
 *                     }
 *                 }
 *             ],
 *             "parameters": {
 *                 "numInferenceSteps": 8,
 *                 "guidanceScale": 1.0,
 *                 "maxSequenceLength": 512
 *             },
 *             "timestamp": 1797134424500
 *         }
 *     }
 *
 * @apiSuccessExample {json} 频道正忙（HTTP 200）
 *     {
 *         "sn": 1884444000000000004,
 *         "state": 26,
 *         "timestamp": 1797134402000
 *     }
 *
 * @apiExample {curl} 下载生成图片
 *     curl -L "http://211.157.179.37:7010/filestorage/file/?token={token}&fc={fileCode}&type=png" -o generated.png
 *
 * @apiError 401 Token 无效、过期或缺失。
 * @apiError 403 缺少操作序号、序号格式错误，或任务属于其他用户或域。
 * @apiError 404 操作序号不存在或任务已过期。
 *
 */
