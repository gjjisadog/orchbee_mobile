# 02 · Bridge ↔ Android v1

2026-12-28，草案。第 1 节和附录为 Orchbee 0.1.0-beta.37 本机证据。第 2–4 节为双方拟实现的规范，所有限额均为初始设计值。原生 App 永远不提交 CLI 字符串。

## 1 · 上游契约与实测

### 事件

执行 `orchbee events subscribe --format json --timeout 3000`，本次 35 行，首 opened、33 条 event、末 closed。stderr 提示超时，退出 7。以下为其中三行，ID 和标签已替换，E 等短别名仅供阅读，不可直接作为有效 ID。

```jsonl
{"kind":"opened","result":{"outcome":{"cursor":{"epoch":"E","sequence":"3344"},"existing":false,"kind":"opened","subscriptionId":"U"},"protocolVersion":1,"requestId":"R","sessionId":"S"},"schema":"orchbee.events.stream","source":{"kind":"server","revision":"36","sessionId":"S"},"version":1}
{"kind":"event","result":{"outcome":{"cursor":{"epoch":"E","sequence":"3345"},"event":{"data":{"contentGeneration":"14","contentRevision":"5168","kind":"output","matchedLine":null,"panel":{"binding":{"terminalId":"T","workerId":"W"},"label":"L","panelId":"P","presentationId":"A","tabId":"B","terminalContextId":"C"}},"event":"panel.output_changed","position":{"cursor":{"epoch":"E","sequence":"3345"},"kind":"journal"},"workbenchRevision":"36","workspaceId":"X"},"kind":"matched","subscriptionId":"U"},"protocolVersion":1,"requestId":"R","sessionId":"S"},"schema":"orchbee.events.stream","source":{"kind":"server","revision":"36","sessionId":"S"},"version":1}
{"kind":"closed","result":{"cleanup":"closed","reason":"timeout"},"schema":"orchbee.events.stream","source":{"kind":"server","revision":"36","sessionId":"S"},"version":1}
```

第二次取 opened 的 result.outcome.cursor，整对象 JSON 序列化为 `--after-cursor` 的单个 argv。实测 3508 → opened 3508 → event 3509，existing=false 也能续传。epoch 原样保存，sequence 是十进制 uint64 字符串，禁止转 JS Number 或按字典序比较。workbenchRevision 可在多条事件间保持不变。不得用 revision、终端序号代替事件 cursor。

schema 的外层 kind 只有 opened/event/gap/closed。内层 outcome 还定义 events 数组、more、gap 等分支。逐条解析，批量以完整处理后的批尾游标提交。遇 gap、非空 gap、closed.reason=history-lost 或 cursor-epoch/cursor-ahead 等拒绝时重建基线。未人工制造历史丢失。不能仅凭数字跳号认定丢失。

### 终端

对本执行代理自己的 terminalId 运行 `orchbee terminal session observe <id> --timeout 900 --format json`，28 行，退出 7。以下保留实际几何、序号和字段，bytes 用合成的 ANSI 清屏样本替换，未保留屏幕内容。

```jsonl
{"kind":"opened","result":{"height":40,"mode":"observe","width":120},"schema":"orchbee.terminal.stream","source":{"attachmentId":"A","hostEpoch":"H","revision":"36","sessionId":"S","terminalId":"T","viewerId":"V","workerId":"W"},"version":1}
{"kind":"frame","result":{"bytes":"G1sySg==","encoding":"ansi","full":true,"generation":"2","height":40,"revision":"1037","sequence":"1","sourceHeight":24,"sourceWidth":80,"width":120},"schema":"orchbee.terminal.stream","version":1}
{"kind":"closed","result":{"cleanup":"detached","reason":"timeout"},"schema":"orchbee.terminal.stream","version":1}
```

只有 opened 带 source。frame 是 base64 编码的完整 ANSI 投影，非 PTY 增量。默认 120×40，源为 80×24。上游每边 1..4096，积 ≤262144。schema 另有 history（startRow、totalRows，缺源尺寸）、reset（reason）、control（ordinal 字符串、operation、outcome）。reset 后停止显示旧流为实时，等待新全帧。history 独立于实时画布。

