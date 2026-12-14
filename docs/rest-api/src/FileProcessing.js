/**
 * @apiDefine File_Processing 文件处理
 */


/**
 * @api {post} /filestorage/operation/list/ 批量获取文件清单
 * @apiName 批量获取文件清单
 * @apiGroup File_Processing
 * @apiVersion 1.0.0
 * 
 * @apiDescription 分页读取当前用户的文件，按上传完成时间倒序排列。默认查询索引 <code>0</code> 至 <code>9</code>；下一页可使用 <code>begin=10</code>、<code>end=19</code>。
 *                 <p>从 <code>data.list</code> 读取文件标签，使用 <code>data.total</code> 判断是否还有数据。<code>hierarchy=true</code> 时一次返回根目录下的全部文件并忽略分页，此时响应字段差异见参数表。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/filestorage/operation/list/
 *
 * @apiExample {json} 按索引区间列出文件标签
 *     {
 *         "token": "UQYrEcbPaZhHSBvJippdpPrwvIfvuPlG",
 *         "begin": 0,
 *         "end": 9
 *     }
 *
 * @apiParamExample {json} 下一页：第 11 至 20 项
 *     {
 *         "token": "UQYrEcbPaZhHSBvJippdpPrwvIfvuPlG",
 *         "begin": 10,
 *         "end": 19
 *     }
 *
 * @apiHeader {String} [x-baize-api-version] 省略时返回 {sn,name,data}；设为 v1 时直接返回 data 对象。
 * @apiHeader {String} [x-baize-api-token] 可代替请求体中的 token；两处都提供时优先使用请求体。
 *
 * @apiBody {String} [token] 有效账号的令牌；与请求头 x-baize-api-token 至少提供一处。
 * @apiBody {Number} [begin] 指定查询位置的起始索引。默认值：<code>0</code>。
 * @apiBody {Number} [end] 指定查询位置的结束索引。默认值：<code>9</code>。
 * @apiBody {Boolean} [hierarchy] 是否按目录层级读取。默认值：<code>false</code>。<br/>
 *                              设为 <code>true</code> 时先取该用户的根目录，再一次性返回根目录下的全部文件，
 *                              此时 <code>begin</code> / <code>end</code> 被忽略，且响应中不含 <code>ownerId</code>、<code>domain</code>、<code>begin</code>、<code>end</code> 字段。
 *
 * @apiSuccess {Number} sn 本次请求的流水号。
 * @apiSuccess {String} name 本次请求的名称。
 * @apiSuccess {Object} data 数据。
 * @apiSuccess {Number} data.ownerId 文件所属者的触点ID 。
 * @apiSuccess {String} data.domain 文件所属者所在的域。
 * @apiSuccess {Number} data.total 文件总数量。
 * @apiSuccess {Object[]} data.list 文件数据清单，每个元素为一个文件标签对象。
 * @apiSuccess {Number} data.list.id 文件标签 ID。
 * @apiSuccess {String} data.list.domain 文件所属域。
 * @apiSuccess {String} data.list.fileCode 上传完成的文件码，后续文件接口使用该值。
 * @apiSuccess {Number} data.list.ownerId 文件所有者的触点 ID。
 * @apiSuccess {String} data.list.fileName 原始文件名。
 * @apiSuccess {Number} data.list.fileSize 文件大小，单位：字节。
 * @apiSuccess {Number} data.list.lastModified 原文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.list.completedTime 上传完成时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.list.expiryTime 文件到期时间，Unix 毫秒时间戳。
 * @apiSuccess {String} data.list.fileType 文件类型的扩展名，如 jpg、mp3、pdf。
 * @apiSuccess {String} [data.list.md5] 文件内容的 MD5 摘要。
 * @apiSuccess {String} [data.list.sha1] 文件内容的 SHA-1 摘要。
 * @apiSuccess {String} [data.list.fileURL] HTTP 文件访问地址。
 * @apiSuccess {String} [data.list.fileSecureURL] HTTPS 文件访问地址。
 * @apiSuccess {String} [data.list.directURL] 存在时返回的文件直连地址，精简表示可省略。
 * @apiSuccess {String} [data.list.externalURL] 文件的外部来源地址。
 * @apiSuccess {Object} [data.list.context] 业务自定义键值对象，键为字符串，值可为任意 JSON 值；无固定子字段，例如 {"scene":"inspection"}。
 * @apiSuccess {Number} data.begin 文件清单数据的起始索引。
 * @apiSuccess {Number} data.end 文件清单数据的结束索引。
 *
 * @apiSuccessExample {json} 应答示例（HTTP 200）
 *     {
 *         "sn": 896144295,
 *         "name": "listFileLabels",
 *         "data": {
 *             "ownerId": 22003303,
 *             "domain": "default_domain",
 *             "total": 2,
 *             "begin": 0,
 *             "end": 9,
 *             "list": [
 *                 {
 *                     "fileName": "新闻.docx",
 *                     "completedTime": 1704861088556,
 *                     "fileCode": "XUvHsheBTvyQusIRBQCpANdxojdHtLHgWvxhYBZAkECKgizIlpZwwZCNxbKvmCeK",
 *                     "ownerId": 22003303,
 *                     "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=XUvHsheBTvyQusIRBQCpANdxojdHtLHgWvxhYBZAkECKgizIlpZwwZCNxbKvmCeK&type=docx",
 *                     "sha1": "5acd0a81b871b71408b1fedd0e545c891340c8a1",
 *                     "fileSize": 51642,
 *                     "domain": "default_domain",
 *                     "expiryTime": 1707453088556,
 *                     "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=XUvHsheBTvyQusIRBQCpANdxojdHtLHgWvxhYBZAkECKgizIlpZwwZCNxbKvmCeK&type=docx",
 *                     "id": 3676603220,
 *                     "lastModified": 1704859312422,
 *                     "fileType": "docx",
 *                     "md5": "f107b6ac58928539f822cbbdfc5ef5f2"
 *                 },
 *                 {
 *                     "fileName": "黟县国际乡村旅游度假区.txt",
 *                     "completedTime": 1703942996049,
 *                     "fileCode": "ZZwzeQjuMqAZQLQOHlHwNSelKSYrRkTzKOHKZgfxOXcJYZBzEgyFiSthFOKVmpRk",
 *                     "ownerId": 22003303,
 *                     "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=ZZwzeQjuMqAZQLQOHlHwNSelKSYrRkTzKOHKZgfxOXcJYZBzEgyFiSthFOKVmpRk&type=txt",
 *                     "sha1": "5b208b20aaffbe3e2e12b39d2bbb249838773e1c",
 *                     "fileSize": 6303,
 *                     "domain": "default_domain",
 *                     "expiryTime": 1706534996049,
 *                     "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=ZZwzeQjuMqAZQLQOHlHwNSelKSYrRkTzKOHKZgfxOXcJYZBzEgyFiSthFOKVmpRk&type=txt",
 *                     "id": 3397137026,
 *                     "lastModified": 1701756454027,
 *                     "fileType": "txt",
 *                     "md5": "8b49315f06e7a312c89eb8028b1c6d2c"
 *                 }
 *             ]
 *         }
 *     }
 *
 * @apiError 400 查找数据时发生错误。
 * @apiError 401 Token 无效。
 * @apiError 403 参数错误。
 * @apiError 404 未找到数据。
 *
 * @apiSuccessExample {json} 没有可用文件或已翻到列表末尾（HTTP 200）
 *     {
 *         "sn": 896144296,
 *         "name": "listFileLabels",
 *         "data": {
 *             "ownerId": 22003303,
 *             "domain": "default_domain",
 *             "total": 0,
 *             "begin": 10,
 *             "end": 19,
 *             "list": []
 *         }
 *     }
 *
 */


