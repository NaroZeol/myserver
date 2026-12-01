# App 更新与发布

App 支持两种更新来源，在「设置 → 应用更新 → 更新来源」选择：

- **当前服务器**：通过已配置、已核验身份的 SSH 连接获取管理员发布的版本，不需要 GitHub Actions 或新增 HTTP 服务。
- **GitHub Releases**：保留现有公开仓库检查、分支筛选与系统下载流程，不需要 GitHub token。

GitHub 仓库、GitHub 分支与服务器分支分别保存；切换来源不会改写另一种来源的配置。版本列表、检查时间与错误按来源隔离，服务器还按地址、账户、端口和主机公钥区分。已有有效 GitHub 仓库的用户继续使用 GitHub；本机构建没有配置仓库而已连接服务器时，默认使用当前服务器。未注入分支时默认 `main`。

两种来源都支持手动检查，打开 App 时默认按所选来源自动检查，成功后十二小时内复用结果，失败尝试间隔至少十五分钟。下载后校验文件大小、SHA-256、包名、版本和签名，并核对当前已安装应用的签名。安装包保存在 App 内部私有目录，安装始终由 Android 系统确认。取消系统安装会保留已校验安装包，安装完成后清理。

GitHub 下载由系统 DownloadManager 管理；服务器下载由用户点击后启动 `dataSync` 前台服务，通过同一受限 SSH 文件协议分块下载，支持失败或进程退出后继续下载。不会从开机广播或后台自动启动下载。切换更新来源/分支会取消原下载；切换服务器地址、账户、端口或主机公钥后，原服务器的任务和候选版本不能投到新服务器。友好名称变化不改变服务器身份。

## 服务器发布

服务器更新目录只包含管理员明确发布的安装包，普通收件箱 APK 不会自动成为更新。设备使用现有 `system.read` 权限读取目录和已发布安装包；这不授予普通收件箱读取、上传或发布权限。设备不能通过 RPC 发布或撤回版本。

先按正常方式本机构建并使用现有发布证书签名，给 `versionCode` 设置一个大于已安装版本、相关已发布版本的值。然后在开发机运行：

```sh
export JAVA_HOME=/path/to/jdk-17
export ANDROID_BUILD_TOOLS=/path/to/build-tools/35.0.0
bash deploy/publish-update.sh SSH_TARGET android/build/myserver.apk main
```

脚本先用 `aapt2`、`apksigner` 检查实际 APK，生成 schema 2 更新清单，通过 SSH 上传快照，再由服务器验证大小和摘要后发布。不会上传签名私钥、密码或工作区配置。发布过程不依赖提交、分支推送或 GitHub Actions；`main` 是这份更新目录的分支名称，可换成自己的分支。

也可分别执行：

```sh
python3 android/release.py server-manifest --apk android/build/myserver.apk \
  --build-tools "$ANDROID_BUILD_TOOLS" --branch main --output android/build/server-update.json
# 将 APK 和清单上传到服务器私有路径后，在服务器运行：
python3 -S ~/.local/share/myserver/app/cli.py updates publish /private/myserver.apk /private/update.json
python3 -S ~/.local/share/myserver/app/cli.py updates list
python3 -S ~/.local/share/myserver/app/cli.py updates withdraw SHA256_ID
```

相同 APK 与清单重复发布为幂等操作；相同分支、相同版本号不能替换为另一个 APK；已有发布目录时拒绝换用不同签名证书，避免误发布测试签名。服务器把已发布文件作为不可变收件箱对象保存，`app_updates` 表记录清单及对象标识，每日完整备份包含目录和安装包。已发布文件不能直接从收件箱删除，先撤回发布再删除；撤回后客户端无法继续从该目录获取文件。原有数据库备份仍仅包含数据库，恢复安装包须使用完整备份。

RPC `GET /system/updates` 返回最近 100 个已发布版本的 `items`；二进制 `myserver-transfer-v1` 使用 `op=update-download`、`release=SHA256`、`offset`、`length`，每块最多 4 MiB，只允许读取已发布对象。清单包含 `schema: 2`、`source: server`、`branch`、版本、包名、最低系统要求、大小、摘要、证书摘要和发布时间；不提供可执行命令、任意文件路径或外部下载 URL。客户端把查询时的服务器身份绑定到候选版本与下载任务，后台响应不能修改目标服务器。

首次接入时，旧 App 需通过收件箱覆盖安装包含此功能的版本；之后可直接在“应用更新”中选择当前服务器并检查。

## 更新分支

`main` 与开发分支统一使用 `myserver` 名称、`app.thoughts.mobile` 包名和现有发布证书，覆盖安装时保留本机数据与设备密钥。App 按选定分支查找最新构建，不会自动切换到其他分支。开发分支可直接发布，无需先合并到 `main`。