control 仅核对 help 和 schema，未获取控制权。stdin 每行一个对象，四种合法形状示意如下。

```jsonl
{"type":"terminal.input","text":"example"}
{"type":"terminal.resize","cols":100,"rows":30}
{"type":"terminal.scroll","direction":"up","lines":3,"source":"wheel"}
{"type":"terminal.release"}
```

input 的 text 与 base64 bytes 二选一。无 terminal.key。scroll 的 lines 为 1..65535，可选 source=wheel/page_key、column、row、modifiers。CLI 每行上限 2 MiB，解码输入 ≤256 KiB，按 4 KiB 分块接收。control.operation 为 acquire/parse/input/resize/scroll，outcome.kind 包含 input-accepted、scroll-accepted、resized、rejected、unavailable、failed、outcome-unknown。failed 可有 acceptedBytes 和 deliveryMayBeUnknown。EOF/release 脱离，不终止 shell。输出阻塞上限 5 秒，清理可耗时 2 秒。

### 工作区和 Agent

`orchbee api snapshot --format json` 实测外层 schema/version/source/result，source 含 kind、sessionId、revision。下列为 result.snapshot 字段树，方括号表示数组。未记录值。

```text
kind=workbench.snapshot, protocolVersion, revision, sessionId
navigation
  directories[] directoryId, path, workerId
  projects[], workspaceOrder[]
  workspaces[] workspaceId, projectId, primaryDirectoryId, terminalContextId,
               automaticLabel, label, terminalDirectory
terminalContexts[] terminalContextId, groups[]
  tabs[] tabId, groupId, pinned, automaticLabel, label, root
    root(kind=panel) panelId, primaryPresentation, childPresentations[]
      presentationId, label, customLabel, launchProgram, conversationTitle?,
      binding {terminalId, workerId}
```

按 workspaceOrder 排序，通过 terminalContextId 连接 tabs。schema 另允许 split.children[].node 递归和仅含 content 的文件面板。不能假设一 panel 一终端。快照不提供事件 cursor 或完整 Agent 状态。需另读 agent list 并按 placement 关联，不能依赖面板标题。

|命令，均用 --format json|上游 schema 后缀 v1|result 核心字段与证据|
|---|---|---|
|agent list|agent.list|实测 kind/clientId/items/revision/nextCursor。item 有 handle/name/provider/status/caller/canonical/client/cwd/machine/machineLabel/machineState/ordinal/placement/source/terminal/workspaceLabel。placement 含 workspaceId、terminalContextId、tabId、panelId、presentationId、terminalId|
|agent get 目标|agent.get|实测 kind/agent/detection/explanation/inspection。agent 含 placement/status/provider/terminal 等。禁止透传 detection 的规则证据和 inspection 的进程或路径|
|agent read 目标 --lines 1|terminal.output|实测 content.text、firstRow/lastRow/physicalRows/startsMidLine/endsMidLine 均在 content 内，另有 cursor/encoding/observed/selection/terminal。读取游标仅用于输出|
|agent start|agent.start|schema，kind=started，confirmation=session/observed/sent/launched，providerId、elapsedMs、submission、interactiveReady、place、panelId。launched 可无提交，child 带 terminalId。后续失败可能保留已创建的终端|
|agent send|agent.send|schema，kind=sent、agent、sender、state、submission。submission 是嵌套回执。遇未回答的问题可能等待至 30 秒，不能用它代替按键审批|
|agent send-keys|terminal.send|help + schema，action、requestId、sessionId、workerId、terminalId、inputStatus、cleanupStatus、payloadKind、records、recordsAccepted、firstStoppedRecord、acceptedEncodedBytes。1..64 键。inputStatus 可为 accepted/not-submitted/rejected/partial-accepted/unknown|

后三项未为测试而执行。失败需联合 HTTP 映射前的退出码、JSON failure 信封、流末记录判断。拒绝或部分送达均不可报作执行成功。

## 2 · HTTPS REST

