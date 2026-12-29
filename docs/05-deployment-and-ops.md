# 主机部署与跨平台运维

## 1. 访问边界

用运行 Orchbee 的普通 macOS 或 Linux 登录用户部署。每个实例固定一个 session、一个专用数据目录和一个端口。手机使用主机的 Tailscale 域名或私网地址。限制私网策略和防火墙来源，不做公网端口映射。按 [快速上手](../README.md) 构建后再操作。

下文示例使用同一终端中的变量。自定义目录时所有 CLI 命令都要指向相同目录，安装脚本需显式传 `--data-dir`。

```sh
B="$PWD/packages/bridge/dist/bin/orchbee-bridge.js"
D="$HOME/.orchbee-mobile-bridge"
export ORCHBEE_BRIDGE_DATA_DIR="$D"
node "$B" doctor --session default
node "$B" up --session default --write
```

这两条命令分别对应 `orchbee-bridge doctor` 和 `orchbee-bridge up --write`。先看体检报告的 `[!]` 项，确认 Orchbee 路径、会话、Tailscale、OpenSSL 和目录权限。首次启动前目录可能尚未创建。找不到 CLI 时指定 `--orchbee-bin` 绝对路径。会话未运行时用 `orchbee session list` 确认名称，必要时用 `orchbee --session default server start` 启动。

### 选择连接方式

| up 模式 | 手机如何验证 | 运维要点 |
|---|---|---|
| `--mode auto`（默认） | 有 HTTPS 证书域和主机 DNS 名时选 CA，否则有私网 IPv4 时选 SPKI | 自动探测读取 `tailscale status --json`。Tailscale 离线时先恢复连接。 |
| `--mode tailscale-serve` | 系统 CA 校验 HTTPS 域名 | 启用 MagicDNS 和 HTTPS。Tailscale Serve 终止 TLS，转发到本机回环临时 HTTP 端口。仅在可信主机上运行。 |
| `--mode tailscale-ip` | 自签证书，校验地址与 SPKI | 用 `tailscale ip -4` 核对地址，用 `node "$B" cert fingerprint` 核对指纹。地址变化见第 3 节。 |

Serve 启用或核验失败时会停止。用 `tailscale serve status` 排查已有映射，换空闲的 `--port` 或显式指定 IP 模式。正常退出会尝试移除本次创建的映射，异常退出后先核对归属，避免重置其他服务。切换域名、端口或验证方式后重新配对。`--mode local` 仅供本机测试。

交互终端按 `p` 生成新的二维码和 `orchbee://pair?...`，按 `d` 查看设备，按 `q` 退出。链接和二维码均含一次性凭据，有效 120 秒。只读场景去掉 `--write`。不要把输出写入共享日志。

|权限|授权效果|
|---|---|
|read|读取看板、终端、历史及工作区文件、搜索结果和 Git 变更。终端可能显示敏感内容，仅授权受信设备。|
|write|回复、按键、审批和申请终端控制。输入可在主机登录用户权限下执行命令。|
|manage|创建、拆分、关闭资源和启动白名单 Agent。关闭前复核预览。|
|takeover|与 write 同时授予才可强制接管，可能中断其他控制端。|

服务端 `--max-scopes` 和配对 `--scopes` 默认均为 read，配对范围不可超过服务上限。需要回复时用 `--max-scopes read,write` 重启，再执行 `node "$B" pair --scopes read,write`。追加 manage 或 takeover 前逐项确认需要。旧设备不会自动获得新增权限，降权时撤销旧授权后重新配对。写请求结果未知时先查终端，避免重复执行。

### 工作区只读 API 与沙箱

手机和 Bridge 都升级至 v0.3.0 后，在右侧面板选择工作区。以下接口均使用 `GET /v1/workspaces/{workspaceId}/` 前缀，需要已配对设备的 `read` 权限。

| 路径 | 范围和限制 |
|---|---|
| `files`、`file` | 列目录、预览普通文件。文件预览默认且最多 256 KiB，可用 `maxBytes` 调低。二进制文件不返回文本。 |
| `search` | `q` 指定内容或文件名查询。默认返回最多 100 项，上限 200 项。优先使用 ripgrep（`rg`），未找到时改用纯 Node 遍历。跳过符号链接、`.git`、`node_modules`、二进制及超过 512 KiB 的文件。 |
| `git/status`、`git/diff` | 只读查看工作区内已暂存、未暂存与未跟踪变更。单文件 Diff 最多 256 KiB。不能通过这些接口暂存、提交或回退。 |

