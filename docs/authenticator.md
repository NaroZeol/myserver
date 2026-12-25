# 2FA 验证器

入口：**底部导航 → 验证器**，默认启动进入此页。可在 **设置 → 通用 → 开屏页面** 改为其他功能；长按应用图标的「验证码」始终直接进入验证器。

首页把搜索、布局和添加账户放在同一行，可点布局图标切换单栏和双栏。验证码进度条显示 TOTP 的有效时间。右上角菜单提供「导入账户」「备份与恢复」「安全设置」。

- TOTP 离线生成验证码；点按账户复制，支持搜索、改名、删除。常用站点图标随 App 打包，按发行方、别名或站点域名在本机识别。其他账户显示默认图标。
- 长按账户进入编辑模式并显示操作点。继续拖动卡片时，其他卡片会让出位置。放手自动保存顺序，点「完成」退出编辑。两种布局共用同一顺序，备份会一并保留。删除账户在确认后还需系统身份验证。
- 扫描普通 `otpauth://` 二维码，或在系统文件选择器中选二维码图片；支持多选图片。
- Google Authenticator：菜单 → 转移账号 → 导出账号，在本应用扫描全部迁移二维码后勾选确认。也可一次选中所有迁移图片。退出到后台会清除尚未确认的迁移，需重新扫描。
- 手动添加支持 Base32 密钥、TOTP/HOTP。二维码导入支持 SHA-1/256/512、6/8 位验证码和自定义 TOTP 周期。HOTP 点按生成并复制，先保存递增后的计数；导入或合并不会降低已有计数。
- 每次修改后自动尝试加密备份。离线或上传失败时，下次解锁或修改会重试。也可在右上角菜单 → 备份与恢复 → 创建快照，单独保存当时的账户和顺序。备份位置绑定到 SSH 主机、公钥、端口和用户名，切换服务器需要确认。
- 「版本历史」支持单栏、双栏、按类型和日期范围筛选。日期范围包含起止两天。选中版本并输入对应口令后，可合并账户或确认替换本机账户。右上角「保留设置」可分别调整自动备份和手动快照的上限。替换恢复该版本的账户和顺序，并保留本机已有的较高 HOTP 计数及当前备份口令。换手机时，先配置同一服务器并授权设备，再进入「从服务器恢复」。多台设备各自备份。

## 保存方式

本机使用 AndroidKeyStore AES-256-GCM 加密文件，放在 `noBackupFilesDir/authenticator/vault.enc`，不进入 Android 自动备份。

- 新建验证器默认直接查看验证码，不要求手机锁屏。安全设置可启用生物验证，支持系统强生物识别或锁屏密码（Android 11 及以上；旧版本使用锁屏验证）。已有验证器升级后保留原身份验证要求。
- 启用时使用要求近期设备验证的 Keystore 密钥，会话最长四分钟。关闭时改用不要求用户验证的独立 Keystore 密钥，打开即可查看验证码。开关变更均先要求系统身份验证，再原子地重新加密文件；失败保留原文件和原模式。关闭生物验证降低本机访问门槛，不改变服务器备份口令。
- 本机文件 v2 将保护模式绑定到 GCM 附加认证数据；旧 v1 文件仍可读取并视为已启用保护，下一次保存更新文件格式。模式由文件读取，不由普通偏好设置控制。两个模式均保持本机加密存储。
- 所有模式切到后台或离开验证器都会立即清除解密账户及备份派生密钥。直接查看模式返回时重新解密；受保护模式需要重新验证。

验证码、恢复凭据、银行卡和证件窗口默认启用 `FLAG_SECURE` 禁止截图（可在 **设置 → 通用 → 禁止截图** 或 **验证器 → 安全设置 → 禁止截图** 中关闭/开启），禁止自动填充和视图状态保存；复制的敏感内容均标记为 `EXTRA_IS_SENSITIVE`。

卡包统一收纳银行卡（含 EMV NFC 读取）与身份证件（优先适配中国居民身份证、中国护照、港澳台通行证、驾驶证、社保卡/其他）。证件结构化信息随 `Vault` 加密保存；正反面/资料页扫描件在本机经传统矩形框裁剪（支持四边/四角调整、旋转、黑白增强与一键重置）后，每张附件生成独立 256 位随机密钥在端侧以 `AES-256-GCM` 加密保存至 `noBackupFilesDir/authenticator/media/`，并按密文 SHA-256 经受限二进制通道同步到服务端 `authenticator_media`，服务端不持有明文图像或附件密钥。分享证件时在本机动态合成防盗水印临时副本，并在离开或锁定时清除临时缓存。扫描导入或点击「识别」时支持通过自托管服务器受限二进制通道调用 ECS 本地 `RapidOCR`（纯内存推理，不落盘图片），优先识别中国政府签发证件字段及 ICAO 9303（TD3 / TD1）MRZ 机读码并智能合并到表单（同时端侧仍支持离线解析手动粘贴的 MRZ 机读码）。

