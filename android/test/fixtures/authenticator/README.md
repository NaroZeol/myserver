# Google 迁移协议交叉测试

全部为公开测试数据或合成密钥，不可用于真实账户。测试入口：
`app.thoughts.mobile.modules.authenticator.MigrationCompatibilityChecks`（JVM），以及
`app.thoughts.mobile.test/app.thoughts.mobile.modules.authenticator.MigrationScanChecks`（Android instrumentation）。

此前的迁移用例使用与解析器同一处手写的 wire encoder，缺少独立 oracle。
新用例从 Ente 的 protoc 生成描述符导入 Python 官方 protobuf runtime，生成二进制载荷；
预期 Base32、SHA-1/256/512 验证码由 Python 标准库 base64/hmac/struct 独立计算。
测试断言账户字段、原始密钥、默认值、批次元数据和固定时刻的验证码，避免只检查“没有抛异常”。
测试数据固定在 `MigrationCompatibilityChecks.FIXTURES` 中，不需要运行时联网。

独立来源：

- [Ente 的编译器生成描述符（固定版本）](https://github.com/ente/ente/blob/dab865026cc8d5cfae2b25faf23cedd978f51326/mobile/apps/auth/lib/models/protos/googleauth.pbjson.dart)
- [Ente 的协议定义（固定版本）](https://github.com/ente/ente/blob/dab865026cc8d5cfae2b25faf23cedd978f51326/mobile/apps/auth/protos/googleauth.proto)
- [2FAuth 的公开 Google 迁移测试样本](https://github.com/Bubka/2FAuth/blob/master/tests/Data/MigrationTestData.php)，首条 `GOOGLE_AUTH_MIGRATION_URI`，虚构的 `account/service` 两个账户。
- [Aegis 对 TOTP/HOTP 字段的独立映射](https://github.com/beemdevelopment/Aegis/blob/d5b5246efee1fa2c0cf2466e3df87a4f8b33a2f8/app/src/main/java/com/beemdevelopment/aegis/otp/GoogleAuthInfo.java)。TOTP 不使用迁移记录中的 counter。

覆盖规范 Base64、URL-safe、换行、TOTP 无关 counter、空显示名、proto3 的零默认值、
Unicode、负 batch_id、64 位 HOTP counter、多页批次以及不可支持/损坏的数据。
Android 测试实际生成迁移 QR，经过生产 `QrImages.frame`（含旋转）和 `QrImages.read` 解码后，
再调用生产导入器，逐字节和逐验证码比较结果。

这些测试证明已列格式可互操作，不能替代真实 Google App / 物理相机端到端测试。
客户端错误只显示 `GA-*` 格式诊断码，不附带原始 URI、密钥、账户名或异常 cause。


## v2 版本回归

实际用户反馈 `GA-VERSION-2` 后，发现原先的 `unknown future schema` 负例错误地把 v2 定义为不支持。
版本字段不会自行改变已经支持的 OTP 参数解释；[Aegis](https://github.com/beemdevelopment/Aegis/blob/d5b5246efee1fa2c0cf2466e3df87a4f8b33a2f8/app/src/main/java/com/beemdevelopment/aegis/otp/GoogleAuthInfo.java)
及 [Ente](https://github.com/ente/ente/blob/dab865026cc8d5cfae2b25faf23cedd978f51326/rust/crates/auth/src/import/google.rs)
也并未用 0/1 白名单排除这类记录。

v2 正例继续使用同一独立描述符与 Python hmac 生成，单变量样本仅修改消息的版本，
账户子消息序列化字节保持一致。加入三页 v2 导出和相同 batch_id 的 v1 干扰页，
验证完整收集、排序、去重、拒绝混批及固定时刻的验证码。未来版本拒绝负例移至 v3。
