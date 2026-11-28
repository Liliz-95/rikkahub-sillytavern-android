# Repository Guidelines

## 临川增量开发约束
- 以 `docs/spec-v1.3-addendum.md` 和 `docs/acceptance.md` 为临川需求入口；保留本文件其余上游架构约束。
- 先记录上游基线，再按 M0–M4 实施；每阶段提交前运行对应构建、测试、迁移检查并记录证据。未通过不得宣称完成。
- 复用聊天、Provider、Room、WorkManager、插件、MCP、角色卡、世界书、记忆、备份。虚拟生活独立于真实设备和身体记录，默认关闭。
- 前台不注册虚拟生活写工具；后台按模式限定上下文和工具，隐藏结果在事件结束前不得进入主模型。
- V1.3 精简须同时检查 UI、工具、提示词和后台任务；保留旧数据读取与迁移，禁止直接删除数据库表。
- 语音采用 `docs/spec-v1.4-voice-mailbox.md` 的独立信箱；只在既有 MAIN_ACTION 中生成，不向前台自动注入或注册语音工具，不使用待发送消息池。
- 搜索、生图、视觉参考图库按 `docs/spec-v1.5-image-services.md` 路由；复用 Tavily/高德/`mediagen`，参考图仅在授权的后台生图任务中按需选择。
- 首版范围以 `docs/spec-v1.6-album-scope.md` 为准：相册只做高德/Tavily 网络图本地收藏；AI 生图与参考图库延后，不能作为首版验收门槛。
- API 密钥、签名私钥、个人地址和记录不得提交。正式 APK 必须用长期自有签名；调试签名只供测试。
- 交付给用户的测试与正式 APK 均须使用 `docs/signing-and-upgrade.md` 的同一长期签名及 `cn.linchuan.android` 包名；不交付临时调试签名包。
- GitHub 操作只用本地 Git、`gh` CLI 或 GitHub 集成，不用浏览器；连续失败两次后记录原因并换非浏览器方案。
- 按 `docs/quality-baseline.md` 比较同提交上游单测/Lint；只将已确认低风险历史项纳入固定 Lint baseline，新增问题和数据/权限风险必须修复。
- 备份范围与测试路径见 `docs/backup-migration-audit.md`；真实私人备份只由用户在测试 APK 上做真机验收，禁止上传公共 CI。

## Project Overview

RikkaHub is a native Android LLM chat client that supports switching between different AI providers
for conversations.
Built with Jetpack Compose, Kotlin, and follows Material 3 Expressive (MD3 Expressive) design language.

## Design Language

The UI follows Material 3 Expressive. New and reworked screens should match it rather than the older baseline
Material 3 look (cards with dividers, plain forms).

- The app theme is `MaterialExpressiveTheme` (app/src/main/java/me/rerere/rikkahub/ui/theme/Theme.kt); prefer the
  expressive variants of components, shapes (`MaterialShapes`), emphasized typography (e.g. `titleSmallEmphasized`)
  and motion from `androidx.compose.material3` over hand-rolled equivalents.
- Settings-style and form pages use segmented groups via `CardGroup` (
  app/src/main/java/me/rerere/rikkahub/ui/components/ui/CardGroup.kt) instead of a card with dividers.
- Favor larger corner radii, filled/tonal containers, and whole-row click targets.

## Build, Test, and Development Commands

```bash
./gradlew assembleDebug          # 构建 Debug APK
./gradlew test                   # 运行所有模块的 JVM 单元测试
./gradlew lint                   # 运行 Android Lint
python3 tools/generate_db_schema.py --check   # 校验 AppDatabaseSchema.kt / AppDatabaseLegacyMigrations.kt 与 schema JSON 一致
python3 tools/verify_db_migrations.py         # 用 sqlite3 验证任意旧版本都能升到最新版
./gradlew spotlessApply          # 用 ktlint 格式化相对 origin/master 改动过的 Kotlin 文件
./gradlew spotlessCheck          # 只检查格式不改文件
```

## Module Structure

- **app**: Main application module with UI, ViewModels, and core logic
- **ai**: AI SDK abstraction layer for different providers (OpenAI, Google, Anthropic)
- **common**: Common utilities and extensions
- **document**: Document parsing module for handling PDF, DOCX, PPTX, and EPUB files
- **highlight**: Code syntax highlighting implementation
- **material3**: Material color utility extensions used by the app UI
- **mediagen**: Media generation provider abstraction (image/video) used by the media creation feature
- **oauth**: OAuth authorization helpers (loopback callback server, launcher, foreground service)
- **ui**: Reusable Compose UI components that do not depend on app logic
- **search**: Search functionality SDK for multiple providers (Exa, Tavily, Zhipu, Bing, Brave, SearXNG, and others)
- **speech**: Speech module for TTS and ASR implementations
- **web**: Embedded web server module that provides Ktor server startup function and hosts static frontend build files (
  built from web-ui/ React project)
- **workspace**: Sandboxed per-workspace file system and shell execution environment exposed to the AI as tools.

## Concepts

