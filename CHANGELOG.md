# Changelog
All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.3.2] - 2026-11-27

版本代码：1302。全量落地 17 项无人值守硬件守护、极端网络降级、防轰炸折叠、远程只读查询、双向 MQTT 3.1.1、内置局域网/Tailscale HTTP API、周期自动保号、规则命中即停止与真实短信批量仿真、AES-256-GCM 加密备份及收件箱净化升级。

### 无人值守硬件守护与全场景通信感知

- **外接电源断开告警与供电恢复通知**：监听充电断开并经 3 分钟防抖二次确认后告警当前电量，来电恢复后自动推送恢复通知。
- **SIM 卡掉卡 / 无服务告警**：基于已插卡槽基线做 5 分钟防抖检测（自动忽略空卡槽与飞行模式），掉卡或持续无服务时及时推送告警。
- **来电响铃即时推送与彩信 MMS 摘要转发**：新增 `notifyOnRinging` 来电响铃第 1 秒即时推送（单通电话严格幂等）；新增 `forwardMmsSummary` 提取彩信主题、文本与附件类型转发。

### 极端网络降级、防轰炸保护与交互体验

- **假 Wi-Fi 网络终态失败自动降级短信直发**：所有网络通道终态失败时支持按验证码过滤、每日硬上限与单短信唯一幂等锁自动降级走 `SMS_DIRECT` 兜底。
- **防恶意短信轰炸自动折叠与机器人富文本卡片**：正常流量保持 0ms 秒发，30 秒突发超阈值自动聚合为 15 秒摘要卡片（本机 100% 留存并写转发证明防补发）；钉钉/飞书/企微支持结构化富文本高亮验证码与品牌签名卡片。
- **下拉快捷设置磁贴与大盘一键静音 1 小时**：新增 `ForwardingQuickTileService` 系统快捷磁贴与运行大盘暂停控制条，基于绝对到期时间戳自动恢复。

### 远程只读查询、极客协议栈与周期自动保号

- **全渠道远程只读状态与记录查询**：所有远程渠道统一支持 `/状态`、`/查短信 [条数] [关键词]`、`/查来电 [条数]`。
- **原生双向 MQTT 3.1.1 与内置局域网/Tailscale HTTP API**：零第三方依赖实现 MQTT 3.1.1（TCP/TLS、QoS 0/1）出站推送与入站指令订阅；内置仅限私网与 Tailscale（`100.64.0.0/10`）访问的 Bearer Token 鉴权 HTTP API（`/api/status`、`/api/sms`、`/api/sms/send`）。
- **周期循环自动保号短信与自动回复审计账本**：新增按 30/60/90/180 天周期循环执行的双卡保号发信调度器（发信前原子推进下次执行时间防双发）及 `AutoReplyHistoryStore` 最近 60 条自动回复审计记录。

### 共享连接池、规则批量仿真、加密备份与收件箱净化

- **共享 OkHttp 连接池与全量占位符统一**：全 HTTP 通道复用共享连接池并通过 `EventListener` 识别写出前网络异常以安全重试；统一 `TemplateRenderer` 支持全部 20+ 占位符。
- **规则 `stopOnMatch`、真实短信批量回放仿真与按应用通知分流**：双端规则编辑器支持「命中后停止继续匹配」及本机最近 20 条真实短信零副作用批量仿真；通知转发支持按应用包名独立配置关键词与通道实例。
- **AES-256-GCM 跨机加密备份（`.sfenc`）与收件箱体验**：支持口令派生加密导出/导入备份；会话列表新增 `全部 / 未读 / 验证码 / 通知服务号` 筛选胶囊及过期纯验证码自动清理（豁免金融账单与快递取件码）。

[正式版说明](docs/release-1.3.2.md)

## [1.3.1] - 2026-11-18

版本代码：1301。全量代码三轮深度复盘加固：高频连发 1:1 守恒防漏发、运营商短信零误扣费闭环、Android 12-16 前台服务与数据库升级自愈、全转发协议栈与双 UI 双向对齐。

### 收发守恒、防漏发与运营商计费防护

- **跨路径一对一配对令牌与回滚机制**：重构广播与通知兜底防重为配对计数制，支持短时连发相同验证码与批量短信 1:1 守恒转发；当通知兜底缺少真实号码或规则 `0` 命中未入队时自动回滚释放令牌，确保广播与 `SmsRecoveryWorker` 凭真实号码及入站快照卡槽正常补发。
- **严防 `SMS_DIRECT` 误发与计费死循环**：第三方通知转发默认排除 `SMS_DIRECT`；显式绑定规则的 `SMS_DIRECT` 实例仅在规则命中时执行，杜绝非命中短信走全局独立直发；区分同一短信多收件人并发与运营商回环回声；远程短信指令新增 15 秒跨路径内容级去重；`BulkSendWorker` 改为文件载荷与逐收件人断点持久化，防止系统重试重复扣费。

### 系统稳定性、全协议栈与隐私安全加固

- **根治前台服务超时崩溃与数据库升级异常**：在 `IncomingSmsService`、`SmsKeepAliveService`、`PushPlusWorker` 补齐每次启动的前台通知重申与 `stopService` 直接停机路径；`SmsIngressDatabase` 升至 v8 并通过 `PRAGMA table_info` 自动补齐历史缺失列。
- **精确重试策略与多通道协议修复**：新增 `PreSubmitNetworkFailure` 将 SMTP `DATA` 前阶段、企微/飞书/微信测试号 Token 预取与未建连 WebSocket 纳入安全自动重试；修复 QQ OneBot/Qmsg 实例字段、Custom Webhook `GET` 请求及 URL 模板渲染、`ServerChan3` 安全校验、`ntfy` 标签清洗与 `WxPusher` 多订阅者判定。
- **日志容量修复、全局崩溃脱敏与备份隔离**：修复 `RingBufferLogManager.clear()` 未重置计数导致日志容量永久为 0 的缺陷；增强 `+86` 号码、URL 密钥、验证码及年份时间戳防误伤脱敏；全局注册 `CrashDiagnosticsHandler` 并完善 Android 云备份敏感配置排除清单；修复 Root 管道死锁、Shizuku/Sui 识别及手动更新签名校验。

### 规则引擎、备份恢复与经典版/开发版双向同步

- **规则保真与跨天免打扰修正**：保留经典版规则发件人匹配及多关键词 `OR` + 正则 `AND` 组合语义；修正跨午夜免打扰凌晨时段归属前一自然日；模板渲染改为单遍替换防止正文占位符二次展开。
- **双 UI 实时同步与列表性能优化**：解除 WebSocket 转发与远控配置串扰，打通旧版 PushPlus 自动迁移、经典版与开发版远控/渠道/规则双向读写及配置备份空值精确还原；将 `YellowPageHelper` 首次加载移出会话与搜索列表主线程绑定路径。

[正式版说明](docs/release-1.3.1.md)

## [1.3.0] - 2026-11-18

版本代码：1300。全链路架构升级：零延迟通知保底秒发、合成消息全生命周期自愈、3 万+ 大数据量性能飞跃与转发安全全面加固。

### 收信保底、零延迟双向防重与合成消息自愈

- **系统短信通知 0ms 零延迟接入标准短信转发管线**：当 ColorOS 17、OriginOS、MIUI/HyperOS、Flyme 等夺回默认短信角色或屏蔽验证码广播时，`NotificationForwardListenerService` 捕获系统短信通知后（即使用户未开启第三方应用通知转发），0ms 零延迟通过 `IncomingSmsService.forwardFromNotificationFallback` 执行黑名单过滤、`ForwardingRuleEngine` 规则匹配、正则替换、单动作模板渲染、`{{CODE}}` 提取与隐私脱敏后秒发至目标通道。
- **广播与通知双向 CAS 零延迟防重**：在 `SmsReceiver` / `SmsFallbackReceiver` 广播入口第一行（`T=0ms`）立即登记内存指纹，配合 `claimNotificationSmsForward` 双向原子互斥，无论广播与通知谁先到达，先到者 0ms 秒发、后到者自动跳过重复外部推送。
- **彻底净化系统短信识别边界**：从 `SYSTEM_SMS_PACKAGES` 剔除 `com.xiaomi.xmsf`、`com.heytap.mcs`、`com.coloros.mcs` 等非短信系统推送守护进程；前置拦截 `FLAG_ONGOING_EVENT`、`FLAG_FOREGROUND_SERVICE`、服务/进度类通知及“正在发送/正在备份”等状态通知，根治非短信通知污染本地会话列表；修复 `targetPackageNames` 每次读取强制追加系统包名导致无法取消勾选的问题。
- **合成保底消息（`8_000_000_000_000L`）全生命周期自愈**：当系统 Provider 真实短信延迟落库时，自动清理并原地替换同内容临时合成记录与孤立合成会话；修复 `ThreadActivity.refreshMessages()` 刷新后合成短信消失及 `lastMaxId` 阻断后续发信入库的缺陷；允许在非默认短信模式下正常删除或移入回收站本地/合成会话。

### 3 万+ 短信大数据量性能与 Room 数据库优化

- **新增 `messages(type, date)` 复合索引（Room v17 迁移）**：消除首页看板统计 `getReceivedSmsCountBetween` 与保底排重 `getInboxBodiesBetween` 在 3 万条短信下的全表扫描。
- **重写 `ConversationsDao.getAllRegularWithLatestSnippet`**：将逐会话 `SELECT COUNT(*) > 0` 与 `SELECT MAX(date)` 重写为 `EXISTS (SELECT 1 ...)` 与索引倒序 `LIMIT 1`，消除每次数据库刷新时的数万次关联子查询扫描。
- **消除千次逐行独立事务与 IPC 全表扫描**：将 `ConversationsViewModel.storeFreshProviderThreads`、`MainActivity.getNewConversations` 与 `SmsHistorySync` 中的逐会话独立事务合并为批量单事务（保留用户自定义会话标题 `usesCustomTitle`），将 `Context.getStoredThreadDates` 限制为最近 500 条记录，彻底消除全量同步与列表刷新时的磁盘 fsync 与 `InvalidationTracker` 重组风暴。

### 转发引擎、规则模板、来电转发与无障碍安全加固

- **规则自定义模板补齐隐私脱敏**：在 `ForwardingMessageFormatter.renderRuleTemplate` 补齐 `PrivacyDataMasker.mask` 调用，确保规则/动作自定义模板下手机号与验证码脱敏 100% 生效。
- **定时报活与低电量告警透传 `bodyAlreadyRendered = true`**：防止设备心跳与低电量告警被用户的 `{{CODE}}` 自定义短信模板覆盖为空消息。
- **来电转发 `CallStateReceiver` 修复**：接入 `missedCallOnly` 配置并结合 `CallLog.Calls.REJECTED_TYPE` 过滤用户主动挂断的来电；增加响铃状态超时过期保护；兼容模式下同步遍历 `ChannelRepository` 多实例通道并修复多实例 `uniqueId` 冲突。
- **v1 规则兼容、Telegram `customHost` 与 Bark 迁移补齐**：修复 `ForwardingRules.matchesConditions` 在结构化条件下忽略 `excludeKeywords`/`excludeRegex` 的问题；为 Telegram 转发通道接入 `customHost` 自定义反代域名；补齐 Custom Webhook 多实例 `successMode` 参数与 Bark 旧配置迁移字段；修复微信等应用通知触发 `markSmsAsRead` 创建幽灵空会话的问题。
- **无障碍验证码防误填与 Android 14-16 FGS 保活降级**：移除 `SmsAutofillAccessibilityService` 盲取首个 `EditText` 的危险逻辑，在微信/QQ/飞书/钉钉/Telegram 等聊天软件中严格要求输入框具备验证码特征词才允许填充；为 `SmsKeepAliveService` 与 `IncomingSmsService` 增加 Android 14+ `startForeground` 无类型安全降级；补齐设置页 `ON_RESUME` 权限状态实时刷新。

