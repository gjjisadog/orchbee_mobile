# Mac mini 部署与运维

## 1. 访问边界

用运行 Orchbee 的普通 macOS 登录用户部署。每个实例固定一个 session、一个专用数据目录和一个端口。默认地址 127.0.0.1 仅供本机，手机用 Mac 的 Tailscale 地址。限制私网策略和防火墙来源，不做公网端口映射。按 [快速上手](../README.md) 构建后再操作。

下文示例使用同一终端中的变量。自定义目录时所有 CLI 命令都要指向相同目录，安装脚本需显式传 `--data-dir`。

```sh
B="$PWD/packages/bridge/dist/bin/orchbee-bridge.js"
D="$HOME/.orchbee-mobile-bridge"
export ORCHBEE_BRIDGE_DATA_DIR="$D"
HOST="$(tailscale ip -4)"
LABEL=com.orchbee.mobile-bridge
JOB="gui/$(id -u)/$LABEL"
```

|权限|授权效果|
|---|---|
|read|读取看板、终端和历史。终端可能显示敏感内容，仅授权受信设备。|
|write|回复、按键、审批和申请终端控制。输入可在 Mac 登录用户权限下执行命令。|
|manage|创建、拆分、关闭资源和启动白名单 Agent。关闭前复核预览。|
|takeover|与 write 同时授予才可强制接管，可能中断其他控制端。|

服务端 `--max-scopes` 和配对 `--scopes` 默认均为 read，实际权限取交集。需要回复时用 `--max-scopes read,write` 重启，再执行 `node "$B" pair --scopes read,write`。追加 manage 或 takeover 前逐项确认需要。旧设备不会自动获得新增权限，降权时撤销旧授权后重新配对。写请求结果未知时先查终端，避免重复执行。

## 2. 登录时常驻

先检查 CLI 和会话，确保项目和 Node 在重新登录后仍在原绝对路径。外接盘应在登录时挂载，避免使用需要交互授权的目录。安装时自动检测的 Tailscale IPv4 会固定写入 plist。

```sh
orchbee --session default api snapshot --format json >/dev/null
tmp="$(mktemp -d)"
node scripts/install-launchd.mjs --auto-tailscale --port 9443 --session default \
  --orchbee-bin "$(command -v orchbee)" --data-dir "$D" --max-scopes read \
  --dry-run --output "$tmp/bridge.plist"
plutil -lint "$tmp/bridge.plist"
plutil -p "$tmp/bridge.plist"
```

确认配置并停止旧实例后，正式安装可用以下命令。显式 `--host "$HOST"` 可替代自动检测。需要防止空闲休眠时在安装命令末尾加 `--caffeinate`，以 `/usr/bin/caffeinate -i` 包裹 Node，仍允许显示器休眠。该选项不保证强制睡眠、退出登录或断电后在线。

```sh
node scripts/install-launchd.mjs --auto-tailscale --session default --data-dir "$D"
launchctl print "$JOB"
tail -n 30 "$D/bridge.err"
curl --cacert "$D/cert.pem" "https://$HOST:9443/v1/health"
```

LaunchAgent 位于 `~/Library/LaunchAgents/com.orchbee.mobile-bridge.plist`。采用绝对路径和最小 PATH，登录后 RunAtLoad，KeepAlive 失败重启间隔设为 10 秒。健康响应应显示 `data.ready=true`。日志在 `bridge.log`、`bridge.err`，定期检查占用，停服后归档。避免分享原始日志、二维码、数据库、终端正文或私钥。

### 停止、升级、卸载

- 临时停止用 `launchctl bootout "$JOB"`。同次登录恢复用 `launchctl bootstrap "gui/$(id -u)" "$HOME/Library/LaunchAgents/$LABEL.plist"`。
- 升级前记录当前 commit，停服并备份专用目录至仅本人可读位置。按锁文件安装、构建、运行契约检查后恢复服务。健康检查失败时停服，切回旧版本重建，核实数据库兼容性再恢复，避免恢复已撤销的凭据。
- 更换路径、会话、权限或地址时先卸载再安装。脚本拒绝覆盖现有 plist。地址变化还需轮换证书。不同信任边界的会话使用新的数据目录。
- `node scripts/uninstall-launchd.mjs --dry-run` 预览，去掉 `--dry-run` 后卸载，只移除自有服务定义，保留数据。卸载后检查 `launchctl print "$JOB"` 找不到服务。
- 彻底弃用时先停止所有手动实例，确认目录并预览 `node scripts/uninstall-launchd.mjs --purge-data --data-dir "$D" --dry-run`，确认要不可逆删除配对、私钥和日志才去掉 `--dry-run`。清理仅接受含 bridge.sqlite 和已知 Bridge 文件的专用目录。绝不能把 Orchbee 自身目录或主目录作为数据目录。

## 3. 撤销与轮换

先用 `node "$B" devices list` 核对名称、ID、权限和时间。手机丢失、转交或令牌疑似泄露时执行 `node "$B" devices revoke <deviceId>`，再次列出核实 revokedAt。在线连接会断开，令牌默认 90 天到期。手机「仅清除本机凭据」不会撤销 Mac 授权。

证书为自签 ECDSA P-256，有效期 365 天。用 `openssl x509 -in "$D/cert.pem" -noout -dates` 检查有效期。Android 同时校验 SAN、有效期及 SPKI SHA-256。更换密钥、地址或即将到期时执行以下步骤。

