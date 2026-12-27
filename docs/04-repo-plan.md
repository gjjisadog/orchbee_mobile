# 04 · 仓库与交付计划

2026-12-28，macOS arm64，本机只读摸底。当前阶段只交付 docs 内四份 Markdown。下列目录、依赖选择和测试均为后续计划。

## Monorepo 与边界

```text
docs/                       架构、协议、交互、计划
packages/
  protocol/                 v1 JSON Schema、TS 类型、脱敏契约样本
  bridge/
    src/cli/                固定命令、子进程、NDJSON、上游适配
    src/session/            快照投影、订阅、控制权、流量限制
    src/http/               TLS、设备、REST、WSS
    test/                   模拟 CLI、集成与故障注入
apps/android/
  app/                      Compose、WindowManager、原生网络与状态
    src/main/assets/        本地终端页面及固定版本 xterm.js
  gradle/wrapper/           Android 独立构建入口
scripts/                    契约检查、隔离联调、部署检查
```

pnpm workspace 只管 JS/TS 包与前端资源构建，Android 用仓库内 Gradle Wrapper。以 protocol 中的线协议和相同 JSON 样本约束 TS 与 Kotlin，CLI 特有字段只在 bridge 内解析。禁止 Android 直接拼命令或 WebView 自行联网。重大不兼容提升主版本，未知上游版本拒绝写入。每次升级 CLI 比对目录、关键定义和契约样本。

## 本机工具链

|工具|实测|后续动作|
|---|---|---|
|Orchbee|~/.local/bin/orchbee，0.1.0-beta.37，140 项 schema|Phase 1 记录实际绝对路径，验证 LaunchAgent 用户会话可访问性|
|Node.js / pnpm / npm|v24.6.0 / 11.13.1 / 11.5.1，均可执行|Phase 1 固定复验过的版本及锁文件，仅用 pnpm 管理工作区|
|Java|默认 Homebrew OpenJDK 17.0.19，javac 同版，另有 Corretto 11.0.24|Phase 2 按所选 AGP、Gradle、Kotlin 兼容性确认 JDK|
|Android SDK|/opt/homebrew/share/android-commandlinetools，sdkmanager 可用路径，cmdline-tools 20.0，platforms 33、35、36、37.1，build-tools 30.0.3、33.0.2、34.0.0、35.0.0、36.0.0、37.0.0|当前 shell 未设置 ANDROID_HOME、ANDROID_SDK_ROOT。Phase 2 在本机构建环境指向实际 SDK，避免提交机器路径|
|adb|PATH 未命中。SDK 下 platform-tools/adb 可执行，1.0.41，37.0.0-14910828|按绝对路径或配置开发 PATH。未启动设备服务或枚举设备|
|Gradle|PATH 未命中。用户 Wrapper 缓存存在 gradle-9.8.1-bin 及可执行文件|未运行缓存构建。项目尚无 Wrapper，Phase 2 生成并锁定兼容版本，校验分发包|
|Tailscale|应用与 CLI 已安装，1.104.7，BackendState=Running|Phase 1 验证手机实际路由、访问策略与 TLS 主机名。未读取或记录节点清单到文档|
|模拟器和真机|SDK 目录有 emulator 和 system-images|未确认可用折叠屏 AVD、Android Studio 或真机授权。Phase 2 需可调姿态设备，Phase 3 需真机|

环境表来源为命令路径、版本输出、java_home、SDK source.properties、Wrapper 缓存与 Tailscale 状态字段。未安装依赖、改系统配置、创建面板、启动 Agent 或执行接管测试。网络互通、证书和后台运行能力均待验。

## Phase 1 · Mac Bridge 和契约