[正式版说明](docs/release-1.3.0.md)

## [1.2.10] - 2026-11-13

版本代码：1220。针对 ColorOS 17、MIUI/HyperOS、OriginOS、Flyme 及鸿蒙等定制系统的无死角深度代码审查与并发加固。

### 核心通信与保底链路

- **系统通知无缝入库本地会话**：在 `NotificationForwardListenerService` 中，只要捕获系统短信通知，无论外部通道转发开关是否启用，均异步独立入库本地 Room 数据库，彻底根治 ColorOS 17 / vivo / 小米等夺回默认短信或拦截验证码时「通知栏弹了短信但 App 对话列表没有」的顽疾。
- **发件人解析与双向号码归一化**：智能解包 AndroidX `MessagingStyle` 中的 `person.uri`（提取 `tel:` 真实发件人号码）与 `conversationTitle`，过滤「信息/短信/通知类短信/验证码」等系统通用占位词；在 `ConversationsDao` 升级号码双向归一化匹配，带与不带 `+86` 均能精确匹配本地已有会话。
- **通知保底双卡识别与单卡推断**：实现 `ReceivingSubscriptionReader.resolveFromBundle`，深度解析 `notification.extras` 中的私有卡槽字段（`subId`、`subscription_id`、`simSlot`、`slot_id` 等）；单卡设备自动推断回填唯一有效 SIM 卡槽，消除通知保底转发时的「未知接收卡」与 `[SIM?]` 标识。
- **并发防重与短时验证码容错**：优化广播与通知互通防重窗口为 20 秒，本地保底优先根据 Provider 真实 ID 判重，杜绝 30 秒内合法连发的同正文验证码被误杀。
- **空白正文与不可见字符严格过滤**：严密过滤系统通知 `FLAG_GROUP_SUMMARY`（组汇总摘要）；正则拦截扩展至全部零宽控制字符（`\u200B-\u200F`、`\u2060-\u206F`、`\uFEFF`）及全角空格、窄不换行空格；自定义规则模板渲染为空时前置熔断拦截，杜绝飞书/钉钉空气泡。
- **内存健康、线程守护与超长会话防卡死**：限制静态缓存上限与过期修剪机制；工作线程池（`fallbackExecutor`、`fallbackScheduler`）接入带 `UncaughtExceptionHandler` 的守护线程工厂；会话详情页对 3 万条以上超长会话采用固定分页上限与差量写入策略，彻底避免卡死与 ANR。
- **超大数据量（3 万条以上）短信搜索流畅度优化**：重构 SQLite 短信搜索查询，移除全量 `GROUP BY MAX(date)` 与 `lower(body)` 全表转换；增加 300ms 搜索防抖与结果上限分页；移除 Compose 搜索过滤中的内联黄页高频计算与 $O(N^2)$ 诊断循环，彻底消除全量同步 3 万条短信后搜索框输入卡顿、掉帧与无响应。

[正式版说明](docs/release-1.2.10.md)

## [1.2.9] - 2026-11-10

版本代码：1219。本节记录 1.2.9 相对 1.2.8 的累计修改。

### 短信直发安全防护与频率限制

- 新增本机号码回环拦截（`isSelfNumber`）与已转发模板特征拦截（`isForwardedLoopContent`），阻止双卡本机互发及多机循环转发。
- 新增短信直发频率限制开关（`smsDirectRateLimitEnabled`），支持配置 1 分钟最大发送条数（默认 10 条）与 1 小时最大发送条数（默认 30 条），基于 `sms_direct_guard.db` 持久化账本在提交前硬拦截。
- 所有短信直发通道实例、全局设置与传统模式均支持「仅断网时发送（断网直发兜底）」。

### 系统短信通知兜底、Bark 增强与规则单动作独立模板

- **系统短信通知监听兜底模式（vivo/OPPO/魅族防夺权模式）**：在通知转发中内置 vivo/iQOO、OPPO/ColorOS、华为、荣耀、小米/魅族、三星与 Google 信息等主流系统短信包名，提供一键加入系统短信兜底按钮与「默认短信正常时跳过系统短信通知」智能防重开关（`skipSystemSmsWhenDefault`），在默认短信角色被系统夺回时自动通过通知栏无缝兜底转发，且正常持有默认短信权限时绝不重复推送。
- **空白通知与空消息彻底拦截**：自动过滤系统短信 Group Summary（通知组汇总摘要）与不可见空白字符，当通知正文或模板渲染结果去除空白后为空时直接拦截；在 `MultiChannelForwardWorker` 增加正文防空保护，彻底杜绝群机器人收到空气泡、单个空格或流水显示 `(无正文)` 的问题。
- **广播与系统通知短时防重**：建立短信广播与系统短信通知的 20 秒内容指纹互通防重机制，已被广播处理的短信自动跳过后续通知触发，解决双通道开启时同条短信连发两遍的痛点。
- **国产 ROM 验证码本地保底留存**：针对非默认短信模式或小米澎湃 OS/vivo/OPPO「验证码安全保护」导致系统短信库拒绝/隐藏验证码的情况，增加本地 Room 数据库保底写入，确保转发出去的验证码在转发手机本机列表 100% 留存可见。
- **对话列表进入性能全面优化**：移除每次进入对话都全量扫描全机通讯录构建自动补全适配器的冗余操作（改为管理联系人时按需初始化）；将私密联系人 Cursor 查询移入后台线程；对已有消息避免全量重复回写 SQLite，彻底解决点进对话卡顿和布局抖动。
- **Bark 通道增强（iOS 专注模式突破与验证码自动复制）**：Bark 多实例与经典设置新增通知提醒级别 `level`（`active` 默认 / `timeSensitive` 突破专注模式 / `critical` 忽略静音强制响铃 / `passive` 静默）、自定义通知分组 `group` 以及「收到验证码时在 iPhone 自动复制」（`autoCopyCode`，自动提取验证码并附加 `autoCopy=1&copy=验证码`）。
- **规则单通道独立模板与经典版规则增强**：开发版规则编辑器支持为每个目标通道动作单独配置专属模板（如同一条规则下 Webhook 发完整 JSON、短信直发只发简短验证码）；经典版规则页同步开放「独立消息模板」与「正则替换内容清洗（`pattern => replacement`）」编辑能力。
- **鸿蒙 NEXT（卓易通 / 出境易容器）环境检测与引导**：自动检测鸿蒙及卓易通容器环境，在系统兼容页与验证码填充页给出针对性说明（解释宿主多任务管理与跨容器无障碍限制，引导开启「写入剪贴板」直接粘贴）。
- **批量发送间隔扩展**：批量发送支持立即发送及 1、2、3、5、10、15、30、60 秒多档间隔选择，降低运营商连续发信风控概率。

### 双卡识别、验证码填充与界面功能对齐

- 补充 `subId`、`simSlot`、`slotIdx` 广播额外字段解析并将已确认卡槽传入接收快照，修复双卡同时编辑自定义名称后推送不显示所属卡槽名称的问题。
- 在 `AndroidManifest.xml` 注册 `SmsAutofillAccessibilityService` 无障碍服务，接通验证码自动填入输入框与自动点击提交（`autoSubmit`）开关。
- 在开发版转发高级设置补齐「转发内容隐私脱敏」、「同时遮挡验证码」与「双卡本机号码」配置；在远程控制页展示「系统发信环境检查」并补齐 Telegram 自定义反代地址（`customHost`）。
- 在开发版规则管理页补齐「规则作用范围」切换与「最近规则判定」展示；修复经典版编辑规则时丢失 v2 高级字段的问题，并放宽心跳周期备份恢复校验（支持 1~24 小时）。
- 对齐 Miuix 与 Material 主题页，补齐橘红主题色、AMOLED 纯黑背景开关，并修复非动态色下调色板风格与色彩规范的实时应用。

[正式版说明](docs/release-1.2.9.md)

## [1.2.8] - 2026-11-02

版本代码：1218。本节记录 1.2.8 相对 1.2.7 的累计修改。代码验证基线：`7fe08fa`。

### 短信接收与持久化

- 增加加密原始接收暂存、接收 Journal 与原始事件所有权，处理队列繁忙或进程重建后可按已保存记录补偿；不确定的系统短信写入先只读核对，避免盲目重插。
- 广播持久化由受控后台执行器处理；暂存失败时尝试提交 Journal。服务启动成功不再作为持久化确认，饱和时不在广播主线程执行写盘。
- 增加独立的 8 秒广播生命周期看门狗和未确认接收诊断。超时释放系统广播令牌不代表短信已保存，后台持久化可能随后完成；存储、密钥或资源全部不可用时不承诺可靠留存。
- 恢复接收结束时的 WakeLock 主动释放、非前台处理完成后的恢复请求及服务结束清理。
- 原始暂存使用不参与备份的目录，接收 Journal 排除系统备份和设备迁移，减少旧加密接收数据被恢复到其他密钥环境的风险。

### 短信显示与历史同步

- 收信时使用快速 Room 事务提交消息、会话摘要和未读计数；查询最新消息和未读数量，减少整条会话数据的重复加载。
- 经典主页和开发者主页增加 Room 变化订阅；连续变化合并处理，不反复取消正在执行的读库，读库期间到达的变化再补读一次。页面刷新不是转发的前置条件。
- 联系人姓名、头像独立后台补全，只更新展示字段，保护正文、已读状态、SIM 信息和用户自定义会话标题；首次读库也纳入异常处理，最多执行 4 次并记录终止失败。
- 历史 SMS 按 500 条分页、逐页提交缺失记录；厂商 Provider 不支持 SQL LIMIT 时回退到有界游标消费。保留未完成导入标记，后续刷新或回前台可重新补导。
- 恢复扫描按会话去重，在接收处理锁外补齐本地数据；核对目标消息和会话后再推进检查点，增加过期快照保护。
- 会话回前台重新读取消息；后台刷新不主动将新短信全部标为已读。

### 接收卡、转发与恢复

- SIM 识别依赖接收广播、Provider 等实际证据；取消依赖默认发送卡或仅一张活动卡的推断，无法核实时保留未知状态。
- 转发任务保存接收卡及执行快照、原始目标和任务所有权，重试不随当前设置改变历史短信目标；保持收费短信和未知发送结果的保守保护。
- 路由摘要按规则和凭据语义比较，避免相同凭据重新加密造成误变化；读取旧 PushPlus 凭据不执行迁移或删除。
- 配置无法验证时仍允许记录接收事件并优先保存短信，相关转发进入待核查，不自动按新配置重发。
- 合并外部恢复请求，通知重试使用独立 Worker；分页补偿保留有界续跑，降低重复任务链对收信恢复的影响。
- 新增不含短信正文的持久化转发判重凭据，在确认任务 UUID、实际执行或明确跳过后记录，为历史记录压缩后的判重提供额外依据。

### 通知、验证码与后台状态

