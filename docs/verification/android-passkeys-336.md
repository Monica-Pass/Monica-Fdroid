# Android 1.0.336 通行密钥兼容性与验证

范围：普通版、F-Droid。仅使用合成数据。下表的“注册”指在 Android Credential Provider 的创建和登录 Activity 上，用本机 HTTPS 测试 RP 验证应用关联、凭据 ID、COSE、客户端数据、签名和使用计数。不是公网浏览器、真实账号或第三方客户端 GUI 的登录认证。

## 算法和存储

| 算法（COSE） | 本地注册、登录 | MDBX 重开 / 设备载荷 | KDBX | CXF / Monica 加密 ZIP | Bitwarden 写入 |
| --- | --- | --- | --- | --- | --- |
| ES256 (-7) | 实测 | 实测 | 原生字段、RosettaPass | CXF、PRF 恢复实测 | Vaultwarden 实测 |
| ES384 (-35) | 实测 | 实测 | 原生字段、KeePassXC 文件回读实测 | CXF 实测 | Vaultwarden 实测 |
| ESP384 (-51) | 实测 | 实测 | Monica 元数据保留算法 | 仅限能保留算法标识的格式 | 拒绝 |
| ES512 (-36) | 实测 | 实测 | 编辑、重开、验签实测 | CXF → KDBX → ZIP → MDBX → CXF 实测 | 拒绝 |
| RS256 (-257) | 实测 | 实测 | 原生字段、RosettaPass | CXF 实测，保留既有移动限制 | 拒绝 |
| EdDSA / Ed25519 (-8) | 实测 | 实测 | 编辑、重开、验签及 RosettaPass | CXF → KDBX → ZIP → MDBX → CXF 实测 | 拒绝 |
| ML-DSA-44/65/87 (-48/-49/-50) | 三种实测 | 三种实测 | Monica 编解码支持 | 复用现有支持，未逐格式回读 | 拒绝 |
| PS256 (-37) | 历史签名测试，不新增协商 | 未单独验收 | 需显式元数据 | 不把通用 RSA 推断成 PS256 | 拒绝 |

