# Coda 0.1.5 移植覆盖清单

比较范围为上游 `v0.1.4`（`6bcc56c`）至 `v0.1.5`（`dbcd5f7`），Android 基线为 `5969dc5`。下方索引记录了带重命名检测的完整 Git 目录差异。汽水 Passport 的主体文件在这两个标签之间未变动，但登录页的新 QR 生命周期依赖它，因此也纳入阶段一审计。上游 Swift 使用 Apple 平台框架，验证分开记录 Android 可自动验证的行为与需要真实账号或设备的行为。

## 阶段一功能

| 范围 | 上游依据 | Android 实施 | 验证或剩余差异 |
|---|---|---|---|
| 多平台启用和同平台互斥 | AggregateMode、MusicAccountManager、AccountStore | 五平台使用独立加密账号记录。每个平台保存一个当前会话，启停状态独立于登录、页面筛选及播放。关闭保留凭证，启用同平台另一账号切换当前会话 | JVM 覆盖选择策略、旧字段解析、登录数据隔离。原生 Keystore 升级及多平台真实账号需设备测试 |
| 游客和排序 | AggregateModeTests、MusicAccountsSection | 持久化平台顺序、游客开关和浏览筛选。排序和启停实时推导默认请求账号。设置中的纵向拖动按平台分组，长按提供移动、启用和移除操作 | JVM 覆盖顺序补全、游客无账号身份及独立筛选。手势和各屏尺寸需设备测试。账号卡片的动态云纹由 Android 径向渐变近似 |
| 聚合基础和能力 | MusicProvider、MusicServiceCatalog、AggregateMode | 提供按优先级的启用账号、浏览平台及带账号 ID 的请求上下文。页面筛选为空时仍展示现有单平台页面。实际播放继续使用歌曲的来源标识 | 汽水完整搜索、酷狗云盘及聚合搜索、播放调度和聚合页面保留后续移植 |
| 统一登录 | LoginSheet、PlatformLoginSheet、QRLoginLifecycle、QQMusicAuth、KugouMusicAuth | 五平台共用可切换登录弹层。扫码前台门控、确认延迟保存、网络重试有界。保留网易云短信、QQ 三种扫码方式及汽水凭证导入。汽水通过官方 Passport WebView、签名 SDK 和人工验证组件 | JVM 测试前台暂停、恢复、终止错误及扫码 URL。五平台真实扫码和汽水二次验证需设备及真实账号 |
| 账号初始化和隔离 | AccountStore、MusicAccountManager | 先读取加密目录，再启动各平台资料加载。账号切换及导入导出由独立模块串行化。后台历史和曲库仍使用原有平台客户端与账号隔离逻辑 | 账号目录、加密迁移解析及请求选择与 ViewModel 无关，可做 JVM 验证。旧平台客户端仍保留各自活跃会话缓存 |
| 音乐库账号区 | LibraryAccountHeader、AccountSwitcherCard、PlatformMark | 100 dp 目标布局，最多两层后置头像、顺序取模、按层缩放／透明度、点按／横滑及弹簧。展示选择留在页面。云盘、最近、下载、更多接真实页面和菜单 | JVM 验证堆叠深度及透明度。窄窗口允许头像和快捷按钮按可用宽度收缩。平台标识和弹层层级需设备对照 |
| 底栏和迷你播放器 | GlassTabBar、LibraryStackIcon、IOSMainWindow、ButtonStyles、PlayerBar | 音乐库名称及堆叠音符图标、探索罗盘图标；仅页面内容层 380 ms 横推，保留各标签布局实例。圆形玻璃快捷按钮和迷你播放器图标按压使用弹簧。迷你栏文字和图标随玻璃的局部前景色 | Android 使用 Compose 绘制图标及转场。真实触摸反馈、旋转和折叠屏上的锚点需设备对照 |
| 其余聚合 UI | AggregateHomeView、AggregateLibrarySections、CoverFlowView、PhoneCoverFlow | 当前阶段保留既有页面集合和导航 | 聚合页面、横屏专属导航及 Cover Flow 留待后续阶段 |

## 职责变化