基址 /v1，JSON UTF-8，禁止未知请求字段，ID 为不透明字符串，Orchbee 资源使用完整 ID。路径参数须校验类型及所属 session。成功 200 返回 {requestId,data}，失败返回 {requestId,error:{code,message,retryable,delivery}}，delivery=none/partial/unknown/accepted。400 参数，401 无效设备，403 权限，404 目标消失，409 过期、占用或重复冲突，413 超限，429 限速，502 上游协议，503 离线，504 超时。仅安全读取自动重试。

配对二维码含 origin、TLS 公钥指纹、一次性随机码（至少 128 位，120 秒失效）。原生端要求 HTTPS、主机名与受信证书匹配并核对指纹，禁止跨站重定向。Mac 配置决定授权上限。配对按来源每分钟最多 5 次，原子消费，成功只返回一次随机 256 位 Device Token，有效期拟 90 天。除配对和最简健康检查，均需 Authorization Bearer，禁止 URL 携带。撤销后立即拒绝旧 Token。

|方法与路径|请求 → data|权限与适配|
|---|---|---|
|GET /health|无 → {v:1,ready:boolean}|匿名，仅就绪位，未就绪 503|
|POST /pair|{code,deviceName} → {deviceId,token,expiresAt,scopes}|本机授权，时间为 UTC RFC3339|
|DELETE /devices/{id}|无 → {revoked:true}|仅自身。Mac 可本地撤销任一设备|
|GET /snapshot|无 → Snapshot|read，含分页读完的 Agent 列表|
|GET /agents|无 → {agents:Agent[]}|read，list|
|GET /agents/{id}|无 → Agent|get，read 权限，id 为 terminalId|
|GET /agents/{id}/read?lines=40|1..500 → {text,truncated}|read，recent，默认纯文本，最多 64 KiB，按 UTF-8 边界截断|
|POST /agents/start|{program,panelId,task?} → {panelId,terminalId?,confirmation,interactiveReady}|manage，固定白名单程序，--new-tab --panel 指定父面板 --no-focus|
|POST /agents/{id}/send|{text} → {state,inputStatus}|write，--terminal 和 --stdin，取嵌套提交结果|
|POST /agents/{id}/send-keys|{keys,expectedStatus,expectedSequence} → {inputStatus,recordsAccepted,cleanupStatus}|write，--terminal，白名单按键，复读状态和 terminal.sequence，不一致拒绝|
|POST /workspaces|{label} → {workspaceId}|manage，workspace create|
|POST /tabs|{workspaceId,label} → {tabId}|manage，tab create --workspace|
|POST /panels|{panelId,direction} → {panelId}|manage，panel split，方向 left/right/up/down，返回新 ID|
|POST /{collection}/{id}/close-preview|{} → {targets,revision,confirmId}|manage，workspaces/tabs 用 close --dry-run，panels 用快照列出受影响绑定|
|POST /{collection}/{id}/close|{confirmId} → {state,operationId?}|manage，映射单数资源 close --confirm，state=closed/pending/unknown，pending 返 202，刷新快照核实|

资源写请求须带 Idempotency-Key（UUID）及 If-Match（带引号的快照 revision，snapshot 同返 ETag）。Bridge 在执行前核实最新 revision、目标绑定和权限。按设备与键保留 10 分钟操作记录，执行前记录 pending，同键同请求返回已有结果，不同内容 409，重启遗留 pending 标记 unknown。仅存请求摘要和最小回执。配对、撤销不走该缓存。确认 ID 单次有效 30 秒，绑定设备、资源、影响集合和 revision，变化必须重新预览。CLI 检查与写入间仍有竞态。所有创建用 --no-focus，禁止透传 exec/env/cwd/arg。label、deviceName 限 80 字符，text/task 非空 ≤16 KiB，请求体 ≤128 KiB。拒绝控制字符型标签及选项注入。

