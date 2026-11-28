# 架构调查与增量边界

基线：华灯 `huadeng` `e5006f36cf50451c1598f922cc0eacca40b04ac6`，AGPL-3.0。Gradle 9.6、JDK 21（工作流）、compile/target SDK 37、min SDK 26、Room 34、NDK 28.2.13676358。上游代码以 Kotlin/Compose 为主，`app` 持有 UI、聊天服务、Room 与设置；`ai` 是 Provider 抽象；`search`、`mediagen`、`speech`、`web`、`workspace` 等为现有模块。

现有 `ChatService` 组装工具和聊天请求，`ConversationSession` 是运行中会话的事实源；不可直接覆盖整个 Conversation。`AppDatabase` 已有迁移脚本与 schema 校验工具。`ProactiveMessageWorker`/`ProactiveMessageService` 管主动消息，WorkManager 可复用但消息生成应停用。`HuaDengSettings` 的 Jev 默认关闭。现有 clean mode 可隐藏部分娱乐入口和工具，但不足以完整满足 V1.3 的后台停用要求。

建议新增独立 life 包（初期仍在 `app` 模块内，降低 Gradle 改动）：Room 实体/DAO、事件 reducer、调度器、模式请求构造、状态快照、配置仓库；通过只读状态快照接入前台。真实设备/健康工具不得注入后台模式。事件结果与候选在揭晓前须在 DAO 和请求构造两层过滤。旧表先保留，迁移工具验证后才替换入口。

媒体扩展调查：`search/TavilySearchService.kt` 已发送 `include_images`；`mediagen` 已有火山方舟 Seedream 图片输入实现；`speech/TTSManager.kt` 已支持 ElevenLabs。临川应增加后台路由、预算和独立数据层，复用现有 Provider 配置。视觉参考图库只向获得授权的生图任务提供少量本地素材，不进入聊天上下文。

独立包名已设置为 `cn.linchuan.android`；Manifest 中 FileProvider、DocumentsProvider 和 startup authorities 使用 `${applicationId}`。发布仍受上游 `hdguard.c` 中签名证书前缀及 KDF 因子绑定限制；未重建并验证前，不能把测试 APK 当正式包。
