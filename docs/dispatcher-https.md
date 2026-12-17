# Dispatcher REST 的 HTTPS 部署与证书管理

由 dispatcher 的 Jetty 在 `7017` 提供 HTTPS，公网和内网入口均优先使用 `7017`。公网如经过四层负载均衡或端口映射，优先将入口的 `7017` 转发到 dispatcher 的 `7017`。客户端校验服务端证书，业务鉴权使用各接口规定的 Token。

## 选择访问地址和签发机构

先确定客户端最终使用的 URL。证书的主题备用名称（SAN）只填访问域名或 IP，协议、端口和路径由客户端配置。下表中的地址均为示例。

| 部署环境 | 客户端地址 | 证书签发与信任 |
| --- | --- | --- |
| 公网服务 | `https://api.example.com:7017` | 申请公有 CA 证书，SAN 为 `DNS:api.example.com`。建议通过 ACME 自动申请和续期，使用 DNS-01 验证域名控制权。 |
| 公网只能用固定 IP | `https://203.0.113.20:7017` | 选择支持公网 IP 证书的公有 CA，按其要求验证 IP 控制权，SAN 为 `IP:203.0.113.20`。短期证书需配套自动续期和发布。 |
| 客户内网，有内部 DNS | `https://cube.intra.example.com:7017` | 优先由客户企业 CA 签发，SAN 为 `DNS:cube.intra.example.com`。客户端信任企业根 CA 后，服务器换 IP 只需更新 DNS。 |
| 客户内网，只能用固定 IP | `https://10.20.30.40:7017` | 企业或客户专属私有 CA 签发，SAN 包含 `IP:10.20.30.40`。IP 变更时重新签发。若同时使用域名，把 DNS 和 IP 都写入 SAN。 |
| 仅内网访问，客户持有可公开验证的域名 | `https://api.example.com:7017` | 也可通过公网 DNS-01 申请公有 CA 证书，内部 DNS 将域名解析到内网入口。签发机需要能完成公网验证和续期，REST 端口可以只对内网开放。 |

**同一套服务同时面向公网和内网**时，优先统一域名和访问端口，例如两边都用 `https://api.example.com:7017`。内外 DNS 分别指向各自的入口，一张包含该域名的公有 CA 证书即可覆盖两边。每个 dispatcher 只有一组 `external.https.host/port`，两边都要能访问它生成的下载地址。若必须使用两组互不可达的地址，可分别部署 dispatcher 并配置各自的对外地址。

**客户已有七层网关**时，可由网关托管公网证书和自动续期，再通过 HTTPS 回源到 dispatcher 的 `7017`。回源证书可由内部 CA 签发，网关配置受信根、回源主机名和匹配的 SNI。文件分享页按照 `request.isSecure()` 选择链接，当前 Jetty 对 HTTP 回源只传 `X-Forwarded-Proto` 仍会按 HTTP 处理。网关还应支持 SSE 流式返回和实际文件上传大小。

## 制作 dispatcher 密钥库

从 `cube-server` 根目录执行 `ant dispatcher-cert-tool` 可单独构建证书工具。`ant deploy` 也会将工具和说明发布到 `deploy/tool/`。各客户在部署环境独立生成密钥库。构建时仅复制 JAR 和说明，已有环境的密钥库由部署人员管理。自签、客户专属 CA 签发、PKCS#12 导入和换证命令见 [REST 证书工具](../dispatcher/tool/README.md)。

REST 配置默认指向运行目录下的 `tool/server.jks`。根目录的 `server.jks` 是 WSS 等组件使用的示例密钥库，证书为 `CN=127.0.0.1`，缺少 SAN。使用自签服务器证书时，将 `tool/server.crt` 作为客户端信任证书。使用客户 CA 时，客户端信任客户根证书。

以下为手工制证流程。使用部署所用 JDK 8 的 `keytool`，在受限的空目录中操作。命令交互输入密码，示例中库密码与私钥密码相同。手工生成的 `rest.jks` 可按下文配置单独指定路径。

### 客户 CA 签发，私钥在本地生成

1. 在部署端生成 RSA 2048 位密钥和证书签名请求（CSR）。按实际访问方式裁剪 SAN。私钥密码提示处按回车可沿用库密码。

   ```sh
   keytool -genkeypair -alias cube-rest -storetype JKS -keystore rest.jks -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -dname "CN=cube.intra.example.com"
   keytool -certreq -alias cube-rest -storetype JKS -keystore rest.jks -file rest.csr -ext "SAN=DNS:cube.intra.example.com,IP:10.20.30.40" -ext "EKU=serverAuth" -ext "KU=digitalSignature,keyEncipherment"
   ```