```ts
type Id = string
type Dec = string // 无符号十进制，除 0 外不以 0 开头
type Cursor = {epoch: Id, sequence: Dec}
type Status = "idle"|"working"|"blocked"|"done"|"error"|"unknown"
type Agent = {terminalId:Id, panelId:Id, presentationId:Id, name:string|null,
              provider:string, status:Status, sequence:Dec|null}
type NodeV1 = {kind:"split", orientation:string, children:[NodeV1,NodeV1]}
  | {kind:"panel", panelId:Id, terminals:{presentationId:Id,terminalId:Id}[]}
type Snapshot = {sessionId:Id, revision:Dec, cursor:Cursor, agents:Agent[],
  workspaces:{workspaceId:Id,label:string,tabs:{tabId:Id,label:string,root:NodeV1}[]}[]}
```

Snapshot 是移动端全量投影。文件面板 terminals 为空，主终端排第一。仅暴露可定位的 Agent，缺失序号时禁快捷审批。名称按显示需要脱敏，无安全标签用序号代替。cursor 取读前已建立的事件水位，缓存覆盖读取期，否则返回 503 重试。绝不把读后水位附到较旧快照。

## 3 · WSS /v1/ws

原生客户端在 Upgrade 时携带与 REST 相同的 Authorization，子协议 orchbee.v1。校验 TLS、设备、权限，拒绝浏览器 Origin 和未知版本。失败在升级前返 401/403/426。成功后首条为 hello，5 秒内未收到即断开。每个 WS 文本消息恰好一个 JSON 对象，禁用压缩。客户端请求带唯一 rid，服务端用同 rid 回应一次 ack 或 error，主动推送无 rid。sid 在连接内唯一，取消后不可复用。下列联合类型与前节共享定义。

```ts
type RequestV1 = {rid:Id} & (
  | {type:"events.sub",sessionId:Id,after:Cursor}
  | {type:"events.unsub"}
  | {type:"term.sub",sid:Id,terminalId:Id,cols:number,rows:number}
  | {type:"term.unsub"|"term.release",sid:Id}
  | {type:"term.acquire",sid:Id,takeover:boolean}
  | ({sid:Id,lease:Id,n:Dec} & (
      | {type:"term.input",text:string}
      | {type:"term.key",key:"esc"|"tab"|"enter"|"up"|"down"|"left"|"right"|"ctrl+c"}
      | {type:"term.resize",cols:number,rows:number}
      | {type:"term.scroll",direction:"up"|"down",lines:number})))
type Screen = {encoding:"ansi",full:true,sequence:Dec,generation:Dec,
               revision:Dec,width:number,height:number,bytes:string}
type PushV1 =
  | {type:"hello",v:1,connectionId:Id,sessionId:Id,heartbeatMs:15000,maxStreams:4}
  | {type:"ack",rid:Id,sid?:Id,lease?:Id,acceptedBytes?:number}
  | {type:"error",rid:Id,code:string,delivery:"none"|"partial"|"unknown"|"accepted",
     acceptedBytes?:number}
  | {type:"event",cursor:Cursor,name:string,workspaceId?:Id,panelId?:Id}
  | {type:"events.gap",reason:string}
  | {type:"term.opened",sid:Id,streamId:Id,mode:"observe"|"control"}
  | {type:"term.frame",sid:Id,streamId:Id,screen:Screen & {sourceWidth:number,sourceHeight:number}}
  | {type:"term.history",sid:Id,streamId:Id,screen:Screen & {startRow:Dec,totalRows:Dec}}
  | {type:"term.reset"|"term.closed",sid:Id,streamId:Id,reason:string}
```

### 时序与失败语义

