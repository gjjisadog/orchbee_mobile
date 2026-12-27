# 01 · Orchbee Mobile 架构决策

Phase 0，2026-12-28。基线为本机 Orchbee 0.1.0-beta.37。下图及策略是拟实施设计，实测证据与边界见 [v1 协议](02-protocol-spec.md)。第一版服务一个 macOS 登录用户、一个显式指定的 Orchbee session，可配对多台设备。

```mermaid
flowchart LR
  subgraph Phone[Android]
    UI[Compose / WindowManager] <--> State[ViewModel / 会话仓库]
    State <--> Net[原生 HTTP 与 WS 客户端]
    State <--> Port[受限消息通道]
    Port <--> Term[本地 WebView / xterm.js]
  end
  Net <-->|HTTPS / WSS| VPN[Tailscale 或 WireGuard]
  subgraph Mac[Mac mini 用户会话]
    VPN <--> Gate[TLS / 配对 / 权限检查]
    Gate <--> Router[Node.js Bridge / REST 与多路复用]
    Router <--> Cache[事件缓冲与状态投影]
    Router <--> Lease[控制租约与队列]
    Cache <--> CLI[orchbee 子进程]
    Lease <--> CLI
    CLI <--> Server[本机 Orchbee]
    Desktop[桌面客户端] <--> Server
  end
```

- **Mac** 持有真实拓扑、Agent 观测和终端。Bridge 用绝对路径和参数数组启动固定命令，关闭 shell 解释，固定 session，剔除调用面板环境变量。stdout 逐行校验 schema/version，stderr 单独限长处理。只返回白名单字段。CLI 失联时保留健康检查，拒绝写入。
- **网络** 只负责私网可达。切换 Wi-Fi、蜂窝网或 VPN 后按新连接处理。Android 原生层独占证书校验、Token、续传和输入路由。WebView 仅处理当前屏幕和本地交互，详见 [折叠屏规范](03-foldable-ux-spec.md)。
- **资源** 每个 session 一个无过滤事件读取器。相同 terminalId 与视口的 observe 可共享，独立订阅计数，最后一个取消才终止读取器。control 每终端独立进程，不共享 stdin。所有子进程都要回收，关闭读取器不执行 panel close。

## 共存与控制权

1. 看板、点开终端、折叠和改变焦点均只读。observe 默认 120×40，可裁剪或补齐。要看完整源屏，按首帧 sourceWidth/Height 重订阅并在本地缩放或平移。不要为适应手机写源尺寸。
2. 用户点击输入后先申请普通 control，按最近的源尺寸打开，确认成功才启用输入。切换期间保留旧图并冻结键盘，不缓存触发申请的按键。Bridge 按 session + terminalId 串行仲裁，绑定设备、连接、订阅和短租约。其他手机仍可观察。Agent 快捷写操作也经过同一互斥检查。
3. 忙时展示当前占用和风险。仅有接管权限且再次明确确认才另发 takeover。CLI 明示失败也可能撤销旧控制者，须通知旧端冻结、重新观察和核实控制权，禁止自动重试。Bridge 租约只能约束经过它的客户端，外部桌面仍可能抢回控制。
4. 显式释放、切后台、切换目标、撤销、断线或超时立即停止接收写入，发送 terminal.release，关闭 stdin 并等待 closed，超时回收进程。清理未确认时标记未知并阻止自动重获。继续查看时重建 observe。主动远程调尺寸会影响桌面，须单独开启，释放时不盲写旧尺寸。
5. 快捷回复和审批是独立的显式写动作，执行前复查绑定与状态。已有控制者时拒绝快捷写，提示先释放或改在控制终端手动处理。桌面并发变化无法由 CLI 原子排除，审批需显示目标与最新问题。

## 信任与部署

- 默认绑定 127.0.0.1。远程部署指定一枚本机 Tailscale/WireGuard 地址，LAN 需显式开启，拒绝通配地址和公网监听。地址不可用就退避重试，禁止降级暴露。私网访问策略只放行授权设备到指定端口。禁止公网转发。
- Mac 本地显示短时二维码。手机校验地址与 TLS 身份后一次性交换设备凭据。长效 Token 按设备独立生成，Mac 只保存摘要、授权范围、过期和撤销状态，手机以 [Android Keystore](https://developer.android.com/privacy-and-security/android-keystore) 管理的密钥加密保存。设备丢失可从 Mac 本地撤销，关闭其连接并释放租约。证书换钥走可信渠道重新配对。
- 终端控制等价于该登录用户的命令执行能力。默认只读，按需授予操作权限。日志仅记时间、匿名设备标识、动作、结果、耗时。禁记请求正文、二维码、终端字节、凭据、路径、原始错误和 Agent 证据。参考 [OWASP WebSocket 安全指南](https://cheatsheetseries.owasp.org/cheatsheets/WebSocket_Security_Cheat_Sheet.html)。
- 规划用用户级 launchd LaunchAgent，登录加载，异常退出限速重启，显式指定 Node、CLI、工作目录、session 和最小 PATH。等待 Orchbee 与私网就绪，退出先停写再释放。用户注销、重启后尚未登录均可能离线。需要持续在线时可在供电条件允许下用 caffeinate -i 包裹服务或设置接电时防自动睡眠，保留锁屏和显示器休眠。现场以锁屏、睡眠唤醒、重启登录验证。Phase 0 未更改设置。

## 一致性与恢复

- 先订阅，拿到 opened 基线并缓存后续事件，再读 snapshot 和 agent list。两份读取不原子。客户端安装基线后按顺序处理缓存，事件作为失效通知，合并刷新受影响的列表，变化跨越刷新时再读一次。禁止把旧事件直接覆盖新快照。定期及前台恢复时复核 Agent，避免漏掉无拓扑变更的状态变化。
- WS 心跳、退避和队列阈值见协议。网络断开先禁写，保留标为过期的屏幕。只在本地成功应用后推进事件游标。Bridge 缓冲未命中时可用独立短期订阅追赶，与实时流按同 epoch 游标去重交接。无法证明衔接、历史丢失、session 切换或 epoch 变化时，丢弃旧游标并重做基线。
- 事件、终端和写入分别恢复。终端重新 observe 等完整帧，旧连接的帧和回执不得复用。所有未确认的写入都提示核实，不自动重发。未授权、证书不符和协议不兼容停在明确错误页。
