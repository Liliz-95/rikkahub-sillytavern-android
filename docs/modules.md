# 模块开发文档

| 模块 | 复用点 | 临川新增边界 | 最小测试 |
|---|---|---|---|
| 聊天与模型 | `ChatService`、`ai` Provider、`ConversationSession` | 独立模式请求构造；前台仅短只读状态 | 模式工具白名单、前台长度、流式失败 |
| 生活事件 | Room、现有 schema/迁移工具、WorkManager | event/outcome/run/config、统一 reducer、epoch | 重启幂等、取消、改期、隐藏结果 |
| 地图 | 现有 MCP/HTTP 客户端 | 高德 Key、POI、地理编码、路线、缓存 | mock 错误与真 Key 验收 |
| 共同事项与评价 | 聊天消息 ID、角色配置 | 片段选择、全局事项、状态版本 | 跨窗口、重复事件、隐私范围 |
| 经济与文化 | 现有生活空间/媒体 UI 可选择复用 | 账本、进度、文化档案、灵感愿望 | 守恒、门槛、旧数据迁移 |
| 相册 | `mediagen`、`search` | 双来源请求、事件结束触发、预算和归类 | 0/100% 边界、取消/重启、来源标识 |
| 视觉参考图库（后续） | `mediagen` 的 Seedream 多图输入、已有媒体文件管理 | 首版只预留来源类型与 Provider 扩展接口 | 后续阶段单独验收 |
| 语音信箱 | `speech` 的 ElevenLabs 设置和 `TTSManager`、`ChatService.sendMessage` | MAIN_ACTION 可选语音、独立 Room/缓存、全局未读、引用卡片 | 无新唤醒、无自动注入、预算、重复引用、离线播放 |
| 旧功能收敛 | clean mode、旧 DAO/备份 | 逐路径停用旧 UI/工具/提示词/任务 | 旧数据仍可导入；无主动消息 |

开发时先读对应实现和调用方，再更改入口；新增 Room 实体必须同步 schema 与迁移验证。每个模块默认关闭或缺 Key 安全降级，不生成虚假的真实地点、资产或图片。