- `CodaModel` 的浏览 Provider 字段改为读取账号目录中的独立页面筛选。源码中 `selectedProvider` 引用由基线的 57 处降到 0，旧 `browse-provider` 仅用于首次迁移。
- 加密账号持久化继续由 `AccountVault` 负责。顺序、启停、默认上下文、账号切换协调、名单状态、会员刷新去重、导入导出由 `MusicAccounts` 负责。扫码协议和暂停规则由 `AccountQrLogin` 与 `AccountLoginForeground` 负责。
- `MainActivity.kt` 从 2,876 行降到 2,741 行。
- `CodaModel` 仍协调各平台的 Profile 和曲库刷新、播放和下载上下文；此阶段保留既有调用入口，后续聚合页面可直接读取账号目录与请求上下文。

## 验证范围

- `assembleDebug` 成功，APK 签名通过验证，`minSdk` 为 26。全量 JVM 单测 188 项，186 项通过，包括新增 9 项。酷狗榜单分页元数据和跨账号接续各有一项既有失败，两项在阶段一前的基线上已经复现（见 [PORTING.md](PORTING.md)）。
- `lintDebug` 通过，0 个错误、67 条警告、9 条提示。修正流体背景分支已有的 Media3 PCM API opt-in 和 RGBA_F16 半精度写入标注，保留原有处理逻辑。
- 新增 9 项可独立运行的 JVM 测试，覆盖默认请求与页面筛选分离、游客身份、平台排序、五平台旧账号解析、账号存储、扫码前台生命周期和头像层级。
- 汽水 Passport 的内嵌脚本按 Android 运行时使用的异步函数包装通过 JavaScript 语法检查。该检查覆盖语法，实际服务联通和人工二次验证仍需在线账号。
- API 28 模拟器受当前环境的数据盘空间限制，未能启动。五平台真实扫码、旧版本设备上的 Keystore 实际升级、手机和平板视觉、折叠切换及帧率待设备验收。

## 阶段二：聚合搜索与跨平台身份

| 上游依据 | Android 实施 |
|---|---|
| AggregateSearch、AggregateFeed、AggregateSearchTests | 五平台匿名请求独立于账号启停及浏览筛选。各分类独立维护到达批次、平台分页游标、已见 ID 和失败状态。2.5 秒窗口发布已到达的数据，慢平台随后追加结果或已发布条目的版本。换词、换范围及离开搜索入口取消会话 |
| SearchIdentity、LyricsTitle、LyricsMatching | 共享简繁和录音标题归一化。歌曲要求同专辑、双方主艺人均有署名及有效时长。Live 容差 1 秒，其余 3 秒。专辑比较艺人、版本及曲数，歌手检查别名和仿冒装饰字符，歌单只按平台内 ID 识别 |
| SearchView | 综合与五平台范围、独立分类、分页、重试及跨平台版本入口。专辑和歌手卡片保留长按入口，详情页可原位切换平台，曲目复用歌曲操作菜单。保留 Android 手机和平板现有栅格与导航 |
| 五平台搜索 API | 网易云 offset、QQ 页码、波点 pn/rn、酷狗目录页码及汽水签名 PC 游标。酷狗按原版从歌曲页提取专辑。汽水四分类均使用搜索接口 |
| 阶段三基础 | 搜索身份匹配接口与阶段二版本查询可独立使用。现有播放入口负责打开歌曲版本，播放调度和音源切换留在阶段三 |

- `CodaModel` 移除了搜索请求、分类结果与任务三组状态，以及清空、读取、发起、翻页和取页五个方法，`MainActivity.kt` 从 2,741 行降到 2,678 行。当前只注入平台顺序和会员可播性。结果排序、取消、重试和版本查询可通过注入请求函数做独立 JVM 测试。
- 汽水匿名签名传输沿用上游服务。实际探测「周杰伦」的歌曲、专辑、歌手、歌单请求，四类均各返回 20 条。签名端使用上游 HTTP 地址，Android 仅放行该主机的明文连接，签名请求使用搜索词和匿名请求元数据。
- 现场测试五平台四分类首屏，用真实第二页核对游标。波点歌曲接口虽返回仅一页的总数，强制请求第二页仍得到 20 个新 ID。改为满页时探测后续，并由已见 ID 集合终止重复页。修复后重跑，波点歌曲自动取得 20 个第二页新 ID。查询「周杰伦」的 20 组平台与分类均取得首屏，19 组取得有效第二页。QQ 歌手「周杰伦」仅返回一页，改用「周」取得 19 个第二页新 ID。
- 隔离的阶段二 Debug 构建及签名检查通过，最低 API 26。Lint 通过，0 个错误、67 条警告、10 条提示。全量 JVM 单测 196 项中 194 项通过，新增 8 项全部通过。酷狗榜单分页元数据及跨账号接续的两项既有断言失败继续复现。
- 手机、平板与折叠屏的视觉验收由用户进行。

