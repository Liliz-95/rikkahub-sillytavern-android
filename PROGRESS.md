# 当前开发进度

2026-11-28，官方底座选型完成，开始 M1 第一切片。官方基线 `c08d720036857445038249220a9168009e3160a0`。

- 评估分支 `eval/rikkahub-c08d720`，提交 `a2dc70054562e25a91da7cb8d581fe972f280863`。
- 最小构建通过：https://github.com/Liliz-95/rikkahub-sillytavern-android/actions/runs/46120791461 。仅验证未签名 GitHub Debug APK 编译打包；不含单测、Lint、安装、迁移验收。
- 开发分支 `linchuan-official`：新增独立 `:life`，事件领域实现与边界测试。业务源码提交 `cb1fb7b91`，验包修正 `dbb107efd51b5bc88ef62f6ebd7af3191154b800`。
- 业务 CI 已通过：https://github.com/Liliz-95/rikkahub-sillytavern-android/actions/runs/46123055169 ，用时 9m49s；life 单测、APK 编译、包名、既有证书核验与产物上传均成功。产物 `linchuan-official-stage-one-apk`，测试报告 `life-domain-tests`。未做真机安装与覆盖升级验收。
- 前次业务运行 46122285443 的单测和编译通过，验包脚本未通过；修正签名输出标签解析后本轮通过，未更换密钥。
- 包名 `cn.linchuan.android`，沿用既有长期签名，versionCode 10001。无签名材料时不交付安装包。
- 下一步：Room/原子持久化、角色开关及只读时间线、统一 WorkManager 调度和模式请求隔离、高德接入。按任务清单分段，不并行扩张业务。
- 当前 APK 是官方底座与事件领域切片，不含生活页面或后台模型；不得用来覆盖已经存有私人数据的旧临川安装。跨底座数据迁移未完成，不能承诺直接覆盖安全。
- 缓存与迁移保留为核心验收项。官方与华灯 v34 schema 不同；不直接替换数据库。真实备份由用户在手机验证，不上传公共 CI。
- 原华灯工作区和两处基线未提交修改保持原样。当前未修改密钥、未重新生成签名材料。