1. GET snapshot → hello（sessionId 必须一致）→ events.sub(after=snapshot.cursor)。每连接一个事件订阅。先 ack，再推送严格晚于 after 的事件。name 取 outcome.event.event，cursor 取 outcome.cursor，禁止下发 matchedLine。客户端串行应用，刷新完成才持久化水位，重复忽略。若无配套本地状态，直接拉新快照。events.gap 结束当前订阅，按 [恢复流程](01-architecture.md) 重来。
2. term.sub 只读，成功 ack → term.opened → term.frame*。同一连接至多 4 路。目标必须在当前会话中且具 read 权限。取消任一路只结束该 sid，先释放其租约。term.closed 使该 streamId 失效。意外关闭需以新 sid 重订阅。reset 丢弃待渲染帧并等下一完整帧，5 秒无帧则重订。
3. term.acquire 需 write，默认 takeover=false。被占用返 BUSY，显式二次确认且有 takeover 权限才能提交 true。确认 CLI 打开 control 后 ack 携带 lease，再发同 sid 新 streamId 的 opened，旧流作废。失败保持或重建 observe。release 按当前连接与 sid 校验归属，成功 ack 后切回新 observe 流。回收未确认返 CLEANUP_UNKNOWN，绝不将 release 映射为关闭面板。
4. 每租约 n 从 "1" 连续递增，重复、跳号、过期租约拒绝 STALE_WRITE，客户端停写核实。每路 FIFO，最多一个 CLI 操作在途，按 operation 和 ordinal 关联，禁止把 acquire 或无关帧当输入确认。input 非空 ≤16 KiB，按 UTF-8 传 terminal.input.text。key 映射 Esc=1B、Tab=09、Enter=0D、方向上/下/左/右=1B 5B 加 41/42/44/43、Ctrl+C=03，以 base64 bytes 发 terminal.input。应用光标模式等需精确序列时用 xterm 编码的 input，禁止双发。
5. resize 与 sub 沿用 CLI 整数几何限制。scroll 映射 terminal.scroll，v1 限 1..100 行，仅 control 可发。仅 input-accepted 全长、resized、scroll-accepted 对应成功 ack。部分接收返 PARTIAL，未知返 UNKNOWN，附已知 acceptedBytes，冻结写入。ack 只表示上游接收，不能证明命令完成。WS 断开时所有未决写入视为未知。
6. 服务端每 15 秒 Ping，连续 30 秒无 Pong 断开并释放租约。租约由活动连接的 Pong 续期，撤销和主动释放立即失效。断网按 1、2、4、8、16、30 秒上限带随机抖动重连，重新鉴权。1008 权限或策略错误停重试，1009 消息过大，1013 过载退避。

## 4 · 有界缓冲

- Bridge 独立排空子进程 stdout，处理拆行、粘行、跨块 UTF-8 和末行截断。单行及下行单消息上限 8 MiB，上行 128 KiB。超限不截断 base64，明确失败并提示减小视口。
- 每 sid 实时画面最多 20 fps，只保留最新待发全帧。按 streamId、generation 隔离，reset、history、控制回执和关闭是合并边界。客户端允许全帧序号跳跃，丢弃过时帧。resize 连续变化在手机端稳定 150 ms 后提交。输入队列最多 32 项或 64 KiB，满时拒绝新写并提示，禁止静默丢键。
- 每连接排队预算 16 MiB，控制回执优先于其他流的画面，同一路保持因果顺序。持续拥塞 5 秒断开。事件环最多 4096 条或 8 MiB，先到为准。慢客户端无法追赶时发 events.gap，无法发送则断开。不要把输出事件当屏幕传输，也不要逐帧触发全量刷新。

## 附录 · 完整 schema 目录

本机 `orchbee api schema` 共 140 项。以下为 ID 与版本，完整定义可用 `orchbee api schema --format json` 的 result.schemas 按 ID 取出。单项命令的路径为 result.schema.document。唯一 v2 为 layout.export。