## 完整上游差异索引

「阶段一部分」表示该文件同时含本阶段及后续阶段改动。其余类别表示本阶段的审计范围，条目不表示已移植。

- 资源与发布，73 项
- 阶段一部分，17 项
- 搜索与探索，13 项
- 其余功能与平台适配，33 项
- 阶段一，23 项
- 聚合页面与曲库，28 项
- 播放调度与历史，20 项
- 下载与缓存，24 项
- 歌词与播放画面，7 项

### 资源与发布

- `M` `AGENTS.md`
- `M` `CHANGELOG.md`
- `M` `README.md`
- `M` `Scripts/build-app.sh`
- `D` `docs/assets/platform-capabilities.png`
- `A` `docs/assets/screenshots/ios/artist.png`
- `M` `docs/assets/screenshots/ios/comments.png`
- `A` `docs/assets/screenshots/ios/coverflow-library.png`
- `A` `docs/assets/screenshots/ios/coverflow-songs.png`
- `A` `docs/assets/screenshots/ios/explore.png`
- `M` `docs/assets/screenshots/ios/featured.png`
- `M` `docs/assets/screenshots/ios/home.png`
- `M` `docs/assets/screenshots/ios/landscape-player.png`
- `A` `docs/assets/screenshots/ios/library.png`
- `M` `docs/assets/screenshots/ios/lyrics.png`
- `A` `docs/assets/screenshots/ios/player.png`
- `A` `docs/assets/screenshots/ios/playlist.png`
- `M` `docs/assets/screenshots/ios/search.png`
- `M` `docs/assets/screenshots/ipad/artist.png`
- `M` `docs/assets/screenshots/ipad/comments.png`
- `M` `docs/assets/screenshots/ipad/explore.png`
- `M` `docs/assets/screenshots/ipad/home.png`
- `A` `docs/assets/screenshots/ipad/library.png`
- `M` `docs/assets/screenshots/ipad/player.png`
- `M` `docs/assets/screenshots/ipad/playlist.png`
- `A` `docs/assets/screenshots/ipad/search.png`
- `D` `ios/CodaIOS/Assets.xcassets/FavoriteHeart.imageset/Contents.json`
- `D` `ios/CodaIOS/Assets.xcassets/FavoriteHeart.imageset/heart.svg`
- `D` `ios/CodaIOS/Assets.xcassets/FavoriteHeartFilled.imageset/Contents.json`
- `D` `ios/CodaIOS/Assets.xcassets/FavoriteHeartFilled.imageset/heart.svg`
- `D` `ios/CodaIOS/Assets.xcassets/HeartPulse.imageset/heart-pulse.svg`
- `D` `ios/CodaIOS/Assets.xcassets/LyricsTranslate.imageset/Contents.json`
- `D` `ios/CodaIOS/Assets.xcassets/LyricsTranslate.imageset/translate.png`
- `D` `ios/CodaIOS/Assets.xcassets/LyricsTranslate.imageset/translate@2x.png`
- `D` `ios/CodaIOS/Assets.xcassets/LyricsTranslate.imageset/translate@3x.png`
- `D` `ios/CodaIOS/Assets.xcassets/PlaylistAdd.imageset/list-plus.svg`
- `R086` `ios/CodaIOS/Assets.xcassets/ProfileDownloads.imageset/Contents.json` → `ios/CodaIOS/Assets.xcassets/PlaylistAddBodian.imageset/Contents.json`
- `A` `ios/CodaIOS/Assets.xcassets/PlaylistAddBodian.imageset/bodian-plus.svg`
- `R086` `ios/CodaIOS/Assets.xcassets/PlaylistAdd.imageset/Contents.json` → `ios/CodaIOS/Assets.xcassets/PlaylistAddKugou.imageset/Contents.json`
- `A` `ios/CodaIOS/Assets.xcassets/PlaylistAddKugou.imageset/kugou-plus.svg`
- `A` `ios/CodaIOS/Assets.xcassets/PlaylistAddNetease.imageset/Contents.json`
- `A` `ios/CodaIOS/Assets.xcassets/PlaylistAddNetease.imageset/netease-plus.svg`
- `R087` `ios/CodaIOS/Assets.xcassets/ProfilePlayRanking.imageset/Contents.json` → `ios/CodaIOS/Assets.xcassets/PlaylistAddQQ.imageset/Contents.json`
- `A` `ios/CodaIOS/Assets.xcassets/PlaylistAddQQ.imageset/qq-plus.svg`
- `R086` `ios/CodaIOS/Assets.xcassets/HeartPulse.imageset/Contents.json` → `ios/CodaIOS/Assets.xcassets/PlaylistAddQishui.imageset/Contents.json`
- `A` `ios/CodaIOS/Assets.xcassets/PlaylistAddQishui.imageset/qishui-plus.svg`
- `D` `ios/CodaIOS/Assets.xcassets/ProfileDownloads.imageset/folder-down.svg`
- `D` `ios/CodaIOS/Assets.xcassets/ProfilePlayRanking.imageset/podium.svg`
- `A` `site/assets/donate-alipay.png`
- `A` `site/assets/donate-wechat.png`
- `M` `site/assets/screenshots/ios/artist.png`
- `M` `site/assets/screenshots/ios/comments.png`
- `A` `site/assets/screenshots/ios/coverflow-library.png`
- `A` `site/assets/screenshots/ios/coverflow-songs.png`
- `A` `site/assets/screenshots/ios/explore.png`
- `M` `site/assets/screenshots/ios/featured.png`
- `A` `site/assets/screenshots/ios/frame-landscape.png`
- `M` `site/assets/screenshots/ios/home.png`
- `M` `site/assets/screenshots/ios/landscape-player.png`
- `A` `site/assets/screenshots/ios/library.png`
- `M` `site/assets/screenshots/ios/lyrics.png`
- `M` `site/assets/screenshots/ios/playlist.png`
- `M` `site/assets/screenshots/ios/search.png`
- `M` `site/assets/screenshots/ipad/artist.png`
- `M` `site/assets/screenshots/ipad/comments.png`
- `M` `site/assets/screenshots/ipad/home.png`
- `A` `site/assets/screenshots/ipad/library.png`
- `M` `site/assets/screenshots/ipad/playlist.png`
- `M` `site/assets/screenshots/ipad/search.png`
- `A` `site/assets/video/iphone-coverflow.jpg`
- `A` `site/assets/video/iphone-coverflow.mp4`
- `M` `site/index.html`
- `M` `site/style.css`