/**
 * @api {post} /filestorage/operation/find/ 查找已上传的文件
 * @apiName 查找已上传的文件
 * @apiGroup File_Processing
 * @apiVersion 1.0.0
 *
 * @apiDescription 按文件码、文件名或 MD5 查找当前用户可访问的文件。建议每次只选择一种查询方式；已知文件码时优先使用 <code>fileCode</code>。
 *                 <p>默认从 <code>data.list</code> 读取匹配的文件标签，确认文件码和类型后再调用下载或后续处理接口。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/filestorage/operation/find/
 *
 * @apiExample {json} 按文件码查找文件标签
 *     {
 *         "token": "dbCdxBbfCWAMQprkXroWcLjDWRrtMMsi",
 *         "fileCode": "pAjoxDqsuCvCHatmTRmoPMvlSKqyfJCDIgRbanuvcPZIWOevIfLLVxRmvwUUkJlm"
 *     }
 *
 * @apiParamExample {json} 按文件名查找文件标签
 *     {
 *         "token": "dbCdxBbfCWAMQprkXroWcLjDWRrtMMsi",
 *         "fileName": "yuebing.wav"
 *     }
 *
 * @apiParamExample {json} 按MD5查找文件标签
 *     {
 *         "token": "dbCdxBbfCWAMQprkXroWcLjDWRrtMMsi",
 *         "md5": "354f1fbdb30e5dcce26edaf06d1f5252"
 *     }
 *
 * @apiHeader {String} [x-baize-api-version] 省略时返回 {sn,name,data}；设为 v1 时直接返回 data 对象。
 * @apiHeader {String} [x-baize-api-token] 可代替请求体中的 token；两处都提供时优先使用请求体。
 *
 * @apiBody {String} [token] 有效账号的令牌；与请求头 x-baize-api-token 至少提供一处。
 * @apiBody {String} [fileName] 通过原文件名查询。兼容字段名 filename。
 * @apiBody {String} [md5] 按照文件的 MD5 进行查询。
 * @apiBody {String} [fileCode] 按照文件码进行查询。
 *
 * @apiBody {Boolean} [verify=false] 设为 true 时只返回文件内容实际存在的记录，用于确认文件可供后续处理。
 *
 * @apiSuccess {Number} sn 默认响应的请求流水号。
 * @apiSuccess {String} name 默认响应的操作名，为 findFile。
 *
 * @apiSuccess {Object} data 查找结果。
 * @apiSuccess {String} data.domain 文件查询所在的域。
 * @apiSuccess {Number} data.contactId 发起查询的触点 ID。
 * @apiSuccess {Object[]} data.list 查找到的文件数据清单。
 * @apiSuccess {Number} data.list.id 文件标签 ID。
 * @apiSuccess {String} data.list.domain 文件所属域。
 * @apiSuccess {String} data.list.fileCode 上传完成的文件码，后续文件接口使用该值。
 * @apiSuccess {Number} data.list.ownerId 文件所有者的触点 ID。
 * @apiSuccess {String} data.list.fileName 原始文件名。
 * @apiSuccess {Number} data.list.fileSize 文件大小，单位：字节。
 * @apiSuccess {Number} data.list.lastModified 原文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.list.completedTime 上传完成时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.list.expiryTime 文件到期时间，Unix 毫秒时间戳。
 * @apiSuccess {String} data.list.fileType 文件类型的扩展名，如 jpg、mp3、pdf。
 * @apiSuccess {String} [data.list.md5] 文件内容的 MD5 摘要。
 * @apiSuccess {String} [data.list.sha1] 文件内容的 SHA-1 摘要。
 * @apiSuccess {String} [data.list.fileURL] HTTP 文件访问地址。
 * @apiSuccess {String} [data.list.fileSecureURL] HTTPS 文件访问地址。
 * @apiSuccess {String} [data.list.directURL] 存在时返回的文件直连地址，精简表示可省略。
 * @apiSuccess {String} [data.list.externalURL] 文件的外部来源地址。
 * @apiSuccess {Object} [data.list.context] 业务自定义键值对象，键为字符串，值可为任意 JSON 值；无固定子字段，例如 {"scene":"inspection"}。
 *
 * @apiSuccessExample {json} 应答示例（HTTP 200）
 *     {
 *         "sn": 2240457160,
 *         "name": "findFile",
 *         "data": {
 *             "domain": "default_domain",
 *             "contactId": 20230001,
 *             "list": [
 *                 {
 *                     "fileName": "yuebing.wav",
 *                     "completedTime": 1681613195560,
 *                     "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *                     "ownerId": 20230001,
 *                     "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx&type=wav",
 *                     "sha1": "0f6de9dceafff20f2146f3beb88ffdb84ad106db",
 *                     "fileSize": 10248112,
 *                     "domain": "default_domain",
 *                     "expiryTime": 1684205195560,
 *                     "directURL": "http://211.157.179.37:6080/files/UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *                     "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx&type=wav",
 *                     "id": 3222371014,
 *                     "lastModified": 1607927012129,
 *                     "fileType": "wav",
 *                     "md5": "354f1fbdb30e5dcce26edaf06d1f5252"
 *                 }
 *             ]
 *         }
 *     }
 * 
 * @apiError 400 查找数据时发生错误。
 * @apiError 401 Token 无效。
 * @apiError 403 参数错误。
 * @apiError 404 未找到数据。
 *
 */