Bridge 从会话快照确定本地主机工作区根目录，优先使用终端目录，其次使用主目录。客户端只能提交相对路径。绝对路径、`..`、反斜杠和 `.git` 目录会被拒绝。逐段解析符号链接并检查真实路径是否留在根目录内，打开文件后复核文件身份。远程目录或缺失的工作区不可用。

**只读权限仍可读取源码和秘密。** 搜索会包含隐藏文件，不依赖 `.gitignore` 隔离内容。升级前用 `node "$B" devices list` 复核已有授权，把私钥、令牌和私密配置移出共享工作区。只读限制只适用于上述接口，具备写权限的终端仍可执行主机命令。

返回 `truncated=true` 表示内容或结果不完整，请缩小搜索范围或在主机查看原文。面板不可用时先确认 Bridge 版本、工作区是否在本机、服务用户的读取权限和 Git 是否可用。搜索较慢时检查服务进程的 PATH 中是否有 `rg`。

## 2. 登录时常驻

先退出前台实例。以下两种安装方式默认只读，按系统任选一种。需要写入时，在预览和安装命令中都追加 `--max-scopes read,write`。使用同一账户、数据目录和会话，保持 Node、项目与 CLI 路径稳定。

### macOS · launchd

先检查 CLI 和会话，确保项目和 Node 在重新登录后仍在原绝对路径。外接盘应在登录时挂载，避免使用需要交互授权的目录。安装脚本用 `serve` 直接提供 SPKI 模式，检测到的 Tailscale IPv4 会固定写入 plist。

