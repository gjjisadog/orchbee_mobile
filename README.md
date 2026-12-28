# Orchbee Mobile

在 Android 手机、折叠屏或平板上查看和操作 macOS / Linux 主机上的 Orchbee 会话。每台主机的 Bridge 连接一个会话，手机可保存多个主机档案。终端使用本地 xterm.js，凭据留在 Android 原生层。

## 快速上手

### 首次准备

主机安装 Node 24、pnpm 11.13.1、Orchbee CLI、Tailscale 和 OpenSSL。Android 8.0 及以上设备需有可用的系统 WebView。两端登录同一 Tailscale 私网，允许手机访问主机 TCP 9443。在仓库根目录构建一次，确认目标会话正在运行。

```sh
pnpm install --frozen-lockfile
pnpm -r build
orchbee session list
```

### 1 分钟连接

**1. 主机启动并出码。** 默认连接 `default`，其他会话在命令末尾加 `--session 会话名`。

```sh
node packages/bridge/dist/bin/orchbee-bridge.js up --write
```

Bridge 自动查找 Orchbee 和 Tailscale。优先使用 `tailscale serve` 提供 HTTPS 域名，由系统 CA 验证，无需自己管理证书。未启用 HTTPS 时，自动使用 Tailscale IPv4（可用 `tailscale ip -4` 查看）和自签证书，手机锁定 SPKI 公钥指纹。

`--write` 允许配对设备申请控制、输入命令和审批。只查看时去掉它。保持终端开启，按 `p` 刷新紧凑二维码和链接，`d` 查看设备，`q` 退出。

**2. 手机安装并配对。** 从 [GitHub Releases](https://github.com/gjjisadog/orchbee_mobile/releases) 下载 [orchbee-mobile-v0.2.0-debug.apk](https://github.com/gjjisadog/orchbee_mobile/releases/download/v0.2.0/orchbee-mobile-v0.2.0-debug.apk)。这是内置原版 Orchbee 桌面图标的 Debug 签名体验版。核对同页 `SHA256SUMS.txt`，打开 APK，按提示允许当前应用安装未知来源的应用，装好后可关闭该权限。

打开 Orchbee，扫码或在手机上点击、粘贴主机显示的 `orchbee://pair?...` 深链。核对主机地址、验证方式和适用的指纹，填写设备名称，点「验证并配对」。一次性码有效 120 秒，勿转发或截图。进入看板确认 Agent 状态，打开工作区查看终端。

**3. 切换主机。** 点顶栏主机名 →「添加新主机」，分别配对家里电脑、公司电脑或云服务器。以后点顶栏即可切换。v0.1 用户保留应用数据覆盖升级，原配对会迁移为主机档案。

## 日常操作

| 场景 | 操作 |
|---|---|
| 手机或折叠屏外屏 | 先看阻塞和错误，进入单栏终端。审批前核对当前主机、目标和最新问题。 |
| 展开内屏或平板 | 选一个终端，再对第二个目标点「分屏打开」。顶栏可切换单栏、左右或上下分屏，长行适合上下对照。 |
| 水平悬停 | 支持姿态报告的设备上，上区看输出，下区编辑草稿。授权并取得控制后才能直输。 |
| 后台提醒 | 在设置开启「后台持续监看」并允许通知。退到后台会释放控制，可在常驻通知停止监看。 |

支持深色、浅色和 Onyx 主题。后台运行受系统时限和省电策略影响，见[多厂商设置与排障](docs/05-deployment-and-ops.md#4-后台与故障排查)。

## 运维和开发

连接失败先运行 `orchbee-bridge doctor`。从源码构建时使用以下等价命令。

```sh
node packages/bridge/dist/bin/orchbee-bridge.js doctor
```

常驻部署前先退出手动实例。macOS 使用 `node scripts/install-launchd.mjs --auto-tailscale`，Linux 使用 `node scripts/install-systemd.mjs`。两者默认只读，安装预览、配对、升级与卸载见[主机部署与跨平台运维](docs/05-deployment-and-ops.md)。

从源码构建 Android 需 JDK 17、Android SDK 35 和 platform-tools。将 `ANDROID_HOME` 指向 SDK，手机打开 USB 调试并授权。先完成上面的 Node 构建，JVM 互通测试会从 PATH 调用 Node。

```sh
pnpm -r typecheck && pnpm -r build && pnpm -r test && pnpm -r lint
node scripts/check-contracts.mjs
apps/android/gradlew -p apps/android :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
"$ANDROID_HOME/platform-tools/adb" install -r apps/android/app/build/outputs/apk/debug/app-debug.apk
```

可选真实 E2E 需 macOS、Orchbee CLI 和 expect。运行 `ORCHBEE_E2E=1 pnpm --filter @orchbee-mobile/bridge test` 会临时创建并销毁专用会话。