/**
 * @api {post} /filestorage/operation/delete/ 删除已上传的文件
 * @apiName 删除已上传的文件
 * @apiGroup File_Processing
 * @apiVersion 1.0.0
 *
 * @apiDescription 通过 <code>fileCodeList</code> 或 <code>md5List</code> 删除已上传文件，至少提供一种清单。调用前可用查找接口确认目标。
 *                 <p>默认从 <code>data.list</code> 读取删除结果。删除后，使用原文件的下载或分析功能可能不可用；应用应同步移除对应文件入口。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/filestorage/operation/delete/
 *
 * @apiExample {json} 按文件码清单批量删除文件
 *     {
 *         "token": "dbCdxBbfCWAMQprkXroWcLjDWRrtMMsi",
 *         "fileCodeList": [
 *             "ZwWjxuebTvyQusIRBQCpANsMdYfWGyhTWVkuLBZnXePmVXoKAPmWwMPNXbkvzpRK",
 *             "CSoqOXtVMCjScTDoKvsPkQUFbVKCRLSXKKKqOdfaXRcmVXOKACMWJZpnkbXVZpEx"
 *          ]
 *     }
 *
 * @apiParamExample {json} 按MD5 清单批量删除文件
 *     {
 *         "token": "dbCdxBbfCWAMQprkXroWcLjDWRrtMMsi",
 *         "md5List": [
 *             "354f1fbdb30e5dcce26edaf06d1f5252",
 *             "112629479e47e90164f7ecc3e752f0d2"
 *         ]
 *     }
 *
 * @apiHeader {String} [x-baize-api-version] 省略时返回 {sn,name,data}；设为 v1 时直接返回 data 对象。
 * @apiHeader {String} [x-baize-api-token] 可代替请求体中的 token；两处都提供时优先使用请求体。
 *
 * @apiBody {String} [token] 有效账号的令牌；与请求头 x-baize-api-token 至少提供一处。
 * @apiBody {Array} [fileCodeList] 指定待删除文件的文件码列表。
 * @apiBody {Array} [md5List] 指定待删除文件的 MD5 码列表。
 *
 * @apiSuccess {Number} sn 本次请求的流水号。
 * @apiSuccess {String} name 本次请求的名称。
 * @apiSuccess {Object} data 数据。
 * @apiSuccess {Object[]} data.list 已删除的文件数据清单，每个元素为一个文件标签对象。
 * @apiSuccess {Number} data.list.id 文件标签 ID。
 * @apiSuccess {String} data.list.domain 文件所属域。
 * @apiSuccess {String} data.list.fileCode 上传完成的文件码，后续文件接口使用该值。
 * @apiSuccess {Number} data.list.ownerId 文件所有者的触点 ID。
 * @apiSuccess {String} data.list.fileName 原始文件名。
 * @apiSuccess {Number} data.list.fileSize 文件大小，单位：字节。
 * @apiSuccess {Number} data.list.lastModified 原文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.list.completedTime 上传完成时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.list.expiryTime 文件到期时间，Unix 毫秒时间戳。
 * @apiSuccess {String} data.list.fileType 文件类型的扩展名，如 jpg、mp3、pdf。
 * @apiSuccess {String} [data.list.md5] 文件内容的 MD5 摘要。
 * @apiSuccess {String} [data.list.sha1] 文件内容的 SHA-1 摘要。
 * @apiSuccess {String} [data.list.fileURL] HTTP 文件访问地址。
 * @apiSuccess {String} [data.list.fileSecureURL] HTTPS 文件访问地址。
 * @apiSuccess {String} [data.list.directURL] 存在时返回的文件直连地址，精简表示可省略。
 * @apiSuccess {String} [data.list.externalURL] 文件的外部来源地址。
 * @apiSuccess {Object} [data.list.context] 业务自定义键值对象，键为字符串，值可为任意 JSON 值；无固定子字段，例如 {"scene":"inspection"}。
 *
 * @apiSuccessExample {json} 应答示例（HTTP 200）
 *     {
 *         "sn": 1498466208,
 *         "name": "deleteFile",
 *         "data": {
 *             "list": [
 *                 {
 *                     "fileName": "yuebing_1681977076354.wav",
 *                     "completedTime": 1681977076658,
 *                     "fileCode": "ZwWjxuebTvyQusIRBQCpANsMdYfWGyhTWVkuLBZnXePmVXoKAPmWwMPNXbkvzpRK",
 *                     "ownerId": 20230001,
 *                     "fileSecureURL": "https://211.157.179.37:7017/filestorage/file/?fc=ZwWjxuebTvyQusIRBQCpANsMdYfWGyhTWVkuLBZnXePmVXoKAPmWwMPNXbkvzpRK",
 *                     "sha1": "0f6de9dceafff20f2146f3beb88ffdb84ad106db",
 *                     "fileSize": 10248112,
 *                     "domain": "default_domain",
 *                     "expiryTime": 1684569076658,
 *                     "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=ZwWjxuebTvyQusIRBQCpANsMdYfWGyhTWVkuLBZnXePmVXoKAPmWwMPNXbkvzpRK",
 *                     "id": 226243982,
 *                     "lastModified": 1681977076000,
 *                     "fileType": "wav",
 *                     "md5": "354f1fbdb30e5dcce26edaf06d1f5252"
 *                 }
 *             ]
 *         }
 *     }
 *
 * @apiError 400 查找数据时发生错误。
 * @apiError 401 Token 无效。
 * @apiError 403 参数错误。
 * @apiError 404 未找到数据。
 *
 */