### 阶段一部分

- `M` `Sources/Coda/CodaApp.swift`
- `M` `Sources/Coda/Core/API/PlatformMusicAPI.swift`
- `M` `Sources/Coda/Core/Models/Models.swift`
- `M` `Sources/Coda/Core/Storage/SettingsManager.swift`
- `M` `Sources/Coda/DesignSystem/Components.swift`
- `M` `Sources/Coda/DesignSystem/Theme.swift`
- `M` `Sources/Coda/Features/IOSMainWindow.swift`
- `M` `Sources/Coda/Features/MainWindow.swift`
- `M` `Sources/Coda/Features/Navigation.swift`
- `M` `Sources/Coda/Features/Pages/LibraryPages.swift`
- `M` `Sources/Coda/Features/Pages/LibraryView.swift`
- `M` `Sources/Coda/Features/Pages/SettingsView.swift`
- `M` `Sources/Coda/Features/Player/PlayerBar.swift`
- `M` `Sources/Coda/Features/SidebarView.swift`
- `M` `Sources/Coda/Resources/en.lproj/Localizable.strings`
- `M` `Sources/Coda/Resources/zh-Hans.lproj/Localizable.strings`
- `M` `Sources/iOS&iPadOS/CodaIOSApp.swift`

### 搜索与探索

