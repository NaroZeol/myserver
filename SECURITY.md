# 安全边界

## 身份与权限

SSH 连接严格核验用户确认的服务器指纹。首次发现指纹不发送登录凭据；主机身份变化时拒绝连接。密码只用于当次登录，不保存到配置或日志。设备私钥由 Android Keystore 生成和保管。首次授权可在一次密码登录中分别登记服务与终端密钥；终端权限在授权界面明确展示，用户可取消启用。

myserver 设备条目使用 `restrict` 与固定强制命令，网关按服务端配置的能力和路由白名单授权。每次请求重新核验设备登记和 SSH 授权，随后直接调用业务模块，不创建登录会话。终端使用独立密钥，具有配置账户的 shell 权限；须由用户明确登记，不启用 agent 或 X11 转发。手机端口转发复用终端密钥，`permitopen` 只允许服务器 `127.0.0.1` 与 `::1`，App 仅在手机 `127.0.0.1` 监听。每次手动开启时核对当前密钥条目，并在目标 TCP 连接成功后显示运行状态；目标服务随后退出仍会导致访问失败。App 不提供反向转发，密钥的 `permitlisten` 仅放行回环地址的 1 号端口；这不能取代账户隔离，已有 shell 权限的账户仍能自行运行网络程序。

RPC 进程以 SSH 账户权限运行，设置 `umask 0077`，限制请求大小、响应大小和执行时间。收件箱的二进制传输使用独立受限命令，每个通道核验设备和 `inbox.read` / `inbox.write` 权限，限制块大小、偏移和执行时间。发布与备份由用户级 systemd 定时管理，使用 `NoNewPrivileges` 和 `UMask=0077`。文件隔离边界是运行账户和文件权限。GitHub 发布使用出站 HTTPS。内容公开不代表管理权限公开。

收件箱管理页仅由用户显式执行 `myserver inbox web` 启动，监听 `127.0.0.1`。电脑使用自己的 SSH 登录凭据进行本机端口转发，手机可使用 App 的终端密钥转发；App 的受限服务密钥始终禁止转发。访问令牌随机生成、保存在进程内存，通过登录请求换取短期会话，不放进 URL 或访问日志。管理页校验 Host、Origin 和 CSRF，资源全部随程序打包。它只管理收件箱，不能执行 shell 或浏览任意目录。命令退出或到期时撤销会话。令牌不是传输加密，不能将该入口当作公网明文服务使用。

## 数据与凭据

财务快照、来源与提醒设置位于服务器数据库，使用独立的 `finance.read` / `finance.write` 权限，不进入 Gist 发布。App 的财务金额只在当前进程内显示，本地只缓存服务器身份、提醒计划及通知授权提示状态；更换服务器后清除上一台的计划并拒绝旧请求回调。数据库事务内检查版本并计算整数分合计，拒绝陈旧写入。财务界面禁止截图，日常备份包含财务记录。

财务自动汇率由服务器通过 HTTPS 从固定的 Frankfurter 接口获取，只发送支持的币种与查询日期，不发送财务金额、账户名称或备注。参考汇率缓存在服务器数据库；保存快照时使用用户确认的汇率，不联网重估历史金额。

服务器地址、账户、Gist 目标和签名配置由使用者设置。`.env`、数据库、私钥、keystore 和安装包构建目录不进入 Git。GitHub 写入凭据仅保存在服务器受保护文件中，发布内容不包含设备或配置。

收件箱与公开想法的数据、权限和分享入口相互独立，内容不会进入 Gist。文件以随机标识存储，显示名称不参与路径拼接；上传完成并校验后才可领取。网页下载主动内容使用附件响应，上传的 HTML 不作为管理页面执行。私有存储不等同端到端加密，服务器账户和 root 仍可读取文件。完整备份包含数据库与已完成附件，不包含登录令牌、设备私钥或未完成传输。

Android 分享接收仅导入 `content://` 附件，暂存于 App 私有目录，不信任外部 `file://` 路径。传输任务固定保存目标服务器身份，配置变化时暂停，不能自动改投另一台服务器。对外文件 Provider 仅授予已完成下载的单个文件临时读权限。APK 交给系统安装器，由用户确认；不执行附件或自动安装应用。