/**
 * @api {post} /filestorage/file/ 上传文件数据
 * @apiName 上传文件数据
 * @apiGroup File_Processing
 * @apiVersion 1.0.0
 *
 * @apiDescription 以原始二进制请求体上传文件。将令牌和文件名放入查询参数，文件名中的中文、空格等字符应进行 URL 编码；不要使用 multipart/form-data 或将文件内容包装为 JSON。
 *                 <p>默认响应从 <code>data.fileCode</code> 读取文件码；后续音频、心理学、视觉或知识库接口都使用该值。提供 <code>filesize</code> 时须与实际字节数一致，<code>modified</code> 使用 Unix 毫秒时间戳。</p>
 *                 <p>下方 curl 示例发送 <code>hello</code> 的 5 个字节，并以 <code>sample.txt</code> 保存。使用 Windows PowerShell 时将命令名写为 <code>curl.exe</code>。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/filestorage/file/?token={token}&filename=sample.txt
 *
 * @apiParamExample {text} 上传 sample.txt 的原始字节
 *     hello
 *
 * @apiQuery {String} [token] Cube 令牌。也可通过 x-baize-api-token 请求头传递。
 * @apiQuery {String} filename 文件名。
 * @apiQuery {Number} [filesize] 文件大小，单位：字节。可选参数。
 * @apiQuery {Number} [modified] 文件最后修改时间。
 *
 * @apiQuery {Number} [sn] 请求流水号，不填时由服务生成。
 * @apiHeader {String} [x-baize-api-token] 在查询参数未填 token 时传递令牌。
 * @apiHeader {String} [x-baize-api-version] 设为 v1 时直接返回下列 data 对象中的字段。
 *
 * @apiBody {Binary} body 文件原始字节，示例正文为五个 UTF-8 字节 hello。
 *
 * @apiSuccess {Number} sn 本次请求的流水号。
 * @apiSuccess {String} name 本次请求的名称。
 * @apiSuccess {Object} data 数据。
 * @apiSuccess {String} data.fileName 文件名。
 * @apiSuccess {Number} data.fileSize 上传文件的大小，单位：字节。
 * @apiSuccess {String} data.fileCode 文件码。
 * @apiSuccess {Number} data.lastModified 文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.position 已写入服务器的文件数据位置，单位：字节。
 *
 * @apiSuccess {String} [data.state] 文件状态。completed 表示文件可用，pending 表示正在处理，可用查找接口确认就绪，failed 表示上传失败。
 * @apiSuccess {Object} [data.fileLabel] 文件就绪后可能返回的完整文件标签。文件码和文件名可直接从 data 读取。
 * @apiSuccess {String} data.fileLabel.fileCode 该文件的 64 字符文件码。
 * @apiSuccess {String} data.fileLabel.fileName 文件名。
 * @apiSuccess {String} [data.fileLabel.fileURL] 文件标签中的访问地址，下载时按下载接口认证。
 *
 * @apiSuccess (HTTP 200 · v1) {String} fileName 文件名。
 * @apiSuccess (HTTP 200 · v1) {Number} fileSize 上传文件的大小，单位：字节。
 * @apiSuccess (HTTP 200 · v1) {String} fileCode 文件码。
 * @apiSuccess (HTTP 200 · v1) {Number} lastModified 文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess (HTTP 200 · v1) {Number} position 已写入服务器的文件数据位置，单位：字节。
 * @apiSuccess (HTTP 200 · v1) {String} [state] 文件状态。completed 表示文件可用，pending 表示正在处理，可用查找接口确认就绪，failed 表示上传失败。
 * @apiSuccess (HTTP 200 · v1) {Object} [fileLabel] 文件就绪后可能返回的完整文件标签。文件码和文件名可直接从响应中读取。
 * @apiSuccess (HTTP 200 · v1) {String} fileLabel.fileCode 该文件的 64 字符文件码。
 * @apiSuccess (HTTP 200 · v1) {String} fileLabel.fileName 文件名。
 * @apiSuccess (HTTP 200 · v1) {String} [fileLabel.fileURL] 文件标签中的访问地址，下载时按下载接口认证。
 *
 * @apiSuccessExample {json} 文件正在处理，用 fileCode 确认就绪（HTTP 200）
 *     {
 *         "sn": 2114771911,
 *         "name": "uploadFile",
 *         "data": {
 *             "fileName": "sample.txt",
 *             "fileSize": 5,
 *             "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *             "lastModified": 1738564324101,
 *             "position": 5,
 *             "state": "pending"
 *         }
 *     }
 *
 * @apiSuccessExample {json} v1 直接读取文件上传状态（HTTP 200）
 *     {
 *         "fileName": "sample.txt",
 *         "fileSize": 5,
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *         "lastModified": 1738564324101,
 *         "position": 5,
 *         "state": "failed"
 *     }
 *
 * @apiError 401 Token 无效。
 * @apiError 403 参数错误。
 * @apiError 404 未找到令牌。
 * @apiError 406 令牌无效。
 * @apiError 503 接收数据错误。
 *
 */


