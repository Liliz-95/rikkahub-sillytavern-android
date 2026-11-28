# 华灯原版与临川分支质量基线

## 对比边界

- 上游源码固定为 `e5006f36cf50451c1598f922cc0eacca40b04ac6`（`huadeng`）。`baseline/e5006f3` 在此提交上增加测量工作流，并把 `app/build.gradle.kts` 的签名因子校验改为仅在提供正式口令时运行；此改动与临川分支一致，只允许无原作者密钥的调试构建进入测试/Lint，其他应用源码未变。
- 临川当前远程提交 `6096a0e` 的 [CI 运行](https://github.com/Liliz-95/rikkahub-sillytavern-android/actions/runs/46111246973) 使用 Java 21、相同 `setup-android-native` action、相同 `:app:testDebugUnitTest` 与 `:app:lintDebug` 命令。
- 原版同提交的 [Build APK 运行](https://github.com/MiaoWuNYA/rikkahub-sillytavern-android/actions/runs/45770935422) 未执行单测和 Lint，因此不能当作这两项的基线。
- GitHub 集成创建分支曾返回 `403 Resource not accessible by integration`；用户已完成 `gh` 登录，已用 `gh api` 写入基线分支。初次运行 `46114223161` 因原版签名硬检查在 Gradle 配置阶段退出。第二次运行 `46115110083` 的单测因腾讯 Gradle 镜像下载超时，Lint 则产出 HTML/SARIF，但默认没有 XML，报告关卡判失败。已给单测增加仅在缺少 JUnit 报告时的重试，显式打开 Lint XML；[第三次基线运行](https://github.com/Liliz-95/rikkahub-sillytavern-android/actions/runs/46116507361)正在执行。**在取得原版单测与 Lint XML 前，不把任何当前错误认定为历史遗留，也不启用 Lint baseline。**

## 当前分支原始结果

| 项目 | 结果 | 证据 |
|---|---:|---|
| 单元测试 | 1157 项，26 失败、1 跳过 | 上述 CI job 日志与上传的 `linchuan-verification-reports` artifact |
| Android Lint | 2225 错误、859 警告、18 提示 | 同一 job 日志与上传的原始 HTML 报告 |
| `assembleDebug` | 成功 | 同一 job 日志；仅用于诊断，不能作为首个稳定签名交付包 |
| schema 与迁移脚本 | 成功 | 同一 job 日志 |

## 已知问题与处理原则

1. 首个 Lint 错误为 `GenerationForegroundService.kt:82 [MissingPermission]`。已增加通知运行时权限检查和权限撤销竞态保护；这是权限和稳定性问题，优先修复，不等待基线豁免。
2. 26 项失败的完整名称保留在原始 CI 日志。包括 Chub 卡片、Onboarding、主动消息源断言、时间宏、状态表、世界书预算等；需用原版同环境结果逐项对比，不能仅凭名称归因。
3. 备份恢复代码会过滤无法反序列化的 TTS/ASR 类型，且身体周期在独立 SharedPreferences 中。导入兼容性须单独审计和实测，不能被质量基线豁免。
4. 新增 Lint 错误、数据丢失、权限、崩溃和迁移问题必须修复。确认属于上游且不影响核心功能的历史问题，可以记录到固定 Lint baseline；保留完整原始 XML/HTML 与失败测试清单，不全局关闭检查。

## 下一次基线运行与差异门槛

1. 等待 `baseline/e5006f3` 的有效运行完成并下载报告；原版基线的唯一构建脚本改动为签名校验条件，须在对比报告注明。
2. 下载原版和临川的 Lint XML、HTML 与 JUnit XML；按规则 ID、文件、消息构建多重集，扣除原版相同项。行号偏移不算新增问题；同一项在临川出现次数增加则算新增。
3. 逐项比较失败测试的类名、方法名和堆栈。修复本次改造新增项及核心稳定性、数据安全、权限、迁移问题。
4. 仅将审核确认的历史 Lint 项写入静态 baseline 文件，并继续运行 `lintDebug`，保证新问题仍导致 CI 失败。不可用 `abortOnError=false`、全局禁用规则或通用 `continue-on-error` 作为最终质量门槛。