- `A` `Sources/Coda/Core/API/AggregateSearch.swift`
- `A` `Sources/Coda/Core/Models/SearchIdentity.swift`
- `A` `Sources/Coda/Core/Storage/DownloadSourceSearch.swift`
- `A` `Sources/Coda/Core/Storage/PlatformPages.swift`
- `A` `Sources/Coda/Features/Explore/AggregateExplore.swift`
- `M` `Sources/Coda/Features/Explore/ExploreShelves.swift`
- `M` `Sources/Coda/Features/Explore/ExploreView.swift`
- `M` `Sources/Coda/Features/Explore/QQMusicBrowseView.swift`
- `M` `Sources/Coda/Features/Pages/SearchView.swift`
- `A` `Sources/Coda/Features/Shared/PlatformPageSwitching.swift`
- `A` `Tests/CodaCoreTests/AggregateSearchTests.swift`
- `A` `Tests/CodaCoreTests/DownloadSourceSearchTests.swift`
- `A` `Tests/CodaCoreTests/PlatformPagesTests.swift`

### 其余功能与平台适配

- `M` `Sources/Coda/Core/API/BodianMusicAPI.swift`
- `M` `Sources/Coda/Core/API/NeteaseAPI.swift`
- `M` `Sources/Coda/Core/API/Providers/KugouMusicAPI.swift`
- `M` `Sources/Coda/Core/API/Providers/QQMusicAPI.swift`
- `M` `Sources/Coda/Core/API/SongCommentsAPI.swift`
- `M` `Sources/Coda/Core/Models/Track.swift`
- `M` `Sources/Coda/Core/Storage/PlaylistContent.swift`
- `M` `Sources/Coda/Core/Sync/SyncedPreferences.swift`
- `M` `Sources/Coda/DesignSystem/Cards.swift`
- `M` `Sources/Coda/Features/Detail/AlbumDetailView.swift`
- `M` `Sources/Coda/Features/Detail/ArtistDetailView.swift`
- `M` `Sources/Coda/Features/Detail/PlaylistDetailHero.swift`
- `M` `Sources/Coda/Features/Detail/PlaylistDetailView.swift`
- `A` `Sources/Coda/Features/Home/FlowingMixArtwork.swift`
- `A` `Sources/Coda/Features/Home/ListeningModeCard.swift`
- `D` `Sources/Coda/Features/Home/ListeningModeTiles.swift`
- `M` `Sources/Coda/Features/Pages/AboutView.swift`
- `M` `Sources/Coda/Features/Player/DesktopNowPlayingPresentation.swift`
- `M` `Sources/Coda/Features/Player/NowPlayingAddToPlaylistColumn.swift`
- `A` `Sources/Coda/Features/Player/NowPlayingArtworkSwipe.swift`
- `M` `Sources/Coda/Features/Player/NowPlayingPresentation.swift`
- `M` `Sources/Coda/Features/Player/NowPlayingView.swift`
- `M` `Sources/Coda/Features/Player/SongCommentsColumn.swift`
- `M` `Sources/Coda/Features/Shared/AppNavigationBarBackground.swift`
- `M` `Sources/Coda/Features/Shared/DesktopNavigationTransition.swift`
- `M` `Sources/Coda/Features/Shared/PanelRefresh.swift`
- `M` `Sources/Coda/Features/Shared/ProfileDetailLayout.swift`
- `A` `Sources/Coda/Features/Shared/ShakeToRotate.swift`
- `M` `Sources/Coda/Features/Shared/TrackList.swift`
- `M` `Sources/Coda/Features/Shared/TrackListScrollView.swift`
- `M` `Sources/iOS&iPadOS/Config/Shared.xcconfig`
- `M` `Tests/CodaCoreTests/NeteaseCDNHostTests.swift`
- `M` `Tests/CodaCoreTests/QishuiMusicTests.swift`

### 阶段一

