# Coda for Android

Coda 的原生 Android 移植，基于 [Wow-CaiCai/Coda v0.1.4](https://github.com/Wow-CaiCai/Coda/tree/6bcc56c13a02091a90ef7bd1dc4d9104855700cd)。应用使用 Kotlin、Jetpack Compose 和 Media3，支持 Android 8.0 及以上。

## 当前可用

- 网易云音乐的歌曲、歌手、专辑和歌单搜索，浏览排行榜与曲目，扫码登录后查看账号歌单。
- QQ 音乐的公开歌曲搜索、在线播放与同步歌词。可用音频取决于平台返回的播放权限。
- 后台播放、媒体通知、音频焦点、进度拖动、待播队列、循环与随机播放。
- 网易云逐行和逐字歌词、翻译及可用的罗马音。本地收藏、导入设备音频，保存队列和播放进度。
- 网易云下载使用独立下载接口，按账号保存在应用私有目录。就绪后校验字节数与 MD5。默认仅在非计量网络运行。
- Android Auto 使用 Media3 媒体库接口浏览本地文件和收藏。车机连通性尚需设备验证。

[功能对照表](PORTING.md)记录与上游的差距。源码适配自上游的网易云协议、歌曲解码、离线完整性检查、QQ 请求和歌词解析，保留 [AGPL-3.0-or-later](LICENSE) 许可与上游应用图标。

## 构建

需要 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。

```sh
./gradlew :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。Android 工作流运行同样的检查并上传调试 APK。
