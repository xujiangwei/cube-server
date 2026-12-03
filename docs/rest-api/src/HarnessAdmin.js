/**
 * @apiDefine HarnessResourceAdmin
 * @apiUse HarnessAuth
 * @apiDescription 通用业务资源管理面。管理权限由 BZ 独立白名单授予，上传的 policy 不能授予管理权限。所有 POST/PUT 要求 Idempotency-Key；同键同请求重放，冲突为 409。请求体最多 262144 字节，复用现有包仓库及策略绑定。
 * @apiError (403) {String} errorCode ADMIN_FORBIDDEN、ADMIN_SIGNER_FORBIDDEN、ADMIN_PERMISSION_FORBIDDEN 或 DATA_SOURCE_FORBIDDEN。
 * @apiError (409) {String} errorCode IDEMPOTENCY_CONFLICT、VERSION_CONFLICT 或不可变版本冲突。
 */

/**
 * @api {post} /harness/v1/admin/packages/validate 校验业务资源包
 * @apiName HarnessValidatePackage
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiHeader {String} Content-Type application/zip。
 * @apiHeader {String} Idempotency-Key 请求标识。
 * @apiDescription 要求 admin.release.subjects。正文为原始 ZIP；验证 manifest、摘要、依赖声明及已注册 Provider 的连接器/分析配置，不发布或激活。校验成功不证明依赖或 UNIT 在线。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/packages/validate
 *
 * @apiBody {Binary} body 待校验的 ZIP 文件原始字节。
 *
 * @apiSuccess {String} digest 规范化 manifest 的 SHA-256；用于签名，不是整个 ZIP 的摘要。
 * @apiSuccess {Object} manifest 已验证的原 manifest。
 *
 * @apiSuccess {Number} manifest.schemaVersion 资源包清单版本。
 * @apiSuccess {String} manifest.name 技能名称。
 * @apiSuccess {String} manifest.version 资源包版本。
 * @apiSuccess {Object[]} manifest.files 文件清单。按所用资源包清单版本读取文件、工具和运行时等其他声明。
 *
 * @apiSuccess {Object} manifest.runtime 资源包对运行时的引用。
 * @apiSuccess {String} manifest.runtime.id 运行时标识。
 * @apiSuccess {String} manifest.runtime.version 运行时版本。
 * @apiSuccess {String} manifest.skillFile 技能正文的文件名。
 * @apiSuccess {String} manifest.dependencyLock 依赖锁定文件名。
 * @apiSuccess {String[]} manifest.permissions 资源包声明的权限。
 * @apiSuccess {String} manifest.files.path 包内文件路径。
 * @apiSuccess {String} manifest.files.sha256 文件 SHA-256 摘要。
 * @apiSuccess {Number} manifest.files.size 文件字节数。
 * @apiSuccess {String} manifest.files.mediaType 文件媒体类型。
 * @apiSuccess {String} manifest.files.role 文件在包中的用途。
 * @apiSuccess {Object[]} manifest.tools 清单声明的工具，按资源包清单版本读取对应工具类型的字段。
 *
 * @apiSuccessExample {json} 校验通过，提取 digest 供后续签名（HTTP 200）
 *     {
 *         "digest": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
 *         "manifest": {
 *             "schemaVersion": 6,
 *             "name": "forest/patrol",
 *             "version": "1",
 *             "runtime": {
 *                 "id": "resources",
 *                 "version": "1"
 *             },
 *             "skillFile": "SKILL.md",
 *             "dependencyLock": "dependencies.lock.json",
 *             "permissions": [],
 *             "files": [
 *                 {
 *                     "path": "SKILL.md",
 *                     "sha256": "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
 *                     "size": 24,
 *                     "mediaType": "text/markdown",
 *                     "role": "skill"
 *                 },
 *                 {
 *                     "path": "dependencies.lock.json",
 *                     "sha256": "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
 *                     "size": 37,
 *                     "mediaType": "application/json",
 *                     "role": "lock"
 *                 }
 *             ],
 *             "tools": []
 *         }
 *     }
 */

