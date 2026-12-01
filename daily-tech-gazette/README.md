# Daily Tech Gazette

Gemini Tasks 每天撰写四篇技术文章，经 Gmail 交给 Apps Script。脚本发布当期 JSON 和历史目录，并把标题写回 Drive 供次日去重。myserver 按需拉取 GitHub Pages，Android 的「报刊」栏目通过已有的 SSH 连接读取。

```text
Drive 历史 → Gemini Tasks → Gmail → Apps Script → GitHub Pages → myserver → Android
  ↑                                     │
  └────────────── 近 240 条标题 ──────────┘
```

`public/latest.json` 是两篇文章的联调样本。初始历史索引为空。收到首封正式报刊后，脚本发布对应的 `public/issues/YYYY-MM-DD.json`，更新最新一期和最多 365 期的索引。同一个日期以首次归档为准。同步中断时，邮件保留未读，下次继续补齐文件和 Drive 历史。

## 10 分钟人工部署

以下为配置操作时间，账号授权与 Pages 首次发布另计。

### 1. 建立 Pages 仓库与 PAT · 约 3 分钟

1. 创建公开的 GitHub 仓库 `daily-tech-gazette`。将本目录中的内容复制到仓库根目录，包含 `.nojekyll` 和 `public/issues/.gitkeep`，然后推送到 `main`。
2. 在仓库 **Settings → Pages → Build and deployment** 选择 **Deploy from a branch → main → /(root)**。发布后打开 `https://OWNER.github.io/daily-tech-gazette/public/latest.json` 和 `index.json` 验证。此仓库及其历史 JSON 均公开。 [GitHub Pages 文档](https://docs.github.com/en/pages/getting-started-with-github-pages/configuring-a-publishing-source-for-your-github-pages-site)
3. 在 GitHub **Settings → Developer settings → Personal access tokens → Fine-grained tokens** 创建仅限此仓库的 PAT，授予 **Contents: Read and write**，设置有效期。该令牌只填入 Apps Script。 [GitHub Contents API 权限](https://docs.github.com/en/rest/repos/contents#create-or-update-file-contents)

### 2. 创建 Apps Script 项目 · 约 3 分钟

1. 用接收报刊的 Google 账号创建独立 Apps Script 项目，将 [Code.gs](gas/Code.gs) 全部粘贴到编辑器。在 **项目设置**配置与 Gemini 日程相同的时区，例如 `Asia/Shanghai`。
2. 在 **项目设置 → 脚本属性**填入下表。

| 属性 | 值 |
| --- | --- |
| `GITHUB_TOKEN` | 上一步创建的 PAT |
| `REPO_OWNER` | GitHub 仓库所有者 |
| `REPO_NAME` | `daily-tech-gazette` |
| `ALERT_EMAIL` | 接收缺刊告警的邮件地址 |
| `GAZETTE_SENDER` | 可选。默认仅接收由 Apps Script 运行账号发出的报刊。实际发件方不同时，填入已核实的 Gmail 发件地址 |

3. 在编辑器手动运行一次 `syncGazette`，用该账号授权 Gmail、Drive 和外部请求。然后在 **触发器**添加两个时间驱动触发器。

| 函数 | 调度 |
| --- | --- |
| `syncGazette` | 小时计时器，每小时一次 |
| `checkDailyHealth` | 日计时器，选择 11:00–12:00 时段 |

Apps Script 的日触发器在所选小时内执行，具体分钟由 Google 调度。缺刊时会发送 `[Gazette Alert] YYYY-MM-DD 报刊未生成`。 [Apps Script 触发器文档](https://developers.google.com/apps-script/guides/triggers/installable)

### 3. 创建 Gemini Tasks · 约 2 分钟

1. 使用个人 Google 账号打开 Gemini，开启活动记录并连接 **Google Workspace**。在任务权限中启用 Gmail 和 Drive。确认该账号界面提供 **Task / Scheduled**。
2. 从 [Gemini 生产提示词](docs/gemini_task_prompt.md)复制全文，在粘贴的副本里把 `[你的邮箱@gmail.com]` 替换为接收报刊的地址。创建任务并确认每天 **07:30** 和正确的时区。
3. 先运行一次，检查 Gemini 能读取 Drive 根目录的 `DailyGazette_History.txt`（首次可为空或缺失），然后确认 Gmail 收件箱有主题严格为 `[DailyGazette] YYYY-MM-DD` 的纯文本未读邮件。如果 Gemini 生成的是草稿或要求确认，请从 Gmail 发送，必要时在收件箱标记为未读。

本工程无 Gemini API 调用或按量费用。Google 允许部分地区的免费账号按宽泛时段调度，精确指定 07:30 需支持该功能的账号与订阅。Google 文档列出了 Gmail 草稿、转发与回复，首次必须在实际账号验证任务能否自动发送新邮件。账号只能生成草稿时，下游仍可在手动发送后运行，全自动邮件链路仍待该账号验证。 [Gemini 调度资格](https://support.google.com/gemini/answer/17094710?hl=en-EN) · [Gemini Workspace 操作](https://support.google.com/gemini/answer/17094507?hl=en-VU#zippy=%2Cwhat-workspace-actions-can-gemini-perform-for-tasks)

### 4. 连通 myserver 和 App · 约 2 分钟

1. 手动运行 `syncGazette`，确认 Gmail 邮件已读、Drive 历史新增了该期标题，GitHub 出现期刊文件，且 `latest.json`、`index.json` 更新。Pages 发布完成后访问同一路径验证。
2. 按 myserver 的服务端部署流程激活新版本。默认上游是 `https://narozeol.github.io/daily-tech-gazette/public`。使用其他仓库时，在启动环境设置 `GAZETTE_BASE_URL`。SSH 网关可在运行根目录的 `config/gazette.json` 设置 `base_url` 与 `cache_ttl_seconds`，环境变量优先。
3. 安装同一发布签名构建的新 App，使用已验证、具备 `system.read` 的设备进入「报刊」。打开往期目录再返回最新一期。在任一文章底部点「去 Gemini 深入钻研」，在 Gemini 中粘贴提示词。

## 本地验证

使用 Node.js 18 或更高版本运行解析测试。

```sh
node --test gas/parser.test.js
python3 -m http.server 8765 -d public
```

本地静态服务器提供示例期刊和空历史索引，可将服务器的 `GAZETTE_BASE_URL` 指向 `http://127.0.0.1:8765`。正常发布后，读取接口返回 `X-Gazette-Cache` 状态。历史期刊的缓存有效期为 24 小时，其他路径默认一小时。App 的刷新动作重新读取 myserver，回源时遵循服务端缓存有效期。
