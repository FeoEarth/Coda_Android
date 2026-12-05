# Coda for Android

Coda 的原生 Android 移植，基于 [Wow-CaiCai/Coda v0.1.4](https://github.com/Wow-CaiCai/Coda/tree/6bcc56c13a02091a90ef7bd1dc4d9104855700cd)。应用使用 Kotlin、Jetpack Compose 和 Media3，最低支持 Android 8.0。

## 当前实现

- 首次使用时先确认免责声明，再选择音乐平台账号登录或稍后继续。声明版本及引导进度保存在本机，可在设置的「关于」中重新查看声明。
- 手机界面沿用上游的「推荐」「探索」「我的」三个入口。迷你播放器和导航栏使用统一的 Liquid Glass 材质。Android 13 起支持 Backdrop 折射和色散，Android 12／12L 支持 Backdrop 模糊，Android 8–11 使用 Haze 兼容渲染。可在「设置 → 外观」选择模式并查看实际生效等级。点按迷你播放器可展开封面、歌词、音量与待播队列。
- 网易云音乐支持歌曲、歌手、专辑、歌单搜索，排行榜与推荐，扫码、个人歌单和喜欢列表操作。
- QQ 音乐和酷狗音乐支持歌曲搜索、排行榜、逐行歌词、平台取流和扫码登录流程。两者的公开歌曲榜单都可免登录浏览，每榜最多展示前 100 首。波点音乐另有专辑、歌手、歌单搜索、排行榜和逐字歌词。
- 汽水音乐支持公开榜单、歌词、Coda 登录数据导入与个人歌单，播放取决于第一方接口返回的完整音频权限。
- Media3 后台播放、系统媒体通知、进度控制、待播队列、循环、随机、最近播放、定时停止和播放页常亮。四个平台可设置播放音质偏好。
- 播放页提供评论、歌词来源切换与时间校准。酷狗支持 KRC 逐字歌词，LRCLIB 可作为歌词备选。
- 支持本地音频、收藏及网易云和酷狗下载。下载任务可批量提交、查看进度、取消和重试，只在非计量网络运行。服务器支持 HTTP Range 时可接续中断的传输，保存前校验大小和 MD5。
- 可导入并排序多个 LX 自定义音源。播放平台切换复用聚合搜索的录音匹配，取流按实际播放权限核验。获得官方整曲授权后可比对自定义音源的实际音质。
- 同一网易云账号可以通过共享文件夹手动共享和接续播放队列，并交换音质和歌词翻译两项设置。
- Android Auto 通过 Media3 媒体库公开本地文件和收藏。车机尚待验证。

[功能对照表](PORTING.md)记录与上游的差距及验证范围。移植沿用上游协议、数据模型、应用图标和 LX JavaScript 宿主。许可证与依赖来源见下方「开源许可与致谢」。

## 构建

需要 JDK 21、Android SDK Platform 36 和 Build Tools 35.0.0。Gradle Wrapper 使用 8.13。

```sh
./gradlew :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。GitHub Actions 执行同一组检查并上传调试 APK。

汽水签名与自定义音源的服务、数据范围及授权管理见 [隐私说明](PRIVACY.md)。

## 开源许可与致谢

本项目是 [Wow-CaiCai/Coda](https://github.com/Wow-CaiCai/Coda) 的非官方 Android 移植，由 [FeoEarth](https://github.com/FeoEarth) 维护，并非原项目的官方 Android 发行版。原项目及其贡献者保留其各自的版权。

Android 移植及相关修改始于 2026 年，包含平台适配、Kotlin 实现、Jetpack Compose 界面和 Media3 播放集成；具体修改及日期见 Git 提交历史。

本项目整体按照 [GNU Affero General Public License v3.0 or later（AGPL-3.0-or-later）](LICENSE) 发布。来自上游及第三方的代码、资源和依赖保留其各自适用的许可证与版权声明，包括按 GPL-3.0-only 许可的 MeloX 歌词同步算法改编部分；请参阅文件头的 SPDX 标识和 [ThirdPartyNotices](ThirdPartyNotices)。原项目的许可与致谢见其 [LICENSE](https://github.com/Wow-CaiCai/Coda/blob/6bcc56c13a02091a90ef7bd1dc4d9104855700cd/LICENSE) 和 [README](https://github.com/Wow-CaiCai/Coda/blob/6bcc56c13a02091a90ef7bd1dc4d9104855700cd/README.md)。

分发 APK 时，应按照 AGPL 第 6 条提供与该构建对应的完整源代码及必要的构建文件，并在发行页面明确说明源码获取方式。接收者享有适用许可证授予的使用、研究、修改和再分发权利。软件按现状提供，不附带保证，详见许可证。

上述开源许可适用于软件及其相应的受许可组件，不代表获得音乐平台、歌曲、歌词、封面或其他第三方内容的版权或商标授权。
