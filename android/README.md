# 琴判 · Android 原生版

Kotlin + Jetpack Compose 写的平板应用，功能与同目录上一层的网页版一致，并新增 **BLE-MIDI 蓝牙电钢琴直连**（Roland FP-30 / FP-30X 等）。

## 安装

把仓库根目录的 `琴判-Android-debug.apk` 拷到 Android 平板上安装（允许“安装未知来源应用”）。首次打开后：

1. 打开电钢琴电源和琴的蓝牙。
2. 点右上角「未连接电钢琴」→「开始搜索」→ 选名字里带 `FP-30` 的设备。
3. 不要在平板的系统蓝牙设置里先配对，直接在应用内连接。
4. 搜索不到时，确认平板已开启定位（Android 11 及以下搜索 BLE 需要定位服务）。

没有琴也能用：右侧「输入方式」切到「触屏」，直接点下方琴键；或接外接键盘用「键盘」模式（A S D F G H J，Shift 半音，1–7 换组，空格延音踏板）。

## 功能对照

- 读取 MusicXML（`.xml` / `.musicxml` / `.mxl`）与 MIDI（`.mid` / `.midi`）
- 下落音符 + 琴键高亮 + 命中 / 错音 / 漏音判定，练习范围、循环、严格模式、左右手
- 自动弹奏（0.5× / 0.75× / 1× / 1.25×、循环、拖动进度）
- 真实钢琴采样（Salamander Grand Piano V3，CC BY 3.0），Ogg Vorbis，30 个音高，SoundPool 播放
- 结束时弹出成绩单与薄弱小节
- 判定核心 `core/` 与网页版 `piano-core.js` 逐项对照过，`CoreCheck` 可复跑

## 蓝牙说明

- 使用 BLE-MIDI 标准服务 `03B80E5A-EDE8-4B33-A751-6CE34EC4C700` 与特征 `7772E5DB-3868-4112-A1A9-F2669D106BF3`，自行解析数据包（含 13 位毫秒时间戳）。
- 判定时间优先使用 BLE-MIDI 包里的琴端时间戳，而不是到达时间，能抵消一部分传输延迟；但连接间隔带来的抖动仍在，节奏分仅供参考，力度/音高/错漏音判定不受影响。
- 不参与判定：踏板、装饰音、反复记号（反复目前只按谱面顺序弹一遍）——与网页版一致。
- 连接成功后会记住设备，下次启动自动重连。

## 构建

需要 JDK 17、Android SDK（platform 34、build-tools 34.0.0）、Gradle 8.7：

```powershell
$env:JAVA_HOME = '<jdk17>'
$env:ANDROID_HOME = '<android-sdk>'
gradle assembleDebug --no-daemon
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。`local.properties` 里的 `sdk.dir` 指向本机 SDK，不入库。

## 代码结构

| 路径 | 作用 |
| --- | --- |
| `app/src/main/java/com/qinpan/coach/core/` | 乐谱解析（MusicXML / MIDI）、和弦分组、`Coach` 判定引擎（纯 Kotlin，无 Android 依赖） |
| `.../audio/PianoSound.kt` | SoundPool 钢琴采样播放、踏板、自动弹奏排程 |
| `.../ble/BleMidi.kt` | BLE 扫描/连接、BLE-MIDI 数据包解析与时间戳换算 |
| `.../AppController.kt` | 状态机：载入、判定入口、自动弹奏、输入方式、界面状态 |
| `.../ui/PianoStageView.kt` | 自定义 View：下落音符、琴键、触屏按键 |
| `.../ui/AppUi.kt` | Compose 界面：顶栏、侧栏、成绩单、蓝牙对话框 |
| `app/src/main/assets/samples/` | 30 个钢琴采样（Ogg Vorbis） |

## 音源署名

钢琴采样来自 **Salamander Grand Piano V3**，演奏与录制 Alexander Holm，以 [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) 授权。由网页版的 Opus 采样转码为 Ogg Vorbis，未改动音高与音色性质。
