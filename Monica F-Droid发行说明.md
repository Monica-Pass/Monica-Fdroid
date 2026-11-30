# Monica for Android (F-Droid) 1.0.333 · Hanekawa Tsubasa

状态 / Status: 未发布 / Unreleased

## 中文

- 保留由普通版或备份迁入的通行密钥附加数据（credBlob、largeBlob）；F-Droid 不提供 Google Play 凭据传输入口。
- 登录时仅在客户端转发读取请求、用户完成验证且来源通过校验后返回附加数据。暂不支持写入 largeBlob，未实现的 PRF 和支付扩展仍会跳过。

## English

- Preserves supported credBlob and largeBlob data in compatible vaults and encrypted backups. The F-Droid edition does not include the Google Play credential transfer entry point.
- Blob reads require a client that forwards the extension request, user verification and a verified caller origin. Updating largeBlob is not supported; PRF and payment credentials still cannot be imported.
