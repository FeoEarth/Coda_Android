# Coda for Android

Coda 的原生 Android 移植，基于 [Wow-CaiCai/Coda v0.1.4](https://github.com/Wow-CaiCai/Coda/tree/6bcc56c13a02091a90ef7bd1dc4d9104855700cd)。应用使用 Kotlin、Jetpack Compose 和 Media3，最低支持 Android 8.0。

## 当前实现

- 首次使用时先确认免责声明，再选择音乐平台账号登录或稍后继续。声明版本及引导进度保存在本机，可在设置的「关于」中重新查看声明。
- 手机界面沿用上游的「推荐」「探索」「我的」三个入口。迷你播放器和导航栏悬浮在页面上。Android 12 起使用 Haze 模糊下方内容，较早版本使用半透明材质。点按迷你播放器可展开封面、歌词、音量与待播队列。
- 网易云音乐支持歌曲、歌手、专辑、歌单搜索，排行榜与推荐，扫码、个人歌单和喜欢列表操作。
- QQ 音乐和酷狗音乐支持歌曲搜索、排行榜、逐行歌词、平台取流和扫码登录流程。两者的公开歌曲榜单都可免登录浏览，每榜最多展示前 100 首。波点音乐另有专辑、歌手、歌单搜索、排行榜和逐字歌词。
- 汽水音乐支持公开榜单、歌词、Coda 登录数据导入与个人歌单，播放取决于第一方接口返回的完整音频权限。
- Media3 后台播放、系统媒体通知、进度控制、待播队列、循环、随机、最近播放、定时停止和播放页常亮。四个平台可设置播放音质偏好。
- 播放页提供评论、歌词来源切换与时间校准。酷狗支持 KRC 逐字歌词，LRCLIB 可作为歌词备选。
- 支持本地音频、收藏及网易云和酷狗下载。下载任务可批量提交、查看进度、取消和重试，只在非计量网络运行。服务器支持 HTTP Range 时可接续中断的传输，保存前校验大小和 MD5。
- 可导入 LX 自定义音源，在官方地址不可用时依次尝试已启用脚本和其他平台。跨平台匹配检查歌名、歌手和时长。
- 同一网易云账号可以通过共享文件夹手动共享和接续播放队列，并交换音质和歌词翻译两项设置。
- Android Auto 通过 Media3 媒体库公开本地文件和收藏。车机尚待验证。

[功能对照表](PORTING.md)记录与上游的差距及验证范围。移植沿用上游协议、数据模型、应用图标和 LX JavaScript 宿主。许可证与依赖来源见 [LICENSE](LICENSE) 和 [ThirdPartyNotices](ThirdPartyNotices)。

## 构建

需要 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。

```sh
./gradlew :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。GitHub Actions 执行同一组检查并上传调试 APK。