/**
 * @api {post} /harness/v1/admin/releases 发布签名业务资源包
 * @apiName HarnessPublishRelease
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiHeader {String} Content-Type application/zip。
 * @apiHeader {String} Idempotency-Key 请求标识。
 * @apiHeader {String} X-Harness-Key-Id BZ 为本租户批准的签名公钥标识。
 * @apiHeader {String} X-Harness-Signature Base64 编码的 SHA256withRSA 签名；签名原文是校验返回的小写 64 字符 digest 的 ASCII 字节。
 * @apiDescription 要求 admin.release.subjects。发送和校验时相同的 ZIP。远程作者只可发布资源包，不能上传 executable 工具安装 Java/Python 插件。依赖必须在本租户已发布且 ready。发布后还需发布 policy 并 CAS 绑定，才对新任务生效。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/releases
 *
 * @apiBody {Binary} body 校验通过并完成签名的同一 ZIP 文件的原始字节。
 *
 * @apiSuccess (201) {String} digest 固定的发布摘要。
 * @apiSuccess (201) {String} state 发布状态，成功为 ready。
 *
 * @apiSuccess (201) {String} tenant 此发布所属的租户。
 * @apiSuccess (201) {String} skill_name 资源包清单中的技能名称。
 * @apiSuccess (201) {String} manifest_json 资源包清单的 JSON 字符串，解析后读取包名、版本和资源声明。
 * @apiSuccess (201) {String} provenance_json 发布来源的 JSON 字符串，解析后读取签名者和依赖摘要。
 * @apiSuccess (201) {Number} version 资源发布记录的版本号，生命周期变化时递增。
 *
 * @apiSuccessExample {json} 发布资源包后读取摘要与状态（HTTP 201）
 *     {
 *         "tenant": "forest-domain",
 *         "digest": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
 *         "skill_name": "forest/patrol",
 *         "manifest_json": "{\"schemaVersion\":6,\"name\":\"forest/patrol\",\"version\":\"1\",\"runtime\":{\"id\":\"resources\",\"version\":\"1\"},\"skillFile\":\"SKILL.md\",\"dependencyLock\":\"dependencies.lock.json\",\"permissions\":[],\"files\":[{\"path\":\"SKILL.md\",\"sha256\":\"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc\",\"size\":24,\"mediaType\":\"text/markdown\",\"role\":\"skill\"},{\"path\":\"dependencies.lock.json\",\"sha256\":\"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd\",\"size\":37,\"mediaType\":\"application/json\",\"role\":\"lock\"}],\"tools\":[]}",
 *         "provenance_json": "{\"actor\":\"10010\",\"source\":\"remote-author\",\"signed\":true,\"keyId\":\"f-author\",\"signature\":\"c2FtcGxl\",\"algorithm\":\"SHA256withRSA\",\"dependencies\":[]}",
 *         "state": "ready",
 *         "version": 1
 *     }
 */

/**
 * @api {get} /harness/v1/admin/releases/:digest 查询业务资源发布
 * @apiName HarnessReadRelease
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiParam {String} digest 实际发布摘要。
 * @apiDescription 要求 admin.release.subjects。只读本租户的发布元数据、manifest_json、provenance_json 和生命周期；不返回私有凭据。JSON 后缀字段为序列化 JSON 字符串。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/releases/{digest}
 *
 * @apiSuccess {String} digest 发布摘要。
 * @apiSuccess {String} state 当前发布状态。
 *
 * @apiSuccess (200) {String} tenant 此发布所属的租户。
 * @apiSuccess (200) {String} skill_name 资源包清单中的技能名称。
 * @apiSuccess (200) {String} manifest_json 资源包清单的 JSON 字符串，解析后读取包名、版本和资源声明。
 * @apiSuccess (200) {String} provenance_json 发布来源的 JSON 字符串，解析后读取签名者和依赖摘要。
 * @apiSuccess (200) {Number} version 资源发布记录的版本号，生命周期变化时递增。
 *
 * @apiSuccessExample {json} 读取该摘要对应的资源包发布记录（HTTP 200）
 *     {
 *         "tenant": "forest-domain",
 *         "digest": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
 *         "skill_name": "forest/patrol",
 *         "manifest_json": "{\"schemaVersion\":6,\"name\":\"forest/patrol\",\"version\":\"1\",\"runtime\":{\"id\":\"resources\",\"version\":\"1\"},\"skillFile\":\"SKILL.md\",\"dependencyLock\":\"dependencies.lock.json\",\"permissions\":[],\"files\":[{\"path\":\"SKILL.md\",\"sha256\":\"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc\",\"size\":24,\"mediaType\":\"text/markdown\",\"role\":\"skill\"},{\"path\":\"dependencies.lock.json\",\"sha256\":\"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd\",\"size\":37,\"mediaType\":\"application/json\",\"role\":\"lock\"}],\"tools\":[]}",
 *         "provenance_json": "{\"actor\":\"10010\",\"source\":\"remote-author\",\"signed\":true,\"keyId\":\"f-author\",\"signature\":\"c2FtcGxl\",\"algorithm\":\"SHA256withRSA\",\"dependencies\":[]}",
 *         "state": "ready",
 *         "version": 1
 *     }
 */

