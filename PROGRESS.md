# 当前开发进度

2026-11-28，官方底座选型完成，开始 M1 第一切片。官方基线 `c08d720036857445038249220a9168009e3160a0`。

- 评估分支 `eval/rikkahub-c08d720`，提交 `a2dc70054562e25a91da7cb8d581fe972f280863`。
- 最小构建通过：https://github.com/Liliz-95/rikkahub-sillytavern-android/actions/runs/46120791461 。仅验证未签名 GitHub Debug APK 编译打包；不含单测、Lint、安装、迁移验收。
- 开发分支 `linchuan-official`：新增独立 `:life`，事件领域实现与边界测试；首次提交的业务 CI 状态待核验，不能提前标记通过。
- 包名 `cn.linchuan.android`，沿用既有长期签名，versionCode 10001。无签名材料时不交付安装包。
- 下一步：业务 CI、Room/原子持久化、角色开关及只读时间线、统一 WorkManager 调度和模式请求隔离、高德接入。按任务清单分段，不并行扩张业务。
- 缓存与迁移保留为核心验收项。官方与华灯 v34 schema 不同；不直接替换数据库。真实备份由用户在手机验证，不上传公共 CI。
- 原华灯工作区和两处基线未提交修改保持原样。当前未修改密钥、未重新生成签名材料。