/**
 * @api {get} /filestorage/file/ 下载文件数据
 * @apiName 下载文件数据
 * @apiGroup File_Processing
 * @apiVersion 1.0.0
 *
 * @apiDescription 使用文件码 <code>fc</code> 和令牌获取文件内容。成功响应为文件本身的二进制数据，客户端应保存或按文件类型展示。
 *                 <p>按响应的 Content-Type 解码，或保存原始字节。使用 curl 时用 --output 指定保存路径。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/filestorage/file/?token={token}&fc=UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx
 *
 * @apiQuery {String} [token] Cube 令牌。也可通过 x-baize-api-token 请求头传递。
 * @apiQuery {String} fc 指定文件码。
 * @apiQuery {String} [type] 文件类型的扩展名，如 png、pdf。省略或无法识别时，响应 Content-Type 使用文件标签中的类型。
 *
 * @apiQuery {String} [domain] 文件域。指定时，先对域名做 Base64 编码，再对查询值做 URL 编码。
 * @apiQuery {String} [device] 下载事件使用的设备标识。
 * @apiQuery {Number} [sn] 请求流水号，不填时由服务生成。
 * @apiHeader {String} [x-baize-api-token] 在查询参数未填 token 时传递令牌。
 * @apiSuccess (HTTP 200) {Binary} content 文件原始字节，按响应的 Content-Type 读取。
 *
 * @apiError 401 Token 无效。
 * @apiError 403 参数错误。
 * @apiError 404 未找到文件。
 * @apiError 406 令牌无效。
 * @apiError 503 接收数据错误。
 *
 * @apiSuccessExample {http} 音频文件响应（下方为内容说明）
 *     HTTP/1.1 200 OK
 *     Content-Type: audio/mpeg
 *
 *     <consultation_01.mp3 的二进制数据>
 */