```text
orchbee.operation.close 1
orchbee.panel.structure 1
orchbee.layout.ratio 1
orchbee.terminal.run 1
orchbee.panel.graphics 1
orchbee.panel.graphics.stream 1
orchbee.cli.failure.graphics 1
orchbee.cli.failure.events 1
orchbee.events.wait 1
orchbee.events.stream 1
orchbee.cli.failure.command 1
orchbee.command 1
orchbee.popup.result 1
orchbee.machine 1
orchbee.update 1
orchbee.install 1
orchbee.uninstall 1
orchbee.plugin.logs 1
orchbee.plugin.provision 1
orchbee.channel.show 1
orchbee.plugin.runtime 1
orchbee.plugin.registry 1
orchbee.terminal.title 1
orchbee.notification.show 1
orchbee.server.configuration 1
orchbee.panel.terminal-create 1
orchbee.server.agent-manifests 1
orchbee.panel.agent-report 1
orchbee.panel.metadata 1
orchbee.workspace.metadata 1
orchbee.cli.failure.workbench-query 1
orchbee.cli.failure.client-query 1
orchbee.layout.apply 1
orchbee.cli.failure.layout-apply 1
orchbee.layout.export 2
orchbee.cli.failure.layout 1
orchbee.panel.move 1
orchbee.cli.failure.panel-move 1
orchbee.workspace.move 1
orchbee.cli.failure.workspace-move 1
orchbee.workspace.close-preview 1
orchbee.session.list 1
orchbee.session.create 1
orchbee.session.rename 1
orchbee.session.delete 1
orchbee.terminal.control.input 1
orchbee.terminal.stream 1
orchbee.status.client 1
orchbee.status.server 1
orchbee.terminal.output 1
orchbee.tab.move 1
orchbee.cli.failure.tab-move 1
orchbee.cli.failure.machine-route 1
orchbee.lent.list 1
orchbee.lent.close 1
orchbee.cli.failure.lent 1
orchbee.browser.open 1
orchbee.port.list 1
orchbee.port.get 1
orchbee.port.stop 1
orchbee.port.forward 1
orchbee.process.list 1
orchbee.process.end 1
orchbee.processes.open 1
orchbee.cli.failure.processes 1
orchbee.browser.list 1
orchbee.browser.get 1
orchbee.browser.change 1
orchbee.browser.profile.list 1
orchbee.browser.read 1
orchbee.browser.screenshot 1
orchbee.browser.send 1
orchbee.browser.navigate 1
orchbee.browser.wait 1
orchbee.browser.cdp 1
orchbee.cli.failure.browser 1
orchbee.cli.failure.configuration 1
orchbee.workspace.creation 1
orchbee.creation.result 1
orchbee.panel.swap 1
orchbee.panel.rename 1
orchbee.panel.layout 1
orchbee.cli.failure.schema-export 1
orchbee.cli.failure.diagnostics 1
orchbee.diagnostics.create 1
orchbee.client.view 1
orchbee.client.control 1
orchbee.cli.failure.client-control 1
orchbee.project.close-all 1
orchbee.worktree.operation 1
orchbee.server.stop 1
orchbee.server.restart 1
orchbee.agent.start 1
orchbee.cli.failure.agent-start 1
orchbee.cli.failure.agent-runtime 1
orchbee.panel.process-info 1
orchbee.cli.failure.process-info 1
orchbee.agent.get 1
orchbee.agent.list 1
orchbee.agent.send 1
orchbee.cli.failure.agent-send 1
orchbee.agent.prompt 1
orchbee.cli.failure.agent-prompt 1
orchbee.cli.failure.agent-names 1
orchbee.cli.failure.agent-projection 1
orchbee.agent.wait 1
orchbee.api.schema 1
orchbee.api.snapshot 1
orchbee.cli.failure 1
orchbee.cli.failure.agent 1
orchbee.cli.failure.launch-profile 1
orchbee.cli.failure.source 1
orchbee.cli.failure.worktree 1
orchbee.config.check 1
orchbee.doctor 1
orchbee.launch-profile.get 1
orchbee.launch-profile.list 1
orchbee.mutation.result 1
orchbee.panel.current 1
orchbee.panel.get 1
orchbee.panel.list 1
orchbee.project.get 1
orchbee.project.list 1
orchbee.project.rename 1
orchbee.server.start 1
orchbee.status 1
orchbee.tab.get 1
orchbee.tab.list 1
orchbee.terminal.get 1
orchbee.terminal.history 1
orchbee.terminal.list 1
orchbee.terminal.read 1
orchbee.terminal.clear 1
orchbee.terminal.send 1
orchbee.terminal.wait-output 1
orchbee.workspace.get 1
orchbee.workspace.layout 1
orchbee.workspace.list 1
orchbee.worktree.query 1
orchbee.worktree.list 1
```
