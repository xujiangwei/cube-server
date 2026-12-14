/**
 * @apiDefine HarnessResourceAdmin
 * @apiUse HarnessAuth
 * @apiDescription 管理租户的业务资源包、策略和数据源。调用者须具有对应的管理员权限，请联系服务提供方开通。所有 POST/PUT 请求须携带 Idempotency-Key，同一次操作重试时保持键和内容一致。同键同内容返回该次操作的结果，同键不同内容返回 HTTP 409。请求体上限为 262144 字节（256 KiB）。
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
 * @apiDescription 校验业务资源包的清单、文件摘要、依赖声明及连接器和分析配置。调用者须具有资源发布管理权限，请求体直接发送 ZIP 文件字节。校验成功后保存 digest，用于签名和发布。可用技能及其状态通过任务能力目录查询。
 *
 * @apiExample {url} 示例 URL
 *     http://211.157.179.37:7010/harness/v1/admin/packages/validate
 *
 * @apiBody {Binary} body 待校验的 ZIP 文件原始字节。
 *
 * @apiSuccess {String} digest 资源包清单规范化后的 SHA-256 摘要，签名时使用此值。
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
 * @apiHeader {String} X-Harness-Key-Id 服务提供方为本租户批准的签名公钥标识。
 * @apiHeader {String} X-Harness-Signature Base64 编码的 SHA256withRSA 签名，签名原文为校验接口返回的小写 64 字符 digest 的 ASCII 字节。
 * @apiDescription 发布已校验并签名的业务资源包。调用者须具有资源发布管理权限，请发送与校验时相同的 ZIP。资源包依赖须已在本租户发布且状态为 ready。发布成功后，将摘要加入租户业务策略，发布该策略并调用切换业务策略绑定接口，使后续新任务可以使用所选资源。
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
 * @apiDescription 查询本租户业务资源包的发布信息和当前状态。调用者须具有资源发布管理权限。manifest_json 和 provenance_json 为 JSON 字符串，解析后分别读取资源声明和签名来源信息。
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
 * @apiDescription 发布租户业务策略，指定可用资源包、业务权限和任务限额。调用者须具有策略管理权限，正文使用参数表中的 JSON 结构。permissions 须在服务提供方为本租户开放的业务权限范围内。每个版本发布后内容固定，修改时使用新的 version。发布后调用切换业务策略绑定接口，使新任务采用该版本。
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
 * @apiBody {String[]} permissions 至多 64 项，须属于服务提供方为本租户开放的业务权限。空数组表示不额外授予业务权限。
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
 * @apiDescription 查询当前生效的业务策略及绑定版本。调用者须具有策略管理权限。切换绑定时，将本接口返回的 version 填入 expectedVersion。尚未绑定策略时返回 target=""、version=0。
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
 * @apiDescription 选择后续新任务使用的已发布策略版本。调用者须具有策略管理权限。先查询当前绑定，再提交目标策略引用和 expectedVersion，防止并发修改覆盖他人的更新。收到 VERSION_CONFLICT 时重新查询绑定，确认目标版本后使用新的 Idempotency-Key 提交。需要恢复某个已发布版本时，也可将其作为 target。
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
 * @apiBody {String} baseUrl 服务提供方批准的 HTTP(S) origin，仅含协议、主机和可选端口，不能含路径、末尾斜杠、用户信息、查询串或 fragment。
 * @apiBody {String} secretRef 服务提供方批准的私有凭据引用名。
 * @apiBody {String} identityMapping 固定为 cube-subject-hmac-v1。
 * @apiBody {String[]} allowedPaths 服务提供方批准的固定 GET 路径，最多 16 项。
 * @apiDescription 登记业务系统数据源的地址、凭据引用和允许访问的路径。调用者须具有数据源管理权限，字段取值须在服务提供方批准的范围内。更改配置时使用新的版本号，连接器通过 id@version 引用指定版本。需要允许用户访问时，另行调用数据源授权接口。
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
 * @apiDescription 查询本租户已登记的数据源版本。调用者须具有数据源管理权限。响应中的 secretRef 为凭据引用名。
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
 * @apiDescription 为同一租户内的用户授权或撤销数据源访问。调用者须具有数据源授权管理权限，租户由认证 Token 确定。用户读取数据时还须具有业务系统授予的访问权限。同键同内容重复提交返回该次操作的结果，调整授权时使用新的 Idempotency-Key。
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
 * @apiSuccess {Boolean} allowed 该次操作提交的授权值，重复提交时返回同一次操作的结果。
 *
 * @apiSuccessExample {json} 撤销请求已受理（HTTP 200）
 *     {
 *         "subject": "10001",
 *         "sourceRef": "source-f@1",
 *         "allowed": false
 *     }
 */