- `M` `Sources/Coda/Core/API/MusicServiceCatalog.swift`
- `M` `Sources/Coda/Core/API/Providers/KugouMusicAuth.swift`
- `M` `Sources/Coda/Core/API/Providers/QQMusicAuth.swift`
- `M` `Sources/Coda/Core/Storage/AccountStore.swift`
- `A` `Sources/Coda/Core/Storage/AggregateMode.swift`
- `M` `Sources/Coda/Core/Storage/MusicAccountManager.swift`
- `M` `Sources/Coda/Core/Storage/MusicProvider.swift`
- `M` `Sources/Coda/DesignSystem/ButtonStyles.swift`
- `A` `Sources/Coda/DesignSystem/LibraryStackIcon.swift`
- `A` `Sources/Coda/DesignSystem/MusicProviderStyle.swift`
- `A` `Sources/Coda/DesignSystem/PlatformMark.swift`
- `M` `Sources/Coda/Features/GlassTabBar.swift`
- `A` `Sources/Coda/Features/Pages/LibraryAccountHeader.swift`
- `M` `Sources/Coda/Features/Pages/LoginSheet.swift`
- `A` `Sources/Coda/Features/Pages/MusicAccountCard.swift`
- `M` `Sources/Coda/Features/Pages/MusicAccountsSection.swift`
- `M` `Sources/Coda/Features/Pages/OnboardingView.swift`
- `M` `Sources/Coda/Features/Pages/PlatformLoginSheet.swift`
- `A` `Sources/Coda/Features/Shared/AccountSwitcherCard.swift`
- `A` `Sources/Coda/Features/Shared/QRLoginLifecycle.swift`
- `A` `Tests/CodaCoreTests/AggregateModeTests.swift`
- `M` `Tests/CodaCoreTests/MusicProviderTests.swift`
- `M` `Tests/CodaCoreTests/MusicServiceCatalogTests.swift`

### 聚合页面与曲库

- `M` `Sources/Coda/Core/API/QishuiListeningScenes.swift`
- `M` `Sources/Coda/Core/Models/PlaylistCoverSource.swift`
- `A` `Sources/Coda/Core/Storage/AggregateCollections.swift`
- `A` `Sources/Coda/Features/Home/AggregateHomeModel.swift`
- `A` `Sources/Coda/Features/Home/AggregateHomeView.swift`
- `A` `Sources/Coda/Features/Home/FeaturedCard.swift`
- `M` `Sources/Coda/Features/Home/HomeBrowseView.swift`
- `M` `Sources/Coda/Features/Home/HomeCoverShelf.swift`
- `D` `Sources/Coda/Features/Home/HomeDiscoverySections.swift`
- `D` `Sources/Coda/Features/Home/HomeRecommendationPageView.swift`
- `M` `Sources/Coda/Features/Home/HomeSongRecommendationLists.swift`
- `M` `Sources/Coda/Features/Home/HomeView.swift`
- `D` `Sources/Coda/Features/Home/QishuiHomeView.swift`
- `A` `Sources/Coda/Features/Home/QishuiScenesModule.swift`
- `M` `Sources/Coda/Features/Pages/CollectionsView.swift`
- `M` `Sources/Coda/Features/Pages/DailySongsView.swift`
- `A` `Sources/Coda/Features/Pages/LikedSongsView.swift`
- `A` `Sources/Coda/Features/Shared/AggregateLibrarySections.swift`
- `A` `Sources/Coda/Features/Shared/CoverFlowFlip.swift`
- `A` `Sources/Coda/Features/Shared/CoverFlowPlayback.swift`
- `A` `Sources/Coda/Features/Shared/CoverFlowView.swift`
- `A` `Sources/Coda/Features/Shared/PhoneCoverFlow.swift`
- `M` `Sources/Coda/Features/Shared/ScenePreservingScrollView.swift`
- `A` `Tests/CodaCoreTests/AggregateCollectionsTests.swift`
- `A` `Tests/CodaCoreTests/AggregateExploreTests.swift`
- `M` `Tests/CodaCoreTests/KugouCloudLibraryTests.swift`
- `M` `Tests/CodaCoreTests/KugouLibraryLiveTests.swift`
- `A` `Tests/CodaCoreTests/LikedPlaylistCoverTests.swift`

### 播放调度与历史

