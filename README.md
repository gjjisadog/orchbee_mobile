# Orchbee Mobile

在折叠屏上查看 Mac mini 的 Orchbee 会话。外屏找出等待处理的 Agent，展开后对照两路终端，水平悬停时在下半屏输入。一个 Bridge 连接一个登录用户的一个 session，多台设备可同时只读观察。

```mermaid
flowchart LR
  M[Mac mini · Orchbee CLI] <--> B[Node Bridge · 固定 session]
  B <-->|Tailscale · HTTPS/WSS| A[Android · OkHttp 固定 SPKI]
  A --> O[外屏 · 状态看板]
  A --> I[内屏 · 导航树与双栏终端]
  A --> F[悬停 · 上屏观察与下屏输入]
```

默认只读。手机端本地加载 xterm.js，凭据留在原生层。可选后台监看受 Android 权限、系统时限和网络约束。当前提供 Debug APK 构建，真机与发布前检查见[运维手册](docs/05-deployment-and-ops.md)。

## 准备

- Mac mini 登录用户能运行 Orchbee，已有要监看的会话。以下使用 `default`，请按 `orchbee session list` 的实际结果替换。
- Mac 和手机已登录同一 Tailscale 私网，访问策略允许该手机访问 Mac TCP 9443。Mac 的 PATH 中有 `tailscale`、`orchbee`、`openssl`。
- 验证环境为 Orchbee 0.1.0-beta.37、Node 24.6.0、pnpm 11.13.1、JDK 17、Android SDK 35、platform-tools。手机需 Android 8.0 以上及新版系统 WebView，推荐用支持折叠姿态报告的设备。

## 快速上手

命令均从仓库根目录运行。先构建，再在第一个终端保持 Bridge 运行。首次启动按监听 IP 生成证书，手机配对时应使用同一个 IP。

```sh
pnpm install --frozen-lockfile
pnpm -r build
node scripts/check-contracts.mjs
orchbee session list
HOST="$(tailscale ip -4)"
node packages/bridge/dist/bin/orchbee-bridge.js serve --host "$HOST" --port 9443 --session default
```

手机端可直接从 [GitHub Releases](https://github.com/gjjisadog/orchbee_mobile/releases) 下载 Debug 签名体验版 `orchbee-mobile-v0.1.0-debug.apk`。核对同页 `SHA256SUMS.txt` 后，打开 APK，按提示允许当前应用安装未知来源的应用，安装完成后可关闭该权限。

也可在第二个终端从源码构建并安装。把 SDK 路径换成本机路径，手机打开 USB 调试并确认该 Mac 的授权。

```sh
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
apps/android/gradlew -p apps/android :app:assembleDebug
"$ANDROID_HOME/platform-tools/adb" install -r apps/android/app/build/outputs/apk/debug/app-debug.apk
```

打开 App 后在 Mac 生成一次性二维码。核对地址与公钥指纹，点击「离线扫码」，输入设备名称并点「验证并配对」。也可在受信任环境粘贴完整 JSON。码有效 120 秒，过期请重新生成，切勿转发或截屏存档。

```sh
B=packages/bridge/dist/bin/orchbee-bridge.js
node "$B" cert fingerprint
node "$B" pair --scopes read
node "$B" devices list
```

看到连接状态为 CONNECTED，打开「工作区」选一个终端确认首帧。没有 Agent 时也能从工作区进入终端。

## 日常操作

|场景|操作|
|---|---|
|外屏|先看 blocked 和 error 卡片，点开查看详情，再进入只读终端。审批前核实最新问题和目标。|
|展开|在导航树点终端，再对另一个目标点「分屏打开」。空间不足时收起树或回到单栏。切换活动栏会释放原控制权。|
|水平悬停|在终端页半折，上区看输出，下区使用草稿和快捷键。获得写权限并申请控制后才可直输。|
|离开 App|默认断开。顶栏「设置 → 后台持续监看」允许通知后可保留事件连接，退到后台释放控制和画面订阅。常驻通知可停止监看。|
|减少提醒|设置中可只提醒阻塞和错误，或启用本地时间 22:00–08:00 静默。点击提醒只打开只读目标，锁屏无审批入口。|

## OPPO Find N6（ColorOS 16）推荐设置

展开后在导航树对第二个终端点「分屏打开」，再用顶栏切换左右、上下或单栏。长行输出建议用上下分屏。窄窗和展开窗口分别记忆字号，默认 12 sp 和 14 sp。

需要后台提醒时，开启「设置 → 后台持续监看」并允许通知。进入「系统电池与应用设置」，按需允许后台运行与自启动。系统仍可能限制后台服务。

## 运维和开发

设备丢失时立即在 Mac 列出设备并撤销对应 ID。手动运行的 Bridge 用 Ctrl+C 停止。切换常驻模式前先停止手动实例，避免端口冲突。

```sh
node packages/bridge/dist/bin/orchbee-bridge.js devices list
node packages/bridge/dist/bin/orchbee-bridge.js devices revoke <deviceId>
```

下面各行按需单独执行。正式安装会写入当前用户 LaunchAgents 并启动服务，卸载默认保留配对和证书。

```sh
node scripts/install-launchd.mjs --auto-tailscale --session default --dry-run
node scripts/install-launchd.mjs --auto-tailscale --session default
node scripts/uninstall-launchd.mjs --dry-run
node scripts/uninstall-launchd.mjs
```

先构建 Node 包，Android JVM 互通测试会从 PATH 调用 Node 启动临时 Bridge。真实 E2E 需要 macOS 的 Orchbee CLI 和 expect，会临时创建并销毁专用会话。

```sh
pnpm -r typecheck && pnpm -r build && pnpm -r test && pnpm -r lint
ORCHBEE_E2E=1 pnpm --filter @orchbee-mobile/bridge test
node scripts/check-contracts.mjs
apps/android/gradlew -p apps/android :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

[架构](docs/01-architecture.md) · [协议](docs/02-protocol-spec.md) · [折叠屏交互](docs/03-foldable-ux-spec.md) · [部署、证书轮换与故障排查](docs/05-deployment-and-ops.md)