1. **契约先行**。把 [协议](02-protocol-spec.md) 的 REST、WS 与错误枚举制成可校验样本。固定上游版本，补齐真实隔离样本的字段类型，验证 cursor 超出 JS 安全整数、文件面板、递归 split、子终端、Agent 分页与空结果。
2. **只读适配**。按 [架构](01-architecture.md) 实现子进程边界，先完成 snapshot/list/get/read，再接事件与 observe。模拟拆包、粘包、超长行、错误信封、退出 7、EOF、epoch 切换、缓冲溢出。测试 snapshot 读取期间插入事件。
3. **安全传输**。实现绑定地址、TLS、一次性配对、设备撤销、权限与审计，再开放私网。测试并发兑换、过期码、错误证书、撤销活动连接和越权路径。先启只读路由。
4. **写入与控制**。在自行创建、可销毁的专用测试 session 验证四类输入、control 回执顺序、释放与争用。再验证 Agent 和资源写入、关闭预览、冲突及未知结果。无隔离条件时仅跑模拟用例，真测列为未通过。
5. **交付门槛**。干净安装后类型检查、契约和集成测试全绿。两个观察者同时订阅不改变源几何或桌面选择。一个控制者写入时另一个收到 BUSY。断开后无残留控制进程。重放相同写请求只产生一次动作，注入部分接收不补发。丢历史最终投影与重新查询一致。未配对、已撤销和超权限请求零上游写入。保留脱敏测试报告。

## Phase 2 · Android 可用闭环

1. 建立 Wrapper、Kotlin/Compose 和 WindowManager 工程，打包本地 xterm.js。用 Phase 1 样本先接模拟服务器，再接真实 Bridge。验证扫码、凭据存储、证书拒绝与撤销回到配对页。
2. 完成原生状态仓库、快照与游标恢复，外屏列表、问题卡、回复和显式审批。状态冲突、无匹配规则、未决请求均需有可解释 UI。
3. 按 [交互规范](03-foldable-ux-spec.md) 实现单栏观察、双栏切换、Flex、控制租约和快捷栏。覆盖软键盘组合输入、外接键盘、复制粘贴、滚动、缩放、系统主题与 WebView 重建。
4. **交付门槛**。Wrapper 可执行 assembleDebug、单元测试及 lint。模拟器或真机完成外屏 → 内屏 → 悬停 → 外屏，目标和草稿保持，源尺寸默认不变。双栏快速切换与输入无串台，中文输入只提交一次。断网恢复从只读开始。非信任页面消息、伪造视图代次、过期审批均无法触发写入。

## Phase 3 · 真机、运维与发布

1. 在 Mac 登录用户下试部署 LaunchAgent 和可选防休眠，验证冷启动、登录、锁屏、睡眠唤醒、私网延迟就绪及 CLI 重启。提供停止、卸载、撤销和证书轮换操作说明。卸载仅清理 Bridge 自有文件。
2. 真机测 Wi-Fi 与移动网络切换、VPN 离线、后台限制、通知权限拒绝和静默合并。确认服务类型适用性，后台不符合条件时交付明确的前台监看行为。
3. 双设备和桌面并发，隔离环境压测 4 路高频全帧 30 分钟，注入慢消费、错误帧、延迟回执和断线。记录队列峰值、内存、渲染延迟、耗电、重连时间及孤儿进程数。
4. **交付门槛**。无越权、误审批、重复输入或残留租约，排队不超过协议预算。网络稳定恢复后按退避上限加一次成功同步耗时核验恢复。相同阻塞不重复报警，日志与崩溃报告不含正文或凭据。归档签名构建、版本清单、设备测试矩阵、已知限制与上一个可用版本的回滚验证。

## Phase 0 复核入口

- 查看 `orchbee api schema --format json` 的 result.schemas，对照协议附录。只读复测用 `orchbee api snapshot --format json`、`orchbee agent list --format json`，只提取字段名。
- 事件用 `orchbee events subscribe --format json --timeout 3000`，取 opened 游标重新订阅。终端仅对明确属于测试者的 ID 执行 observe，短超时退出 7 为预期。避免保存原始屏幕、路径及事件内容。
- 写操作的结构以单项 schema 和命令帮助为证。Phase 0 不替代 Phase 1 隔离写入测试或 Phase 2/3 构建与设备验收。