服务器只保存加密信封，没有账户名、OTP 密钥或口令。口令由用户设置（12–256 个字符），使用 PBKDF2-HMAC-SHA256 / 600,000 次 / 随机 16 字节盐派生 256 位密钥。每份备份使用独立随机 12 字节 nonce、AES-256-GCM、128 位认证标签，版本/KDF/盐绑定为附加认证数据。本地派生密钥也在 Keystore 加密文件内，口令本身不保存。

**请把备份口令保存在手机以外的安全位置。没有口令无法恢复服务器密文。** 修改口令仅影响之后的备份；历史备份仍需原口令。手机遗失也需要保有独立的服务器 SSH 登录/恢复方式，避免把唯一的服务器登录验证码也只存在丢失的手机里。

服务器 SQLite 中，`authenticator_backups` 保存自动备份，`authenticator_snapshots` 独立保存手动快照。两类默认均不限数量，App 可分别设置保留上限。保存上限会立即清理超出的同类最旧版本，后续备份会继续按此上限清理。两类记录均为不可变密文，同类相同密文上传幂等。文件系统和数据库备份继续使用既有部署机制。删除账户会影响之后的备份，仍保留的历史密文可能包含此账户。远端主机所有者可删除、隐藏或回放旧密文，本功能提供内容保密和篡改检测，不提供对恶意服务器的可用性或最新性保证。HOTP 从旧手机备份恢复时，可能需要与服务端重新同步计数。

设备 Keystore 失效时不自动覆盖原文件；恢复流程先将旧目录保留为 `authenticator-unreadable-<timestamp>`，再建立新设备密钥并恢复。不要卸载唯一保存有尚未备份数据的应用。

## 服务端接口

仅通过现有 SSH RPC：

| 权限 | 方法 | 路径 | 内容 |
| --- | --- | --- | --- |
| `authenticator.read` | GET | `/authenticator/versions` | 分页返回版本的 ID、时间、类型和加密大小 |
| `authenticator.read` | GET | `/authenticator/backups` | 旧版 App 获取最近 1,000 份版本的元数据 |
| `authenticator.read` | GET | `/authenticator/backups/<sha256>` | 加密信封 |
| `authenticator.write` | POST | `/authenticator/backups` | 自动备份的加密信封 |
| `authenticator.write` | POST | `/authenticator/snapshots` | 手动快照的加密信封 |
| `authenticator.read` | GET | `/authenticator/retention` | 查询两类版本的保留上限 |
| `authenticator.write` | PUT | `/authenticator/retention` | 设置两类版本的保留上限并清理超出版本 |
| `authenticator.read` | POST | `/authenticator/media/missing` | 批量检查尚未上传的加密扫描件 SHA-256 |
| `authenticator.write` | `myserver-transfer-v1` | `vault-media-upload` | 分块上传端到端加密的证件扫描密文块 |
| `authenticator.read` | `myserver-transfer-v1` | `vault-media-download` | 按 SHA-256 下载端到端加密的证件扫描密文块 |
| `authenticator.write` | `myserver-transfer-v1` | `vault-doc-ocr` | 内存 OCR 识别证件扫描图并返回结构化字段 JSON（不保存图片） |

版本历史每次最多返回 50 行。可用 `kind=all|automatic|snapshot` 筛选类型，也可用带时区的 ISO 8601 `from`（包含）和 `until`（不含）筛选日期。将响应中的 `next` 原样编码为下一次请求的 `before` 参数可继续向前浏览。设置保留上限时，同时提交 `automatic` 和 `snapshots`，每个字段接受正整数或表示不限的 `null`。

信封仅包含 `version:1`、`kdf:"PBKDF2-HMAC-SHA256"`、`iterations:600000`、`salt`、`nonce`、`ciphertext`（后三者标准 Base64）。明文账户上限 200 个或 64 KiB。二维码图片只在手机本地处理，不进收件箱、不上传服务器、不进入 Thoughts/Gist。

## 验证

