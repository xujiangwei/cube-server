# Cube REST 证书工具

在 JDK 8 环境中，从 dispatcher 运行目录执行以下命令。工具调用当前 Java 运行时的 `keytool`，支持 Windows 和 Linux。用 `java -jar tool/cube-cert.jar --help` 查看参数。

## 生成自签服务器证书

首次部署时，按实际访问地址依次填写域名和 IP。首个地址用作 CN，所有地址写入 SAN。地址只包含主机名或 IP。有效期可写成 `10y`（含闰日的 10 个日历年）或 `180d`（180 天）。

```sh
java -jar tool/cube-cert.jar self tool 10y api.example.com files.example.com 10.20.30.40
```

按提示输入至少 6 个字符的密码。工具生成 RSA 3072 位私钥和 SHA256withRSA 证书，密钥库与私钥使用同一个密码。输出文件已存在时工具会退出，换证请使用新的输出目录。

| 文件 | 用途 |
| --- | --- |
| `tool/server.jks` | 含私钥，交给 dispatcher 读取，密钥别名为 `cube-rest`。 |
| `tool/server.crt` | PEM 格式的公开服务器证书。使用自签证书时，客户端核对指纹并信任此文件。 |

## 接入 dispatcher

在 `config/dispatcher.properties` 中设置以下字段。把两个密码占位符替换为生成时输入的密码，按 Java Properties 规则转义特殊字符。密钥库路径相对于 dispatcher 的启动目录。限制密钥库和配置文件的读取权限。

```properties
https.port=7017
keystore=tool/server.jks
storePassword=<密钥库密码>
managerPassword=<私钥密码>
external.https.host=api.example.com
external.https.port=7017
```

`external.https.host` 和 `external.https.port` 用于生成客户端可访问的文件地址。若外部通过 443 端口转发到 7017，外部端口填 443。重启 dispatcher 后，用实际域名验证访问。

```sh
keytool -list -v -storetype JKS -keystore tool/server.jks -alias cube-rest
curl -i --cacert tool/server.crt https://api.example.com:7017/v1/models
```

启用兼容路由时，无令牌的请求应完成 TLS 握手并返回 HTTP 401。私有 CA 签发时将 `--cacert` 的参数换成客户的根证书。使用客户端已信任的公有 CA 时可直接使用系统信任库。

## 使用客户专属 CA

在客户授权的签发机上运行以下命令。每个客户首次创建一次 CA，以后用同一个 CA 直接签发和续签服务器证书。服务器证书的到期时间应早于 CA 到期时间。

```sh
java -jar tool/cube-cert.jar ca customer-ca 15y "Customer TLS CA"
java -jar tool/cube-cert.jar issue first 180d customer-ca/ca.jks cube.intra.example.com 10.20.30.40
java -jar tool/cube-cert.jar issue renewed 180d customer-ca/ca.jks cube.intra.example.com 10.20.30.40
```

签发机保管 `customer-ca/ca.jks`，客户端信任 `customer-ca/ca.crt`。通过安全渠道向 dispatcher 提供签发目录中的 `server.jks` 和 `server.crt`。客户已有企业 CA 时，可按企业流程取得含私钥和完整中间证书链的 PKCS#12 文件并导入。

## 导入 PKCS#12

```sh
java -jar tool/cube-cert.jar import imported customer.p12
```

PKCS#12 包含多个私钥时，最后追加所选别名。源文件的密钥密码需与源库密码相同。导入保留原证书链、访问地址和有效期。持有 PEM 文件时，可先用 OpenSSL 打包。

```sh
openssl pkcs12 -export -name cube-rest -inkey privkey.pem -in cert.pem -certfile chain.pem -out customer.p12
```

## 换证与自动化

在新目录完成生成或导入并检查证书。保留上一版有效配置和密钥库，将 `keystore` 指向新文件，按需更新密码，重启并检查实际入口的证书指纹。自签证书换证时先向客户端分发新的公开证书。沿用客户 CA 时，客户端继续信任原根证书。

交互模式下密码隐藏输入。自动化任务可通过以下环境变量传入各自的密码，工具按操作读取需要的变量。

| 环境变量 | 用途 |
| --- | --- |
| `CUBE_CERT_PASSWORD` | 输出的服务器 JKS 和私钥密码 |
| `CUBE_CA_PASSWORD` | 创建或使用客户 CA 时的 CA 密码 |
| `CUBE_P12_PASSWORD` | 导入时的源 PKCS#12 密码 |