- [WebAuthn 创建流程](https://www.w3.org/TR/webauthn-3/#sctn-createCredential)：按网站顺序取目标库支持的第一项。缺少必填的 pubKeyCredParams 或结构非法时拒绝；显式空数组用 ES256、RS256 的规范默认值；跳过合法未知算法。无交集返回 NotSupportedError。无新增开关，PRF 独立。新建 Ed25519 输出 RFC 8410 PKCS#8 v0，兼容读取已有密钥；P-521 的 EC2 坐标各 66 字节。签名对照 [RFC 8032 §7.1](https://www.rfc-editor.org/rfc/rfc8032#section-7.1) 测试 1。
- KDBX 原生 KPEX 只提供私钥时按类型、曲线推断；没有显式标记无法区分 P-384 的 -35/-51，或通用 RSA 的 -257/-37。Monica 的扩展数据保留原算法和计数。原字段、未知 JSON、PEM、用户句柄及备份标志不应由普通编辑改写。无法解析、字段冲突或含第三方 KPEX_PASSKEY_PRF 的凭据留在原库，提示受限；完整导出遇到不可读凭据时中止。普通列表仍可使用其余有效凭据。
- 以上结论不覆盖每一种算法、扩展、标志的任意组合。保留原有 PRF、不可备份凭据、非零计数、设备绑定密钥和删除保护限制。LAN 和 WebRTC 使用同一个 DevicePasskeyShape；设备验收覆盖载荷导入、导出和算法不一致拒绝，未做双机跨公网 WebRTC。含 PRF / blob 的密钥拒绝经该载荷迁移。

## 第三方互操作

- [RosettaPass 4ccf797a](https://github.com/JoyinJoester/RosettaPass/tree/4ccf797acd15be385b227a18132fed6f48f8184d)：实际调用 ConversionAudit.exportVerified 与 FormatRegistry.importBytes。ES256、RS256、Ed25519 各走 CXF JSON、KDBX、Monica 加密 ZIP，另有 ES256 Bitwarden JSON，共 10 组原公钥验签。将三份 KDBX 交给 Monica 的 Kotpass、原生字段解码器与编辑器，修改备注、保存、重开，再核对字段并验签。RosettaPass 再次导入三份编辑件并以原公钥验签成功。另用 KeePassXC CLI 2.7.11 从合成 XML 导入带未知受保护字段的 P-384 和 P-521 原库，经过同样的 Monica 编辑重开。最后用 KeePassXC CLI 导出上述五组原库和编辑件，核对 KPEX 值、字段保护状态、备注和新增的未知字段，使用独立的 Python cryptography 43.0.3 对编辑后导出的密钥与原公钥签名验签，五组通过。这是文件互操作，不代表 GUI 登录。该 RosettaPass 版本的 EC 路径只验 P-256；[Keyguard 4.1.0](https://github.com/AChep/keyguard-app/releases/tag/r20261231)、KeePassDX 和 KeePassXC 的 GUI 互操作未验收。
- 本机 Vaultwarden 1.38.0 回环测试用两个合成账号流程验证 P-256、P-384 的注册、同步、计数 42 回读、私钥恢复与原公钥验签。Bitwarden 官方云未实测。以 ECDSA + P-256/P-384 为写入范围，禁止不兼容迁移或丢弃扩展后上传。测试服务的能力不代表官方客户端均可登录。
- Bitwarden 账号密钥与网站通行密钥是两层不同格式。测试资源 bitwarden-modern/account-pq.json 摘自 SDK 的公开测试向量：[复合密钥 #1952](https://github.com/bitwarden/sdk-internal/pull/1952)（2fa075b1，composite_kem_key_test_vectors.json）和 [V2 初始化 #1994](https://github.com/bitwarden/sdk-internal/pull/1994)（1338ce5d，v2-argon2id-pq.json）。确认 kty=7、alg=-72000；对不支持的已签名混合公钥中止账号验证，不发布已验证身份。保留旧格式和已支持的签名状态验证。[设备登录 #25499](https://github.com/bitwarden/clients/pull/25499) 仅作协议参考；未实现混合加密或在线设备登录。遇到不识别的封装、解密失败或非法计数须保留原数据，不把失败当空库或零计数。

## 跨端接入

1. 保留有符号整数 public_key_algorithm、完整公钥和原私钥表示、credential_id、rp_id、user_id、sign_count、backup_eligible、backup_state。不要按字段长度猜算法。-8 使用 OKP (kty=1, crv=6, x=32 字节)，-36 使用 EC2 (kty=2, crv=3, x/y 各 66 字节，含前导零)。校验 SPKI/COSE 与私钥导出的公钥相同，保留未知字段和历史标识。
2. KMP：SecondaryVaultModels.kt 的便携凭据检查仅接受 -7 和零计数，JVM 的 MdbxPasskeyMaterial.kt 也限制 -7。扩展：src/passkey/registration-policy.ts 的注册集合尚无 -8/-36；src/nearby/wire-shape.ts 接受 -8，未接受 -36。CLI：src/keys/payload.rs 和 src/passwords.rs 涉及 passkey_bindings，不能据此推断已有独立凭据签名能力。这里只读核对，未修改或验收其他端。
3. 接收端应先核对算法、扩展和存储目标；不能无损表达时拒绝并保留源凭据。通过原公钥验签、重启读回、错误算法和取消测试后再开放写入。传输协议本身没有新增字段。

## 实测环境与边界

- 两版分别运行 Gradle 的 Passkey、CXF、WebAuthn、FIDO、Bitwarden 账号/密钥/同步、设备同步和 WebRTC 等相关 JVM 测试，非全项目测试。各 508 项报告记录，506 通过、0 失败、2 跳过。其中含外置 RosettaPass 文件回读用例。首次 F-Droid 失败的旧断言是拒绝 P-521，已替换为 P-521 正向交换验签和 secp256k1、RSA-1024 负向检查后复测。
- 补测：两版各自使用已有主机 JNI 执行 DeviceSyncModeTest 3 项及 DeviceVaultProviderTest 中的 8 项通行密钥回归，全部通过。覆盖只接收、不覆盖错配密钥、旧记录公钥恢复、删除保留和计数限制。另一个跳过项是 DeviceNativePasskeyPreparationTest：桌面引擎缺少 Android 接口；改用 Android 同源引擎后 Windows Robolectric 两项未通过，涉及临时路径和 BasicFileAttributes.fileKey() 为空，未放宽文件身份检查。Android 原生库另行验收，不替代这两项主机结果。
- MuMu Android 15，普通版与 F-Droid 分别按类名和方法去重，各 55 项设备测试通过，无假设跳过。x86_64、测试包独立安装、合成数据。注册登录、取消、锁定、错误算法和公钥、PRF 加密备份与跨库保留、删除恢复、KDBX 3/4 混合条目、Bitwarden 创建和编辑等测试使用 instrumentation。F-Droid 首轮扩展回归中 6 个创建用例因本机 HTTP 模拟服务受阻失败；改为仅在指定隔离测试包中临时启用并恢复原策略，未改产品网络策略。普通版的 WebDAV 部分备份模拟也补齐测试设置并复测。两版的外部 PRF 测试初次发现零匹配删除仍会创建回收站并写库，增加提交前检查后，导出、过期编辑与删除全部拒绝，原文件逐字节相同；9 种算法在真实 Android MDBX 库重开、签名、同步快照校验通过。
- Release：从改动前普通版 be4c9eca1d、F-Droid 724d8434af 的同版本基线创建 7 种旧凭据、加密密码和加密 ZIP。同包名、同测试证书、adb install -r 覆盖混淆版本；旧凭据逐一验签，确认旧密码、从旧备份恢复密码，写入 Ed25519、ES512，重启进程再验证 9 种凭据和密码，均通过。最后修正 KDBX 删除保护后，再覆盖到这份已包含九种凭据的安装上，冷启动验签并检查旧密码。各次构建均为 x86_64、复用同一组 JNI，附加独立包名后缀及外置探针，未用发行密钥。不是商店版跨版本或 ARM 真机验证。
- 隔离包 APK 大小为字节。TotalTime 是 am start -S -W 启动验收 Activity 的单次测量，分别为基线、首次覆盖、再次冷启、最终覆盖，不能据此判断启动回归。测试签名证书 SHA-256：6e1c4c795d062b74c28c3d4fa13833a71deef19f6501e917ee6b3df60797a4b0。

| 版本 | 基线 | 改后 | 增减 | TotalTime (ms) |
| --- | ---: | ---: | ---: | --- |
| main | 51,533,840 | 51,521,852 | -11,988 | 309 / 597 / 396 / 377 |
| main SHA-256 | c78f1e57f94b11b8bdff78301698f0faad1bee5acfea413de9edc48db619ed87 | 99a168443460024c45d2fcf5c464f61b0170056a0907ed89922543df30c188c0 | | |
| main 中间验收版 | 4d796f00f280376360b545db687fad6598b49b76826c53bc1abc8d29c11f9ff4 | 51,521,852 字节 | | |
| fd | 48,539,730 | 48,560,502 | +20,772 | 678 / 385 / 248 / 398 |
| fd SHA-256 | c72c2fb7fb880d833ade27ada2d33184b2aa539856ed0bc0ad5db130537df511 | 5b428a1190bfcd0a8ca39e0e6d476f9b45c72ba2d2b4613fdd6974b6d1fd096e | | |
| fd 中间验收版 | 40fbf01ceeaaed773f7ccba1d4fc95f42c4f7936e486d01dee5772ddfea6d889 | 48,544,118 字节 | | |

桌面 JDK 17 使用应用类和已有 Bouncy Castle 1.87，预热 12 次后测 31 次的中位数（毫秒，生成 / 重新加载并签名）：ES256 0.912 / 1.287，Ed25519 0.414 / 0.721，ES512 0.651 / 3.302。新增算法包含公钥一致性校验；每次另验签。无新增运行时依赖。该数据不含系统 UI、用户验证、网络和文件读写，不代表手机端完整登录耗时。
