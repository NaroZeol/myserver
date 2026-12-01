# myserver · Android

[工具集与模块结构](../README.md) · [终端说明](TERMINAL.md) · [服务端](../server/README.md)

Android 8.0+。App 不预置服务器地址、用户名或凭据，安装后在服务器首页配置。application ID 为 `app.thoughts.mobile`。

[财务](../docs/finance.md)以每月批量更新为主，也可点某个账户单独更新。账户下可自定义资产项，币种沿用上次设置；零余额账户默认收起，闲置账户可归档并恢复。金额、历史与提醒设置保存在服务器，净资产趋势带日期和金额坐标轴。首次使用从空记录开始，旧设备可在财务页启用权限。

外币按原币录入，汇率自动按记录日期获取并可手动修改，概览统一折算人民币。历史保留保存时的汇率；获取失败时保留原汇率或使用服务器缓存，并显示状态。

[收件箱](../docs/inbox.md) 接收系统分享的文字、链接和多文件，使用独立 SSH 传输队列，支持中断恢复及 APK 系统安装。文件传输使用 `dataSync` 前台服务，终端会话使用自己的 `specialUse` 服务，二者生命周期独立。

「服务器 → 端口转发」读取一次服务器本机 TCP 监听列表，也可手动填写端口；同一时间保持一条转发。手机只监听 `127.0.0.1`，可从页面打开浏览器或复制本机地址。转发使用已登记的终端密钥；首次使用时自动升级旧密钥的转发权限，无需再次输入密码。后台运行时有独立通知和停止操作。

## 构建与安装包

需要 JDK 17、Android platform 35 和 build-tools 35.0.0，不需要 Gradle。从仓库根目录运行：

```sh
export JAVA_HOME=/path/to/jdk-17
export ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
export ANDROID_BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
export MYSERVER_KEYSTORE=/path/to/private/signing.jks
export MYSERVER_KEYSTORE_PASSWORD_FILE=/path/to/private/signing-password
export MYSERVER_KEY_ALIAS=myserver
bash android/build.sh
bash android/check-boundaries.sh
```

安装包：`android/build/myserver.apk`。签名别名由 `MYSERVER_KEY_ALIAS` 注入，默认 `myserver`。当前发布证书为 `CN=myserver`，不包含个人名称、邮箱或服务器信息。构建目录已被 Git 忽略，私钥和密码文件不进入仓库。

GitHub Actions 在 Android 10 / 15 测试全部通过后，使用现有发布证书重新签署已测试 APK，并发布到 GitHub Releases。`main` 与开发分支均使用 `myserver` 名称和 `app.thoughts.mobile` 包名，可在 App 设置中选择更新分支并覆盖安装。CI 版本号跨分支递增，版本名为 Manifest 基础版本加构建编号，如 `1.12.0+123`。PR 和测试任务不读取发布密钥；缺少签名 secrets 时停止发布。环境变量、更新来源和发布协议见 [App 更新](../docs/app-updates.md)。

本机参数可参考 [.env.example](.env.example)，复制到 `android/.env` 并填写后，显式加载：

```sh
set -a
. ./android/.env
set +a
bash android/build.sh
```

`.env` 不提交；脚本不会自动读取或执行它。私钥和密码仍使用受保护文件或 CI secrets。发布证书指纹与安装要求见 [签名说明](SIGNING.md)。

应用更新可选择 GitHub Releases 或当前服务器。服务器来源支持本机构建后直接发布、后台分块下载及失败后续传；两种来源共用签名、版本和安装包校验。发布方法见 [App 更新](../docs/app-updates.md)。

## 网络读取

收件箱列表、搜索与附件预览复用有界的私有缓存，写入后更新或失效；手动刷新绕过列表缓存，具体规则见[收件箱](../docs/inbox.md)。

监控按所选间隔继续采样，切页或短暂后台不会提前发起额外请求；手动模式复用已有快照，点击刷新后再读取服务器。无本地待上传改动时，想法自动同步在成功后的五分钟内复用本机内容；同一失败队列三十秒内不因重复前台或网络事件反复重试。新增修改立即参与同步，手动同步可随时获取最新数据。

## 验证

`build.sh` 递归编译 `src/`，`test.sh` 递归编译 `test/src/`。终端测试与终端源码使用相同 Java 包，使会话、渲染器和授权实现继续保持包内可见。`check-boundaries.sh` 单独编译公共层、服务器、终端、收件箱与设置，不提供想法源码或已编译的想法类，验证模块独立性。

Android 10 / 15 模拟器覆盖离线草稿、同步、服务器身份、设备密钥登记、一次授权后的服务与终端连接、监控刷新调度、真实 SSH PTY、内置键盘/Fn/系统输入法切换、tmux 触摸滚动、锁屏/后台、页面重建、旋转、选区复制及布局边界。收件箱测试覆盖私有分享编辑、多附件、真实 SSH 分块与续传、前台服务队列、文件摘要、只读 Provider 与目标服务器变化。CI 使用临时服务器和随机密码，不访问生产环境或 Gist。测试产物保存在 `build/test/`。

终端渲染交互测试（开发时安装 Playwright 及 Chromium）：

```sh
node android/test/terminal-renderer.mjs
```

可通过 `PLAYWRIGHT_MODULE` 指向已有 Playwright 的 `index.mjs`。终端依赖随 APK 打包，维护更新使用 `vendor-terminal.sh`，正常构建不依赖 npm 或 CDN。

2FA 验证器默认固定在底栏，也可用桌面长按快捷方式进入。支持离线验证码、Google Authenticator 分批二维码迁移和口令加密的 SSH 服务器备份。[使用和恢复说明](../docs/authenticator.md)。ZXing core 由 `dependencies.sh` 按固定版本与 SHA-256 获取，不需要 Google Play 服务。

新增模块时，实现 `Feature` 并在 `MainActivity` 注册，使用稳定的 `id()` 和简短的 `label()`。模块会自动进入「模块」面板和开屏页面选择。自定义底栏按模块 ID 保存顺序，读入时跳过已移除的模块。报刊是采用这套接入方式的示例。