```sh
HOST="$(tailscale ip -4)"
LABEL=com.orchbee.mobile-bridge
JOB="gui/$(id -u)/$LABEL"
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

### macOS 停止、升级、卸载

- 临时停止用 `launchctl bootout "$JOB"`。同次登录恢复用 `launchctl bootstrap "gui/$(id -u)" "$HOME/Library/LaunchAgents/$LABEL.plist"`。
- 升级前记录当前 commit，停服并备份专用目录至仅本人可读位置。按锁文件安装、构建、运行契约检查后恢复服务。健康检查失败时停服，切回旧版本重建，核实数据库兼容性再恢复，避免恢复已撤销的凭据。
- 更换路径、会话、权限或地址时先卸载再安装。脚本拒绝覆盖现有 plist。地址变化还需轮换证书。不同信任边界的会话使用新的数据目录。
- `node scripts/uninstall-launchd.mjs --dry-run` 预览，去掉 `--dry-run` 后卸载，只移除自有服务定义，保留数据。卸载后检查 `launchctl print "$JOB"` 找不到服务。
- 彻底弃用时先停止所有手动实例，确认目录并预览 `node scripts/uninstall-launchd.mjs --purge-data --data-dir "$D" --dry-run`，确认要不可逆删除配对、私钥和日志才去掉 `--dry-run`。清理仅接受含 bridge.sqlite 和已知 Bridge 文件的专用目录。绝不能把 Orchbee 自身目录或主目录作为数据目录。

### Linux · systemd --user

使用已开启 systemd 用户管理器的登录账户。先预览，核对 ExecStart 和数据路径后执行安装。默认使用 `up --mode auto`。需要固定连接方式时将两处 auto 同时改为 tailscale-ip 或 tailscale-serve。

```sh
UNIT=orchbee-mobile-bridge.service
node scripts/install-systemd.mjs --mode auto --session default --data-dir "$D" --dry-run
node scripts/install-systemd.mjs --mode auto --session default --data-dir "$D"
systemctl --user status "$UNIT"
journalctl --user -u "$UNIT" -n 30
```

安装脚本写入 `~/.config/systemd/user/`，重载并立即启用服务。服务使用精简 PATH，确认能找到 tailscale 和 openssl。退出登录后是否常驻取决于用户管理器策略。用 `systemctl --user stop "$UNIT"` 停止，`systemctl --user start "$UNIT"` 恢复。

升级前记录旧提交，停服并私密备份数据目录。切换版本后执行 `pnpm install --frozen-lockfile && pnpm -r build && node scripts/check-contracts.mjs`，Linux 契约检查需要 systemd-analyze。路径和参数不变时启动服务并复查状态。配置变化时先用旧版脚本卸载，再按新参数安装。失败时停服，切回旧版本重建，恢复数据前核对撤销记录。

```sh
node scripts/uninstall-systemd.mjs --dry-run
node scripts/uninstall-systemd.mjs
```

卸载会禁用服务并移除脚本生成的 unit，保留数据。校验失败时先检查 unit 是否被修改。

### 两个平台的常驻配对

服务就绪后，在同一用户的终端运行 `node "$B" pair --scopes read`，按需改为 `read,write`。手机扫码并核对看板。旧客户端需要 v1 JSON 时，仅在 SPKI 模式下追加 `--legacy-json`。升级后保留应用数据，原主机档案可继续使用。更换服务地址时先核对新地址再添加。

## 3. 撤销与轮换

先用 `node "$B" devices list` 核对名称、ID、权限和时间。手机丢失、转交或令牌疑似泄露时执行 `node "$B" devices revoke <deviceId>`，再次列出核实 revokedAt。在线连接会断开，令牌默认 90 天到期。手机「仅移除本机记录」不会撤销主机授权。

Serve 模式由 Tailscale 管理域名证书，以下轮换仅适用于 SPKI 模式。证书为自签 ECDSA P-256，有效期 365 天。用 `openssl x509 -in "$D/cert.pem" -noout -dates` 检查有效期。Android 同时校验 SAN、有效期及 SPKI SHA-256。更换密钥、地址或即将到期时执行以下步骤。

1. 记录授权清单，撤销旧设备，停止手动实例或对应的用户服务。确认端口已释放。怀疑泄露时直接换用全新专用目录，隔离旧目录，避免沿用旧设备和未兑换码。
2. 常规轮换时把证书和私钥一起移至受保护目录。两者只缺其一会导致启动失败。

   ```sh
   backup="$(mktemp -d "$HOME/.orchbee-old-tls.XXXXXX")"
   mv "$D/cert.pem" "$D/key.pem" "$backup/"
   ```

3. 按新地址重启或重新安装，首次启动生成新密钥对。执行 `node "$B" cert fingerprint`，核对新指纹和健康状态。手机断开并清除旧凭据，逐台生成新码重新配对。确认旧设备无法再连接后按本机密钥销毁流程处理旧私钥。不要跳过 TLS 校验。

## 4. 后台与故障排查

### Android VPN 与多厂商后台设置

连接 Tailscale 地址时，应用会检查 VPN 状态。未检测到 VPN 时点「打开 Tailscale」，安装或登录后连接主机所在私网。有 VPN 也可能连的是其他网络，仍需确认主机在线、私网访问策略和 DNS。切换 Wi-Fi 与移动网络后重新验证。

在应用设置开启「后台持续监看」，允许通知，点「系统电池与应用设置」。按设备和系统版本选择可用选项。

| 设备示例 | 后台受限时可尝试 |
|---|---|
| OPPO（含 Find N6）、OnePlus、realme | 允许后台运行，按需开启自启动。 |
| 小米、Redmi、POCO | 允许后台自启动，按需放宽应用省电限制。 |
| vivo、iQOO | 允许自启动和后台高耗电。 |
| 华为、荣耀 | 启动管理改为手动，允许自启动和后台活动。 |
| Samsung | 在后台使用限制中加入从不休眠列表。 |

放宽限制可能增加耗电。锁屏后用新阻塞事件验证提醒，不能保证后台服务永久运行。

### 后台监看与通知

后台监看需要用户在前台开启，使用 dataSync 前台服务。退到后台后只保留事件连接和状态刷新。服务停止、权限不足或系统限制时回到前台监看，进程重启后需手动再开。Android 15 起对目标 SDK 35 的后台 dataSync 有累计时限，超时回调会停止服务，参见 [Android 前台服务超时说明](https://developer.android.com/develop/background-work/services/fgs/timeout)。不保证离线提醒。

首次同步不报警。后台新阻塞和错误立即提醒，同目标 60 秒内静默更新，状态解除后撤回。完成项按首项起算 30 秒合并。重连只汇总仍待处理项。摘要点击定位其中一个目标，请在看板核对全部。锁屏使用私密通知与通用公开文案，具体显示受系统设置影响。仅常驻通知有停止操作。

|现象|按顺序检查|
|---|---|
|手机连不上|确认两端 Tailscale 在线、私网策略允许 9443、Serve 映射或 SPKI 监听地址正确。检查对应服务状态与日志。登录时 VPN 未就绪可等下一次重启。|
|503 或看板过期|检查同一用户的 Orchbee 会话和 CLI 路径。用上面的 snapshot 命令复查，再刷新。断线恢复后重新确认只读状态。|
|证书拒绝|核对系统时钟和地址。CA 模式检查域名与信任链，SPKI 模式检查 SAN、指纹和数据目录。首次以回环地址生成的证书不能直接用于 VPN IP。|
|配对失败或 401|检查码是否已用或超过两分钟，查看设备是否过期或已撤销。单个来源每分钟最多尝试 5 次。|
|403、BUSY 或状态冲突|核对两层权限、程序白名单、控制持有者与最新状态。先释放旧端，谨慎接管。|
|无提醒|检查设置开关、系统通知权限、各通知渠道、勿扰模式、夜间静默及厂商后台策略。首次快照和前台看板不触发系统报警。|
|JVM 互通测试失败|确认 Node 24 在 Gradle 的 PATH 中，先运行 pnpm -r build。离线资源不匹配时运行 node scripts/sync-xterm-assets.mjs 并复验。|

## 5. 验证矩阵

v0.3.0 于 2026-12-29 在 macOS 上验收，使用 Node 24.6.0、pnpm 11.13.1、Orchbee 0.1.0-beta.37、JDK 17 和 Android SDK 35。复现命令见[运维和开发](../README.md#运维和开发)。

|范围|本次结果与边界|
|---|---|
|Node|冻结锁文件安装、类型检查、构建和 Lint 通过。Protocol 129 项通过，Bridge 常规 80 项通过。|
|真实 E2E|开启 ORCHBEE_E2E 后 Bridge 81 项全部通过，包含隔离会话双端观察、输入和控制移交。测试结束后专用会话和关联进程均为 0。|
|启动与配对|自动化测试覆盖模式选择、模拟 Serve 映射与清理、CA 和 SPKI 链接、旧版 JSON。|
|工作区|覆盖五个只读接口的鉴权、路径与符号链接检查、UTF-8 截断、rg 与 Node 搜索、Git 状态和 Diff。|
|契约与服务|8 份 v1 样本、v2 配对样本、4 份离线资源和终端 JS 测试通过。临时 plist 经 plutil 校验，systemd unit 仅在 macOS 生成并检查内容。|
|Android|强制重跑 JVM 测试 90 项通过，含 Node 互通、主机档案、网络诊断、三栏布局和代码预览。Lint 0 错误、15 条警告。Debug APK 构建成功，versionCode 3。|

### 尚未实测

- Android 14/15/16 真机验证 v0.1 和 v0.2 覆盖升级、主机切换、真实 Serve 与 SPKI 配对、深链、扫码、锁屏隐私与点击定位、拒绝和撤销通知权限、常驻停止、超时及厂商杀后台。实体铰链、侧栏拖动、标签切换、分屏、旋转、IME 中文组合、蓝牙键盘及双栏切换检查草稿、焦点与输入归属。
- 真机 Wi-Fi ↔ 4G/5G、VPN 断开再连，记录重连时间，确认只读恢复、无重复输入和误审批。
- macOS launchd 和 Linux systemd 用户服务的登录自启、锁屏、睡眠唤醒、外接盘与 VPN 延迟就绪、CLI 重启、卸载和证书轮换演练。
- 双设备与桌面并发，四路持续 30 分钟，注入慢消费、错误帧和断线，记录队列峰值、内存、渲染延迟、耗电与租约回收。完成签名发布包、升级与回滚演练后再评估生产放行。
