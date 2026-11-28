# 2026-11-29：生活模拟器测试零执行审计与补验

核对下载的原始JUnit XML，以下绿色工作流的Android模拟器报告都是tests=0，没有任何testcase：M1最终46143137878、M2最终46150938227、M3基础46156828495、M3事务46174075272。此前把「connectedDebugAndroidTest任务绿色」记成「Room模拟器测试通过」不准确，现撤回该验收表述。37/74/87/91项报告分别是这些批次的JVM单测数量；应用编译、既有证书与APK哈希证据仍有效，不能据此推断旧APK的Room迁移已经获得设备自动验证。

源代码确有四组Android测试，且compileDebugAndroidTestKotlin执行；尚未确认自动发现为何返回零项。当前修正为模块显式AndroidJUnitRunner/runner依赖、显式列出四个测试类，并检查每个源文件@Test方法都出现在设备JUnit报告中。任一缺失、失败、跳过或零执行均阻止验收和打包，不接受只看任务退出码。

tools/verify_life_instrumentation.py已对现存零测试报告验证会拒绝。待补验20项设备测试，包括M1持久化/迁移/恢复，M2索引/评价/语音和后台诊断，以及M3已交付v4 schema迁移、旧逻辑备份、账本/库存/进度事务。此处不把新增检查配置当作测试已执行成功。

此问题是自动化验收证据缺口，不是已确认的旧版日初始化失败根因；M2独立模型测试HTTP400推理参数拒绝仍是另一项已确认问题，不能混为一谈。

281353738的46175560968已真实执行并通过LifePersistenceTest四项（v1→v5迁移、持久化重开、逻辑备份及Worker幂等）；原始XML包含具体方法名。但多类逗号过滤只报告首类，剩余16项缺失，逐方法门控按预期使CI失败。改为每次指定一个类、保存各组原始报告并合并核对全部20项，不修复上游AGP。后续只补设备测试，可复用同源码已通过的91项单测及应用编译；devices_only禁止构建阶段APK。

c96d0fd73的46176771500逐类真实执行20项，19项通过，1项测试夹具失败：Room导出schema省略无索引表的indices字段，夹具读取用getValue误当必填，尚未进入4→5迁移。已改为缺失时空列表；冻结4.json保持原字节，不改数据库迁移逻辑。下一批与HTTP拒绝不进入网络重试的兼容修正合并验证，成功前不标整个设备验收通过。

Runner配置和类过滤依据：[Android instrumented tests](https://developer.android.com/training/testing/instrumented-tests)、[AndroidJUnitRunner参数](https://developer.android.com/reference/androidx/test/runner/AndroidJUnitRunner)。

## 新版补验完成

2357897c8863d5291c05a3b0c08ace2c842fe4d3的46178066668完整批次于12m50s通过：91项JVM单测、20项实际设备测试，合计111项，无失败或跳过。设备四组分别4/5/4/7项，逐方法报告门控通过；原始报告已取回再次运行门控核对。包括已交付v4 schema迁移、v1备份兼容、v2世界备份、事务回滚、18k索引重开、进度与库存重复推进、诊断/预算恢复。HTTP拒绝在原生NETWORK策略下仍只发一次的回归也通过。

本批未构建APK，旧APK未修改；上述设备证据属于新版源码，不回填为旧M1/M2产物当时已验收。M3整体仍待手机/语音引用、完整候选链、原生职业排程、收入/估值/补货等功能，不能把111项通过当作完整M3交付。