/**
 * @api {post} /harness/v1/admin/policies 发布租户业务策略
 * @apiName HarnessPublishPolicy
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiHeader {String} Idempotency-Key 请求标识。
 * @apiDescription 要求 admin.policy.subjects。正文为现有 kind=policy 的 tenant-policy JSON，包含 schemaVersion、id、version、skillReleases、permissions、businessLimits。权限不能超过 BZ execution.permissions 上限；服务器 model/runtime 不由此发布。新版本不可变，发布不自动绑定。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/policies
 *
 * @apiExample {json} 发布默认租户策略的第 2 版，并设置任务并发和最长存活时间
 *     {
 *         "schemaVersion": 1,
 *         "kind": "policy",
 *         "id": "default",
 *         "version": "2",
 *         "skillReleases": [
 *             "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
 *         ],
 *         "permissions": [],
 *         "businessLimits": {
 *             "maxActiveRuns": 4,
 *             "maxLifetimeMillis": 300000
 *         }
 *     }
 *
 * @apiUse HarnessJson
 *
 * @apiBody {Number} schemaVersion 固定为 1。
 * @apiBody {String} kind 固定为 policy。
 * @apiBody {String} id 固定为 default。
 * @apiBody {String} version 新的不可变版本标识。
 * @apiBody {String[]} skillReleases 至多 64 项。用本租户已发布业务包及其依赖的真实 64 位小写 SHA-256 替换示例摘要。
 * @apiBody {String[]} permissions 至多 64 项，必须属于部署允许的业务权限。空数组表示不额外授予业务权限。
 * @apiBody {Object} businessLimits 业务任务限额。
 * @apiBody {Number{1..256}} businessLimits.maxActiveRuns 租户允许同时活动的任务数。
 * @apiBody {Number{1000..86400000}} businessLimits.maxLifetimeMillis 任务最长存活时间，单位为毫秒。
 * @apiSuccess (201) {String} kind policy。
 * @apiSuccess (201) {String} version 已发布的版本。
 *
 * @apiSuccess (201) {Number} schemaVersion 策略格式版本。
 * @apiSuccess (201) {String} id 策略标识，当前为 default。
 * @apiSuccess (201) {String[]} skillReleases 此版本选定的业务资源包摘要。
 * @apiSuccess (201) {String[]} permissions 此版本授予的业务权限。
 * @apiSuccess (201) {Object} businessLimits 已保存的并发和存活限额。
 * @apiSuccess (201) {Number} businessLimits.maxActiveRuns 同时活动的任务数上限。
 * @apiSuccess (201) {Number} businessLimits.maxLifetimeMillis 任务最长存活时间，单位为毫秒。
 * @apiSuccessExample {json} 策略已发布，保存 id 和 version 以便绑定（HTTP 201）
 *     {
 *         "schemaVersion": 1,
 *         "kind": "policy",
 *         "id": "default",
 *         "version": "2",
 *         "skillReleases": [
 *             "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
 *         ],
 *         "permissions": [],
 *         "businessLimits": {
 *             "maxActiveRuns": 4,
 *             "maxLifetimeMillis": 300000
 *         }
 *     }
 */

/**
 * @api {get} /harness/v1/admin/bindings/policy/default 查询当前业务策略绑定
 * @apiName HarnessReadPolicyBinding
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiDescription 要求 admin.policy.subjects。查询得到的 version 用于下次 CAS；没有绑定时 target=""、version=0。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/bindings/policy/default
 *
 * @apiSuccess {String} target 当前策略引用，例如 default@1。
 * @apiSuccess {Number} version 当前绑定版本。
 * @apiSuccessExample {json} 当前绑定
 *     {"target":"default@1","version":1}
 */

/**
 * @api {put} /harness/v1/admin/bindings/policy/default 切换业务策略绑定
 * @apiName HarnessBindPolicy
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiHeader {String} Idempotency-Key 请求标识。
 * @apiDescription 要求 admin.policy.subjects。CAS 和幂等回执同事务提交。冲突后读取当前版本，使用新幂等键显式决定是否重试。回退同样引用旧版本并执行 CAS；在途 run 保持原快照。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/bindings/policy/default
 *
 * @apiExample {json} 切换到新策略
 *     {"target":"default@2","expectedVersion":1}
 *
 * @apiUse HarnessJson
 *
 * @apiBody {String} target 已发布的策略引用。
 * @apiBody {Number} expectedVersion 读取的绑定版本，首次绑定为 0。
 * @apiSuccess {String} target 实际绑定引用。
 * @apiSuccess {Number} version 新的绑定版本。
 *
 * @apiSuccessExample {json} 绑定已切换，保存新的版本号（HTTP 200）
 *     {
 *         "target": "default@2",
 *         "version": 2
 *     }
 */