两种更新来源共用包名、签名和版本比较规则。切换来源不允许降级：如果该来源提供的版本更旧，界面显示“已安装更新的版本”。Actions 的临时测试 APK 使用一次性测试证书，仅供自动测试，不能用于日常覆盖更新。

覆盖安装要求包名和签名兼容，且不能降低 Android `versionCode`。CI 使用 `100000 + github.run_number`，跨分支依次递增；版本名为 Manifest 基础版本加 `+` 和构建编号，如 `1.12.0+123`。重新运行同一次工作流保持原编号。若目标分支的构建早于当前已安装版本，需要先为该分支生成新构建。后续发布继续使用现有签名证书。参见 [Android 版本规则](https://developer.android.com/studio/publish/versioning) 与 [签名说明](../android/SIGNING.md)。

## GitHub Actions 发布流程

`android.yml` 只在 Android 源码、资源、构建脚本和原生 SSH 测试依赖变化时触发；仅网页或说明文档的修改不会生成 APK。标签推送不触发 Android 工作流。

1. Android 10 / 15 测试使用独立的临时签名，无权读取发布密钥。
2. 两个平台全部通过后，单独的发布任务获取已测试的 API 35 APK；只重新签名，不重新编译。
3. 发布任务验证包名、版本、源码仓库、分支、提交、签名和 SHA-256，然后在草稿 Release 上传 APK 与校验清单。
4. 上传前后均检查远端分支仍指向本次提交；分支已前进则不公开旧构建。上传全部成功后才公开 Release。

发布只接受仓库分支的 `push` 或 `workflow_dispatch`，PR 不会接触长期签名或发布权限。发布任务单独获得 `contents: write`；其余任务保持 `contents: read`。同一构建重新运行时不会覆盖已发布 APK。GitHub 的公开 Release API 不要求客户端持有凭据，参见 [Release API](https://docs.github.com/en/rest/releases/releases)。

发布前需在仓库 Actions 配置：

| 用途 | Secrets | 可选 variable |
|---|---|---|
| 所有分支的发布签名 | `MYSERVER_KEYSTORE_BASE64`、`MYSERVER_KEYSTORE_PASSWORD` | `MYSERVER_KEY_ALIAS`，默认 `myserver` |

缺少密钥时发布失败，不会退回测试密钥或生成替代证书。私钥只在发布任务的临时目录展开，并在任务结束时删除；应另行保留受保护的离线备份。

## 构建注入

仓库源码不保存个人仓库地址。CI 通过以下环境变量生成 APK 内的 `assets/update-source.json`：

```sh
MYSERVER_UPDATE_REPOSITORY=OWNER/REPOSITORY
MYSERVER_UPDATE_BRANCH=feature/example
MYSERVER_UPDATE_COMMIT=<完整的40位提交SHA>
MYSERVER_VERSION_CODE=<正整数>
MYSERVER_VERSION_NAME=1.2.0+123
```

本机构建未指定更新仓库时，更新来源为空，不会默认连接其他人的仓库。构建注入只修改被忽略的 `android/build/`，不修改提交中的 Manifest、资源或原始 assets。

## GitHub 发布协议

所有分支的发布标签为 `android-stable-<version_code>`，原始分支名称保留在清单中。Release 设为非 prerelease，并标记为 latest；App 仍按清单中的分支筛选更新。schema 1 的 `channel` 字段固定为 `stable`。

每个 Release 包含 `myserver.apk`、`update.json` 两个附件。`update.json` 使用 schema 1：

```json
{
  "schema": 1,
  "repository": "OWNER/REPOSITORY",
  "channel": "stable",
  "branch": "feature/example",
  "commit": "完整的40位提交SHA",
  "version_code": 100123,
  "version_name": "1.2.0+123",
  "min_sdk": 26,
  "package_name": "app.thoughts.mobile",
  "sha256": "APK的SHA256",
  "size": 500000,
  "certificate_sha256": "签名证书的SHA256",
  "apk_url": "https://github.com/OWNER/REPOSITORY/releases/download/TAG/myserver.apk",
  "release_url": "https://github.com/OWNER/REPOSITORY/releases/tag/TAG",
  "published_at": "2026-01-01T00:00:00+00:00"
}
```

Release 描述同时包含 `<!-- myserver-update` 与 `-->` 包围的同一份 JSON，便于一次列表请求按分支和版本筛选候选，避免逐个读取附件。客户端下载后仍需核对文件大小、摘要、包名、版本和签名，不以 Release 标题或下载文件名代替校验。

可在本地运行 `python3 android/test/release_checks.py` 验证跨分支应用身份、源码注入、过期构建、发布顺序和重跑保护；这些测试不访问 GitHub，也不需要私钥。
