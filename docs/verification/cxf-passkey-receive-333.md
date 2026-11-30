# Android 1.0.333: CXF Passkey 接收、报因与回归

- 环境：MuMu Android 15 / API 35 / x86_64，独立 Android 测试用户，无 Google 账号登录。全程使用合成凭据，不包含用户的原始导出。
- 既有加密记录和数据库版本不变。完整扩展保存在原记录中；向应用交换数据时使用标准 Base64url、整数和原始 DEFLATE 位流。支持严格可逆的 Base64 字母表、可验证的 zlib 封装、非负整数的十进制字符串；仅同时明确写出空缓冲区和长度零时兼容为空。字段缺失、非空损坏流和非零长度的空输入不会当作空数据。
- 导入按第一项未通过的检查为每枚 Passkey 计数一次，避免总数重复。字段、编码、流截断/尾随、长度、容量限制、PRF 算法或种子、未知与支付扩展分开；只记录固定原因和数量。在 Bitwarden 目标按实际扩展组合及不支持的算法（写入仅 ES256）预先排除；切回 MDBX 保留源草稿中的凭据。
- 选定 fd 的 JVM 检查 36 项通过；MuMu 上存储与界面 6 项、初始化与 provider 回归 3 项通过。含独立原始 JSON 的 247 个密码及 4 枚 Passkey、写入真实 MDBX 后清除读取会话、逐项比对原字段和标准化再导出、用原公钥验证签名。另覆盖普通登录、PRF 解密、blob 读取、备份恢复、KeePass 及不兼容的 Bitwarden 目标。

F-Droid 仅复用库和备份兼容逻辑：未注册 Google 传输入口或添加 Play 服务依赖。上述批次从已收到的 CXF 数据开始验证存储路径，不是 F-Droid 系统选择器测试。

混淆 Release 覆盖升级：以旧包创建合成记录和加密备份，同包名、同测试签名安装新包；使用原密码读旧记录、新建并冷启动读回，随后恢复旧备份。数据未清除。不是生产签名、物理设备或用户 Google 账号验收。

参考：[FIDO CXF §3.3.12](https://fidoalliance.org/specs/cx/cxf-v1.0-ps-20250814.html)、[Android Credential Transfer](https://developer.android.com/identity/sign-in/credential-transfer)。[Bitwarden Android 依赖版本](https://github.com/bitwarden/android/blob/d4616823cb56b06b2be2554b7d5182398375bee5/gradle/libs.versions.toml)所指向的 [SDK Passkey 映射](https://github.com/bitwarden/sdk-internal/blob/56c7617b23501af70221094cdee59e10b2a9d8d2/crates/bitwarden-exporters/src/cxf/login.rs) 会导出普通凭据，但将 fido2_extensions 设为 None；不能据此认定能够无损交换 PRF、credBlob 或 largeBlob。Monica 不会删除这些扩展再报告成功。支付凭据和无法验证的数据仍不导入；largeBlob 的网站写入仍不受支持。

早期修复前回归测试失败符合预期。开发期间一次编译仍引用旧原因枚举；一次外部选择器验证因测试类没有打入 APK，未进入传输。最终验证修正了测试源码目录，没有把这些运行算作通过。