图片预览和缩略图使用私有缓存，只有明确选择「保存到相册」才写入系统媒体库。网页预览核验媒体格式并限制大小；HTML 和 SVG 按纯文本处理，预览响应不允许脚本执行。

App 更新可选择公开 GitHub Releases（HTTPS）或当前已核验服务器（受限 SSH）。服务器仅向具有 `system.read` 的设备开放管理员明确发布的 APK，不开放普通收件箱文件或发布写入能力。候选版本、缓存和下载任务绑定来源及服务器公钥，切换服务器时拒绝旧任务回调。下载后校验大小、SHA-256、包名、版本与签名，再保存为 App 内部私有安装包；系统安装器只获得该私有副本的临时只读权限。下载完成广播不被当作成功凭据，仍检查本应用的下载任务与安装包。所有分支使用同一包名及长期发布签名，更新只匹配所选分支，手机和服务器无需 GitHub 写入凭据。

终端 WebView 只加载 APK 内固定资源，禁止网络、文件、content URI、外部页面和 OSC 52 剪贴板写入。终端内容不落日志或磁盘，终端与密码窗口禁止截图。手机或服务器账户被控制后，其现有授权仍可能被使用，应及时撤销对应设备密钥。

## 构建与验证

依赖固定版本和摘要，第三方许可证随源码保留。GitHub Actions 固定到完整提交 SHA，测试任务使用 `contents: read`，独立发布任务使用 `contents: write`，checkout 不保留 Git 凭据。

测试任务和 PR 只使用临时测试签名，无权读取发布密钥。主线和开发分支均在两套原生测试通过后，由独立发布任务使用同一份发布签名 secrets 重新签署已测试 APK。签名文件不上传 artifact，并在任务结束时清理。原生 SSH 测试在一次性环境运行，不访问生产服务器或写入生产 Gist。

服务端测试覆盖设备认证、能力校验、路由限制、密钥撤销、请求边界、无网络 RPC、发布重试和部署回滚；App 测试覆盖主机核验、独立终端授权、一次授权后的密钥复用、内置键盘输入与 WebView 隔离。发布前应检查依赖公告、凭据扫描结果及实际签名，不能仅依赖测试通过。

## Authenticator vault

The 2FA module is independent of Thoughts/Gist and Inbox. OTP seeds, labels and backup
passwords must never be logged, sent as intents, exported as plaintext files, or sent to
server RPC. QR images are decoded locally with a pinned ZXing dependency. Native windows
use FLAG_SECURE and disable autofill/state saving. Local vault files always use
AndroidKeyStore AES-GCM encryption. Optional strong biometric/device credential protection
uses an authentication-bound key; disabling it explicitly re-encrypts with a separate
non-auth-bound key so codes can be viewed directly. Mode changes require device confirmation
and commit atomically. The mode is authenticated as file AAD; legacy v1 files retain protection.
New vaults default to direct access. Plaintext sessions are wiped on backgrounding or leaving
the feature; protected sessions also expire after four minutes. Server backup encryption is
independent of this setting.

Recovery backups use a separate user passphrase (PBKDF2-HMAC-SHA256, 600,000 iterations,
16-byte random salt) and AES-256-GCM with fresh 12-byte nonces and authenticated format
metadata. Only ciphertext envelopes go to the SSH server. `authenticator.read` and
`authenticator.write` are separately enforced capabilities. Automatic backups and manual
snapshots have independent retention policies and are unlimited by default. Setting a cap
prunes the oldest versions of that kind. A missing password cannot be recovered. SSH
credentials must remain recoverable independently of the lost phone. Retained historical
backups can still contain deleted accounts and require earlier passphrases.
A malicious server can delete/replay snapshots; ciphertext authentication does not prove
freshness or availability. Android/Java Strings cannot be reliably zeroized; mutable secret
buffers are cleared where possible, without claiming protection from a compromised OS.
See [docs/authenticator.md](docs/authenticator.md) for recovery format and operating limits.