1. 记录授权清单，撤销旧设备，停止手动实例或卸载 LaunchAgent。确认端口已释放。怀疑泄露时直接换用全新专用目录，隔离旧目录，避免沿用旧设备和未兑换码。
2. 常规轮换时把证书和私钥一起移至受保护目录。两者只缺其一会导致启动失败。

   ```sh
   backup="$(mktemp -d "$HOME/.orchbee-old-tls.XXXXXX")"
   mv "$D/cert.pem" "$D/key.pem" "$backup/"
   ```

3. 按新地址重启或重新安装，首次启动生成新密钥对。执行 `node "$B" cert fingerprint`，核对新指纹和健康状态。手机断开并清除旧凭据，逐台生成新码重新配对。确认旧设备无法再连接后按本机密钥销毁流程处理旧私钥。不要跳过 TLS 校验。

## 4. 后台与故障排查

### OPPO Find N6（ColorOS 16）推荐设置

开启「设置 → 后台持续监看」并允许通知。点下方「系统电池与应用设置」进入 Orchbee 应用详情，在应用耗电管理中允许后台运行，并按需开启自启动。不同系统版本的入口可能不同。锁屏后切换 Wi-Fi 与移动网络，确认私网仍可达，再用新的阻塞事件检查提醒。上述设置不能消除系统时限。

### 后台监看与通知

后台监看需要用户在前台开启，使用 dataSync 前台服务。退到后台后只保留事件连接和状态刷新。服务停止、权限不足或系统限制时回到前台监看，进程重启后需手动再开。Android 15 起对目标 SDK 35 的后台 dataSync 有累计时限，超时回调会停止服务，参见 [Android 前台服务超时说明](https://developer.android.com/develop/background-work/services/fgs/timeout)。不保证离线提醒。

首次同步不报警。后台新阻塞和错误立即提醒，同目标 60 秒内静默更新，状态解除后撤回。完成项按首项起算 30 秒合并。重连只汇总仍待处理项。摘要点击定位其中一个目标，请在看板核对全部。锁屏使用私密通知与通用公开文案，具体显示受系统设置影响。仅常驻通知有停止操作。

|现象|按顺序检查|
|---|---|
|手机连不上|确认两端 Tailscale 在线、私网策略允许 9443、服务绑定实际 VPN IP。检查 launchctl 和错误日志。登录时 VPN 未就绪可等下一次重启。|
|503 或看板过期|检查同一用户的 Orchbee 会话和 CLI 路径。用上面的 snapshot 命令复查，再刷新。断线恢复后重新确认只读状态。|
|证书拒绝|核对系统时钟、二维码 origin、SAN、指纹和数据目录。首次以回环地址生成的证书不能直接用于 VPN IP。|
|配对失败或 401|检查码是否已用或超过两分钟，查看设备是否过期或已撤销。单个来源每分钟最多尝试 5 次。|
|403、BUSY 或状态冲突|核对两层权限、程序白名单、控制持有者与最新状态。先释放旧端，谨慎接管。|
|无提醒|检查设置开关、系统通知权限、各通知渠道、勿扰模式、夜间静默及厂商后台策略。首次快照和前台看板不触发系统报警。|
|JVM 互通测试失败|确认 Node 24 在 Gradle 的 PATH 中，先运行 pnpm -r build。离线资源不匹配时运行 node scripts/sync-xterm-assets.mjs 并复验。|

## 5. 验证矩阵

2026-12-28 在 Mac mini 使用 README 所列版本验证。复现命令见 [开发步骤](../README.md#运维和开发)。

|范围|结果与边界|
|---|---|
|Node|类型、构建和 lint 通过。协议 84 项，Bridge 常规 55 项，开启真实 E2E 后共 56 项。隔离会话双观察、输入、BUSY 与控制移交通过，清理后该测试会话和关联进程均为 0。|
|快速压测|虚拟时钟、模拟 CLI 与慢发送端，四路各 200 fps 输入，验证 50 ms 合并、同流顺序、跨流回执优先、16 MiB 预算、5 秒断开及零残留模拟进程与租约。|
|跨端|临时真实 Node HTTPS/WSS 服务、真实 P-256 证书与 OkHttp JVM 客户端完成健康检查、配对、hello 和 ack。上游事件源使用固定样本。|
|契约和运维|7 份协议样本、4 份本地终端资源、离线 JS 测试、临时 plist 与 plutil 校验通过。未写入或加载真实 LaunchAgent。|
|Android|JVM 57 项通过，Lint 0 错误、15 警告，Debug APK 构建成功。警告涉及依赖版本、目标 SDK、WebView 功能检查、自定义信任管理及 Manifest。|

### 发布前仍需实测

- Android 14/15/16 真机验证扫码、锁屏隐私与点击定位、拒绝和撤销通知权限、常驻停止、超时及厂商杀后台。实体铰链、分屏、旋转、IME 中文组合、蓝牙键盘及双栏切换检查草稿、焦点与输入归属。
- 真机 Wi-Fi ↔ 4G/5G、VPN 断开再连，记录重连时间，确认只读恢复、无重复输入和误审批。
- Mac 登录自启、锁屏、睡眠唤醒、外接盘与 VPN 延迟就绪、CLI 重启、卸载和证书轮换演练。
- 双设备与桌面并发，四路持续 30 分钟，注入慢消费、错误帧和断线，记录队列峰值、内存、渲染延迟、耗电与租约回收。完成签名发布包、升级与回滚演练后再评估生产放行。
