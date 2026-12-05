# Coda for Android

[Coda](https://github.com/Wow-CaiCai/Coda) 的非官方 Android 移植。

使用 Kotlin、Jetpack Compose 和 Media3 开发，尽可能保留原版 Coda 的界面和使用体验。

[下载 APK](https://github.com/FeoEarth/Coda_Android/releases/latest) · [更新记录](https://github.com/FeoEarth/Coda_Android/releases) · [反馈问题](https://github.com/FeoEarth/Coda_Android/issues)

## 下载

目前仍处于 Beta 阶段，支持 Android 8.0（API 26）及以上版本。

前往 [Releases](https://github.com/FeoEarth/Coda_Android/releases) 下载 APK 即可。部分功能仍在移植中，不同音乐平台的支持程度也有所不同。

## 功能

- 支持网易云音乐、QQ 音乐、酷狗音乐、波点音乐及部分汽水音乐功能
- 多平台搜索、排行榜、歌单及账号登录（视平台而定）
- 逐行与逐字歌词、歌词翻译、来源切换及时间轴调整
- 悬浮迷你播放器、底部导航栏及深色模式
- 后台播放、系统媒体控制、播放队列及音质设置
- 本地音乐、收藏、最近播放及离线下载（网易云、酷狗）
- LX 自定义音源与跨平台歌曲匹配
- 网易云播放队列手动同步

Android Auto 已有初步支持，尚未完成车机实测。完整的平台支持情况与移植进度见 [PORTING.md](PORTING.md)。

## 从源码构建

需要 JDK 17、Android SDK 35 和 Build Tools 35.0.0。

```bash
./gradlew :app:assembleDebug
```

APK 输出至 `app/build/outputs/apk/debug/`。

运行检查和单元测试：

```bash
./gradlew :app:lintDebug :app:testDebugUnitTest
```

## Debug 测试包

开发中的测试构建统一使用 [Debug Release](https://github.com/FeoEarth/Coda_Android/releases/tag/debug) 分发，不通过临时文件链接交付。

- 固定标签 `debug`、标题 `Debug`，标记为 Pre-release，不设为 Latest，发行说明始终留空。仅在首次不存在时创建，后续复用同一个 Release。
- 每次交付前提交与 APK 对应的源码，将 `debug` 标签更新至该构建对应的提交（仅允许移动此测试标签）。保持调试签名一致。
- APK 固定命名为 `Coda-Android-debug.apk`，校验完整性后使用 `gh release upload debug Coda-Android-debug.apk --repo FeoEarth/Coda_Android --clobber` 覆盖同名附件。上传后核对附件及大小。
- 不新增其他测试 Release，不修改正式版本、正式发行标签或仓库可见性。

固定下载地址：[Coda-Android-debug.apk](https://github.com/FeoEarth/Coda_Android/releases/download/debug/Coda-Android-debug.apk)。对应源码见 [`debug` 标签](https://github.com/FeoEarth/Coda_Android/tree/debug)；分发时须确保接收者能够获取对应源码及必要构建文件。链接在首次测试包上传后可用。

## 免责声明

- 本项目是非官方客户端，与各音乐平台及原版 Coda 的官方发行方不存在隶属或授权合作关系。
- 本项目不提供音乐内容托管服务。歌曲、歌词、封面等内容的权利归各自权利人所有。请通过合法途径获取和使用音乐，遵守适用法律及平台服务条款。
- 请勿利用本项目侵犯他人版权、绕过付费或会员权益限制，或未经授权传播音乐内容。导入第三方音源时，请自行确认其来源、安全性及使用权限。
- 第三方平台接口可能随时变更，部分功能可能因此失效。软件按现状提供，不保证服务的可用性、稳定性或数据完整性。在适用法律允许的范围内，责任限制以本项目许可证为准。
- 如有版权或其他权利相关问题，请通过 [Issues](https://github.com/FeoEarth/Coda_Android/issues) 联系维护者。

## 致谢

感谢 [Wow-CaiCai](https://github.com/Wow-CaiCai) 及 [Coda](https://github.com/Wow-CaiCai/Coda) 的所有贡献者。Android 版最初基于 [Coda v0.1.4](https://github.com/Wow-CaiCai/Coda/tree/6bcc56c13a02091a90ef7bd1dc4d9104855700cd) 移植，由 [FeoEarth](https://github.com/FeoEarth) 自 2026 年起开发和维护，与原项目的官方发行版无关。

## 第三方组件

### Android 依赖

| 项目 | 许可证 |
| --- | --- |
| [Kotlin](https://github.com/JetBrains/kotlin) | Apache-2.0 |
| [AndroidX](https://github.com/androidx/androidx)（Activity、Lifecycle、WorkManager、DocumentFile） | Apache-2.0 |
| [Jetpack Compose / Material 3](https://github.com/androidx/androidx) | Apache-2.0 |
| [Media3 / ExoPlayer](https://github.com/androidx/media) | Apache-2.0 |
| [Haze](https://github.com/chrisbanes/haze) | Apache-2.0 |
| [Coil](https://github.com/coil-kt/coil) | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp) | Apache-2.0 |
| [ZXing](https://github.com/zxing/zxing) | Apache-2.0 |
| [Rhino](https://github.com/mozilla/rhino) | MPL-2.0（主要许可证） |

### 上游代码与协议参考

以下项目由原版 Coda 或 Android 移植引用、改编或用于协议参考，并非全部作为独立库打包进 APK。

| 项目 | 许可证 |
| --- | --- |
| [Beans-Music](https://github.com/XIaodou0416/Beans-Music) | MIT |
| [Lyricify Lyrics Helper](https://github.com/WXRIW/Lyricify-Lyrics-Helper) | Apache-2.0 |
| [bodian-music-api](https://github.com/Mintcolour/bodian-music-api) / [folia-major](https://github.com/chthollyphile/folia-major) | AGPL-3.0 |
| [bowen_music](https://github.com/ldm0715/bowen_music) | GPL-3.0 |
| [qishui-api](https://github.com/guowenye/qishui-api) | MIT |
| [libresoda](https://github.com/sodahub-org/libresoda) / [SodaM](https://github.com/sodahub-org/sodam)（协议及代码参考） | AGPL-3.0-or-later |

开发分支另有以下组件或上游参考的许可记录，具体以对应版本源码为准：

| 项目 | 许可证 |
| --- | --- |
| [MeloX](https://github.com/youshen2/MeloX)（歌词同步算法） | GPL-3.0-only |
| [Lucide](https://github.com/lucide-icons/lucide)（所用图标） | ISC |
| [NeteaseCloudMusicApiEnhanced](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced) | MIT |
| [QQMusicApi](https://github.com/jsososo/QQMusicApi) / [simple-music](https://github.com/Yyyangshenghao/simple-music) | GPL-3.0 |
| [qq-music-api](https://github.com/yakult-green-tea/qq-music-api) / [qmweb-sign](https://github.com/jixunmoe/qmweb-sign) | MIT |

感谢以上项目的作者及贡献者。版权声明、参考版本及许可原文见 [ThirdPartyNotices](ThirdPartyNotices) 和各项目的许可证文件。本表仅列出主要组件及已记录的参考项目，不是完整的传递依赖清单。

## License

[AGPL-3.0-or-later](LICENSE)

上游代码、图标及第三方组件保留各自的版权与许可证声明。具体适用范围见各版本源码的 SPDX 标识及 [ThirdPartyNotices](ThirdPartyNotices)。上游许可与致谢见原项目的 [LICENSE](https://github.com/Wow-CaiCai/Coda/blob/6bcc56c13a02091a90ef7bd1dc4d9104855700cd/LICENSE) 和 [README](https://github.com/Wow-CaiCai/Coda/blob/6bcc56c13a02091a90ef7bd1dc4d9104855700cd/README.md)。

发行版本的源码可通过 [Releases](https://github.com/FeoEarth/Coda_Android/releases) 中的对应标签获取。分发修改版本或 APK 时，请遵守适用许可证的源码提供要求。软件按现状提供，不附带保证。

软件的开源许可不包含音乐、歌词、封面及音乐平台的内容版权或商标授权。
