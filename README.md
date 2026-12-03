# 课隙 · Kexi

**下一节课之前，我现在能完成什么？**

课隙是一款面向大学生的 Android 课程作品。它把固定周课表与待办结合起来，根据任务耗时、截止时间、所在区域和赶课预留时间，给出最多三项独立候选，由用户选择一项执行。核心功能离线运行，使用 Java 和 XML 开发。

## 1. 功能入口

| 页面 | 能做什么 |
| --- | --- |
| 今日 | 查看当前或下一节课、可用窗口、推荐任务及计算理由 |
| 课表 | 按星期查看和维护课程，拦截同一天的时间重叠 |
| 任务 | 新建、编辑、删除和筛选任务，查看完成与逾期状态 |
| 统计 | 查看本周完成数、专注时长、最近七天记录及预计／实际耗时 |
| 设置 | 修改通勤预留、通知开关，切换和重置演示模式 |
| 专注页 | 开始、暂停、继续、完成，或结束本次执行但保留任务未完成 |

推荐卡片表示“任选一项”，不是连续执行三项的计划。跨区域任务需要到达后再点击开始，通勤不计入专注时长。

## 2. 开发环境

| 项目 | 配置 |
| --- | --- |
| 开发语言／布局 | Java 17 源码／XML |
| IDE | Android Studio；本机版本 2026.1.3 |
| Gradle 插件／Wrapper | AGP 9.3.2／Gradle 9.5.0 |
| 构建用 JDK | 本机 Android Studio 内置 JBR 25.0.2 |
| 编译／目标 SDK | API 37 |
| 最低 Android 版本 | Android 8.0，API 26 |
| 持久化 | SQLiteOpenHelper、SharedPreferences |
| 主要组件 | Activity、RecyclerView、AlarmManager、BroadcastReceiver |

Java 17 是源码兼容级别，JBR 25 是本机构建进程使用的运行环境，两者用途不同。Android 8.0 以上的设备不需要安装 Java。

首次同步 Gradle 时，若本机缺少依赖，需要联网下载；构建完成后的 App 核心功能不依赖网络。

## 3. 在 Android Studio 中运行

1. 解压源码包，使用 Android Studio 的 **Open** 打开 `KexiAndroid` 文件夹。
2. 在 SDK Manager 中准备 Android SDK API 37 和 Android SDK Build-Tools 36.0.0。
3. 在 Gradle 设置中选用兼容的 JDK；本机使用 Android Studio 内置 JBR 25.0.2。让 IDE 使用项目的 Gradle Wrapper。
4. 等待 Gradle Sync 完成。`local.properties` 中的 SDK 路径与电脑有关，在另一台电脑上应让 Android Studio 重新生成。
5. 选择 API 26 以上的模拟器，或已授权 USB 调试的 Android 手机，运行 `app`。
6. 首次使用可以直接录入自己的课表与任务，也可以进入“设置”开启演示模式。

交付目录中的 `Kexi-debug.apk` 可直接传到 Android 设备安装。在文件管理器中打开后，按系统提示允许该安装来源。也可在工程根目录通过 ADB 安装同级交付目录中的 APK。

```sh
adb install -r ../Kexi-debug.apk
```

安装成功后，应用名称为“课隙”。这个 APK 使用课程调试签名。

## 4. 命令行构建与验证

在工程根目录执行：

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
```

依赖已经完整缓存时，可以使用离线方式检查：

```sh
./gradlew --offline assembleDebug testDebugUnitTest lintDebug
```

连接模拟器或真机后执行设备测试：

```sh
./gradlew connectedDebugAndroidTest
```

常见产物：

- APK：`app/build/outputs/apk/debug/app-debug.apk`
- JVM 单元测试报告：`app/build/reports/tests/testDebugUnitTest/index.html`
- Lint 报告：`app/build/reports/lint-results-debug.html`
- 设备测试报告：`app/build/reports/androidTests/connected/`

若离线构建提示缺少依赖，应允许 Gradle 联网完成同步；不要把“离线缓存不全”直接判断为源代码错误。若设备测试没有发现设备，应先确认模拟器启动、USB 调试授权以及 `adb devices` 的连接状态。

## 5. 演示操作

1. 打开“设置”，进入演示模式。首次载入或重置后，示例时间从 **2026 年 11 月 19 日（周四）10:05** 开始推进，下一节课在 **10:50** 开始。
2. 在“今日”确认当前区域，查看 45 分钟课间窗口和推荐理由。
3. 在“任务”新增一个 15 分钟、高优先级、任意地点的任务，再返回“今日”观察推荐变化。
4. 选择一项推荐；若需要换区域，到达后再开始计时。
5. 暂停、继续并点击完成，到“统计”查看记录。
6. 退出并重新打开 App，验证任务和历史记录仍在。

演示时间会随真实时间推进，不会一直停在 10:05；可在设置中调整或重置。精确演示“45 分钟恰好够用”的数学边界时，以单元测试为准，实际点击过程会消耗时间。

演示使用独立数据与设置。重置示例不删除真实数据，演示通知只在应用内预览。运行计时期间不能切换模式或调整演示时间，应先暂停或结束会话。

## 6. 阅读源码的顺序

- `edu.campus.kexi.core`：数据模型、推荐计算和时间接口；算法不依赖 Android 页面。
- `edu.campus.kexi.data`：SQLite、偏好设置、演示时钟、计时状态和通知安排。
- `edu.campus.kexi.ui`：页面、表单、列表及交互。
- `app/src/test`：在本机 JVM 上运行的核心逻辑测试。
- `app/src/androidTest`：需要设备或模拟器的数据库及 Android 行为测试。

先读推荐引擎，再看 Repository 与专注会话，最后阅读页面如何调用这些接口，容易把“计算”“保存”和“显示”的职责分清楚。

## 7. 使用边界

- 课程按周重复，首版不支持单双周、节假日调课或跨午夜课程。
- 区域由用户选择；跨区域时长是手动配置的估计值，不是地图导航结果。
- 后台提醒受 Android 权限、节电及系统调度影响，不能保证精确到秒。拒绝通知权限仍可使用课表、推荐和计时功能。
- 仅保存本机数据，不提供账号、云同步或教务系统导入。
- 任务耗时由用户估计，推荐表示按当前输入能够安排，不保证现实中一定完成。

详细需求、算法、测试矩阵与五分钟答辩提纲见交付目录的《课隙-设计与答辩说明.md》。实际构建与设备测试结果以交付的测试记录为准，不以本文件中的操作步骤替代验证结果。
