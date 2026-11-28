# 华灯完整备份导入审计（首个可安装 APK 前门槛）

审计依据：`BackupManager.createBackup/stageRestore`、`Settings`、Room schema、`ForeignBackupCompat`、`HealthCyclePanel` 和插件存储实现。当前是**源码覆盖范围审计**；用户不提供含私人聊天及凭据的原版 ZIP。先用代表性合成备份做自动化测试并交付独立测试 APK，真实备份导入由用户在手机上验收，状态保持“待用户验证”。

| 内容 | 原版 ZIP 来源 | 当前导入路径 | 状态与限制 |
|---|---|---|---|
| 聊天记录、分支、消息 | `database/` 的 Room 快照，`ConversationEntity`、`message_node` | 数据库升级、暂存校验、重启应用 | 待真实 ZIP 核对会话数、消息数与随机抽样；未知消息部件可能被 `ForeignBackupCompat` 丢弃 |
| 角色卡、头像 | `settings.json` 的 `assistants`；头像在 `upload/` | Settings 反序列化，头像按文件名重映射 | 待核对数量和角色卡字段；缺失头像文件将回退默认头像 |
| 世界书 | `settings.json` 的 `lorebooks` 与角色/会话关联 | Settings + Room | 待核对条目、激活范围、预算配置 |
| 长期记忆 | 当前 Room `memory_file`、`memory_consolidation`；旧版 `MemoryEntity` 经迁移进入 `memory_file` | 数据库快照及迁移 | 待核对记录数和抽样内容 |
| Provider、API、MCP | `settings.json` 的 `providers`、模型、`mcpServers` 等 | Settings 反序列化 | 待核对配置数、模型 ID 和密钥可用性；不得把密钥写入报告 |
| TTS | `settings.json` 的 `ttsProviders`、选择 ID、速度 | `ForeignBackupCompat` 逐项解码 | 本地不支持的 TTS 类型会被过滤，须列出具体类型和数量；选择 ID 指向被过滤项时需修复回退逻辑 |
| 插件包 | 公共外部目录 `Rikkahub/plugins/` | ZIP 不含该目录 | **原版完整 ZIP 无法迁移插件安装包**；需用户另行导出/复制并授权访问；新版并存时不能假设共享目录等于完成迁移 |
| 插件配置、启用状态 | 独立 DataStore `plugin_settings` | ZIP 不含该 DataStore | **无法由原版 ZIP 迁移**；需单独导出或重新配置 |
| 插件私有 KV、文件 | `plugin_data_<id>` SharedPreferences 和 `files/plugin_data/` | ZIP 不含这两处 | **无法由原版 ZIP 迁移**；插件可能因此丢失自己的状态 |
| 原版 v2 加密插件载荷 | 原版签名证书与原版 native 派生因子 | 新版使用用户自有长期证书 | **不能直接解密原版证书绑定的 v2 密文**；须先在原版解密/导出明文，再由新版重新加密；v1 兼容路径另测 |
| 身体周期与日记 | `tumin_health_cycle` SharedPreferences：`periods`、`daily_logs`、周期长度、提醒和 `ai_allowed` | ZIP 不含 SharedPreferences | **无法由原版完整 ZIP 迁移**；应提供受控的单独导出/导入方案，保留用户授权语义 |
| 一般附件与技能 | `upload/`、`skills/`、`fonts/`、`media_creation/` | ZIP 文件恢复 | 待核对数量、路径与引用；其它文件夹不在备份内 |

`BackupManager.stageRestore` 在对齐结构后的 Room 校验失败时会调用 `acceptAlignedSchema` 改写 identity hash。这一路径必须用原版样本验证实体行数和关键外键；不能仅凭启动成功认定数据安全。过滤未知消息部件、TTS/ASR 提供商时，应在导入结果中给出可见的损失清单，不得静默宣称无损。

## 实测步骤

1. 构造不含真实隐私的原版格式 ZIP，包含代表性的 settings、Room 快照及附件；自动化运行恢复流程并核对会话、消息、角色、世界书、长期记忆、Provider、TTS、MCP 数量和抽样内容。另测不支持的条目和 ZIP 缺失项。
2. 用户在原版应用中记录上述类别的数量与抽样标识；新版独立测试 APK 与原版并存，验证原版数据不变。用户自行导入真实备份，备份不上传公开仓库或 CI。
3. 新版导入后重启，由用户比较上述数量、内容和附件引用，反馈未迁移字段；这一真机步骤不阻塞测试 APK，但未通过前不宣称真实备份完全兼容。
4. 验证长期签名的测试包第一次安装及下一版覆盖升级：`applicationId` 均为 `cn.linchuan.android`、证书 SHA-256 一致、`versionCode` 递增、导入数据仍在；无长期签名的本地调试包不交付。
5. 所有自动化 CI 样本必须是合成数据。真实备份与 API 密钥不得上传 GitHub Actions。

