# 发布 F-Droid 更新

F-Droid 官方已启用 Monica 的标签自动更新。常规版本发布在本仓库完成，无需每次向 fdroiddata 提交 MR。

2026-09-16 核对的[官方配置](https://gitlab.com/fdroid/fdroiddata/-/blob/master/metadata/takagi.ru.monica.fdroid.yml)：

```yaml
Repo: https://github.com/Monica-Pass/Monica-Fdroid
AutoUpdateMode: Version
UpdateCheckMode: Tags
CurrentVersion: 1.0.311
CurrentVersionCode: 18
```

审核员在 [MR !48681](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/48681) 合并后建议使用这条现成的自动更新流程。无需添加 GitLab Token、Webhook 或自动提交 MR 的机器人。

## 当前版本与发行说明

当前开发版本以本仓库 `main` 分支的 [app/build.gradle](../app/build.gradle) 为准，完整中英文更新内容见根目录 [Monica F-Droid发行说明.md](../Monica%20F-Droid发行说明.md)。根目录标注“未发布”时，表示开发中的下一版；已公开版本见 [GitHub Releases](https://github.com/Monica-Pass/Monica-Fdroid/releases)，历史说明保存在 `docs/releases/`，不要将历史文件当作当前版本。

本仓库是独立的 `Monica-Pass/Monica-Fdroid`。普通版目录下的同名旧副本、分离 HEAD 的工作区不会随着本仓库 `main` 自动更新；维护前核对当前工作区的远端、分支和未提交改动，再在同一份源码中核对版本字段、根目录说明及 `fastlane/metadata/android/<语言>/changelogs/<versionCode>.txt`。不要只更新旧副本的版本标题或覆盖其中未提交的源码。

准备阶段可建立 GitHub Release 草稿，不创建公开标签或发布 Release。草稿 Target 固定到已验证的提交 SHA，正式发布前再次核对。

1. 在已验证源码中运行 `python3 scripts/check-fdroid-release.py`，并确认同一提交的 [F-Droid release readiness](https://github.com/Monica-Pass/Monica-Fdroid/actions/workflows/check-fdroid-release.yml) 检查通过。输出中的标签名称来自当前静态版本配置。
2. 获得正式发布授权后，打开 [Releases → Draft a new release](https://github.com/Monica-Pass/Monica-Fdroid/releases/new)，确认仓库为 `Monica-Pass/Monica-Fdroid`。
3. **Choose a tag** 使用检查输出中的标签名称，**Target** 选择已验证提交；标题与正文使用同一提交的根目录发行说明。
4. 发布 Release 后，F-Droid 从标签源码自行构建、签名和分发，无需上传 APK。只提交开发源码或修改说明不会触发正式发行。
5. 等待 F-Droid 定期检查、构建和更新索引。可查看[官方元数据](https://gitlab.com/fdroid/fdroiddata/-/blob/master/metadata/takagi.ru.monica.fdroid.yml)、[构建状态](https://monitor.f-droid.org/builds)和[应用页面](https://f-droid.org/packages/takagi.ru.monica.fdroid/)。发布时间由 F-Droid 队列决定，不会在 GitHub 发布后立即上架。

F-Droid 直接扫描 Git 标签；GitHub Release 的正文、是否标记为 Pre-release 或是否上传 APK，都不决定它是否发现版本。当前官方规则没有过滤测试标签，因此本仓库只给正式版打标签，测试版本使用分支。

## 以后更新

每次同步新版源码时，先在 `app/build.gradle` 中准备新的静态版本信息。设置对应的 `versionName` 和递增的 `versionCode`，并同步 `BASE_VERSION_NAME`、`FULL_VERSION_NAME`、`BUILD_DETAIL_TAG` 与 APK 文件名中的版本。`versionCode` 必须高于此前发布的所有版本，仅修改标签或 Release 标题不会更新安装包版本。

完整发行说明统一更新根目录的 `Monica F-Droid发行说明.md`，只按 `## 中文` 和 `## English` 分区。同时准备 `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`，最多 500 字符；需要中文等语言时，可在对应语言目录下增加同名文件。F-Droid 客户端读取这些摘要，GitHub Release 正文可以写更完整的日志，二者不会自动互相复制。

源码和摘要提交后，发布时仍然只需检查通过的提交、创建对应标签、填写 Release 日志。已经发布的标签保持不变；修正已发布版本时增加版本号和 `versionCode`。

## 检查与边界

仓库的只读检查会验证版本字段一致、标签匹配、版本代码递增及摘要文件完整性。它在相关文件变动、`v*` 标签推送时自动运行，也支持手动运行：

```sh
python3 scripts/check-fdroid-release.py
```

此命令检查当前版本元数据；发布前可追加 `--tag` 和拟发布标签核对名称，不会创建标签。工作流只有源码读取权限，不修改版本、不发布 Release、不构建 APK。标签推送后的检查无法阻止 F-Droid 已经看到该标签，所以发布前先检查待发布提交。

自动更新沿用官方配置中最新的构建配方。普通源码和版本更新无需 MR；若以后更换仓库地址、模块路径、Rust/NDK 工具链或需要额外构建步骤，仍可能需要一次 MR 调整配方。检查通过也不等于 F-Droid 官方构建已通过。

依据：[F-Droid 构建元数据参考](https://f-droid.org/docs/Build_Metadata_Reference/#AutoUpdateMode) · [标签检查规则](https://f-droid.org/docs/Build_Metadata_Reference/#UpdateCheckMode) · [更新摘要格式](https://f-droid.org/docs/All_About_Descriptions_Graphics_and_Screenshots/)。
