# MisakaMusic 🎵

一款 **Namida 深色玻璃风 + 网易云式极简毛玻璃播放器** 的安卓网易云音乐第三方客户端（当前版本 **v4.4.0**）。

App 内部实现网易云 `weapi` / `eapi` 加密协议，**无需任何服务器**，设备直连网易云音乐 API。

**扫码登录使用网易云网页版二维码**：二维码地址为 `music.163.com/login?codekey=...`，用网易云手机 App 扫码并确认登录网页版后，
App 从 `Set-Cookie` 里收下 `MUSIC_U` 完成 Cookie 登录 —— 不需要打开浏览器、不需要复制粘贴。

应用图标为《某科学的超电磁炮》御坂美琴。

<div align="center">

![License](https://img.shields.io/badge/license-MIT-blue.svg)
![Android](https://img.shields.io/badge/Android-6.0%2B-brightgreen.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF.svg)
![API](https://img.shields.io/badge/API-23%2B-orange.svg)
![Build](https://github.com/xbfhm/misaka-music/actions/workflows/build.yml/badge.svg)

</div>

---

## ✨ 功能

### 登录（三种方式，任选其一）
1. **扫码登录（默认，推荐）** —— App 申请网易云**网页版**登录二维码
   （`/api/login/qrcode/unikey?type=1`），用网易云手机 App「扫一扫」确认登录网页版，
   `code=803` 时从响应头 `Set-Cookie` 收下 `MUSIC_U`，归一化设备字段后完成 Cookie 登录；
   二维码可保存到相册，只有一部手机也能扫；过期自动换新。
2. **内置网页登录** —— App 里直接打开网易云**官方网页版登录页**
   （`music.163.com/login`），页面是网易云自己的，风控/二维码由官方负责：
   - 支持 **扫码 / 手机号验证码 / 邮箱密码** 三种登录方式；
   - 登录成功后 App 轮询 WebView 的 CookieStore，一出现 `MUSIC_U` 就自动收下，
     再经 `eapi` 校验一次账号资料，通过即完成登录，**全程不用复制粘贴**；
   - 只有一部手机时也能用：网页里的二维码可以长按保存，再用网易云「扫一扫 › 相册」识别。
3. **手动 Cookie 登录（备用）** —— 从浏览器复制 `MUSIC_U` 粘进来，导入时立即校验。

- **登录状态检测**：启动 / 回前台自动校验 Cookie 是否失效，失效时提示重新登录；设置页也可手动检测

### 歌单与搜索
- 「我喜欢的音乐」、我的全部歌单
- **本地歌单**（未登录也能新建 / 重命名 / 删除 / 加歌 / 播放）
- 搜索歌曲 / 搜索用户（搜索栏只在搜索页，首页不再有假搜索框）+ 热门关键词快捷搜索
- 收藏歌单、添加歌曲到歌单（本地歌单与网易云歌单一起选）

### 播放（v4.4.0 简洁毛玻璃播放器）
- 内置 Media3 / ExoPlayer 硬解播放，支持后台播放；状态栏通知 / 锁屏控制 / 蓝牙耳机控制
- **黑胶唱片 / 歌词双舞台**：深色封面模糊氛围背景，点唱片或左右滑动切换旋转黑胶与居中滚动歌词
- **毛玻璃歌词 UI**：当前行加粗居中高亮，「双语歌词 / 纯原文 / 纯翻译」三模式切换，±600ms 容差翻译匹配与长按偏移校准
- **毛玻璃音质面板与音质胶囊**：进度条下方居中毛玻璃胶囊实时显示实际下发音质与码率，弹窗切换 Hi-Res / 无损 FLAC / 极高 320k / 较高 192k / 标准 128k，自动逐级降级并展示真实下发档位自检
- **完整四模式与队列**：顺序 / 列表循环 / **单曲循环** / 随机（记忆模式）；新增**播放队列弹窗**（跳播/删歌）与**「下一首播放」**
- **一键红心喜欢**（同步网易云云端收藏，未登录存本地）、歌曲详情、失败可重试的序号歌单页、带环形进度圈的毛玻璃悬浮迷你条
- **听歌时长云端同步**：NCBL zstd + ChaCha20 + RSA 客户端日志上报（PLV/PLD）+ 网页口径 weblog 双通道，每累计 30 秒增量上报时长，支持在「我的 → 听歌足迹」查看云端累计/本周收听时长与「设置 → 听歌记录同步」一键自检
- **定时关闭**：预设 / 自定义分钟数，可「播完当前歌曲后停止」，最后 10 秒音量渐弱
- **定时播放**：设定每天某个时间自动开始播放上次的歌单（闹钟实现，进程被回收也能拉起）

### 界面与动效（v4.3.0 深色 Namida 玻璃）
- 恢复 v3.9.0 深色 Namida 主题与彩虹色散描边液态玻璃导航胶囊，保留网页扫码登录、环境光、波形进度条等新功能
- 播放页 / 歌词页封面取色环境光与封面实时模糊背景（API 31+ GPU RenderEffect，低版本 BlurUtil 预模糊）
- 首页 / 排行榜单一加载指示器：骨架呼吸、下拉刷新、底部翻页严格互斥，不再出现两个加载动画叠加

### 个性化（v3.6 Liquid Glass）
- **动态取色**：从封面提取种子色并归一化成一套完整配色（主色/容器色/前景色），
  状态栏、底部导航、进度条、播放键、歌词高亮、列表高亮全站统一，换歌 420ms 平滑过渡；
  可在设置中关闭动态取色或改用固定主题色（10 种预设）
- **玻璃拟态（Liquid Glass）**：顶栏 / 迷你播放条 / 底部导航 / 搜索框 / 播放页信息卡 /
  歌词页操作条统一为「半透明白 + 高光描边」的磨砂玻璃，且底色会轻微带上主色
- **自定义背景**：6 张内置二次元插画 + 从相册选图（持久化授权）、毛玻璃强度、背景暗度、
  背景缓慢呼吸微动效（自研三次盒式模糊，Android 6.0 起步都支持）
- **播放历史**：本地记录最近播放（最多 300 首，同一首歌去重置顶），一键清空
- **本地歌单**：不需要登录也能新建歌单、把歌加进去并播放
- **音质真的生效 + 音质自检**：切档后立即按新档位重解析并续播；
  自检会列出「请求档位 / 实际档位 / 实际码率 / 文件大小」，被降级时明确告警
- **歌词平滑跟随**：进歌词页立刻居中当前行，之后平滑滚动，不再硬跳
- 自动连播
- **听歌记录同步**：播放记录上报网易云（最近播放 / 听歌排行 / 累计听歌时长），
  weapi + eapi 双通道，可在设置中开关


### 听歌足迹与云端听歌记录（v4.3.0 新增）
- 「我的 → 网易云听歌足迹」：云端累计听歌时长、本周听歌时长、今日云端已听首数、近 7 天每日时长柱图、听歌天数与周报告成就。
- 「我的 → 云端听歌记录」：最近收听（云端最近 100 首）、本周听歌排行（真实播放次数）、累计听歌排行，点击直接播放。
- **可选自建反代**：默认官方加密接口直连（Cookie 不出本机给第三方）。如自建了 `NeteaseCloudMusicApi` 服务，可在「我的 → 听歌接口反代设置」填 `https://` 地址；拉取失败会自动回退官方接口。注意：反代服务器会收到你的 Cookie，务必只填自己搭建的地址。

### 运行日志与错误反馈（v4.3.0 新增）
- 「我的 → 运行与报错日志」（或首页左上角品牌文字 5 连击）：分级筛选（全部 / 报错 / 登录同步 / 播放接口 / 警告+错误）、颜色高亮、实时滚动。
- 日志落盘持久化（重启不丢），自动脱敏 Cookie / `MUSIC_U` / token，支持一键复制、分享导出、崩溃日志查看与复制。
- 设置页「听歌记录同步自检」结果持久展示，并附带详细诊断日志。

## 🛠 技术栈

| 组件 | 技术 |
|------|------|
| 语言 | Kotlin |
| UI | ViewBinding + Material Components 3 |
| 播放 | Media3 / ExoPlayer |
| 后台 | MediaSessionService + 前台通知 |
| 网络 | OkHttp + 自实现 weapi / eapi 加密 |
| 图片 | Glide + Palette 取色 |
| 异步 | Kotlin Coroutines |

## 📱 系统要求

- Android 6.0（API 23）及以上
- 无需额外权限（除通知权限用于后台播放）

## 🚀 构建

### GitHub Actions（推荐，无需电脑）

1. Fork 本仓库
2. 修改 `overlay/` 目录下的覆盖文件（纯文本源码覆盖层，构建时会自动覆盖到解压后的工程上），
   或直接替换根目录的 `misakamusic.zip`
3. 推送到 `main` 自动触发 Actions 构建（JDK 17 + Gradle 8.5）
4. 构建成功会自动发布到 Releases，并把包含本次改动的工程重新打包回根目录 `misakamusic.zip`（同时同步根目录 `CHANGELOG.md`、`README.md`）
5. 在 Actions / Releases 页面下载 APK

### 本地构建

```bash
# 需要 JDK 17 + Android SDK
gradle assembleDebug
```

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`

> 仓库内自带固定密钥库 `app/misaka-release.jks`（alias `misaka`），debug / release 都用它签名，
> 因此**每次构建出来的 APK 签名一致，新版本可以直接覆盖安装**，不需要先卸载旧版本。
> 该密钥仅用于个人项目签名，请勿用于正式上架。

## 📁 项目结构

```
app/src/main/
├── java/com/xbfhm/misakamusic/
│   ├── App.kt                    # Application 初始化
│   ├── crypto/NeteaseCrypto.kt   # weapi / eapi 加密实现
│   ├── model/Models.kt           # 数据模型
│   ├── net/
│   │   ├── Http.kt               # OkHttp 封装
│   │   ├── NeteaseApi.kt         # 网易云 API 客户端
│   │   ├── Session.kt            # 登录态 / Cookie 管理
│   │   └── Device.kt             # 设备信息模拟
│   ├── player/
│   │   ├── PlayerEngine.kt       # 播放引擎（切歌/模式/上报）
│   │   └── PlaybackService.kt    # 后台播放服务
│   ├── ui/                       # Activity / Fragment / Adapter
│   └── util/Logger.kt            # 内存日志（调试用）
└── res/
    ├── layout/                   # 布局文件
    ├── values/                   # 颜色/主题/字符串
    └── drawable/                 # 图标/形状
```

## 📜 更新日志

详见 [CHANGELOG.md](CHANGELOG.md)。

## 🔒 安全与隐私（v4.0.0 安全审查）

这个 App 的核心机密只有一个：**`MUSIC_U`**。它等价于账号密码 —— 谁拿到它，谁就能登录你的账号。
所以 v4.0.0 做了一轮针对性加固：

| 项目 | 措施 |
|------|------|
| **Cookie 落盘** | 用 **Android Keystore** 里的 AES-256-GCM 密钥加密后写入 `SharedPreferences`（`cookies_enc`），密钥材料不出 TEE，磁盘上不再有明文 `MUSIC_U`；Keystore 不可用时自动回退明文，不会因为加密把登录搞丢 |
| **旧数据迁移** | 升级上来首次启动自动把旧的明文 cookie 加密，并删除明文键 |
| **系统备份** | `allowBackup=false` + `fullBackupContent=false`：`adb backup` / 云备份 / 换机迁移都拿不到登录信息 |
| **网络传输** | `usesCleartextTraffic=false` + `network_security_config`：全站强制 HTTPS，**只信任系统证书**（装了自签证书也抓不到包）；只有网易云图片 CDN `*.music.126.net` 允许 http（历史图片 URL） |
| **内置 WebView** | 不注入任何 `addJavascriptInterface`；`allowFileAccess=false`、`allowContentAccess=false`、禁止混合内容、关闭多窗口；只允许在 `*.163.com / *.126.net / *.127.net / *.netease.com` 内跳转，其它域名一律拦截；关闭 `WebView.setWebContentsDebuggingEnabled` |
| **退出登录** | 同时清空 App 会话与 WebView CookieStore，下次打开网页登录不会复用旧会话 |
| **日志** | `Logger` 统一对 `MUSIC_U / MUSIC_A / __csrf / SESSDATA / token` 打码（只留前 4 位），复制日志发人也不会泄露凭据 |
| **组件暴露** | 除启动页 `MainActivity` 外全部 `android:exported="false"` |
| **签名口令** | `app/build.gradle` 的口令支持 `MISAKA_STORE_PASS` / `MISAKA_KEY_PASS` 环境变量覆盖，换密钥库时不必再改源码 |
| **不收集数据** | 无任何自建服务器、无统计 SDK、无崩溃上报，所有请求设备直连网易云官方域名 |

> ⚠️ **关于仓库里的 `app/misaka-release.jks`**
> 这是个人项目的**更新签名**（为了每次构建出来的 APK 能覆盖安装而公开在仓库里），
> 它的作用只是「证明这个 APK 来自同一个作者」，**不是账号凭据**，泄露不会导致你的账号被盗。
> 但它意味着别人也能签出「同签名」的 APK，所以请**只从本仓库的 Releases / 网站下载**，
> 并核对下面公布的 SHA-256。

### 安装包校验

发布在 [Releases](https://github.com/xbfhm/misaka-music/releases) 的 APK 会附 SHA-256。
手机上可以用 MT 管理器 / 文件管理器查看摘要比对（也可以在电脑上 `sha256sum MisakaMusic_x.y.z.apk`）。
摘要对不上 = 文件被改过，别装。

## 🔐 合规与隐私

### 隐私说明
- 本软件**不收集、不存储、不上传任何个人信息**，无任何服务器端。
- 登录 Cookie（`MUSIC_U`）**加密**保存在设备本地（Android Keystore + AES-256-GCM），仅用于登录**用户本人**的网易云账号，绝不外传。
- 内置网页登录加载的是网易云官方页面，App 不读取、不记录你在页面上输入的任何内容，只读取登录完成后的会话 Cookie。
- 所有请求均由设备直接发往网易云官方服务器，不经过任何第三方中转。
- 播放记录、收藏、歌单等操作均作用于用户本人账号。

### 版权声明
- 本软件**不存储、不缓存、不传播任何音乐文件**。所有音频、歌词、封面均通过网易云公开接口实时获取。
- 歌曲、歌词、封面等相关内容的著作权及其他权利均归**网易云音乐及相应权利人**所有。

### 付费与 VIP
- 本软件**不提供任何破解、绕过付费或 VIP 特权白嫖功能**。
- VIP / 付费歌曲需用户拥有**合法的网易云会员权限**方可正常播放。
- 请勿将本软件用于规避付费或侵害他人权益。

### 使用风险提示
- 本软件使用网易云**非公开接口**（weapi / eapi），接口可能随时变动、失效或触发风控。
- 使用本软件可能违反网易云音乐服务条款，**账号存在被限制的风险，用户需自行承担**。

## 📦 第三方开源许可

本项目使用了以下开源库（均为 Apache-2.0 等宽松许可）：

| 库 | 用途 | 许可 |
|------|------|------|
| AndroidX（core / appcompat / fragment / recyclerview / palette / constraintlayout / swiperefreshlayout） | 基础组件 | Apache-2.0 |
| Material Components for Android | Material 3 UI | Apache-2.0 |
| AndroidX Media3 / ExoPlayer | 播放引擎 | Apache-2.0 |
| OkHttp | 网络请求 | Apache-2.0 |
| Glide | 图片加载 | Apache-2.0 |
| ZXing | 二维码生成 | Apache-2.0 |
| Kotlinx Coroutines | 异步 | Apache-2.0 |

## 🙏 致谢

- [NeteaseCloudMusicApi](https://github.com/Binaryify/NeteaseCloudMusicApi) — 网易云音乐接口协议参考
- [MikuBeat](https://github.com/Pafonshaw/MikuBeat) — Material Design 3 界面设计参考
- [Namida](https://github.com/namidaco/namida) — 播放器视觉风格参考
- [yesplaymusic](https://github.com/qier222/YesPlayMusic) — scrobble 上报方案参考

## ⚖️ 免责声明

1. 本软件**仅用于个人学习与技术研究**，严禁用于任何商业用途或牟利行为。

2. 本软件与网易云音乐（杭州网易云音乐科技有限公司）**无任何关联、合作、代理、授权或隶属关系**。项目名称、图标及界面均不构成任何形式的官方暗示或背书。

3. 本软件**不存储、不提供、不传播任何音乐文件**。所有音频均通过网易云音乐公开接口实时获取，歌曲、歌词、封面等相关内容的著作权及其他权利均归网易云音乐及相应权利人所有。

4. 用户通过本软件登录的账号、产生的播放记录及收藏等行为，均作用于用户本人账号。请勿使用本软件从事任何侵害他人权利、规避付费或违反相关服务条款的行为。

5. 网易云音乐接口属其平台资源，若接口发生变动、失效、风控或依据法律要求，本软件可能随时停止维护，开发者不承担由此产生的任何损失。

6. 本软件为开源项目，任何人可查看、修改及分发源码，但须保留本声明。因第三方修改版本所引发的问题，与原作者无关。

## 📄 许可证

本项目基于 [MIT 许可证](LICENSE) 开源。

**注意**：MIT 许可证仅适用于本项目源代码。通过本软件访问的网易云音乐内容（歌曲、歌词、封面等）的版权归网易云音乐及相应权利人所有，不在本许可证覆盖范围内。

## 📮 联系

- 邮箱：2563805217@qq.com
- 仓库：[github.com/xbfhm/misaka-music](https://github.com/xbfhm/misaka-music)