- 默认将短信守护和企业微信、飞书、钉钉、Telegram、WebSocket、邮箱来源收敛到一个前台服务、一条常驻通知；汇总实际就绪数和各类来源状态，关闭单个功能不误停其余来源。
- 保留旧组件兼容入口，统一服务完成前台化后停止旧服务并清理旧通知；保留 Root 看门狗入口，短时收信处理通知和普通短信通知独立。
- 增加持久化通知补偿、实际发布确认和独立的通知抑制回调；可见会话的已读处理与通知发布协调，UI 补偿成功后撤销对应待同步通知。
- 接通首页前台验证码事件与复制提示，后台继续通过系统通知提醒；开发版“短信与显示”和经典版设置均提供验证码弹窗开关，共享同一偏好，并在显示前再次检查。
- 小米灵动岛仅保留岛展示时长，小米、OPPO 与通用 Live Update 适配器取消整条短信通知的 8 秒自动移除；普通通知继续遵循已读、手动清除等原有流程。
- 通知替代判断改为核对同一会话实际仍在通知栏的更新消息，不再仅凭任意更新的未读短信抑制旧通知，避免过滤消息压掉正常通知。
- 保活诊断区分用户设置、启动请求、实际前台化和启动失败。网络变化唤醒现有远程连接的重连逻辑，不将其表述为被厂商强杀后的必然复活。

### 验证情况与已知边界