- RFC 4226 全部 HOTP 测试向量、RFC 6238 三种算法及完整时间向量。
- URI 参数、Google protobuf 默认值/分批/乱序/重复/不完整/混批、HOTP 去重与计数保护。
- 备份新 nonce、新设备口令恢复、错误口令、密文篡改、KDF 元数据篡改。
- 后端权限、非法信封、幂等、快照保留与读取。
- Android instrumentation：真实系统验证、本机开关重加密、旧 v1 格式读取、篡改保护模式拒绝、原子文件回滚；开屏选择与快捷入口；本地 QR 图片和相机亮度帧解码、界面搜索、后台清除会话、敏感窗口。只使用合成密钥；物理相机对焦、不同厂商设备及真实 Google 导出需真机补充验证。

协议参考：[RFC 4226](https://www.rfc-editor.org/rfc/rfc4226)、[RFC 6238](https://www.rfc-editor.org/rfc/rfc6238)、[Google Key URI](https://github.com/google/google-authenticator/wiki/Key-Uri-Format)、[Google 导出说明](https://support.google.com/accounts/answer/1066447)、[迁移 protobuf 格式参考](https://github.com/beemdevelopment/Aegis/blob/master/app/src/main/proto/google_auth.proto)、[Android Keystore](https://developer.android.com/privacy-and-security/keystore)。QR 识别使用 Apache-2.0 的 ZXing core 3.5.4，源码实现不依赖 Aegis 代码。

## 迁移兼容性修复（1.17.1）

修正了已复现的几类误拒绝：Base64 的 URL-safe/换行形式、TOTP 记录中不参与计算的 counter、
只有服务名或未填写显示名的记录、proto3 缺省零值，以及原先额外限制为 32 页的合法批次。
导入仍保留账户数、数据长度和算法限制；损坏的数据与未支持版本不会被猜测解析。

失败提示现在带有不含密钥、原始 URI 或账户名的诊断码，例如 `GA-BASE64`、`GA-PROTO`、
`GA-VERSION-3`、`GA-ALGORITHM-4`、`GA-SECRET`。`QR-FORMAT` 表示内容并非支持的 OTP/Google 迁移 URI，
`OTP-PARAMS` 表示普通账户二维码的参数不受支持。可仅提供错误文字排查，不要分享二维码。

这次使用独立的 protoc 描述符、Python protobuf 和 Python hmac 生成对照值，并加入第三方公开样本，
补足此前手写编码器测试的盲点。详见 [格式交叉测试](../android/test/fixtures/authenticator/README.md)。
上述兼容缺陷已复现并修正；是否就是某个真实用户导出码的失败原因，仍需在更新后由安全诊断码或实测确认。


## Google v2 迁移修复（1.17.2）

用户提供的 `GA-VERSION-2` 诊断已将实际失败定位为版本白名单：记录已解析并通过账户字段校验，
随后被 `version > 1` 拦截。此前把 v2 列为未来未知版本的测试假设没有充分依据，现已更正。

明确支持迁移版本 0、1、2。账户算法、位数、密钥、HOTP 计数、长度限制和分批校验继续生效，
v3 及以上仍拒绝，不按未知规则猜测生成验证码。原有加密备份格式没有变化。

新增独立 protobuf 生成的 v1/v2 成对样本：仅更改 version，验证账户原始字节和预期验证码不变；
覆盖 v2 的单页、URL-safe、Unicode、64 位 HOTP、三页迁移、乱序、重复扫码和跨版本混批拒绝。
Android 端将 v2 QR 真正经过相机帧解码与同一批次收集器合并，再逐个比较验证码。
测试中的未来版本负例改为 v3，避免把错误的支持范围继续固化在测试中。


## 首页与访问保护（1.18.0）

验证器已接入首页导航，开屏功能可在设置中选择；显式快捷入口优先于开屏偏好。
导入、备份、恢复和安全设置位于右上角菜单。开启/关闭保护不改变备份口令和服务器密文格式。

本轮在 Android 10 模拟器验证了真实锁屏确认、直接访问、模式切换、旧版 v1 文件、
保护模式篡改拒绝和 AtomicFile 回滚；账户、备份派生密钥及服务器绑定保持一致。
验证了常规及 320dp / 1.3 倍字体下的搜索、8 位验证码显示、后台清除，并通过 16 组扫码迁移回归。
Android 15 软件模拟器出现桌面与 System UI 无响应，本轮身份验证切换测试未完成；
强生物识别及厂商系统差异仍需真机验证。
