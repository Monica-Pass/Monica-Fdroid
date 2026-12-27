# 发布 F-Droid 更新

F-Droid 官方已启用 Monica 的标签自动更新。常规版本发布在本仓库完成，无需每次向 fdroiddata 提交 MR。

2026-12-27 核对的[官方配置](https://gitlab.com/fdroid/fdroiddata/-/blob/master/metadata/takagi.ru.monica.fdroid.yml)

```yaml
Repo: https://github.com/Monica-Pass/Monica-Fdroid
AutoUpdateMode: Version
UpdateCheckMode: Tags
CurrentVersion: 1.0.334
CurrentVersionCode: 42
```

审核员在 [MR !48681](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/48681) 合并后建议使用这条现成的自动更新流程。无需添加 GitLab Token、Webhook 或自动提交 MR 的机器人。

## 当前版本与发行说明

当前开发版本以本仓库 `main` 分支的 [app/build.gradle](../app/build.gradle) 为准，完整中英文更新内容见根目录 [Monica F-Droid发行说明.md](../Monica%20F-Droid发行说明.md)。根目录标注“未发布”时，表示开发中的下一版；已公开版本见 [GitHub Releases](https://github.com/Monica-Pass/Monica-Fdroid/releases)，历史说明保存在 `docs/releases/`，不要将历史文件当作当前版本。

本仓库是独立的 `Monica-Pass/Monica-Fdroid`。普通版目录下的同名旧副本、分离 HEAD 的工作区不会随着本仓库 `main` 自动更新；维护前核对当前工作区的远端、分支和未提交改动，再在同一份源码中核对版本字段、根目录说明及 `fastlane/metadata/android/<语言>/changelogs/<versionCode>.txt`。不要只更新旧副本的版本标题或覆盖其中未提交的源码。

准备阶段可建立 GitHub Release 草稿，不创建公开标签或发布 Release。草稿 Target 固定到已验证的提交 SHA，正式发布前再次核对。

1. 将根目录发行说明中的未发布状态改为发布日期，提交后在 [F-Droid release readiness](https://github.com/Monica-Pass/Monica-Fdroid/actions/workflows/check-fdroid-release.yml) 选择 `main`，填写拟用标签运行检查。核对提交 SHA，确认摘要出现 `Universal APK verified` 后再打标签。若目标提交有变化，在新提交上重新检查。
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

1.0.335 的标签已被识别，但自动更新合并请求 [!63233](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/63233) 在 [Kotlin Release 编译](https://gitlab.com/fdroid/checkupdates-bot-fdroiddata/-/jobs/19154510628) 时发生栈溢出。请保留 Gradle 和 Kotlin 编译进程的栈设置，使用通用 Release 构建验证自动填充等大型协程的改动。

本地检查版本字段、标签、版本代码递增和摘要文件

```sh
python3 scripts/check-fdroid-release.py
```

追加 `--tag` 和拟用标签可检查发行说明是否定稿。手动运行工作流时留空标签即可在开发阶段测试通用包。工作流也会在发行说明定稿后的主分支推送、构建配置和自动填充服务等关键文件变动时编译。工作流仅有读取权限，APK 仅在临时运行器上校验。

Linux 构建使用 JDK 21，按官方配方准备 Rust、NDK 和源码，在 `app` 目录执行 `bash ../gradlew -PfdroidUniversal=true assembleRelease`。本地复查时，将 Android SDK 的 `aapt2` 加入 PATH，在仓库根目录运行 `python3 scripts/check-fdroid-release.py --apk-dir app/build/outputs/apk/release`。检查要求单个 APK，包名和版本与源码一致，且 arm64-v8a、armeabi-v7a、x86_64 均包含 Monica 和 MDBX 原生库。

自动更新沿用官方配置中最新的构建配方。普通源码和版本更新无需 MR；若以后更换仓库地址、模块路径、Rust/NDK 工具链或需要额外构建步骤，仍可能需要一次 MR 调整配方。检查通过也不等于 F-Droid 官方构建已通过。

依据：[F-Droid 构建元数据参考](https://f-droid.org/docs/Build_Metadata_Reference/#AutoUpdateMode) · [标签检查规则](https://f-droid.org/docs/Build_Metadata_Reference/#UpdateCheckMode) · [更新摘要格式](https://f-droid.org/docs/All_About_Descriptions_Graphics_and_Screenshots/)。