/**
 * @api {post} /filestorage/operation/modify/ 修改文件的上下文数据
 * @apiName 修改文件的上下文数据
 * @apiGroup File_Processing
 * @apiVersion 1.0.0
 * 
 * @apiDescription 为文件保存业务元数据，例如场景、标签或业务记录 ID。必须同时提供 <code>fileCode</code> 和对象类型的 <code>context</code>。
 *                 <p><code>context</code> 整体替换已保存的内容，更新时须提交需要保留的所有键。提交空对象 <code>{}</code> 清空上下文，默认从 <code>data.context</code> 读取结果。</p>
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/filestorage/operation/modify/
 *
 * @apiExample {json} 用业务对象替换文件的上下文
 *     {
 *         "token": "UQYrEcbPaZhHSBvJippdpPrwvIfvuPlG",
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *         "context": {
 *             "scene": "inspection",
 *             "tags": [
 *                 "fire"
 *             ]
 *         }
 *     }
 *
 * @apiParamExample {json} 清空上下文
 *     {
 *         "token": "UQYrEcbPaZhHSBvJippdpPrwvIfvuPlG",
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *         "context": {}
 *     }
 *
 * @apiParamExample {json} v1：通过请求头认证并直接返回文件标签
 *     {
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *         "context": {
 *             "scene": "inspection",
 *             "tags": [
 *                 "fire"
 *             ]
 *         }
 *     }
 *
 * @apiHeader {String} [x-baize-api-token] 授权令牌。请求体中未提供 <code>token</code> 时使用。
 *
 * @apiHeader {String} [x-baize-api-version] 省略时返回 {sn,name,data}；设为 v1 时直接返回 data 对象。
 * @apiHeader {String} [x-baize-api-token] 可代替请求体中的 token；两处都提供时优先使用请求体。
 *
 * @apiBody {String} [token] 有效账号的令牌；与请求头 x-baize-api-token 至少提供一处。
 * @apiBody {String} fileCode 待修改文件的文件码。
 * @apiBody {Object} context 业务自定义键值对象，键为字符串，值可为任意 JSON 值，无固定子字段。例如 {"scene":"inspection","tags":["fire"]}。整体替换已保存的内容，{} 清空上下文。
 *
 * @apiSuccess {Number} sn 本次请求的流水号。
 * @apiSuccess {String} name 本次请求的名称。
 * @apiSuccess {Object} data 修改后的文件标签数据。
 * @apiSuccess {Number} data.id 文件标签 ID。
 * @apiSuccess {String} data.domain 文件所属域。
 * @apiSuccess {String} data.fileCode 上传完成的文件码，后续文件接口使用该值。
 * @apiSuccess {Number} data.ownerId 文件所有者的触点 ID。
 * @apiSuccess {String} data.fileName 原始文件名。
 * @apiSuccess {Number} data.fileSize 文件大小，单位：字节。
 * @apiSuccess {Number} data.lastModified 原文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.completedTime 上传完成时间，Unix 毫秒时间戳。
 * @apiSuccess {Number} data.expiryTime 文件到期时间，Unix 毫秒时间戳。
 * @apiSuccess {String} data.fileType 文件类型的扩展名，如 jpg、mp3、pdf。
 * @apiSuccess {String} [data.md5] 文件内容的 MD5 摘要。
 * @apiSuccess {String} [data.sha1] 文件内容的 SHA-1 摘要。
 * @apiSuccess {String} [data.fileURL] HTTP 文件访问地址。
 * @apiSuccess {String} [data.fileSecureURL] HTTPS 文件访问地址。
 * @apiSuccess {String} [data.directURL] 存在时返回的文件直连地址，精简表示可省略。
 * @apiSuccess {String} [data.externalURL] 文件的外部来源地址。
 * @apiSuccess {Object} [data.context] 业务自定义键值对象，键为字符串，值可为任意 JSON 值；无固定子字段，例如 {"scene":"inspection"}。
 *
 * @apiSuccess (HTTP 200 · v1) {Number} id 文件标签 ID。
 * @apiSuccess (HTTP 200 · v1) {String} domain 文件所属域。
 * @apiSuccess (HTTP 200 · v1) {String} fileCode 上传完成的文件码，后续文件接口使用该值。
 * @apiSuccess (HTTP 200 · v1) {Number} ownerId 文件所有者的触点 ID。
 * @apiSuccess (HTTP 200 · v1) {String} fileName 原始文件名。
 * @apiSuccess (HTTP 200 · v1) {Number} fileSize 文件大小，单位：字节。
 * @apiSuccess (HTTP 200 · v1) {Number} lastModified 原文件最后修改时间，Unix 毫秒时间戳。
 * @apiSuccess (HTTP 200 · v1) {Number} completedTime 上传完成时间，Unix 毫秒时间戳。
 * @apiSuccess (HTTP 200 · v1) {Number} expiryTime 文件到期时间，Unix 毫秒时间戳。
 * @apiSuccess (HTTP 200 · v1) {String} fileType 文件类型的扩展名，如 jpg、mp3、pdf。
 * @apiSuccess (HTTP 200 · v1) {String} [md5] 文件内容的 MD5 摘要。
 * @apiSuccess (HTTP 200 · v1) {String} [sha1] 文件内容的 SHA-1 摘要。
 * @apiSuccess (HTTP 200 · v1) {String} [fileURL] HTTP 文件访问地址。
 * @apiSuccess (HTTP 200 · v1) {String} [fileSecureURL] HTTPS 文件访问地址。
 * @apiSuccess (HTTP 200 · v1) {String} [directURL] 存在时返回的文件直连地址，精简表示可省略。
 * @apiSuccess (HTTP 200 · v1) {String} [externalURL] 文件的外部来源地址。
 * @apiSuccess (HTTP 200 · v1) {Object} [context] 业务自定义键值对象，键为字符串，值可为任意 JSON 值；无固定子字段，例如 {"scene":"inspection"}。
 *
 * @apiError 400 缺少 <code>fileCode</code> 或 <code>context</code> 。
 * @apiError 403 未提供令牌。
 * @apiError 404 文件不存在或修改失败。
 *
 * @apiSuccessExample {json} 默认响应：修改后的文件标签（HTTP 200）
 *     {
 *         "sn": 1498466209,
 *         "name": "modifyFile",
 *         "data": {
 *             "id": 2237345138,
 *             "ownerId": 22003303,
 *             "domain": "default_domain",
 *             "fileName": "consultation_01.mp3",
 *             "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *             "fileSize": 7702093,
 *             "lastModified": 1774939042000,
 *             "fileType": "mp3",
 *             "completedTime": 1774939043013,
 *             "expiryTime": 3351739043013,
 *             "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx&token=UQYrEcbPaZhHSBvJippdpPrwvIfvuPlG&type=mp3",
 *             "md5": "bbb1288d78a11a06f6dda7a1daea8801",
 *             "sha1": "786cd3aedb41b934960889c1bfbf9158bb8841a0",
 *             "context": {
 *                 "scene": "inspection",
 *                 "tags": [
 *                     "fire"
 *                 ]
 *             }
 *         }
 *     }
 *
 * @apiSuccessExample {json} v1 响应：直接读取 context（HTTP 200）
 *     {
 *         "id": 2237345138,
 *         "ownerId": 22003303,
 *         "domain": "default_domain",
 *         "fileName": "consultation_01.mp3",
 *         "fileCode": "UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx",
 *         "fileSize": 7702093,
 *         "lastModified": 1774939042000,
 *         "fileType": "mp3",
 *         "completedTime": 1774939043013,
 *         "expiryTime": 3351739043013,
 *         "fileURL": "http://211.157.179.37:7010/filestorage/file/?fc=UxUiHFebTvyQusIRBQCpANsMdYfWGlHGwVxHlbzAxepzvKBXapMJJZcNkOXiZpEx&token=UQYrEcbPaZhHSBvJippdpPrwvIfvuPlG&type=mp3",
 *         "md5": "bbb1288d78a11a06f6dda7a1daea8801",
 *         "sha1": "786cd3aedb41b934960889c1bfbf9158bb8841a0",
 *         "context": {
 *             "scene": "inspection",
 *             "tags": [
 *                 "fire"
 *             ]
 *         }
 *     }
 *
 */