- 代码基线 `7fe08fa` 的[完整 CI](https://github.com/2756826865/android-sms-forwarder/actions/runs/41433944113)成功，签名 APK 构建和既定证书指纹校验通过。
- Android 15/16 各 33 项测试通过，无失败、错误或跳过；包含旧服务迁移、单条常驻通知、短信处理通知保护、远程来源保留服务和全部关闭退出。
- 69 项 SQL、25 个只读 UI 补偿模拟场景、18 个联系人补全故障场景，以及单元回归通过。主机测试模拟 Android/Room/WorkManager 边界，不发送真实短信。
- 静态检查使用相同配置对比修补前后，没有新增文件/规则告警；历史 Detekt 告警未清零，未宣称 Detekt/Lint 全绿。
- 模拟器不等同于小米、华为真机验收，厂商锁屏与强杀恢复、双卡广播配对边界及实际页面延迟仍需设备反馈。

[正式版说明](docs/release-1.2.8.md) · [累计联动复查与旧工作区盘点](docs/review-1.2.8-f306962.md)

## [1.2.7]

### 外观与设置

- 开发版提供 **Miuix / Material** 两种界面风格，统一信息、大盘、通道和设置的主题适配。
- 默认强调色为**橘红**，Monet 默认关闭；提供深浅模式、强调色、色彩风格与色彩标准设置。已明确保存的主题选项继续保留。
- 主题页改为**迷你大盘实时配色预览**，其中数字和记录为示例数据，不代表设备运行结果。
- 运维入口调整为**设置**，按外观与主题、短信与显示、保活设置、备份与恢复、诊断与报告、帮助与反馈、完整设置及关于组织功能。
- 调整设置二级页及日志弹层的胶囊导航显示，改善底部操作遮挡；补充深浅主题下的弹窗文字、背景与圆角适配。
- 教程在开发版设置导航内打开；关于提供更新日志、使用声明、开源许可及 QQ 群入口。

### 信息与同步

- 会话列表跨年日期显示年份，补充号码展示处理；新建短信加号固定使用 **1.2.6 的绿色 `#159447`**，不随主题变化。
- 全量同步以 **1000 条**为批次写入短信，每 **500 条**更新读取进度；历史同步不触发历史短信重新转发。
- 增加按短信 ID 向前续查的读取逻辑和手动同步诊断，对照系统查询、遍历、本地写入及最终列表数据源；诊断不记录短信正文或号码。
- 会话时间合并改为保留较新时间，避免旧记录将系统最新会话时间向前覆盖。
- 调整短代码回复入口、会话号码回退及已读状态处理；这些共享页面的行为仍需结合双卡、新短信和未读状态进行真机回归。

### 大盘、通道与日志

- 大盘合并为一个**今日短信与转发**统计卡，四列显示**收件、成功、队列、失败**，保留运行状态、最近记录及详情。
- 收件按本地已同步短信统计；通道成功表示受理，**不代表终端送达**。转发统计基于近期保留流水，不包含通道测试，不能作为无限期完整历史。
- 电量提醒增加**测试发送**入口，使用所选通道并标记测试事件；提交任务不等于已经送达。
- 更新黄页数据，分别处理号码匹配与品牌签名匹配，并对私人手机号增加保护。
- 发送日志导出补充持久化短信发送操作和保留的转发历史，支持预览、保存与分享；内存诊断记录不等同于完整发送日志，导出范围受记录保留策略限制。

### 验证状态与已知限制

- 构建 #178 对应提交 [`31aed40`](https://github.com/2756826865/android-sms-forwarder/commit/31aed4006ea537ac63ba26e12e400bca641f2a9c)，[Actions 构建已完成](https://github.com/2756826865/android-sms-forwarder/actions/runs/40473418140)。本工作区后续修改不自动包含在该 APK 内。
- Android 17 / HyperOS 真机排查发现：ADB 可查询到 **30443 条**系统短信，而此前应用同步日志仅读取 **1310 条**，且部分最新会话未显示。已加入读取调整和诊断，但**尚无足够证据宣布全量同步完整性已修复**，也未证实厂商存在固定 1310 条查询上限。
- 发布准备中修正旧已读状态覆盖新未读的问题；标记已读不再更新会话时间，空游标或异常记录不再标记全量成功。上述行为仍需真机回归，构建不代表真机验收。

[Release 说明](docs/release-1.2.7.md)

## [1.2.6] - 2026-10-24

- **双卡识别与国内 ROM 深度适配**：支持识别高通/联发科/紫光展锐等国内定制 ROM 的广播卡槽参数，解决自定义卡名称不生效、双卡规则漏发及指纹不一致引发的重复转发问题。
- **后台保活机制重构**：解除前台保活服务对“系统默认短信应用”的硬编码绑定，确保在非默认短信应用（副手/转发模式）下，开启保活通知后进程持续稳定常驻，短信到达时不被主动终止。
- **规则模板引擎增强**：规则模板全面支持小写变量（`{{from}}`, `{{body}}`, `{{code}}`, `{{time}}`, `{{sim}}` 等）及直观中文占位符（`{{发件人}}`, `{{短信内容}}`, `{{验证码}}`, `{{时间}}`, `{{卡槽}}`, `{{卡槽序号}}`, `{{接收号码}}` 等）。
- **验证码防误判与签名剔除**：重构验证码提取逻辑，自动剥离首尾发件方签名（如 `【10086】`、`【12306】`），过滤常见客服电话和年份，杜绝银行卡尾号被误识别为验证码。
- **黄页与企业 Logo 智能匹配**：内置 569+ 特服号与银行政企黄页数据库，会话列表、搜索页及系统通知栏自动显示官方品牌名称与高清圆形 Logo，未读消息徽章精准联动。
- **历史漏发补偿与心跳报活优化**：修复 `SmsRecoveryWorker` 扫描历史短信时的卡槽反查兜底，优化 `HeartbeatWorker` 设备状态报活的空安全与容错。

## [1.2.5] - 2026-10-24

- 修复部分降级收信后列表、会话不及时刷新的问题；系统短信落库后独立补同步本地数据。
- 修复恢复扫描中防重判断误跳过本地同步的遗漏，保留系统写库权限与收费发送防重保护。

## [1.2.5(102201)] - 2026-10-22

- 电量提醒增加自定义设备名称，经典版与开发模式共用，支持备份和恢复。

[更新说明](docs/release-1.2.5%28102201%29.md)

## [1.2.5] - 2026-10-21

- 保留批量历史同步优化，补充同步互斥、失败状态与完成标记保护。
- 复查补充同步异常时的游标关闭保护，避免上一轮同步清掉下一轮进度。
- 修正非默认短信接收路径，统一广播兜底和恢复扫描的任务身份及通道实例。
- 企业微信确认超时停止自动重发；重试与补偿请求保存后按固定任务 ID 恢复。
- 短信直发区分准备失败与提交结果未知，发送回执不再被迟到状态覆盖。
- 兼容保活默认开启，保留用户已保存的关闭设置。

整合范围、验证结果与真机待验项见 [整合说明](docs/integration-10210zx-2026-10-21.md)。

[简短更新说明](docs/release-1.2.5.md)

## [1.2.4(101901)] - 2026-10-19

- 修复超长会话地址 ID 报错，补充号码兜底，避免联系人 ID 与号码错位。
- 加强短信直发防重复保护，减少异常重试造成的重复扣费风险。
- 重试前核对原任务，防止重复点击及与自动补偿重复提交。
- 保留具体失败原因，支持查看实际排队原因。

[完整说明](docs/release-1.2.4%28101901%29.md)

## [1.2.4(101801)] - 2026-10-18

- 修复开发模式中，读过短信后未读绿点不消失的问题。
- 开发模式支持长按会话删除，删除前会确认。
- 转发模板统一使用双卡名称，例如“SIM1 · 工作号1234”，修复规则模板及预览显示。
- 兼容保活默认关闭，锁屏转发延迟或排队时可尝试开启。

[完整说明](docs/release-1.2.4%28101801%29.md)

## [1.2.4] - 2026-10-17

### 新增与优化

- 按需短信处理、兼容保活校验及异常补偿，减少后台查询和重复通知刷新。
- 转发记录数据库存储、分页与事件刷新，支持仅重试原通道。
- 通道组执行策略、投递结果未知保护及 Webhook 响应校验。
- 手动检查更新与安装包校验，QQ群复制并跳转。
- 完善首次使用声明，“关于”新增特别声明入口。
- 延续旧邮箱配置重复推送修复及已发布的查询、刷新和重连优化。

[完整更新说明](docs/release-1.2.4.md)

## [1.2.0] - 2026-09-23

### 🛠️ Hotfix
- 修复开发版在存在短信会话时反而不渲染列表的条件分支错误。
- 补齐开发版首次启动的短信权限初始化，并在收到短信或会话刷新事件时更新 Compose 列表。
- 修正签名 APK 工作流的 JDK 版本，并允许热修复构建覆盖已有 `v1.2.0` Release 附件。
- 修复规则实时测试将“条件命中但没有可用通道”误报为“未命中”的问题，匹配状态与投递状态现在分别诊断。
- 新增规则测试 SIM1、SIM2 与未知卡槽选择，并明确提示未配置条件、未选择目标、目标被删除或停用等状态。
- 将未成功投递时的正文区域改为“规则处理后的正文预览”，避免误认为消息已经发往通道。

### 🎨 底栏与 Insets 混合架构重构 (Hybrid Navigation & Edge-to-Edge Architecture)
- **🌟 第三种混合适配架构落地 (`GatewayApp.kt` / 各子界面)**：
  - **全屏穿透沉浸感**：根容器与页面容器解除外层强制 bottom padding 截断，列表卡片可流畅滑动至现代半透明悬浮胶囊 Dock 背后，呈现高质量层叠视觉效果；
  - **统一依赖注入 (`LocalGatewayBottomPadding`)**：引入 `CompositionLocalProvider(LocalGatewayBottomPadding provides dynamicBottomPadding)`，子页面无需硬编码 `Spacer`，根据虚拟导航栏与手势条实时动态避让；
  - **内嵌表单无缝联动 (`isInlineEditorOpen`)**：内嵌规则与通道配置展开时自动隐去悬浮 Dock，底部避让边距平滑收缩至 16.dp，收起后自动恢复；
  - **系统 Insets 全面防御**：Compose 模式结合 `safeDrawing.only(Bottom)` 与悬浮边距；经典模式保持 `maxOf(nav, tappable, gestures)` 动态抬升，彻底解决小米、华为、OPPO、vivo、魅族等各种机型三键导航栏遮挡与全面屏黑边问题。

### 🔌 通道与远程控制增强 (Channels & Remote Control)
- **🤖 OneBot 11 (QQ) 协议鉴权与群/私聊分离 (`ChannelRegistry.kt` / `MultiChannelForwardWorker.kt` / `ChannelTestSender.kt`)**：
  - 支持 `Bearer` Token 鉴权头注入；
  - 支持根据目标 ID 格式智能分流或指定群聊（`/send_group_msg`）与私聊（`/send_private_msg`）；
  - 支持实例配置自定义超时与目标字段 `targetId`。
- **📧 网易 163 邮箱 RFC 2971 身份认证 (`EmailRemoteCommandPoller.kt` / `RemoteControlScreen.kt`)**：
  - 在 IMAP 客户端握手阶段注入标准 RFC 2971 ID 声明参数（`name`, `version`, `vendor`, `support-email`），彻底消除网易 163 邮箱 `Unsafe Login` 拦截与授权码报错；
  - 远程控制配置页新增网易 163 与 QQ 邮箱快捷预设 Chip。
- **💬 自动回复闭环增强 (`AutoReplyProcessor.kt` / `SmsSendModels.kt`)**：
  - 自动回复触发发送后，通过 `MessagingUtils` 完整记录写入系统短信 Provider 与应用会话，实现大盘与会话流统一。
- **🏷️ 自定义双卡槽名称 (`ChannelHubScreen.kt`)**：
  - 支持用户在通道中心为 SIM1 与 SIM2 自定义卡槽备注名称，转发模板与诊断展示均可自动显示用户自定义别名。
- **📶 彻底修复短信对话窗口卡号选择消失缺陷 (`ThreadActivity.kt`)**：
  - 解除卡号选择按钮对通讯录规范化号码的强行阻断依赖（彻底消除 `if (numbers.isEmpty()) return` 误杀）；
  - 增加联系人号码、Intent 参数、会话存留号码与历史消息发件人的多重回退保障；
  - 修复会话缓存复用（`canReuseLoadedThread`）及切后台返回前台（`onResume`）漏调初始化的问题，确保陌生人、验证码短号、服务号等任意会话下双卡切换图标 100% 保持可见与可切换。

### 🛠️ 特权双引擎 (Root / Shizuku 免 Root 联动) 与厂商兼容
- **🛡️ 落地特权运行双引擎架构 (`RootEnhancementManager.kt` / `ShizukuEnhancementManager.kt` / `ChannelHubScreen.kt`)**：
  - **🚀 Root 一键强制修复**：支持在拥有 su 权限的设备上一键静默绑定 SMS Role、写入系统底层短信路由、放行 WRITE_SMS / RECEIVE_SMS / RUN_ANY_IN_BACKGROUND 并注入系统 Doze 电池白名单，附带全流程只读检测与状态回显；
  - **⚡ Shizuku 免 Root 联动支持**：通过集成 Shizuku 官方 SDK（ADB 级进程 Binder 调用），普通用户仅需开启 Android 11+「无线调试」即可免 Root 享受一键静默授权默认短信与核心权限；
  - **📊 双引擎态势感知面板**：在通道高级设置中实时展示 Root (uid=0) 与 Shizuku 客户端/服务状态，提供一键检测、授权申请、强制修复与底层只读诊断报告。
- **📱 魅族 / Flyme / ColorOS 厂商白名单引导 (`DeviceCompatHelper.kt` / `DeviceCompatibilityActivity.kt`)**：
  - 新增魅族与 Flyme 专用的后台运行、自启动和智能拦截绕过指引与一键跳转；
  - 完善 ColorOS、华为等机型自启动与省电策略诊断。

## [1.1.9] - 2026-09-17

### 🚀 新增通道与模板变量 (New Channels & Variables)
- **🎈 方糖 Server酱³ 原生接入 (`ForwardingChannels.kt` / `MultiChannelForwardWorker.kt`)**：
  - 新增 `serverchan3` 专用推送通道，注册于全局通道目录与测试器；
  - 自动依据用户填写的 SendKey（如 `sctp123456t...`）提取 UID，直接对接官方网关 `https://<uid>.push.ft07.com/send/<sendkey>.send`；
  - 支持免后台厂商通道推送（小米 MiPush、华为 Push Kit、OPPO、vivo、iOS、Google FCM 等），无常驻后台更省电。
- **📥 自定义 Webhook 增加接收卡槽号码 `{receiver}` (`WebhookTemplateRenderer.kt`)**：
  - 请求体与 URL 占位符支持 `{receiver}`、`[receiver]`、`{{receiver}}` 提取接收短信的本机号码（无卡号时优雅回退为卡槽别名）；
  - 区分 `{sim_slot}`（纯卡槽标识，如 `SIM1`）与 `{sim}`（完整运营商描述，如 `SIM2 · 中国移动`）；
  - 全面支持单双大括号与中括号、大小写不敏感，并兼容 `content -> msg`、`sender -> from` 等别名映射。

### ⚙️ 高级转发与任务调度 (Advanced Forwarding & Scheduling)
- **📖 转发即标记为已读 (`MultiForwardConfig.kt` / `MultiChannelForwardWorker.kt`)**：
  - 在「通道」顶部「⚙️ 转发设置」中增加「转发成功后标记为已读」开关；
  - 短信经由规则成功转发到所有配置通道后，自动更新系统短信 Provider（`read = 1`）与本地 Room 数据库，并同步清除系统状态栏通知。
- **⏱️ 延时后台转发任务 (`MultiForwardConfig.kt` / `MultiChannelForwardWorker.kt`)**：
  - 在通道高级设置中提供延时任务配置（关闭时隐藏，开启可调节 1~60 秒滑块，默认 5 秒）；
  - 规避 WorkManager 同时调用 `.setExpedited()` 与 `.setInitialDelay()` 导致的系统级崩溃，实现平滑延时防瞬时风控。
- **🛡️ 前台保活服务启停与隐藏通知引导 (`OperationsScreen.kt` / `SmsKeepAliveService.kt`)**：
  - 在「运维诊断」的后台运行卡片中提供「前台保活服务」开关，停用时立即释放 Service 常驻，完全依赖 WorkManager 调度；
  - 提供「隐藏保活通知图标」一键直达系统通知渠道（`sms_background_service`），支持用户在系统层设为静音/最小化隐藏图标。

### 📱 界面与系统导航栏适配 (System Insets & Adaptive UI)
- **📐 三键虚拟导航与全面屏自适应 (`MainActivity.kt` / `GatewayApp.kt`)**：
  - 启用 `WindowCompat.setDecorFitsSystemWindows(window, false)` 与全透明 Scrim；
  - 底部浮动胶囊 Dock 栏与一级/二级所有滚动页面（通道、控制台、会话、运维、规则、来电、电量、通知等）动态计算 `WindowInsets.navigationBars`；
  - 全面屏手势导航下紧贴底边（0 冗余留白），三键虚拟导航下自动依据虚拟按键高度向上抬升，底栏内容不被遮挡；
  - 全工程所有对话框（实例编辑、通道教程、转发设置、通道/应用选择器等）补齐 `Modifier.navigationBarsPadding()`，确保底部「确定/取消」按钮永不被虚拟导航栏遮挡。

### 📝 通知转发自定义模板 (Notification Forwarding)
- **🏷️ 自定义消息模板与快捷插值 (`NotificationForwardConfig.kt` / `EmbeddedFeatureSettings.kt`)**：
  - 支持 `{{APP_NAME}}`、`{{TITLE}}`、`{{CONTENT}}`、`{{TIME}}`、`{{PACKAGE}}` 变量自定义通知正文排版；
  - 提供一键点击插入变量胶囊与恢复默认模板功能，真实通知转发与模拟测试统一渲染。


## [1.1.8] - 2026-09-13

### 🛡️ 安全性与凭据防丢失 (Security & Reliability)

- **🔐 凭据存储彻底消除启发式误判清空 (`MultiForwardConfig.kt`)**：
  - 彻底废除老版本基于 Base64 长度启发式判定密文机制，严格统一采用 `v1:` 版本前缀识别；
  - 彻底解决老用户升级后，钉钉群机器人加签密钥 (`SEC...` 46位)、企业微信应用凭据 (`corpsecret` 43位)、SHA-256 密钥（64位）等明文被误判为密文解密失败而静默置空的严重缺陷；
  - 新增凭据健康感知状态 (`CredentialHealth.kt`) 与全覆盖单元测试保障。
- **🚫 远程发信号码白名单防绕过加固 (`RemoteCommandProcessor.kt` / `NumberMatcher.kt`)**：
  - 新增标准 E.164 归一化双向匹配工具，支持国际区号 (`+86` / `0086` / 短划线 / 空格) 智能规范化处理；
  - 彻底阻断因白名单配置格式与来信/指令来源号码格式不一致引发的鉴权绕过或鉴权误拒漏洞。

### ⚡ 转发链路与稳定性加固 (Forwarding & Engine)

- **🛑 未知号码拦截与规则过滤兜底防漏 (`IncomingSmsService.kt` / `SmsRecoveryWorker.kt`)**：
  - 当短信被主链路拦截（如开启未知号码防骚扰拦截 `blockUnknownNumbers` 或命中黑名单规则）时，显式写入 `system` 拦截状态记录；
  - 彻底防止后台重试补偿 Worker (`SmsRecoveryWorker`) 将主链路明确拦截的短信当作未转发消息重新捞起并误发。
- **🎯 转发规则多实例精准匹配分流修复 (`IncomingSmsService.kt`)**：
  - 修复极简/完整转发链路中多实例与渠道类型 `&&` 匹配导致的实例过滤失效，支持用户针对不同规则精准分流至指定通道实例。
- **💾 数据库损坏降级保护与现场自愈 (`MessagesDatabase.kt` / `DatabaseHealth.kt`)**：
  - 引入数据库健康检测与多层级降级容灾链（磁盘库 → 现场保留备份 → 空库重建 → 内存库兜底），防止因数据库文件损坏导致 App 陷入启动崩溃死循环；
  - 增加数据库恢复状态通知引导与后台预热机制。
- **🚀 冷启动主线程解耦与原子持久化校验 (`App.kt` / `RemoteSourceRepository.kt`)**：
  - 将通道与远程控制数据源预热迁入 `Dispatchers.IO` 后台协程，消除启动时的主线程阻塞与卡顿；
  - 远程源与通道删除操作增加原子持久化成功状态校验，确保内存与磁盘数据严格一致。

### 🎨 界面与用户交互体验升级 (UX & Compose)

- **⌨️ 输入法输入抖动根治 (`ChannelHubScreen.kt`)**：
  - 在通道实例配置弹窗与所有关键输入界面接入 `Modifier.imePadding()`，消除软键盘呼出与按键输入时窗口反复重绘引发的剧烈上下抖动；
  - 优化 Header 与 Webhook 模板输入框的键盘类型配置。
- **📱 规则编辑器 25 变量精简重构 (`RuleEditorScreen.kt` / `RuleStudioScreen.kt`)**：
  - 针对用户反馈“规则页面过长”痛点，将散落平铺的 25 个变量候选 Chips 重构为 **4 列紧凑网格** 排版；
  - 采用简明清晰的中文直观标签（来源号码、来源姓名、短信内容、验证码、卡槽、电量、当前时间等），大幅缩减界面高度，提升配置效率。

---

## [1.1.7] - 2026-09-09

### 🌟 核心新特性与重大升级 (Major Features)

- **💬 企业微信智能机器人官方长连接支持 (WeCom WebSocket Bot Stream)**：
  - 基于腾讯企业微信官方 SDK (`aibot-node-sdk`) 规范，在 Kotlin 端原生移植 WebSocket 全双工长连接；
  - **免公网 IP / 免配置回调 URL**：通过官方长连接通道 `wss://openapis.work.weixin.qq.com/aibot-stream`，凭借 `bot_id` 与 `secret` 即可接入；
  - **双向发信与原路回执**：支持解析 `aibot_msg_callback` 指令并触发备用机发信；支持通过 `aibot_respond_msg`（带 `req_id`）快速应答与 `aibot_send_msg` 异步定向推送，实现原路精准回执；
  - **白名单与连接保活自愈**：内置 30 秒官方心跳保活机制与网络抖动断线自愈重连，支持 UserID / ChatID 权限校验，并由 `RemoteSourceRuntimeManager` 和常驻服务全生命周期托管；
  - **🔄 远程渠道与转发通道自动联动生成**：在「远程控制」中配置企业微信智能机器人后，系统自动在「转发通道」中同步生成「企业微信智能机器人 (长连接)」通道实例，自带独立启闭 Switch，无需推送时可自由关闭，且开关状态被持久化保护，不影响远程发信。

### 🌟 改进与问题修复 (Improvements & Fixes)

- **🔇 远程发信（企业微信/钉钉/飞书/TG/WS）双重回执智能去重与防重闭环 (`RemoteControlReceipt.kt`)**：
  - 彻底解决在机器人会话内发信时，由于同时配置了群 Webhook 机器人导致群内收到两条重复回执卡片的问题；
  - 架构级优先派发原路会话回执（Direct Session Reply），成功送达后自动屏蔽向同平台普通 Webhook 机器人的冗余派发，同时保留向邮箱、Bark、PushPlus 等异构备份通道的正常派发。
- **⚡ 飞书 Stream 长连接稳定性加固与凭证清洗**：
  - 强制对 `appId` 与 `appSecret` 进行首尾空白符过滤清洗，避免复制带入不可见空格导致飞书网关拒绝；
  - 增加对运行时配置热重载的主动识别，消除重载时偶现的 `websocket client closed` 误报为连接失败；
  - 补充关键鉴权错误码（如 `1000040346`）的清晰中文引导。
- **📖 钉钉与飞书机器人配置全指南与端差异指引**：
  - 在 `README.md` 及 App 内部设置界面（飞书/钉钉群机器人与远程控制页）新增显眼的配置指引卡片；
  - 重点提示：飞书与钉钉移动端默认隐藏了「群自定义机器人」入口，必须在电脑端（PC / Mac 桌面端）群设置中添加并获取 Webhook 地址；
  - 明确区分「群自定义机器人（单向短信推送）」与「开放平台自建应用（双向远程控制发信）」的使用场景与配置要点；
  - 明确强调飞书长连接必须在【事件配置】中订阅 `im.message.receive_v1` 事件，切勿选成【回调配置】。
- **🐞 飞书远程发信群聊 @机器人 指令解析修复**：
  - 修复飞书群聊中 `@机器人 /发信 ...` 时，飞书消息自带 `@_user_1` 占位符导致前缀匹配失败、指令被静默吞掉的缺陷；
  - 在 `FeishuStreamClient` 与 `RemoteCommandProcessor` 中增强前导 `@` 占位符的智能清洗与容错剥离，并在回复失败时输出详细错误日志。

## [1.1.6] - 2026-09-08

### 🌟 核心新特性与重大升级 (Major Features)

- **🔔 旁路通知栏消息监听与全渠道转发 (`NotificationForwardListenerService`)**：
  - **无侵入纯旁路监听**：基于 Android 原生 `NotificationListenerService` 架构开发，监听微信、QQ、支付宝、钉钉、飞书、云闪付及任意第三方 App 弹出的状态栏通知；
  - **白名单与预设常用 App**：预设 9 款高频常用 App（微信、QQ、支付宝等），支持用户在控制台中一键勾选常用应用，或直接输入自定义包名；
  - **多维防轰炸与高频防抖**：内置 5 秒时间窗口内容指纹防抖（包名 + 标题 + 正文），避免即时通讯软件高频刷屏造成通知轰炸；
  - **智能缓存与自身循环阻断**：严格过滤自身应用发出的通知，彻底杜绝转发自身提示造成的死循环；内置 500 条 LRU 缓存避免频繁 IPC 读取；
  - **独立控制面板与通道绑定**：在通道中心顶部新增「🔔 通知转发」标签页，提供权限状态检测、一键去系统授权、常驻通知智能过滤、目标通道绑定以及「🧪 发送模拟通知测试」。

- **🚀 经典版 / 开发版双 UI 引擎无缝切换 (Dual-UI Engine)**：
  - **经典极简原生版**：保留极致轻量流畅的经典短信列表和设置页，占用极低内存；
  - **开发版工作台 (SMS Gateway)**：基于 Jetpack Compose 构建的 5-Tab 运维级控制台（大盘监控、信息中心、通道枢纽、规则中心、设置）；
  - **首页显式快捷入口**：在经典版首页右上角常驻绿色胶囊按钮 **`🚀 开发版`**，在开发版工作台顶部常驻 **`📱 经典版`**，用户可随时秒级双向无缝切换，偏好配置持久化保存。

- **🎛️ 现代化 Compose 架构全面重构 (Modern Jetpack Compose UI)**：
  - 全面淘汰老旧繁琐的传统 XML 布局与分散 Activity，重构为高度组件化、响应式的 Jetpack Compose 现代化界面；
  - **全新通道管理枢纽 (`ChannelHubScreen`)**：支持全渠道卡片式管理、多类型实时过滤、健康状态呼吸灯与连接诊断；
  - **全新远程控制控制台 (`RemoteControlScreen`)**：支持国内推荐（钉钉/飞书）、专业接入（WebSocket）、应急备用（邮箱/短信）及海外渠道的分组流式交互。

- **🎨 可视化规则工作室 V2 (Rule Studio & Targeted Dispatch)**：
  - **条件与动作彻底解耦**：支持单条规则绑定任意多个目标通道实例，实现“一条短信同时抄送多端”或“根据发信人/卡槽定向精准分流”；
  - **多维组合过滤**：同时支持卡槽（SIM 1/2）、发信人号码前缀/通配符、关键词包含与高级正则表达式；
  - **动态正则替换 (`RegexReplacementList`)**：支持在转发前对短信文本进行局部正则清洗、敏感信息脱敏与格式重组；
  - **内置实时调试沙箱 (`RuleTestSection`)**：支持在界面直接输入模拟短信，毫秒级验证规则匹配度与最终渲染效果。

- **🛡️ 远程控制安全收敛与六大标准免公网协议 (Remote Control Matrix)**：
  - 彻底下线存在安全隐患的外部中继广播与旧版注入代码，收敛为 6 种标准安全的双向通信协议：
    1. **钉钉 Stream 长连接**：免公网 IP、免内网穿透，官方 Stream 协议全双工指令下发；
    2. **飞书长连接**：飞书企业自建应用官方 WebSocket 协议，原生安全长连；
    3. **双向 WebSocket 客户端**：支持连接用户自建服务，支持自定义 Token 认证与自签名证书信任；
    4. **邮箱 IMAP 轮询收信**：基于标准 IMAP 协议拉取指令，支持 SSL 993 及 STARTTLS，强制拒绝明文登录；
    5. **Telegram Bot 长轮询**：支持自定义反代 API 地址及 ChatID / UserID 白名单鉴权；
    6. **白名单应急短信指令**：无网环境或备用机断网时的本地自愈与指令控制。
  - **闭环原路回执**：远程发信完成后，严格通过 `sourceInstanceId` 靶向回传给原发起人，禁止跨实例回退。

- **🔐 硬件级敏感凭据加密存储 (AndroidKeyStore AES-GCM)**：
  - 所有通道与远程来源的敏感字段（如 AppSecret、Bot Token、邮箱密码等）全面接入 AndroidKeyStore 硬件加密，以 `ENC:` 前缀密文持久化存储，手机丢失或 root 环境下亦无法被逆向嗅探。

- **🔑 XXPermissions 现代化权限网关集成 (`XXPermissionGateway`)**：
  - 接入成熟的 XXPermissions 框架，统一接管 SMS 收发、通知、电池优化、无障碍与通话状态等全部危险权限申请，深度兼容 Android 12~15 及 HyperOS、ColorOS、OriginOS 等品牌系统。

---

### 🛡️ 底层架构加固与并发安全治理 (Architectural Hardening)

- **⚡ 远程仓库死锁彻底清零 (`RemoteSourceRepository.kt`)**：
  - 彻底解除 Repository 锁与 RuntimeManager 锁的反向依赖，将所有运行时通知移至数据库同步块外执行，完全粉碎 AB-BA 死锁闭环；
  - 数据读取-修改-持久化保持全流程 `@Synchronized` 原子性，避免多线程并发修改导致快照覆盖或漏同步。
- **🛑 句柄生命周期与迟到回调隔离 (`RemoteSourceRuntimeManager.kt`)**：
  - 引入 `isHandleActive` 双重检查（`!isStopped && runningHandles[id] === handle`），基于引用一致性拦截旧连接停止过程中迟到触发的异常或状态变更，杜绝热重启时旧连接把新实例的 `READY` 覆盖为 `ERROR`；
  - 钉钉、飞书与 WebSocket 客户端在停止后全面拦截 `onClosed`、`onFailure` 及消息队列消费，杜绝越权处理历史指令。
- **🧹 网络连接无条件断开保障 (`HttpConnectionScope.withDisconnect`)**：
  - 封装内联泛型扩展函数，确保底层 `HttpURLConnection` 无论在正常返回、I/O 超时还是断言抛错时，均在 `finally` 块中 100% 执行 `disconnect()`，彻底杜绝底层 Socket 泄漏与连接池枯竭。
- **🔒 Webhook 模板单次单遍渲染 (`WebhookTemplateRenderer.kt`)**：
  - 采用单遍正则扫描，短信正文中的 `[time]`、`[from]`、`[sim]` 等字符绝不会被二次递归展开，彻底封堵模板二次注入漏洞；
  - 优化 GET 请求 URL 拼接（`WebhookRequestUrl.kt`），确保参数精确追加在 `#` 锚点前，智能保留原有查询参数与编码格式。
- **🔋 低电量提醒状态机与容量计算加固 (`LowBatteryCheckWorker.kt`)**：
  - 即使所有通道均处于停用状态，只要电量回升至阈值以上即可强制复位已提醒状态，解决重新启用通道后不报警问题；
  - 增加对电池 `scale <= 0` 异常刻度的防御，防除零崩溃，计算过程全面转为 Long 防溢出；
  - 每次低电量事件生成独立 UUID 任务标识，避免历史任务去重误伤。
- **🚨 开机与系统广播安全性拦截 (`RescheduleAlarmsReceiver.kt`)**：
  - 导出接收器显式限制只处理系统注册的标准系统 Action（开机、应用覆盖升级、时间及时区变更），拦截外部恶意广播触发高负载调度；
  - 广播自愈中安全加入 `NotificationForwardListenerService.rebindService`，并在后台线程结合 `config.enabled` 与 `runCatching` 执行，零主线程卡死风险。
- **⏱️ 全通道底层网络显式超时加固 (`MultiChannelForwardWorker.kt` & `ChannelTestSender.kt`)**：
  - 为所有底层的 Raw Socket、SMTP 邮件协议及 HTTP 请求增加 8~12 秒显式连接超时与读超时（`connect(InetSocketAddress, timeout)`）；
  - 彻底杜绝弱网、飞行模式或路由黑洞下底层连接无限挂起导致后台线程池卡死耗尽的隐患。

---

### 🐛 细节优化与 Bug 修复 (Bug Fixes & Polish)

- **SMTP 邮件 STARTTLS 自动适配**：修复多实例邮件通道中端口 587 错误硬编码 SSL 导致的握手中断问题，智能支持 STARTTLS / SSL 协议自适应；并在单通道测试器中对齐全套邮件鉴权逻辑；
- **通道群组实例测试支持**：单通道测试器深度支持 `CHANNEL_GROUP`，允许在多实例控制台中一键递归分发测试，并提供防循环调用与成员有效性校验；
- **通知消息格式防篡改**：在通知转发与模拟测试入队中传递 `bodyAlreadyRendered = true`，防止短信模板对通知内容进行二次包裹；
- **全通道单测逻辑对齐**：彻底清理旧版测试器中的冗余分支与未解析引用，全面对齐 19 大通道多实例调度架构；
- **CI/CD 自动化构建工作流增强 (`build-custom-apk.yml`)**：新增对 `master` 分支推送的自动触发支持，构建完成后自动签名并发布 GitHub Release APK 安装包；
- **Gotify 测试逻辑对齐**：测试发送与正式发送统一使用 `id > 0` 校验响应，并对 Token 执行空格修剪；
- **Bark & ntfy 凭据防呆**：对输入的服务器地址和 DeviceKey / Token 自动进行前后空格修剪，防止误输入空格导致推送失败；
- **HTTP 业务码防伪装**：JSON 转换失败时改用 `_httpStatus` 字段记录底层状态码，防止将非 JSON 的 HTTP 200 响应误判为业务层 `code: 200` 成功；
- **通道编辑数据防丢**：保存通道实例时自动保留 UI 未展示的高级字段；已有邮箱端口（如 587/25）不再被强制改成 465；QQ 切换模式时自动清理互斥的旧凭据；同类型重复点击下拉菜单不再清空输入；
- **测试配置快照联动**：通道测试点击时抓取参数快照，参数被再次修改后旧成功提示自动失效，避免误导用户；
- **提醒通道选择弹窗优化**：来电、电量、心跳通道选择弹窗中明确提示已失效的删除通道，仅在用户点击“确定”时清理，停用但存在的通道予以安全保留；
- **定时闹钟平滑降级**：当系统未授予精准闹钟权限时，自动平滑回退至非精准系统空闲闹钟，避免 Android 14+ 抛错崩溃。

---

## [1.1.5] - 2026-09-03

### 🌟 核心新特性与重大升级 (Major Features)

- **🔀 多渠道多实例池与靶向规则分流体系 (Multi-Instance Channel Hub & Targeted Routing)**：
  - 彻底打破单渠道仅能配置单个 Webhook/Bot 的限制，支持用户创建任意数量的独立渠道实例（如：研发企微群、运维钉钉群、告警飞书群等）；
  - **靶向规则定向分流**：转发规则升级支持 `targetInstanceIds` 属性，支持根据发信人、关键词将不同业务短信精准分流推送到指定群组/机器人，实现企业级多群多租户分流。

- **⚡ 免 Root 验证码自动填充引擎 (Accessibility Autofill Engine)**：
  - 基于 Android 官方无障碍辅助服务（AccessibilityService）架构，无需 Root / Xposed 即可实现前台登录或验证界面的全自动验证码模拟输入；
  - **智能特征引擎**：集成 `VerificationCodeExtractor`，精准匹配银行、运营商（包括特殊表达如 `(验证密码)951332`、`【123456】` 等）的 4~8 位数字/字母验证码；
  - **自动提交与剪贴板兜底**：支持配置 500ms 延时自动点击「登录/提交/确定」按钮；对金融加密软键盘等特殊场景自动复制到剪贴板。

- **📋 任务栏通知一键快捷「复制」验证码 (Notification Quick Action)**：
  - 收到验证码类短信时，系统通知栏卡片最左侧首选位置智能渲染 **`[ 复制 ]`** 快捷按钮；
  - 点击后秒级将验证码写入系统剪贴板、弹出 Toast 确认并优雅消除通知。

- **🏝️ 屏幕顶部 5 秒悬浮验证码胶囊 (Floating OTP Pill Overlay)**：
  - 基于 Android 原生 `WindowManager` 动态绘制深色毛玻璃轻量小胶囊（`[ 验证码 951332 · 点击复制 ]`）；
  - 收到短信后屏幕顶部即时弹出，支持单点一键秒级复制，无操作 5 秒后自动缩放淡出消失；
  - 在「验证码自动填充」设置中提供独立控制开关及悬浮窗权限一键引导。

- **💓 定时心跳与系统状态保活上报 (Scheduled Device Health Heartbeat)**：
  - 新增 `HeartbeatConfig` 与 `HeartbeatWorker`（支持 1~24 小时自定义周期）；
  - 定期自动抓取备用机电池电量/充电状态、Wi-Fi/移动数据网络连接、双卡卡槽状态及系统开机时长，秒级推送到所有启用的转发渠道，让用户随时掌握无人值守备用机存活状态。

- **📞 未接来电与通话状态实时转发 (Missed Call & Call State Forwarding)**：
  - 新增 `CallStateReceiver` 纯本地电话状态广播监听器与 `CallForwardingSettingsActivity` 设置界面；
  - 备用机产生未接来电（或通话结束）时，自动抓取来电人、通讯录姓名、卡槽（SIM1/SIM2）、响铃时长，秒级推送至已配好的全部转发渠道。

- **🎭 转发内容「隐私数据正则脱敏/掩码」 (Privacy Data Masking)**：
  - 新增 `PrivacyDataMasker` 纯本地脱敏引擎与全局/规则独立控制开关；
  - 自动对转发消息中的手机号 (`138****1234`)、身份证号 (`110101********1234`)、银行卡号 (`6222 **** **** 1234`) 进行精准正则掩码，杜绝群聊推送信安泄露。

- **⏰ 转发规则生效时段与时间窗口控制 (Time-Window & Active Days Rule Control)**：
  - `ForwardingRule` 实体升级支持 `timeStart`、`timeEnd` 与 `activeDays`（工作日/周末/自定义）；
  - 规则匹配引擎自动校验系统时间与星期，支持“工作日 09:00~18:00 转发至企业微信，其余时段静默或转推 Bark”等精细化分流控制。

- **📱 双卡（SIM 1 / SIM 2）自定义别名全链路覆盖 (Custom SIM Labels Full-Coverage)**：
  - 支持用户为卡 1 / 卡 2 配置个性化别名（如：`卡1-工作主卡`、`卡2-副卡流量`）；
  - 全链路覆盖：短信多渠道转发、消息模板变量 `{{SIM_SLOT}}`、未接来电推送均自动展示自定义卡槽名称。

- **📡 远程控制渠道矩阵重磅扩展至 8 大全渠道 (Remote Command Hub)**：
  - **✈️ Telegram Bot 远程控制**：基于官方 Bot API 的 `getUpdates` 长轮询架构，支持国内自定义 API 反代 Host，支持 ChatID / UserID 白名单与 `message_id` 去重，发信结果原路直接回复。
  - **🔌 WebSocket 全双工远程控制**：建立与用户自建服务端/网关的长连接，支持 Auth Token 鉴权，支持服务器主动下发 `send_sms` 指令载荷（指定卡槽、目标号码、内容），发信结果与回执通过同一连接实时主动上推。
  - **🐧 QQ 远程控制 (OneBot 11)**：支持对接 OneBot 11 / NapCat / LLOneBot 标准 WebSocket 协议，监听 QQ 私聊与群聊消息；支持 QQ 号/群号白名单与「群聊必须 @机器人」触发开关，发信结果原路回复。
  - **🔄 全渠道闭环回执直连上报**：远程指令下发发信完成后，除推送至全局已启用的转发渠道外，特设**原路直接回执响应**（Telegram / WebSocket / QQ），实现指令发起方秒级接收发送状态与送达结果。

---

### 🛡️ 底层架构与稳定性深度加固 (Deep Architectural Hardening)

- **⚡ 内存环形日志 O(N) 遍历降维至 O(1) (`RingBufferLogManager.kt`)**：
  - 原 `ConcurrentLinkedQueue.size` 每次打日志全量遍历 1000 个节点，产生不可忽视的 CPU/电池损耗；升级为 `AtomicInteger` 无锁原子计数器，将容量淘汰开销彻底降为 **$O(1)$**，大幅提升后台常驻省电性能。
- **🛡️ AndroidKeyStore 硬件加密密钥自动故障自愈 (`MultiForwardConfig.kt`)**：
  - 针对 Android 系统升级或修改锁屏密码可能导致 KeyStore 密钥永久失效的隐患，增加异常捕获与 `deleteEntry` 自动清理重建机制，杜绝凭据加解密模块陷入永久瘫痪。
- **📱 未接来电广播 `goAsync` 与进程被杀状态持久化 (`CallStateReceiver.kt`)**：
  - 采用 `goAsync()` 将多渠道入队从广播主线程剥离至 IO 协程并发执行；状态机改用 SharedPreferences 暂态持久化，彻底解决响铃期间备用机进程被杀导致状态丢失的漏洞。
- **🚀 转发历史存储全面异步化 (`ForwardingHistoryStore.kt`)**：
  - 将所有的同步阻塞式 `.commit()` 全量升级为异步 `.apply()`，彻底杜绝多通道并发转发时触发 BroadcastReceiver / UI 主线程 ANR 卡死的风险。
- **📦 WorkManager 10KB 载荷预算安全截断 (`MultiChannelForwardWorker.kt`)**：
  - 针对极端超长短信/彩信，在序列化入队前设置 4000 字符安全防御截断，彻底消除超过 Android WorkManager 10KB Data 限制引发崩溃的风险。
- **🔋 低电量阈值下调漏提醒修复 (`LowBatterySettingsActivity.kt`)**：
  - 用户滑动条调低阈值时自动重置 `lowBatteryLastNotifiedLevel = -1`，修复由此导致的低阈值不触发提醒 Bug。
- **🔍 异常与越界防御全面固化**：
  - 修复 `Context.kt` 会话索引 `.firstOrNull()` 安全防线，避免并发删除时的潜在越界；
  - 修复 `NumberFormatException` 解析风险，全量使用 `toLongOrNull() ?: 0L` 与 `toIntOrNull() ?: 0`；
  - 修复 `FloatingCodePillManager` 误调 `removeCallbacksAndMessages(null)` 隐患，改为只移除自身 Runnable。
- **📱 Android 12~15+ 系统合规加固**：
  - 为 `TransactionService` 显式标明 `android:exported="false"`，规范前台服务与广播权限声明。

---

### 🐛 社区真实反馈与特定机型专项排查修复 (Community Feedback Fixes)

- **📧 邮箱远程指令：RFC 2047 MIME 解码与 `<...>` 纯净邮箱正则提取 (`EmailRemoteCommandPoller.kt`)**：
  - 彻底解决 QQ 邮箱等邮件服务器返回带 MIME 编码的 `From` 头（形如 `["=?utf-8?B?...?=" <user@qq.com>]`）时被系统误判为“未授权发件人”的问题；
  - 增加主题与正文的 Base64 / Quoted-Printable 自动解码，让邮件发送的远程指令 100% 准确被识别。
- **🔌 钉钉 Stream 远程控制：增加 TCP/WebSocket Ping-Pong 心跳保活与智能退避重连 (`DingTalkStreamClient.kt`)**：
  - 注入 `20s` 原生心跳保活帧，防止被基站与路由器 NAT 超时掐断；
  - 针对 `Software caused connection abort` 增加智能排障指引日志，引导用户在钉钉开发者后台勾选 **【Stream 模式】** 并排查多端重复登录。
- **💬 企业微信远程控制：去重降噪与提示完善 (`WeComRemoteControlService.kt`)**：
  - 消除每分钟重复打印守护日志刷屏现象，明确提示企业微信接收指令需配置回调服务器，推荐免公网全双工场景优先使用钉钉/飞书 Stream 或 Telegram。
- **🚨 ColorOS / HyperOS / OriginOS 后台发信 5 秒倒计时弹窗拦截排查指引 (`DeviceCompatHelper.kt`)**：
  - 补充针对 OPPO / 小米 / vivo 系统自带「恶意扣费保护 / 后台发送短信拦截」的自检方案（建议设为默认短信应用，或在系统权限中将「发送短信」设为「始终允许」）。

---

## [1.1.4] - 2026-09-02

### 🌟 核心新特性与重大升级 (Major Features)
- **📡 远程控制发信渠道矩阵全面扩充 (Remote SMS Command Hub)**：
  - **🕊️ 飞书 Stream 远程控制**：基于飞书官方 OpenAPI WebSocket 长连接模式（无需公网 IP），订阅机器人消息事件，实时接收 `/发信 [SIM1|SIM2|默认] 目标号码 内容` 指令并调度发信。
  - **💬 企业微信自建应用远程控制**：支持企业微信应用凭证（CorpID / AgentID / Secret）与指定成员 UserID 白名单安全鉴权，安全管控远程发信权限。
  - **📧 邮箱 IMAP/SSL 远程控制**：支持通过 IMAP4/SSL 协议监听收件箱，支持发件人邮箱白名单校验，从主题或正文提取指令后调用本地 SIM 卡发信，发信后自动标记已读防止重复执行。
  - **🎛️ 远程控制中枢升级**：在「设置 → 远程控制」中集中提供短信、钉钉 Stream、飞书 Stream、企业微信应用、邮箱 5 大渠道的独立配置入口、状态指示灯、实时测试与执行日志查看。
- **🛡️ 全链路 4 大长连接服务保活与自愈守护**：
  - 在应用冷启动 (`MainActivity`) 与系统重启广播 (`RescheduleAlarmsReceiver`) 中注册全套远程长连接与轮询前台服务自愈链路。

### 🐛 问题修复与视觉调优 (Fixed & Improved)
- **🎨 彻底消除 Android 10+ 底部手势区域白色蒙层 (System Scrim Fix)**：
  - 彻底解决 Android 10（API 29+）启用了深色手势条后由系统底层 SurfaceFlinger 强行盖上的半透明白色保护蒙层（Scrim）；
  - 针对对话详情页设置 `enforceNavigationBarContrast = false`，窗口背景与根布局统一采用 `#F8FAFC`，实现纯净通透背景。
- **📐 会话底部输入栏悬浮间距微调**：
  - 优化输入框底栏内边距（`paddingBottom="10dp"`）与会话列表底部垫高高度（`56dp`），彻底解决多余空白与遮挡问题。

---

## [1.1.3] - 2026-08-31

### 🌟 核心新特性与重大升级 (Major Features)
- **🤖 智能防对轰「短信自动回复」引擎 (Smart Anti-Loop Auto-Reply)**：
  - 支持按发件人号码过滤、关键词/排除词过滤、指定卡槽发信；
  - **自由冷却周期**：支持 **1 分钟到任意天数**（如 1 分钟、10 分钟、24 小时、不限制）自由自定义，每条规则独立配置；
  - **4 重防对轰熔断保护**：同号独立冷却 + 0~60 秒模拟真人发信延迟 + 单日上限全局熔断 + 回执实时上报，彻底告别机器人对轰死循环扣话费！
  - 经典版（设置 → 功能 → 短信自动回复）与开发版（规则工坊卡片）双入口支持。
- **🛡️ 接收链路双广播容灾降级 (Dual Broadcast Fallback)**：
  - 接入 `SMS_DELIVER`（默认应用模式）与 `SMS_RECEIVED`（非默认模式）双广播链路，配合全局 SHA-256 指纹防重环，非默认短信应用状态下亦能 100% 兜底接收转发且零重复。
- **🔑 自定义模板 `{{CODE}}` 修复与 18 大全能变量 (Message Template)**：
  - 彻底修复自定义模板中 `{{CODE}}` 验证码未在发信时被调用的问题；
  - 全量扩展支持 18 大变量（`{{CODE}}`、`{{FROM}}`、`{{CONTACT_NAME}}`、`{{SMS}}`、`{{RECEIVE_TIME}}`、`{{DATE_YMD}}`、`{{SIM_SLOT}}`、`{{DEVICE_BRAND}}`、`{{BATTERY_INFO}}`、`{{NET_TYPE}}`、`{{IP_LIST}}` 等）。
- **📦 配置与规则一键备份 / 迁移 (`ConfigBackupHelper`)**：
  - 支持将 12 大通道凭据、智能规则、消息模板一键导出为结构化 JSON 文件并支持换机快速导入。
- **📡 远程发信口令自定义**：
  - 支持用户在设置中自定义远程发信暗号前缀，原生支持 `/短信发送`、`/发信`、`/发短信`、`#发信` 等多重别名。

### 🐛 问题修复与体验优化 (Fixed & Improved)
- **🎨 深色与暗黑模式深度固化**：
  - 新增全套 `res/values-night/colors.xml` 主题规范，彻底解决对话气泡、输入框与全局 Dialog 弹窗在深色模式下的白底白字与对比度问题。
- **✨ 权限引导全面温和化**：
  - 取消冷启动强行弹出系统默认短信拦截框的逻辑，经典版与开发版体验统一为轻量级无感启动，首页新增温和状态提示条。
- **📊 设备自检报告扩展**：
  - 权限自检报告现已覆盖自动回复与双广播容灾链路健康状态。

---

## [1.1.2] - 2026-08-28

### 🌟 核心与视觉重大重构 (Major Features & Visual Redesign)
- **全新悬浮式毛玻璃胶囊底部导航栏 (Floating Capsule Dock)**：
  - 废弃贴底式导航栏，升级为悬浮于屏幕下方的独立圆角胶囊 Dock（`RoundedCornerShape(36.dp)` + 柔和阴影 + 细微边框 + 高刷动态光斑）。
  - 列表底部统一垫高安全距离（`100.dp`），彻底解决滑动遮挡问题。
- **经典版与开发版全态数据双向互通 (Two-Way Real-time Sync)**：
  - 统一 PushPlus、微信测试号、钉钉、飞书、企业微信、QQ、邮件、Bark、Telegram、Gotify 等 15 大通道底层加密 Token 仓库与开关状态，两版任意切换数据 100% 实时同步。
- **消息模板全面升级与两版共享 (Unified Message Template & Sandbox)**：
  - 经典版「设置 -> 功能」正式加入「消息模板」独立入口，与开发版【规则】共用强大的模板工作台 `MessageTemplateActivity`。
  - 支持 5 大预设模式（紧凑/标准/详细/Emoji/自定义）、12 大变量一键插值与智能提取验证码实时预览沙箱。
- **对话时间戳与卡槽智能对齐**：
  - 重构 `item_thread_date_time` 与 `ThreadAdapter`，接收短信靠左对齐、发出短信靠右对齐，卡槽标识 `[1] / [2]` 始终固定在时间戳最前。
- **顶栏底色与沉浸融合**：
  - 开发版 5 大页面顶栏底色全面还原品牌深色背景，沉浸式状态栏与内容流无缝衔接。
- **通道测试数据实时入库大盘**：
  - `ChannelTestSender` 在线测试结果自动归档至 `ForwardingHistoryStore`，大盘页面切换前台自动触发实时刷新，测试记录立即可见。
- **通道卡片防挤压重构**：
  - 按钮精简为「测试」两字，配置固定安全宽度，长状态提示自动折行，彻底解决文字竖排挤压问题。

### 🐛 问题修复 (Fixed)
- **全工程反射与生命周期安全加固**：
  - 排查并重构回收站 (`RecycleBinConversationsActivity`)、主界面 (`MainActivity`)、对话页 (`ThreadActivity`) 的 EventBus 订阅结构，彻底杜绝低版本 Android 因反射 `PictureInPictureUiState` 导致的闪退。

---

## [1.1.1] - 2026-08-28

### 🏗️ 现代化网关底层架构与 Compose 基础 (Architecture & Clean Core)
- **Android 10+ 与华为/荣耀双卡订阅解析彻底重构**：
  - 重构底层 `SubscriptionResolver`，彻底解决各厂商在 Android 10 (Q) ~ Android 14 下的 SIM1/SIM2 绑定与发信权限兼容问题。
- **Outbox 离线事务队列系统 (`OutboxDispatcher`)**：
  - 构建基于 Room 数据库的事务型 Outbox 任务队列（PENDING / RETRY / FAILED），网络断开自动暂存，恢复后按指数退避策略自动恢复发送。
- **Recovery 自动补偿与状态自愈引擎 (`RecoveryEngine`)**：
  - 引入后台周期性巡检与自愈补偿机制，杜绝偶发性漏发与状态丢失。
- **开发版 5 大核心工作台架构奠定**：
  - 全面引入 Jetpack Compose，搭建【信息】、【大盘】、【规则】、【通道】、【运维】5 大业务模块架构与内存环形日志缓冲区（`RingBufferLogManager`）。

---

## [1.1.0] - 2026-08-27

### 🌟 新增功能 (Added)
- **新增 4 大高价值原生推送通道（借鉴 message-pusher 优秀方案）**：
  - 🟢 **微信测试号 (WeChat Test Account)**：个人无需企业资质，通过微信官方公众号模板消息直推个人微信，支持置顶且不折叠。
  - ✈️ **Telegram Bot**：支持富文本 Markdown 排版、图片与极速推送，内置支持自定义 API 反代 Host 解决国内网络限制。
  - 🌐 **自定义通用 Webhook**：支持 GET/POST/PUT/PATCH 请求方法、自定义请求头 (Headers) 与动态 Body 模板变量（`{{TITLE}}`、`{{CONTENT}}`、`{{FROM}}`、`{{SMS}}`、`{{TIME}}`），无缝对接 message-pusher、Server 酱、PushDeer 及用户自建后端。
  - 🎮 **Discord Webhook**：在 Discord 频道内生成 Webhook 即可即时接收短信转发。
- **安全存储与多卡分流**：
  - 所有新通道密钥（AppSecret、Bot Token、Headers 等）均采用 Android Keystore AES-GCM 安全硬件加密存储。
  - 全量适配 SIM1/SIM2 卡槽规则分流引擎与设备低电量告警通知。

### 🐛 问题修复 (Fixed)
- **彻底解决 Android 10/11 闪退顽疾**：
  - 修复了华为 nova 5z、红米 9a 等 Android 10/11 机型上因 EventBus 反射扫描 Activity 继承树缺失 `PictureInPictureUiState` 类而引发 `NoClassDefFoundError` 崩溃的问题（关联 GitHub Issue [#20](https://github.com/2756826865/android-sms-forwarder/issues/20)）。
  - 重构为独立轻量监听器与全局 Throwable 双重兜底架构。
- **网络与接口容错增强**：
  - 修复了部分 Webhook 服务返回 HTTP 204 No Content 空响应时误判失败的问题。
  - 优化了网络异常与鉴权失败时的提示信息解析。

---


## [1.0.9] - 2026-08-26
### Added
- 全新的自定义转发模板系统，支持 {{FROM}}, {{SMS}}, {{RECEIVER_NUMBER}} 等 12 种动态标签。
- 自定义模板设置中增加快捷插入面板，提升配置效率。
- 首页及对话详情页增加下拉刷新（Swipe to Refresh）功能。

### Fixed
- **小米/HyperOS 深度兼容**：解决 10086 等服务号发送短信后气泡消失的顽疾。
- **MMS SMIL 容错**：修复部分彩信解析 XML 时导致的崩溃及日志堆栈堆积问题。
- **性能优化**：优化 getMessages 查询逻辑，大幅减少系统 Provider 的冗余访问。
- **资源泄露**：修复多处 Cursor 未关闭导致的内存与系统资源泄露。

### Changed
- 移除了冗余的黄页识别功能及数据库，应用体积减小约 0.5MB。
- 将所有数据库敏感操作迁移至后台线程，提升 UI 流畅度。


## [1.9.0] - 2026-07-12
### Added
- Added a group message format choice on the first group send ([#52])

### Changed
- Updated translations

### Fixed
- Partially fixed issue with sending MMS images ([#45])
- Fixed slow loading of the conversation list ([#234])

## [1.8.1] - 2026-07-09
### Changed
- Updated translations

### Fixed
- Fixed messages being sent to the wrong contact ([#615])
- Fixed incomplete message exports ([#713])
- Fixed crash when viewing older messages
- Other stability improvements

## [1.8.0] - 2026-01-30
### Added
- Added support for custom fonts
- Added "Copy number to clipboard" option inside chat overflow menu ([#651])

### Changed
- Improved multi-message copy formatting with timestamps and sender names
- Updated translations

### Fixed
- Fixed missing notifications in some cases ([#159])
- Fixed incorrect blocking of MMS messages in some rare cases ([#644])
- Fixed issue with importing alphanumeric blocked numbers ([#282])
- Fixed issue where scheduled messages were not sent after a reboot or app updates ([#641])

## [1.7.0] - 2025-12-16
### Added
- Ability to select and copy multiple text messages at once ([#600])

### Changed
- Updated translations

### Deprecated
- Deprecated the recycle bin feature ([#290])

### Fixed
- Fixed new conversation shortcut ([#416])
- Fixed blocking MMS messages from unknown numbers ([#610])

## [1.6.0] - 2025-10-29
### Changed
- Compatibility updates for Android 15 & 16
- Calling now works directly without launching dialpad ([#562])
- Search bar is now pinned to the top when scrolling
- Updated translations

### Fixed
- Fixed freezing when sending messages ([#574])

## [1.5.0] - 2025-10-18
### Added
- Unread badge count for conversations ([#177])

### Changed
- Optimized loading messages in conversations ([#234])
- Updated conversation item design to be more compact ([#376])
- Pin/unpin actions now always show as action buttons in the menu ([#561])
- Updated translations

### Fixed
- Fixed position reset when opening attachments in conversations ([#82])
- Fixed automatic scroll to searched message in conversations ([#350])
- Fixed non-standard text and avatar sizes in list items
- Fixed "Mark as read" not working in some cases ([#264])

## [1.4.0] - 2025-10-12
### Added
- Ability to save multiple attachments ([#75])
- Ability to select numbers that aren't starred when starting a new conversation ([#153])

### Changed
- Reordered menu options throughout the app
- Updated translations

### Fixed
- Fixed keyword blocking for MMS messages ([#99])
- Fixed contact number selection when adding members to a group ([#456])
- Fixed a glitch in pattern lock after incorrect attempts
- Fixed disabled send button when sending images without text ([#165])

## [1.3.0] - 2025-09-09
### Added
- Option to keep conversations archived ([#334])

### Changed
- Updated translations

## [1.2.3] - 2025-08-21
### Changed
- Updated translations

### Fixed
- Fixed stale/missing notification badge on some devices

## [1.2.2] - 2025-08-01
### Changed
- Updated translations

### Fixed
- Fixed inability to view messages when there is no SIM card ([#461])

## [1.2.1] - 2025-06-17
### Changed
- Preference category labels now use sentence case
- Updated translations

## [1.2.0] - 2025-06-04
### Added
- Conversation shortcuts ([#209])

### Changed
- Updated translations

## [1.1.7] - 2025-04-01
### Changed
- Added more translations

### Fixed
- Fixed incorrect cursor position when reopening the app ([#349])
- Fixed scrolling issue on conversation details screen ([#359])

## [1.1.6] - 2025-03-24
### Changed
- Other minor fixes and improvements
- Added more translations

### Removed
- Removed storage permission requirement ([#309])

### Fixed
- Fixed crash when viewing messages
- Fixes incorrect author name in group messages ([#180])

## [1.1.5] - 2025-02-02
### Changed
- Added more translations

### Fixed
- Fixed issue with third party intents ([#294])
- Fixed toast error when receiving MMS messages ([#287])
- Fixed RTL layout issue in threads ([#279])

## [1.1.4] - 2025-01-23
### Changed
- Added more translations

### Fixed
- Fixed issue with forwarding messages ([#288])

## [1.1.3] - 2025-01-05
### Changed
- Added more translations

### Fixed
- Fixed issues with conversation date update ([#225], [#274])

## [1.1.2] - 2025-01-05
### Changed
- Added more translations

### Fixed
- Fixed issues with conversation date update ([#225], [#274])

## [1.1.1] - 2025-01-04
### Changed
- Improved third party SMS/MMS intent parsing ([#217], [#243])
- Modified short code check to exclude emails ([#115])
- Other minor bug fixes and improvements
- Added more translations

### Fixed
- Fixed issue with messages draft deletion ([#13])
- Fixed multiple toast errors for MMS messages ([#70], [#262])
- Fixed some layout issues in message thread ([#135])

## [1.1.0] - 2024-12-27
### Changed
- Replaced checkboxes with switches
- Improved app lock logic and interface
- Other minor bug fixes and improvements
- Added more translations

### Removed
- Removed support for Android 7 and older versions

### Fixed
- Fixed various issues related to importing/exporting messages
- Fixed keyword blocking for MMS messages
- Fixed issue with messages draft deletion

## [1.0.1] - 2024-02-09
### Changed
- Minor bug fixes and improvements
- Added some translations

## [1.0.0] - 2024-01-24
### Added
- Initial release

[#13]: https://github.com/FossifyOrg/Messages/issues/13
[#45]: https://github.com/FossifyOrg/Messages/issues/45
[#52]: https://github.com/FossifyOrg/Messages/issues/52
[#70]: https://github.com/FossifyOrg/Messages/issues/70
[#75]: https://github.com/FossifyOrg/Messages/issues/75
[#82]: https://github.com/FossifyOrg/Messages/issues/82
[#99]: https://github.com/FossifyOrg/Messages/issues/99
[#115]: https://github.com/FossifyOrg/Messages/issues/115
[#135]: https://github.com/FossifyOrg/Messages/issues/135
[#153]: https://github.com/FossifyOrg/Messages/issues/153
[#159]: https://github.com/FossifyOrg/Messages/issues/159
[#165]: https://github.com/FossifyOrg/Messages/issues/165
[#177]: https://github.com/FossifyOrg/Messages/issues/177
[#180]: https://github.com/FossifyOrg/Messages/issues/180
[#209]: https://github.com/FossifyOrg/Messages/issues/209
[#217]: https://github.com/FossifyOrg/Messages/issues/217
[#225]: https://github.com/FossifyOrg/Messages/issues/225
[#234]: https://github.com/FossifyOrg/Messages/issues/234
[#243]: https://github.com/FossifyOrg/Messages/issues/243
[#262]: https://github.com/FossifyOrg/Messages/issues/262
[#264]: https://github.com/FossifyOrg/Messages/issues/264
[#274]: https://github.com/FossifyOrg/Messages/issues/274
[#279]: https://github.com/FossifyOrg/Messages/issues/279
[#282]: https://github.com/FossifyOrg/Messages/issues/282
[#287]: https://github.com/FossifyOrg/Messages/issues/287
[#288]: https://github.com/FossifyOrg/Messages/issues/288
[#290]: https://github.com/FossifyOrg/Messages/issues/290
[#294]: https://github.com/FossifyOrg/Messages/issues/294
[#309]: https://github.com/FossifyOrg/Messages/issues/309
[#334]: https://github.com/FossifyOrg/Messages/issues/334
[#349]: https://github.com/FossifyOrg/Messages/issues/349
[#350]: https://github.com/FossifyOrg/Messages/issues/350
[#359]: https://github.com/FossifyOrg/Messages/issues/359
[#376]: https://github.com/FossifyOrg/Messages/issues/376
[#416]: https://github.com/FossifyOrg/Messages/issues/416
[#456]: https://github.com/FossifyOrg/Messages/issues/456
[#461]: https://github.com/FossifyOrg/Messages/issues/461
[#561]: https://github.com/FossifyOrg/Messages/issues/561
[#562]: https://github.com/FossifyOrg/Messages/issues/562
[#574]: https://github.com/FossifyOrg/Messages/issues/574
[#600]: https://github.com/FossifyOrg/Messages/issues/600
[#610]: https://github.com/FossifyOrg/Messages/issues/610
[#615]: https://github.com/FossifyOrg/Messages/issues/615
[#641]: https://github.com/FossifyOrg/Messages/issues/641
[#644]: https://github.com/FossifyOrg/Messages/issues/644
[#651]: https://github.com/FossifyOrg/Messages/issues/651
[#713]: https://github.com/FossifyOrg/Messages/issues/713
[#829]: https://github.com/FossifyOrg/Messages/issues/829

[Unreleased]: https://github.com/FossifyOrg/Messages/compare/1.9.1...HEAD
[1.9.1]: https://github.com/FossifyOrg/Messages/compare/1.9.0...1.9.1
[1.9.0]: https://github.com/FossifyOrg/Messages/compare/1.8.1...1.9.0
[1.8.1]: https://github.com/FossifyOrg/Messages/compare/1.8.0...1.8.1
[1.8.0]: https://github.com/FossifyOrg/Messages/compare/1.7.0...1.8.0
[1.7.0]: https://github.com/FossifyOrg/Messages/compare/1.6.0...1.7.0
[1.6.0]: https://github.com/FossifyOrg/Messages/compare/1.5.0...1.6.0
[1.5.0]: https://github.com/FossifyOrg/Messages/compare/1.4.0...1.5.0
[1.4.0]: https://github.com/FossifyOrg/Messages/compare/1.3.0...1.4.0
[1.3.0]: https://github.com/FossifyOrg/Messages/compare/1.2.3...1.3.0
[1.2.3]: https://github.com/FossifyOrg/Messages/compare/1.2.2...1.2.3
[1.2.2]: https://github.com/FossifyOrg/Messages/compare/1.2.1...1.2.2
[1.2.1]: https://github.com/FossifyOrg/Messages/compare/1.2.0...1.2.1
[1.2.0]: https://github.com/FossifyOrg/Messages/compare/1.1.7...1.2.0
[1.1.7]: https://github.com/FossifyOrg/Messages/compare/1.1.6...1.1.7
[1.1.6]: https://github.com/FossifyOrg/Messages/compare/1.1.5...1.1.6
[1.1.5]: https://github.com/FossifyOrg/Messages/compare/1.1.4...1.1.5
[1.1.4]: https://github.com/FossifyOrg/Messages/compare/1.1.3...1.1.4
[1.1.3]: https://github.com/FossifyOrg/Messages/compare/1.1.2...1.1.3
[1.1.2]: https://github.com/FossifyOrg/Messages/compare/1.1.1...1.1.2
[1.1.1]: https://github.com/FossifyOrg/Messages/compare/1.1.0...1.1.1
[1.1.0]: https://github.com/FossifyOrg/Messages/compare/1.0.1...1.1.0
[1.0.1]: https://github.com/FossifyOrg/Messages/compare/1.0.0...1.0.1
[1.0.0]: https://github.com/FossifyOrg/Messages/releases/tag/1.0.0
