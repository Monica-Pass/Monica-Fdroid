# Android 1.0.336 F-Droid Bitwarden 凭据存储验证

2026-12-19 在 MuMu Android 15（API 35，x86_64）上使用隔离应用、测试签名、合成账号和本地模拟服务。覆盖升级用同一开发版本的修改前后代码分别构建混淆 Release，包含仅在隔离包启用的验证入口。未连接真实 Bitwarden 或 Vaultwarden 账号，未测试 ARM64 真机和正式发行签名。

## 覆盖升级

1. 在旧实现中设置合成主密码，保存旧格式账号、令牌和密码条目，创建加密备份。
2. 同包名同签名覆盖安装。原密码可解锁，旧条目可读。错误的账号密码被拒绝，正确密码可以打开账号。强制锁定后五个凭据字段均使用新版密文封装。
3. 错误备份密码被拒绝。原备份成功恢复，写入新条目并终止进程。冷启动后原密码仍可用，新旧条目可读，锁定账号仍需验证。独立设备测试另行核对备份恢复到新 ID 后逐字段重新加密。

| 校验项 | 值 |
| --- | --- |
| 隔离包名 | `takagi.ru.monica.bwprotect336fd` |
| 测试签名 SHA-256 | `6e1c4c795d062b74c28c3d4fa13833a71deef19f6501e917ee6b3df60797a4b0` |
| 修改前 Release SHA-256 | `555981914285b610fb558922ff1a1e1f56f4cad6cf33c1ca41c22c62f1b10b13` |
| 修改后 Release SHA-256 | `f411a49604bfd7441a545cdda6242ca508327cbd0c3e7ab737df76c6c5960d86` |
| Debug SHA-256 | `0522255d76d9aa44db1b1ab8cd4f2c4b9e8e11a35c7feb7d2ae498421c4c8aac` |
| 测试包 SHA-256 | `b89a789794fc10c3364266d44ef047b6b5fef1919a2fcb4ff0e138ce7597f45a` |

## 回归结果

| 测试套件 | 通过数 |
| --- | ---: |
| `BitwardenAuthenticatedSessionTest` | 12 |
| `BitwardenVaultEnvironmentStoreTest` | 5 |
| `BitwardenAccountSessionGuardTest` | 16 |
| `BitwardenRepositorySyncTest` | 8 |
| `BitwardenAccountManagementRepositoryInstrumentedTest` | 14 |
| `BitwardenAuthenticatedRepositoryInstrumentedTest` | 12 |
| `BitwardenAutofillAuthorizationTest` | 10 |
| `BitwardenAutofillEditorTest` | 4 |
| `BitwardenTransportBackupInstrumentedTest` | 9 |

JVM 共 41 项，设备共 49 项。覆盖并发迁移、过期快照、损坏密文保留、跨账号和字段绑定校验、令牌刷新、账号变更恢复、自动填充请求撤销及编辑保存。加密 ZIP 测试还验证无效凭据恢复失败后可以重试，并检查新版账号密钥的空 MAC 字段经过导出和恢复后仍能正确读取。
