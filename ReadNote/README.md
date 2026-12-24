# 阅读笔记（ReadNote）

微信文章 → AI 阅读笔记 → 个人知识库的安卓 App。支持局域网同步到墨水屏设备，手机同时可作为网页版服务器。

## 环境要求

- JDK 17–23（推荐 21）
- Android SDK：platforms;android-34 + build-tools;35.0.0
- Gradle Wrapper 已内置，无需单独装 Gradle

## 构建

```bash
# Windows
gradlew.bat assembleDebug
# macOS / Linux
./gradlew assembleDebug
```

输出：`app/build/outputs/apk/debug/app-debug.apk`

本机（Windows + Git Bash）工具链已安装在 `~/.android-app-building/toolchain`，构建前需指定环境变量：

```bash
export JAVA_HOME="C:\\Users\\eluan\\.android-app-building\\toolchain\\jdk-21"
export ANDROID_HOME="C:\\Users\\eluan\\.android-app-building\\toolchain\\sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
cd ReadNote && cmd //c "gradlew.bat assembleDebug"
```

注意：请保留项目根目录的 `debug.keystore`，更换签名会导致已安装的 App 无法覆盖升级。

## 功能与代码地图

| 功能 | 位置 |
| --- | --- |
| 微信分享接收 + 串行处理队列 | `app/src/main/java/com/readnote/app/share/`（ShareReceiverActivity 透明跳板 → ShareProcessWorker 抽水机） |
| 网页文章抓取（微信/通用） | `data/ArticleFetcher.kt` |
| AI 整理（Kimi API） | `ai/LlmClient.kt`（提示词、reasoning_effort 档位、限流识别、SVG 框图清洗） |
| 笔记存储（index.json + 每篇目录） | `data/NoteStore.kt` |
| 局域网同步（手机=服务器） | `sync/SyncServer.kt`（NanoHTTPD，端口 8765）、`sync/SyncClient.kt` |
| 网页版（手机托管） | `app/src/main/assets/webui/index.html`，接口在 SyncServer |
| 推荐流首页 | `MainActivity.kt` + `data/Recommender.kt` |
| 墨水屏模式（纯文本分页阅读器） | `ui/Eink.kt`、`TextReaderActivity.kt` |
| 每周阅读周报（每周五定时） | `weekly/WeeklyReportWorker.kt` |
| 每周自动备份（保留最近 4 份） | `weekly/AutoBackupWorker.kt`（AI 设置 → 自动备份 选择文件夹后开启） |
| 批量刷新 / 原文自动补漏 | `ai/RefreshAllWorker.kt`、`ai/RetryRawNotesWorker.kt` |
| 设置项（SharedPreferences） | `data/Settings.kt` |

## AI 配置

- 端点：`https://api.moonshot.cn/v1`（OpenAI 兼容），模型默认 `kimi-k3`
- API Key 在 App「AI 设置」页填写，不进源码
- `reasoning_effort` 三档（low/medium/high）由设置页控制，仅 k3 系列生效

## 注意

- 包名 `com.readnote.app`，debug 签名；蒲公英自动更新用的是作者自己的账号，二开请换成自己的分发渠道或删掉相关设置项
- 同步是单向的（手机 → 其他设备），以 `Note.updatedAt` 为增量依据
