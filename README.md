# 记账（malk-accounts）

轻量级个人记账 Android App（Kotlin + Jetpack Compose Material 3），直连 WPS AirScript 表格接口做云端账本增删改查，内置零依赖本地自然语言记账解析器。

## 核心特性

- **一句话快记（支持语音输入）**：基于加权标签词典 + 中文数字/日期时间正则 + 原句残差抽备注（`AccountParser.kt` + `assets/taxonomy.json`），零网络、零模型依赖，手机输入法语音口述后毫秒级自动识别收支、次类、金额、日期时间与备注。
- **左右滑切页 & 细腻动效**：`HorizontalPager` 支持左右滑动切换「记账 / 账本」，顶部指示条连续跟手；底部弹层（日期/时间滚轮、编辑记录）平滑进出场，总览金额与支出构成条形图带过渡动画。
- **离线缓存 + 乐观更新**：本地内存与磁盘 JSON 缓存（`RecordCache.kt`）实现首屏与切月秒开，记账/改删单次请求后即时更新界面并后台对齐服务端，两页均支持下拉刷新。
- **纯 Compose 滚轮与沉浸式界面**：自绘吸附滚轮（支持点按定位与轻触感反馈），Edge-to-Edge 浅色沉浸状态栏，自适应矢量图标；Release 包开启 R8 压缩与资源裁剪后约 **1.2 MB**。

## 技术栈

- Kotlin 2.1.21 · Jetpack Compose (BOM `2024.09.00`, Material 3)
- AGP 8.11.1 · Gradle 8.14.3 · JDK 21
- `minSdk 26` / `targetSdk 35` / `compileSdk 36`

## 本地构建与测试

```bash
# 运行解析器单元测试
./gradlew :app:testDebugUnitTest

# 构建 Debug / Release APK
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

首次运行 App 时在「首次配置」页填入 WPS AirScript 接口地址与 Token，仅保存在本机 `SharedPreferences`。