/**
 * @api {put} /harness/v1/admin/sources/:id/versions/:version 登记数据源版本
 * @apiName HarnessPutSource
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiHeader {String} Idempotency-Key 请求标识。
 * @apiParam {String} id 数据源标识。
 * @apiParam {String} version 不可变版本。
 * @apiBody {String} baseUrl 运维批准的 HTTP(S) origin，不能含路径、末尾斜杠、用户信息、查询串或 fragment。
 * @apiBody {String} secretRef 运维批准的私有凭据引用；不上传明文密钥。
 * @apiBody {String} identityMapping 固定为 cube-subject-hmac-v1。
 * @apiBody {String[]} allowedPaths 运维批准的固定 GET 路径，最多 16 项。
 * @apiDescription 要求 admin.source.subjects。数据源和 secret 引用受部署配置上限限制；更改字段需新建版本。连接器引用 id@version；登记本身不授予任何对话用户读取权限。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/sources/{id}/versions/{version}
 *
 * @apiExample {json} 登记巡检记录和媒体读取的数据源版本
 *     {"baseUrl":"https://forest.example.internal","secretRef":"forest-source","identityMapping":"cube-subject-hmac-v1","allowedPaths":["/api/patrol/records","/api/media/content"]}
 *
 * @apiUse HarnessJson
 *
 * @apiSuccess (201) {String} sourceRef 固定数据源引用。
 * @apiSuccess (201) {String} digest 配置摘要。
 *
 * @apiSuccessExample {json} 数据源版本已登记，保存 sourceRef（HTTP 201）
 *     {
 *         "sourceRef": "source-f@1",
 *         "digest": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
 *     }
 */

/**
 * @api {get} /harness/v1/admin/sources/:id/versions/:version 查询数据源版本
 * @apiName HarnessReadSource
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiParam {String} id 数据源标识。
 * @apiParam {String} version 已登记版本。
 * @apiDescription 要求 admin.source.subjects。只读本租户元数据，返回 secretRef 名称但不返回密钥值。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/sources/{id}/versions/{version}
 *
 * @apiSuccess {String} sourceRef 固定数据源引用。
 * @apiSuccess {String} digest 配置摘要。
 * @apiSuccess {Object} config 已登记配置。
 *
 * @apiSuccess {String} config.baseUrl 已登记的服务 origin。
 * @apiSuccess {String} config.secretRef 私有凭据的引用名。
 * @apiSuccess {String} config.identityMapping 配置的身份映射名。
 * @apiSuccess {String[]} config.allowedPaths 该版本允许的固定 GET 路径。
 * @apiSuccessExample {json} 读取此不可变版本的配置（HTTP 200）
 *     {
 *         "sourceRef": "source-f@1",
 *         "digest": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
 *         "config": {
 *             "baseUrl": "https://forest.example.internal",
 *             "secretRef": "forest-source",
 *             "identityMapping": "cube-subject-hmac-v1",
 *             "allowedPaths": [
 *                 "/api/patrol/records",
 *                 "/api/media/content"
 *             ]
 *         }
 *     }
 */

/**
 * @api {post} /harness/v1/admin/source-grants 授权或撤销用户数据源访问
 * @apiName HarnessSourceGrant
 * @apiGroup Harness
 * @apiVersion 1.0.0
 * @apiUse HarnessResourceAdmin
 * @apiHeader {String} Idempotency-Key 请求标识。
 * @apiBody {String} subject 当前租户内的 Cube 联系人标识。
 * @apiBody {String} sourceRef 已登记的 id@version。
 * @apiBody {Boolean} allowed true 授权只读查询/取图，false 撤销。
 * @apiDescription 要求 admin.source-grant.subjects。租户来自认证 token，不接受自报租户。每次访问重新验证此授权及 F 的实际用户权限；已撤权后重放旧授权请求只返回原回执，不恢复权限。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/source-grants
 *
 * @apiExample {json} 授予指定触点访问数据源的权限
 *     {
 *         "subject": "10001",
 *         "sourceRef": "source-f@1",
 *         "allowed": true
 *     }
 *
 * @apiUse HarnessJson
 *
 * @apiParamExample {json} 撤销访问
 *     {"subject":"10001","sourceRef":"source-f@1","allowed":false}
 *
 * @apiSuccess {String} subject 用户标识。
 * @apiSuccess {String} sourceRef 数据源引用。
 * @apiSuccess {Boolean} allowed 此次请求已提交的授权值；旧请求重放不是当前授权查询。
 *
 * @apiSuccessExample {json} 撤销请求已受理（HTTP 200）
 *     {
 *         "subject": "10001",
 *         "sourceRef": "source-f@1",
 *         "allowed": false
 *     }
 */
