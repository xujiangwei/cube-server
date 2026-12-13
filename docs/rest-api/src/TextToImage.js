/**
 * @api {post} /aigc/text2image/:token 文生图异步任务
 * @apiName 文生图异步任务
 * @apiGroup Natural_Language_Processing
 * @apiVersion 1.0.0
 *
 * @apiDescription 提交 GeneratingImage 文生图任务。请求只在任务进入 Java service 的单元队列后返回，图片推理在后台执行。
 *                 <p>先用 <code>POST /aigc/channel/{token}</code> 创建频道并指定 <code>unit=GeneratingImage</code>，再提交本接口。频道归属于创建它的用户和 service，后续提交与查询使用该用户的有效 Token。</p>
 *                 <p>HTTP 200 只表示任务已受理。保存 <code>imageTask.sn</code>，用 <code>GET /aigc/channel/{token}?cc={channel}</code> 轮询。频道只展示最近一次图像任务，读取 <code>lastRecord.sn</code> 时必须与提交的 SN 比较。</p>
 *                 <p>轮询返回的 <code>queued</code> 和 <code>running</code> 表示任务仍在处理。<code>succeeded</code> 时从 <code>lastRecord.resultPayload.images[]</code> 读取每张图片的实际 <code>width</code>、<code>height</code> 和 <code>seed</code>，从其 <code>fileLabel</code> 读取文件标签，并使用 <code>fileURL</code> 或 <code>fileSecureURL</code> 下载图片。<code>failed</code> 时读取 <code>imageTask.stateCode</code>，失败任务仍可查询，频道可继续提交下一次任务。</p>
 *                 <p>应答直接返回频道 JSON。顶层 <code>code</code> 为频道码，任务是否成功由 <code>imageTask.status</code> 与 <code>imageTask.stateCode</code> 判断。成功记录中的 <code>answerFileLabels</code> 和兼容字段 <code>fileLabels</code> 均包含相同的图片文件标签。示例中的任务号、文件码、文件大小、时间和访问令牌为示意值，下载地址以实际返回为准。</p>
 *                 <p>Java 等待被中断时会结束 Java 侧等待并发布失败终态，Python 推理遵循自身执行与超时机制。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/aigc/text2image/{token}
 *
 * @apiExample {json} 使用 Python 单元默认参数
 *     {
 *         "channel": "mnxRSaLdPuHEVaKA",
 *         "content": "一座被晨雾包围的山间木屋，电影感光线"
 *     }
 *
 * @apiParam {String} token 授权令牌。
 * @apiBody {String} channel 已创建的频道码。创建频道时应指定 <code>unit=GeneratingImage</code>。
 * @apiBody {String} content 非空文生图提示词。
 * @apiBody {String} [unit] 文生图单元，仅支持 <code>GeneratingImage</code>，省略时使用此默认值。
 * @apiBody {Object} [option] 图片生成选项。省略的字段由 Python 单元配置决定，像素总量和模型限制由 Python 校验。
 * @apiBody {Number} [option.width] 图片宽度，正整数，范围为 16 到 2147483647，且必须是 16 的倍数。
 * @apiBody {Number} [option.height] 图片高度，正整数，范围为 16 到 2147483647，且必须是 16 的倍数。
 * @apiBody {Number} [option.numInferenceSteps] 推理步数，正整数，最大为 2147483647。
 * @apiBody {Number} [option.seed] 随机种子，整数范围为 0 到 4294967295。
 *
 * @apiSuccess {String} code 频道代码。
 * @apiSuccess {Boolean} processing 当前频道是否仍在处理图像任务。
 * @apiSuccess {Number} lastMetaSn 最近一次任务序号，与 <code>imageTask.sn</code> 相同。
 * @apiSuccess {Object} imageTask 最近一次图像任务。
 * @apiSuccess {Number} imageTask.sn 本次提交的任务序号。
 * @apiSuccess {String} imageTask.unit 单元名。
 * @apiSuccess {String} imageTask.status 任务状态：<code>queued</code>、<code>running</code>、<code>succeeded</code> 或 <code>failed</code>。
 * @apiSuccess {Number} imageTask.stateCode AIGC 状态码；处理中为 <code>7</code>，成功为 <code>0</code>，失败时为具体失败码。
 * @apiSuccess {Object} [lastRecord] 轮询时返回最近一次成功记录，通过 <code>lastRecord.sn</code> 关联本次任务。
 * @apiSuccess {Object} [lastRecord.resultPayload] Python 返回的图片生成结果，包含模型、图片与完整生效参数。
 * @apiSuccess {Object[]} [lastRecord.resultPayload.images] 图片列表，每项包含 <code>fileLabel</code>、<code>width</code>、<code>height</code> 和 <code>seed</code>。
 * @apiSuccess {Object} [lastRecord.resultPayload.parameters] 推理参数，包含 <code>numInferenceSteps</code>、<code>guidanceScale</code> 和 <code>maxSequenceLength</code>。
 * @apiSuccess {Object[]} [lastRecord.answerFileLabels] 生成图片的文件标签列表。
 * @apiSuccess {Object[]} [lastRecord.fileLabels] 与 <code>answerFileLabels</code> 相同的兼容字段。
 *
 * @apiSuccessExample {json} 受理成功（HTTP 200）
 *     {
 *         "code": "mnxRSaLdPuHEVaKA",
 *         "creationTime": 1797134400000,
 *         "participant": "image-client",
 *         "language": "zh",
 *         "activeTimestamp": 1797134401000,
 *         "rounds": 0,
 *         "processing": true,
 *         "totalQueryWords": 0,
 *         "totalAnswerWords": 0,
 *         "lastMetaSn": 1884444000000000001,
 *         "imageTask": {
 *             "sn": 1884444000000000001,
 *             "unit": "GeneratingImage",
 *             "status": "queued",
 *             "stateCode": 7
 *         }
 *     }
 *
 * @apiError 400 请求体、提示词或图片选项非法。
 * @apiError 401 Token 无效、过期或缺失。
 * @apiError 403 Token 不属于该频道。
 * @apiError 404 频道不存在或已经回收。
 * @apiError 429 频道正在处理其他任务。
 * @apiError 503 GeneratingImage 单元、service 或用量服务未就绪。
 * @apiError 504 service 在 30 秒受理窗口内没有返回提交应答。
 *
 * @apiExample {url} 轮询频道
 *     http://211.157.179.37:7010/aigc/channel/{token}?cc=mnxRSaLdPuHEVaKA
 *
 * @apiSuccessExample {json} 轮询得到成功结果（HTTP 200）
 *     {
 *         "code": "mnxRSaLdPuHEVaKA",
 *         "creationTime": 1797134400000,
 *         "participant": "image-client",
 *         "language": "zh",
 *         "activeTimestamp": 1797134424500,
 *         "rounds": 1,
 *         "processing": false,
 *         "totalQueryWords": 18,
 *         "totalAnswerWords": 6,
 *         "lastMetaSn": 1884444000000000001,
 *         "imageTask": {
 *             "sn": 1884444000000000001,
 *             "unit": "GeneratingImage",
 *             "status": "succeeded",
 *             "stateCode": 0
 *         },
 *         "lastRecord": {
 *             "sn": 1884444000000000001,
 *             "unit": "GeneratingImage",
 *             "query": "一座被晨雾包围的山间木屋，电影感光线",
 *             "answer": "已生成图片。",
 *             "thought": "",
 *             "resultPayload": {
 *                 "model": "TextToImage",
 *                 "images": [
 *                     {
 *                         "width": 1024,
 *                         "height": 1024,
 *                         "seed": 4294967295,
 *                         "fileLabel": {
 *                             "id": 1884444000000000002,
 *                             "domain": "example.com",
 *                             "fileCode": "GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW",
 *                             "ownerId": 10001,
 *                             "fileName": "generated.png",
 *                             "fileSize": 1248392,
 *                             "lastModified": 1797134423500,
 *                             "completedTime": 1797134424000,
 *                             "expiryTime": 1797220824000,
 *                             "fileType": "png",
 *                             "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}",
 *                             "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}"
 *                         }
 *                     }
 *                 ],
 *                 "parameters": {
 *                     "numInferenceSteps": 8,
 *                     "guidanceScale": 1.0,
 *                     "maxSequenceLength": 512
 *                 }
 *             },
 *             "answerFileLabels": [
 *                 {
 *                     "id": 1884444000000000002,
 *                     "domain": "example.com",
 *                     "fileCode": "GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW",
 *                     "ownerId": 10001,
 *                     "fileName": "generated.png",
 *                     "fileSize": 1248392,
 *                     "lastModified": 1797134423500,
 *                     "completedTime": 1797134424000,
 *                     "expiryTime": 1797220824000,
 *                     "fileType": "png",
 *                     "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}",
 *                     "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}"
 *                 }
 *             ],
 *             "fileLabels": [
 *                 {
 *                     "id": 1884444000000000002,
 *                     "domain": "example.com",
 *                     "fileCode": "GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW",
 *                     "ownerId": 10001,
 *                     "fileName": "generated.png",
 *                     "fileSize": 1248392,
 *                     "lastModified": 1797134423500,
 *                     "completedTime": 1797134424000,
 *                     "expiryTime": 1797220824000,
 *                     "fileType": "png",
 *                     "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}",
 *                     "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=GrzovpqsuCvCHatmTRmoPMvlSKqyfJCpkcFvKVcbcLxIWOevIfLLVxRmvwGwgxFW&type=png&token={token}"
 *                 }
 *             ],
 *             "timestamp": 1797134424498
 *         }
 *     }
 *
 */

