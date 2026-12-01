# myserver

myserver 是一款连接自有 Linux 服务器的 Android App。终端、端口转发、监控、收件箱、财务、2FA 验证器和想法都以 SSH 为连接通道，无需额外开放公网 HTTP API。

```text
     +-----------------------+               +---------------------------------+
    /      ANDROID APP      /|    SSH       /           LINUX SERVER          /|
   +-----------------------+ |============>+---------------------------------+ |
   | terminal / monitor    | | shell / RPC | shell / tmux                    | |
   | inbox / thoughts      | | file stream | metrics / inbox / thoughts      | |
   | app updates           |/              | local-only inbox web            |/
   +-----------------------+               +------+-------------------+------+
                                                  ^                   |
  Desktop browser -- SSH tunnel + token ----------+                   +-- publish --> Gist --> Blog
```

首次可用密码登记设备公钥，后续使用密钥连接。电脑端收件箱网页按需启动，凭本次令牌进入。

「服务器 → 端口转发」可选择服务器正在监听的本机 TCP 端口，或手动输入端口，在手机本机临时打开 SSH 转发；切到浏览器时连接仍会保持。转发需先启用终端免密连接，使用后可从页面或通知停止。

代码分为 `android/`（App）、`server/`（服务端）和 `deploy/`（部署脚本）。参见 [Android 安装](android/README.md)、[服务端部署](server/README.md)、[收件箱使用](docs/inbox.md)、[财务记录](docs/finance.md)和[安全说明](SECURITY.md)。

「验证器」支持离线验证码和加密服务器备份，导入、恢复与安全选项位于右上角菜单。底栏「模块」打开模块面板，可进入报刊、设置等功能，也可直接编辑底栏。底栏最多固定五个模块，可拖动排序。开屏页面可从所有模块中单独选择。

- **2FA 验证器**：设置中的离线验证码管理，支持 Google Authenticator 二维码迁移，使用独立口令将加密恢复备份存入自己的服务器。[说明](docs/authenticator.md)