- `A` `Sources/Coda/Core/Player/AutoSourcePreference.swift`
- `M` `Sources/Coda/Core/Player/CloudHistoryReporter.swift`
- `M` `Sources/Coda/Core/Player/KugouPlaybackReporter.swift`
- `A` `Sources/Coda/Core/Player/LocalPlaybackHistory.swift`
- `M` `Sources/Coda/Core/Player/PlaybackHistoryReporter.swift`
- `A` `Sources/Coda/Core/Player/PlaybackPlatforms.swift`
- `M` `Sources/Coda/Core/Player/PlaybackQueuePlan.swift`
- `M` `Sources/Coda/Core/Player/PlayerService.swift`
- `M` `Sources/Coda/Core/Player/PlayerServiceIOS.swift`
- `M` `Sources/Coda/Core/Player/QueuePrefetcher.swift`
- `M` `Sources/Coda/Core/Player/Unblock/AudioSource.swift`
- `M` `Sources/Coda/Core/Player/Unblock/CustomSource/CustomUnblockSource.swift`
- `M` `Sources/Coda/Core/Player/Unblock/UnblockResolver.swift`
- `M` `Sources/Coda/Features/Pages/CustomSourcesSection.swift`
- `M` `Sources/Coda/Features/Player/NowPlayingQualityControl.swift`
- `A` `Sources/Coda/Features/Player/PlaybackSourcePicker.swift`
- `M` `Tests/CodaCoreTests/CustomSourceTests.swift`
- `M` `Tests/CodaCoreTests/KugouPlaybackReportLiveTests.swift`
- `A` `Tests/CodaCoreTests/LocalPlaybackHistoryTests.swift`
- `M` `Tests/CodaCoreTests/QueuePrefetchTests.swift`

### 下载与缓存

- `M` `Sources/Coda/Core/Player/EngineAudioCache.swift`
- `M` `Sources/Coda/Core/Player/StreamingAudioCacheWriter.swift`
- `M` `Sources/Coda/Core/Storage/BackgroundDownloadTransport.swift`
- `A` `Sources/Coda/Core/Storage/CustomSourceDownload.swift`
- `M` `Sources/Coda/Core/Storage/DownloadManager.swift`
- `M` `Sources/Coda/Core/Storage/DownloadModels.swift`
- `M` `Sources/Coda/Core/Storage/ImageCache.swift`
- `M` `Sources/Coda/Core/Storage/OfflineAudio.swift`
- `M` `Sources/Coda/Core/Storage/OfflineAudioValidator.swift`
- `M` `Sources/Coda/Core/Storage/OfflineMetadataStore.swift`
- `M` `Sources/Coda/Core/Storage/OfflineStore.swift`
- `M` `Sources/Coda/Core/Storage/StorageSpaceModel.swift`
- `M` `Sources/Coda/Core/Storage/StorageUsage.swift`
- `M` `Sources/Coda/Features/Pages/DownloadedMusicView.swift`
- `M` `Sources/Coda/Features/Pages/StorageSpaceView.swift`
- `A` `Sources/Coda/Features/Shared/DownloadSourcePicker.swift`
- `M` `Sources/Coda/Features/Shared/MeteredDownloadAlert.swift`
- `M` `Sources/Coda/Features/Shared/TrackDownloadButton.swift`
- `M` `Tests/CodaCoreTests/AudioCacheEvictionTests.swift`
- `A` `Tests/CodaCoreTests/CustomSourceDownloadTests.swift`
- `M` `Tests/CodaCoreTests/DownloadManagerTests.swift`
- `D` `Tests/CodaCoreTests/NeteaseDownloadTests.swift`
- `M` `Tests/CodaCoreTests/OfflineUIFixtureTests.swift`
- `M` `Tests/CodaCoreTests/StorageUsageTests.swift`

### 歌词与播放画面

- `D` `Sources/Coda/Core/Player/Lyrics/LyricFocusCascadePlanner.swift`
- `M` `Sources/Coda/Core/Player/Lyrics/LyricLongToneEmphasis.swift`
- `M` `Sources/Coda/Core/Player/Lyrics/LyricModels.swift`
- `M` `Sources/Coda/Core/Player/Lyrics/LyricPlaybackTimeline.swift`
- `M` `Sources/Coda/Core/Player/Lyrics/TimedLyricTextBuilder.swift`
- `M` `Sources/Coda/Core/Player/LyricsCursor.swift`
- `M` `Sources/Coda/Features/Player/KaraokeLyricLine.swift`