2. 只把 `rest.csr` 提交给客户 CA。申请 TLS 服务器证书，要求最终证书包含申请的 SAN、`serverAuth` 和 `CA:FALSE`。客户没有现成 CA 且环境离线时，可参考[离线客户的私有 CA 示例](#离线客户的私有-ca-示例)。
3. 取回根证书 `root.pem`、签发中间证书 `issuing.pem` 和服务器证书 `rest.pem`。通过客户 CA 管理员核对 CA 证书的 SHA-256 指纹后，按从根到叶的顺序导入。根直接签发时跳过中间证书，多级中间证书依次使用不同别名。服务器证书必须导回生成私钥的 `cube-rest` 别名。

   ```sh
   keytool -importcert -alias ca-root -storetype JKS -keystore rest.jks -file root.pem
   keytool -importcert -alias ca-issuing -storetype JKS -keystore rest.jks -file issuing.pem
   keytool -importcert -alias cube-rest -storetype JKS -keystore rest.jks -file rest.pem
   ```

### 已有 PEM 证书和私钥，转换为 JKS

公有 CA 或 ACME 客户端提供 `cert.pem`（服务器证书）、`chain.pem`（由近到远的中间证书链）和匹配的 `privkey.pem` 后，用 OpenSSL 打包，再用 JDK 8 导入。将 PKCS#12 导出密码与新 JKS 的库密码设为相同值，导入的私钥沿用源密钥密码。

```sh
openssl pkcs12 -export -name cube-rest -inkey privkey.pem -in cert.pem -certfile chain.pem -out rest.p12
keytool -importkeystore -srckeystore rest.p12 -srcstoretype PKCS12 -srcalias cube-rest -destkeystore rest.jks -deststoretype JKS -destalias cube-rest
```

`rest.p12` 也包含私钥，转换完成后清理临时副本。较早的 JDK 8 更新版本可能无法读取新版 OpenSSL 生成的 PKCS#12，部署前用目标 JDK 验证，必要时采用上面的 CSR 流程。

### 核对签发结果和客户端信任

```sh
keytool -list -v -alias cube-rest -storetype JKS -keystore rest.jks
```

确认条目类型为 `PrivateKeyEntry`，检查叶证书的签发者、有效期、SAN、服务器认证用途，以及到受信根所需的全部中间证书。客户端按各自实际使用的信任库验证证书。使用私有 CA 时，浏览器按客户策略分发根证书，Java 应用将根证书加入应用信任库，Python Requests 可通过 `verify="/path/to/root.pem"` 指定根证书。服务器证书续期时，客户端可继续信任同一根 CA。

## 配置和切换

将 `rest.jks` 和含密码的配置文件限制为部署管理员和 dispatcher 运行账号可读。修改运行目录下的 `config/dispatcher.properties`，源工程对应 `dispatcher/config/dispatcher.properties`，部署目录对应 `deploy/config/dispatcher.properties`。下例使用 `7017` 作为监听端口和对外端口。当前配置使用 Java Properties 直接读取，部署时将尖括号中的占位符替换为实际密码。

```properties
http.port=7010
https.port=7017
keystore=/etc/cube/tls/rest.jks
storePassword=<JKS 库密码>
managerPassword=<cube-rest 私钥密码>
external.https.host=api.example.com
external.https.port=7017
```

- 将 `external.https.host` 和 `external.https.port` 设为客户端实际访问的域名或 IP 及端口。已有网关通过 `443` 提供 HTTPS 时，设为 `external.https.port=443`，dispatcher 监听端口仍用 `7017`。Windows 上的密钥库路径可写成 `C:/Cube/tls/rest.jks`。WSS 的 `7077` 和密钥库由 `cell.xml` 或部署时的 `config/dispatcher.xml` 独立配置。
- 同步核对 service 中生效的业务域 HTTPS 地址。使用 `config/auth.properties` 初始化且 `domain.1.enabled=true` 时，默认端口示例为 `domain.1.https=api.example.com:7017`。验证文件与媒体响应中的 `fileSecureURL` 能通过同一入口下载。Console 地址单独配置。
- 重启 dispatcher 后验证 HTTPS 握手。当前实现遇到密钥库路径不存在时可能只启动 HTTP，启动日志中的端口号不足以证明 HTTPS 可用。
- 将客户端基地址直接切到 HTTPS，再通过防火墙、安全组或容器端口发布策略收回 `7010` 的外部访问。部分接口的 Token 位于路径中，重定向前首个 HTTP 请求已经发出。当前实现总会创建 HTTP 连接器，`http.port=0` 会分配随机端口，`http.host` 也未用于绑定。

## 验证与续期

启用兼容接口时，可以从客户端所在网络发起无令牌请求。公网使用系统信任库，内网示例显式指定客户根证书。

```sh
curl -i https://api.example.com:7017/v1/models
curl -i --cacert root.pem https://cube.intra.example.com:7017/v1/models
```

预期 TLS 证书链和主机名校验通过，接口返回 HTTP 401 和 `authentication_error`。再用有效凭据验证正常业务请求、文件上传及 `fileSecureURL` 下载、SSE 逐条返回。双网部署从两侧分别执行，确认下载域名、端口和证书均匹配。

公有 CA 续期后通过部署钩子执行转换和发布，离线客户按证书到期日提前安排 CSR 签发。建议按证书寿命设置实际入口的到期提醒，例如有效期 180 天的证书提前 30、14、7 天提醒。

使用临时目录生成并检查新密钥库，保留上一版有效密钥库和对应配置，原子替换后重启 dispatcher。多实例逐台摘流、等待长连接结束、重启并验证后再恢复流量。单实例安排维护窗口。发布后从客户端核对新证书序列号和有效期，失败时恢复上一版有效配置和密钥库。

## 离线客户的私有 CA 示例

以下示例适用于客户独立管理少量证书的场景，使用 OpenSSL 3。每个客户单独初始化一套 CA，续签 REST 证书时复用该客户的签发 CA。示例有效期可按客户策略调整，签发前检查上级 CA 的剩余有效期。

1. 客户在离线根 CA 机器生成根密钥和根证书，在签发机生成中间 CA 密钥和请求。按提示分别设置强密码，两个密钥各自保存在生成它们的机器上。

   ```sh
   # 离线根 CA 机器
   openssl req -x509 -newkey rsa:3072 -keyout root.key -out root.pem -days 3650 -sha256 -subj "/CN=Customer Root CA" -addext "basicConstraints=critical,CA:TRUE,pathlen:1" -addext "keyUsage=critical,keyCertSign,cRLSign"

   # 签发机
   openssl req -new -newkey rsa:3072 -keyout issuing.key -out issuing.csr -subj "/CN=Customer TLS Issuing CA"
   ```

2. 将 `issuing.csr` 传至离线根 CA 机器。核实请求后将下列内容保存为 `issuing.ext`，签发中间证书。把 `root.pem` 和 `issuing.pem` 交给签发机，离线保管根密钥。

   ```ini
   basicConstraints=critical,CA:TRUE,pathlen:0
   keyUsage=critical,keyCertSign,cRLSign
   subjectKeyIdentifier=hash
   authorityKeyIdentifier=keyid,issuer
   ```

   ```sh
   openssl x509 -req -in issuing.csr -CA root.pem -CAkey root.key -CAcreateserial -days 1825 -sha256 -extfile issuing.ext -out issuing.pem
   ```

3. 每次签发时，在签发机审核部署端提交的 `rest.csr` 和获准使用的域名或 IP。将以下内容保存为 `rest.ext`，按批准的访问地址填写 SAN，签发后分别验证使用的域名和 IP。

   ```ini
   basicConstraints=critical,CA:FALSE
   keyUsage=critical,digitalSignature,keyEncipherment
   extendedKeyUsage=serverAuth
   subjectAltName=DNS:cube.intra.example.com,IP:10.20.30.40
   ```

   ```sh
   openssl req -in rest.csr -noout -verify -text
   openssl x509 -req -in rest.csr -CA issuing.pem -CAkey issuing.key -CAcreateserial -days 180 -sha256 -extfile rest.ext -out rest.pem
   openssl verify -purpose sslserver -verify_hostname cube.intra.example.com -CAfile root.pem -untrusted issuing.pem rest.pem
   openssl verify -purpose sslserver -verify_ip 10.20.30.40 -CAfile root.pem -untrusted issuing.pem rest.pem
   ```

4. 签发机保留签发记录和序列号文件，将 `root.pem`、`issuing.pem`、`rest.pem` 交给部署端导入 JKS。客户通过可信渠道向客户端分发 `root.pem` 并核对指纹。两把 CA 私钥由客户保管，dispatcher 只使用自己的服务器私钥。
