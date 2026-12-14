# S Pen Kindle 翻页

用三星平板把 S Pen 的蓝牙侧键转换为经典蓝牙键盘按键，在 Kindle 上翻页。笔悬空时单击翻下一页，快速双击翻上一页。平板无需 Root，已验证的 Kindle 方案使用原生阅读器，KOReader 可按需选用。

- 已经配置好设备，从[使用说明书](docs/使用说明书.md)开始。
- 首次配置、重新配对或 Kindle 重启后恢复，参阅 [Kindle PW6 配置与恢复](docs/Kindle-PW6-配置与恢复.md)。
- 新用户可按[编译与安装](#编译与安装)生成调试 APK。启用 S Pen 实体按键需要先从三星下载 S Pen Remote SDK。

## 实测环境

| 项目 | 已验证的组合 |
| --- | --- |
| 三星平板 | Galaxy Tab S9+（SM-X810），Android 16，One UI 8.5 |
| Kindle | Paperwhite 第 12 代（PW6），固件 `5.19.3.0.1`，已越狱 |
| Kindle 端工具 | Kindle HID Passthrough `v3.21.1`，Kindle Button Mapper `v1.8.2` |
| 阅读器与动作 | Kindle 原生阅读器，手动上一页和下一页、S Pen 单击和双击均已实测 |
| Android 应用 | `io.github.kindlespen`，版本 `1.0`（versionCode `1`），包含深绿色书页图标 |

Android 9（API 28）是安装下限。设备还需提供经典蓝牙 HID Device Profile。S Pen 必须支持蓝牙「隔空操作」和远程侧键，手写兼容性与远程侧键是两项能力。其他固件请对照上游兼容表。 [Android BluetoothHidDevice](https://developer.android.com/reference/android/bluetooth/BluetoothHidDevice) · [三星 S Pen Remote SDK](https://developer.samsung.com/galaxy-spen-remote/s-pen-remote-sdk.html) · [Kindle 机型兼容表](https://github.com/zampierilucas/kindle-hid-passthrough/blob/main/docs/compatibility.md)

## 工程目录

```text
.
├── README.md
├── docs/
│   ├── 使用说明书.md
│   └── Kindle-PW6-配置与恢复.md
├── kindle/
│   └── spen.ini.example              # Kindle Button Mapper 示例
├── artifacts/
│   ├── S-Pen-Kindle-debug.apk         # 本机安装包，含 S Pen SDK
│   └── SHA256SUMS.txt
├── app/
│   ├── build.gradle.kts
│   ├── libs/                         # 本机导入的三星 SDK
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/io/github/kindlespen/
│       │   └── res/                  # 应用图标、通知图标、字符串及主题
│       ├── spenSdk/kotlin/            # 三星 SDK 实现
│       └── noSpenSdk/kotlin/          # 未导入 SDK 时的实现
├── gradle/wrapper/
├── gradlew / gradlew.bat
└── build.gradle.kts / settings.gradle.kts / gradle.properties
```

`app/build/` 是 Gradle 临时输出。留存的 APK 放在 `artifacts/`，它不会受 Gradle 清理影响。三星 SDK 和本机 APK 均按本地文件处理，已配置 Git 忽略规则。Kindle 的配对数据留在设备上，示例里仅有占位地址。

## 编译与安装

### 环境

| 组件 | 版本或要求 |
| --- | --- |
| JDK | 17 |
| Gradle Wrapper | 8.13 |
| Android Gradle Plugin | 8.13.2 |
| Kotlin | 2.2.21 |
| Android SDK | Platform 35、Build Tools 35.0.0、Platform Tools |
| API 版本 | minSdk 28，compileSdk 和 targetSdk 35 |

Android Studio 可用 SDK Manager 安装组件，在「Settings → Build, Execution, Deployment → Build Tools → Gradle」将 Gradle JDK 指到 JDK 17。命令行构建时设置 `JAVA_HOME` 和 `ANDROID_HOME`，并让 `adb` 可从 PATH 调用。首次解析 Gradle 和插件依赖需要网络。Windows 若因中文工程路径触发 AGP 路径检查，使用纯英文路径的源码副本，例如 `D:\Projects\KindleSPen`，并一起复制需要的 `app/libs/`。 [AGP 8.13 兼容环境](https://developer.android.com/build/releases/agp-8-13-0-release-notes#compatibility) · [Android SDK 环境变量](https://developer.android.com/tools/variables)

### 选择构建方式

**先验证蓝牙。** `app/libs/` 中没有 `spen-remote.aar` 或 `spenremote-*.jar` 时，Gradle 使用 `noSpenSdk` 源集。可以注册蓝牙、连接 Kindle 并用界面按钮翻页。启动中转后 S Pen 状态显示「未导入三星 S Pen Remote SDK」。

**启用 S Pen 实体按键。**

1. 登录三星开发者网站，按页面要求下载 S Pen Remote SDK ZIP。 [Galaxy S Pen Remote SDK 下载页](https://developer.samsung.com/galaxy-spen-remote/download.html)
2. 解压后，将 `spenremote-v*.jar` 和 `sdk-v1.0.0.jar` 一起放入 `app/libs/`。本机实测的文件是 `spenremote-v1.0.1.jar` 和 `sdk-v1.0.0.jar`。 [三星 SDK 组件和安装说明](https://developer.samsung.com/galaxy-spen-remote/s-pen-remote-sdk.html)
3. 如果手上是包含 `com.samsung.android.sdk.penremote` 的等效 AAR，把它放到 `app/libs/spen-remote.aar`。若配套 `sdk-*.jar` 单独提供，也放入该目录。Gradle 优先使用固定名称的 AAR。
4. 同步并重新构建。把刚构建的 APK 安装到平板，开启系统「隔空操作」，启动中转后确认 S Pen 正在监听。

### 构建命令

在工程根目录打开 Windows PowerShell，依次构建、确认设备并安装。

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
adb devices
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
```

macOS 和 Linux 可执行 `sh ./gradlew :app:assembleDebug :app:lintDebug`，APK 输出路径相同。也可以用 Android Studio 的 Run 安装。

安装前在平板开启 USB 调试，保持解锁并允许电脑调试。若 `adb devices` 显示 `unauthorized`，先完成平板上的授权。覆盖安装要求同包名和同签名，本机调试证书可以用来覆盖之前在本机签名的版本。 [Android ADB 安装说明](https://developer.android.com/tools/adb#move)

以下命令将**带三星 SDK**的构建产物复制到 `artifacts/`，并更新校验文件。

```powershell
New-Item -ItemType Directory -Path .\artifacts -Force | Out-Null
Copy-Item .\app\build\outputs\apk\debug\app-debug.apk .\artifacts\S-Pen-Kindle-debug.apk
$hash = (Get-FileHash .\artifacts\S-Pen-Kindle-debug.apk -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  S-Pen-Kindle-debug.apk" | Set-Content -Encoding ascii .\artifacts\SHA256SUMS.txt
```

## 实现与可调参数

```text
S Pen 侧键 → 三星框架 → 单击 / 双击判定
                             ↓
平板测试按钮 ─────────→ 蓝牙 HID 键盘 → Kindle UHID 输入
                                              ↓
                                  Button Mapper → 原生阅读器
```

| 文件 | 职责 |
| --- | --- |
| [HidKeyboardManager.kt](app/src/main/java/io/github/kindlespen/HidKeyboardManager.kt) | 获取 HID Profile、注册键盘描述符、读取已配对设备、跟踪连接状态和发送按键 |
| [SPenController.kt](app/src/main/java/io/github/kindlespen/SPenController.kt) | 定义按键源接口，在两次释放之间用 350 ms 窗口判定单击和双击，过滤抖动和长按 |
| [三星 SDK 实现](app/src/spenSdk/kotlin/io/github/kindlespen/SPenButtonSourceFactory.kt) | 用当前 Activity 连接三星框架，监听 `SpenUnit.TYPE_BUTTON` |
| [HidForegroundService.kt](app/src/main/java/io/github/kindlespen/HidForegroundService.kt) | 承载 HID 会话，发布连接状态和中转通知 |
| [MainActivity.kt](app/src/main/java/io/github/kindlespen/MainActivity.kt) | 原生 View 界面、权限请求、设备选择、测试和纯黑保活 |
| [AndroidManifest.xml](app/src/main/AndroidManifest.xml) | 蓝牙与通知权限、`connectedDevice` 前台服务、入口和桌面图标 |

键盘输入报告的 Report ID 为 `1`，报告载荷为 8 字节。按下报告发送约 50 ms 后发送全零释放载荷。按键依次发送，释放失败会短暂重试。

| 动作 | Android 常量 | HID Usage | Kindle Linux 按键码 |
| --- | --- | --- | --- |
| 上一页 | `PREVIOUS_PAGE_USAGE = PAGE_UP` | `0x4B` | `KEY_PAGEUP` / `104` |
| 下一页 | `NEXT_PAGE_USAGE = PAGE_DOWN` | `0x4E` | `KEY_PAGEDOWN` / `109` |

若要改用方向键，在 `HidKeyboardManager.kt` 把上一页改为 `LEFT_ARROW`、下一页改为 `RIGHT_ARROW`。重建 Android APK 时，务必同步修改 Kindle 映射为 Linux 键码 `105` 和 `106`。手动测试按钮和实体按键共用这组常量。

Android 12 及以上的附近设备权限按需请求。发现平板需 `BLUETOOTH_ADVERTISE`，读取配对与连接需 `BLUETOOTH_CONNECT`。Android 13 及以上可批准通知权限以显示服务通知。HID 前台服务和 S Pen 监听的生命周期不同，主界面暂停时应用会解除 S Pen 监听。纯黑模式持续显示当前 Activity，通过 `FLAG_KEEP_SCREEN_ON` 保持点亮，窗口亮度设为 `0.01f`。 [Android 蓝牙权限](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions) · [通知权限](https://developer.android.com/develop/ui/views/notifications/notification-permission) · [前台服务类型](https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device)

## 调试与验收

1. 运行 `:app:assembleDebug :app:lintDebug`。有 SDK 和无 SDK 两种模式可分别验证。
2. 在平板启动中转，等 HID 状态为「已注册」、Kindle 为「已连接」。
3. Kindle 原生阅读器打开一本书并停在中间页，分别验证两个屏幕测试按钮。
4. 确认「S Pen：已连接三星框架 · 监听按键」，手持笔悬空单击一次，再快速双击一次，核对书页变化。
5. 进入纯黑模式重复手势，双击屏幕后确认回到主界面。若从锁屏恢复，重新确认中转连接与按键状态。

开发时可用 `adb logcat -s KindleSPen` 查看应用记录。若 HID 显示已连接但书页不动，优先检查 Kindle 端 Button Mapper 日志。具体日志位置和判断方法见 [Kindle 配置与恢复](docs/Kindle-PW6-配置与恢复.md)。

## 上游项目

- [Kindle HID Passthrough v3.21.1](https://github.com/zampierilucas/kindle-hid-passthrough/releases/tag/v3.21.1) 接收经典蓝牙 HID，并将报告转给 Kindle 的 UHID 输入设备。
- [Kindle Button Mapper v1.8.2](https://github.com/zampierilucas/kindle-button-mapper-rs/releases/tag/v1.8.2) 接收输入事件并执行原生阅读器翻页动作。
- [KindleTweaks Jobman](https://github.com/KindleTweaks/jobman) 提供已越狱 Kindle 的 USB SSH 入口。

## 许可证

项目源码和文档采用 [Apache License 2.0](LICENSE)。
