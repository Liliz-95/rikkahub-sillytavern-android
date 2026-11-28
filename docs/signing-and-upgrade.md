# 临川长期签名与覆盖升级

签名材料由 `tools/prepare_linchuan_signing.py` 一次性生成：口令保护的 PKCS#12 文件、单独的口令文件、证书 SHA-256 指纹。本机保存目录必须在 Git 仓库之外；GitHub Actions Secrets 仅保存构建副本。不要把密钥、口令、含密钥的 `.env` 或 `local.properties` 提交、放进 Actions artifact 或日志。

## 独立备份与恢复

1. 将 `.p12` 文件复制到用户控制的离线介质或加密云盘；将口令单独存入密码管理器。保留证书指纹记录。仅备份 GitHub Secrets 不足以恢复，因为 Secrets 不能读回明文。
2. 迁移到另一台电脑后，复制 `.p12`，取回口令；用 `keytool -list -v -storetype PKCS12 -keystore <文件>` 验证证书 SHA-256 与既有 APK 一致。不得重新生成密钥。
3. 用 `gh secret set` 重新配置 `LINCHUAN_SIGNING_KEYSTORE_B64`（文件内容的 Base64）、`LINCHUAN_SIGNING_PASSWORD` 和 `LINCHUAN_SIGNING_CERT_SHA256`；不要把值作为命令参数写入终端历史。CI 解码到临时 `app/linchuan-release.p12`，写入不上传的 `local.properties`。
4. 后续版本继续使用 `cn.linchuan.android` 和同一证书，递增 `versionCode`。构建后用 `apksigner verify --print-certs` 与 `aapt dump badging` 核验。密钥丢失或更换将无法覆盖升级既有安装。

原版华灯使用不同包名与证书，新版可并存。新证书只能加解密新版 v2 插件载荷；原版证书绑定的 v2 密文须在原版导出明文后重新加密。调试和正式交付 APK 均要求使用上述长期签名；无密钥的本地临时调试包不交付。