- **Assistant**: An assistant configuration with system prompts, model parameters, and conversation isolation. Each
  assistant maintains its own settings including temperature, context size, custom headers, tools, memory options, regex
  transformations, and prompt injections (mode/lorebook). Assistants provide isolated chat environments with specific
  behaviors and capabilities. (app/src/main/java/me/rerere/rikkahub/data/model/Assistant.kt)

- **Conversation**: A persistent conversation thread between the user and an assistant. Each conversation maintains a
  list of MessageNodes in a tree structure to support message branching, along with metadata like title, creation time,
  update time, pin status, chat suggestions, optional conversation-level system prompt, and prompt injection bindings.
  Once a conversation is persisted it also holds a `ConversationConfig` snapshot (chat model, reasoning level, search,
  MCP servers, workspace, skills) taken from the assistant; from then on chat-page changes to those settings stay on
  the conversation, and code should read them through `Settings.getAssistantOf(conversation)` /
  `Settings.getChatModelOf(conversation)` instead of the assistant directly. Once loaded, the in-memory
  `ConversationSession` is the single source of truth: change a conversation through `ChatService` (which applies
  `session.update { latest -> ... }` and then `flush()`), never by saving a whole `Conversation` snapshot or one read
  back from the database; deleting also goes through `ChatService` so a running generation cannot re-insert it. (
  app/src/main/java/me/rerere/rikkahub/data/model/Conversation.kt,
  app/src/main/java/me/rerere/rikkahub/data/model/ConversationConfig.kt,
  app/src/main/java/me/rerere/rikkahub/service/ConversationSession.kt)

- **UIMessage**: A platform-agnostic message abstraction that encapsulates chat messages with different types of content
  parts (text, images, documents, reasoning, tool calls/results, etc.). Each message has a role (USER, ASSISTANT,
  SYSTEM, TOOL), creation timestamp, model ID, token usage information, and optional annotations. UIMessages support
  streaming updates through chunk merging. (ai/src/main/java/me/rerere/ai/ui/Message.kt)

- **MessageNode**: A container holding one or more UIMessages to implement message branching functionality. Each node
  maintains a list of alternative messages and tracks which message is currently selected (selectIndex). This enables
  users to regenerate responses and switch between different conversation branches, creating a tree-like conversation
  structure. (app/src/main/java/me/rerere/rikkahub/data/model/Conversation.kt)

- **Frontend Card Mode (华灯兼容模式)**: A single per-message rendering path, no whole-page WebView. The
  message list stays native Compose; a message containing an HTML card gets a WebView embedded in that bubble,
  mounted through a serial scheduler and a bounded LRU pool (`ui/components/richtext/PanelLoadScheduler.kt`,
  `PanelWebViewPool.kt`) so only one panel loads at a time. The card talks to the app through the TavernHelper
  bridge (`CardHostShim.kt` injected script → `CardHostBridge.kt` `@JavascriptInterface`), covering slash
  commands, message read/write, variables/MVU and panel form events. `FrontendCardMode` is assistant-level and has
  two values only: `COMPAT` (render cards, the default) and `NATIVE` (text only); legacy `AUTO/ALWAYS/TAVERN`
  deserialize to `COMPAT` and `NEVER` to `NATIVE` via `FrontendCardModeSerializer`. Tavern-compatible helpers
  live under `data/st/` (macro, regex, script, preset, import, extensions, runtime) with their JS runtime bundled at
  `app/src/main/assets/st-runtime/`. Text reaching a card is always already processed by the native pipeline
  (regex, macros, context assembly). (
  app/src/main/java/me/rerere/rikkahub/ui/components/richtext/,
  app/src/main/java/me/rerere/rikkahub/data/model/Assistant.kt,
  app/src/main/java/me/rerere/rikkahub/data/st/)

- **Message Transformer**: A pipeline mechanism for transforming messages before sending to AI providers (
  InputMessageTransformer) or after receiving responses (OutputMessageTransformer). Transformers can modify message
  content, add metadata, apply templates, handle special tags, convert formats, and perform OCR. Common transformers
  include:
  - TemplateTransformer: Apply Pebble templates to user messages with variables like time/date
  - ThinkTagTransformer: Extract `<think>` tags and convert to reasoning parts
  - RegexOutputTransformer: Apply regex replacements to assistant responses
  - DocumentAsPromptTransformer: Convert document attachments to text prompts
  - Base64ImageToLocalFileTransformer: Convert base64 images to local file references
  - OcrTransformer: Perform OCR on images to extract text

  Output transformers support `visualTransform()` for UI display during streaming and `onGenerationFinish()` for final
  processing after generation completes.
  (app/src/main/java/me/rerere/rikkahub/data/ai/transformers/Transformer.kt)

## Internationalization

- String resources are usually located in `app/src/main/res/values*/strings.xml`; feature modules such as `search`
  may also maintain their own `values*/strings.xml`
- Use `stringResource(R.string.key_name)` in Compose
- Page-specific strings should use page prefix (e.g., `setting_page_`)
- If the user does not explicitly request localization, prioritize implementing functionality without considering
  localization. (e.g `Text("Hello world")`)
- For `locale-tui` operations, use the `locale-tui-localization` skill.
