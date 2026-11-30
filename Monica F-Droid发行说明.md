# Monica for Android (F-Droid) 1.0.333 · Hanekawa Tsubasa

状态 / Status: 未发布 / Unreleased

## 中文

- 密码库概览和库内列表可以用账号备注查找密码，同一项目里其他账号的备注也能搜到。补齐库内列表的账单地址备注、回收站的账号备注，以及笔记页与正文分开保存的备注。

- 保留由普通版或备份迁入的通行密钥附加数据（credBlob、largeBlob）；F-Droid 不提供 Google Play 凭据传输入口。
- 登录时仅在客户端转发读取请求、用户完成验证且来源通过校验后返回附加数据。暂不支持写入 largeBlob，未实现的 PRF 和支付扩展仍会跳过。

## English

- Search the vault overview or item list by account remarks, including remarks on another account in the same project. Search also finds billing address remarks in the vault list, account remarks in the recycle bin, and imported remarks stored separately from a note’s body.

- Preserves supported credBlob and largeBlob data in compatible vaults and encrypted backups. The F-Droid edition does not include the Google Play credential transfer entry point.
- Blob reads require a client that forwards the extension request, user verification and a verified caller origin. Updating largeBlob is not supported; PRF and payment credentials still cannot be imported.
