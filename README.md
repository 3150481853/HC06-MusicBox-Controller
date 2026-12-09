# HC06-MusicBox-Controller

STM32 智能八音盒的手机控制端（Android / Java）。一个 Activity、不依赖 Gradle、不写 layout XML——界面全部用代码搭，`build.ps1` 一行命令出 APK。

配套硬件是一块 STM32F103C8T6 + HC-06 蓝牙模块的八音盒板：板上有蜂鸣器（无源）、8 颗 LED、8 个琴键、OLED、DHT11。手机通过蓝牙把「音符串」发下去，板子自己发声、亮灯。

- 主通道：**BLE GATT**，服务 `FFE0`、特征 `FFE1`（HC-08 等 BLE 模块、或带 BLE 的 HC-06 固件）
- 兼容通道：**经典蓝牙 SPP**（标准 HC-06，先系统配对 PIN 1234）
- 协议：ASCII 文本，`\r\n` 结尾，串口参数 9600 8N1

## 功能

| 区域 | 作用 |
|---|---|
| 音轨 C4~C5 | 点一下就往下加一个音符（对应简谱 1 2 3 4 5 6 7 高音1） |
| 时值下拉框 | 之后加入的音符用这个长度：16分 / 八分 / 四分（默认）/ 二分 / 全音符 |
| 清空 / 播放 / 停止 | 清空缓冲 / 把缓存音符弹出来 / 停下来 |
| P1 P2 P3 | 板载内置曲（小星星 / 两只老虎 / 生日歌） |
| 流水 音条 全亮 全灭 跟键 | 22 颗流水灯的 5 种灯效 |
| 亮度 −/+ | PWM 调光，0~32 级 |
| 状态 `?` | 让板子回一行状态（`OK T.. B.. L.. N..`） |
| 自定义指令 | 直接敲协议发下去，例如 `T140`、`A5,8`、`L0` |
| 通信日志 | 最近发出的指令（`>`）和板子的回包（`<`） |

编一首曲的流程：选时值 → 连点音符（例如 `1 1 5 5 6 6 5`）→ 点「播放」。缓冲区最多 128 个音符，超出会被板子丢掉；点「清空」重来。

## 实现方法

### 1. 工程形态：不用 Gradle 的最小 APK

整个 App 只有这些文件：

```
app/AndroidManifest.xml                   清单（蓝牙权限、Activity 声明）
app/src/com/musicbox/bt/MainActivity.java 全部代码（约 720 行）
app/res/values/strings.xml                应用名
app/build.ps1                             手工编译流水线
```

`build.ps1` 做的事就是 Gradle 在这个规模下替你做的事：

```
aapt2 compile  →  aapt2 link  →  javac --release 8  →  d8  →  填 classes.dex  →  zipalign  →  apksigner
```

两个必须踩的坑（脚本里已经处理）：

1. `aapt2` / `d8` **不认中文路径**——脚本先把工程复制到 `D:\apkbuild` 再编。
2. `d8.bat` / `apksigner.bat` 走 `%JAVA_HOME%`——必须 `set JAVA_HOME=<jdk17>`（本机默认 jdk8 跑不起来）。

### 2. 界面：纯代码构建

没有 `activity_main.xml`。`buildUi()`（`MainActivity.java:166`）用 `LinearLayout` 手搭：

- `mkRow()` / `addCell()`：把一行切成等宽格子（`layout_weight=1`），按钮自动铺满；
- `mkBtn()` / `mkSection()` / `mkHint()`：统一的按钮、分区标题、灰字提示样式；
- 音符键盘是 3×5 网格（`addPlayPad()`，`:334`），每个按钮 `bind` 一个 `(音高, 时值)`。

好处是**一个文件就能改界面**，不需要 aapt 处理布局资源，编译链短。

### 3. 双通道蓝牙：BLE 优先，SPP 兜底

`connectSelected()`（`:408`）先看选中的设备是否在已配对列表里有 BLE 能力，能走 BLE 就走 `connectBle()`（`:433`），否则走 `connectClassic()`（`:586`）。

**BLE（主通道，跟手）**

```java
BluetoothGatt gatt = dev.connectGatt(this, false, cb);
// onConnectionStateChange(CONNECTED) → gatt.discoverServices()
// onServicesDiscovered → 取 FFE0 服务的 FFE1 特征
//   → setCharacteristicNotification(rx, true)
//   → 写 CCCD(0x2902) = ENABLE_NOTIFICATION
//   → gatt.requestConnectionPriority(CONNECTION_PRIORITY_HIGH)
//   → 发一条握手（`?`）确认通路
```

写数据走 `bleSend()`（`:530`）→ `mBleQueue` 队列 + `nextBleWrite()`（`:535`）串行取；每次写完在 `onCharacteristicWrite` 回调里取下一条，避免 GATT 忙。特征是 `PROPERTY_WRITE_NO_RESPONSE` 时用无响应写（延迟最低），否则退化到有响应写——`mBleNoRsp` 记着这次用的是哪种。

**SPP（HC-06 兼容）**

```java
BluetoothSocket s = dev.createRfcommSocketToServiceRecord(SPP_UUID);
s.connect();                     // 必须先在系统蓝牙里配对过
mOut = s.getOutputStream();
startReader(s.getInputStream()); // 独立线程
```

发送统一走 `mExec`（单线程池），保证同一时刻只有一个线程写 socket；`send()`（`:676`）是唯一出口：拼 `cmd + "\r\n"` → 写出去 → 记进通信日志。UI 更新一律 `mUi.post(...)` 切回主线程。

### 4. 收包：按行切

HC-06/BLE 都会把一行拆成多个包，所以不能假设一次回调就是一整行：`feedBle()`（`:515`）把字节追加进 `StringBuilder mBleLine`，遇到 `\n` 就切一行交给界面（`<` 开头显示在日志里），残留部分留着等下一包。SPP 的 `startReader()`（`:646`）用同样的思路。

### 5. 状态与日志

- `setStatus()`（`:712`）：顶部一行「已连接：HC-06」「连接失败：xxx」；
- `logLine()`（`:702`）：底部日志区，`>` 是发出去的、`<` 是板子回的，最多保留 80 行，`ScrollingMovementMethod` 自动滚到底。

## 协议（App ↔ STM32，ASCII，`\r\n`，9600 8N1）

| 指令 | 含义 |
|---|---|
| `A<音高1-15>,<时值1/2/4/8/16>` | 添加音符。例：`A1,4` = C4 四分音符 |
| `C` | 清空缓冲区 |
| `R` | 播放缓冲区 |
| `S` | 停止 |
| `T<bpm 40-240>` | 速度 |
| `B<亮度 0-32>` | 呼吸/调光 |
| `L<0-4>` | 灯效：0 流水 1 音条 2 全亮 3 全灭 4 跟键 |
| `P1` `P2` `P3` | 内置曲 |
| `?` | 查询状态，回 `OK T<..> B<..> L<..> N<..>` |

音高对应：1=C4 2=D4 3=E4 4=F4 5=G4 6=A4 7=B4 8=C5 … 15=C6。

## 编译

```powershell
# 需要：JDK17、Android SDK build-tools（aapt2/d8/apksigner）、platform android-30
$env:JAVA_HOME = "D:\APP\jdk17"      # 换成你的 JDK17
cd app
.\build.ps1                          # 产出 MusicBoxBT.apk（已签名，可直接安装）
```

仓库里 `app/MusicBoxBT.apk` 是编译好的现成包，可以直接装到手机上试。

## 使用

1. 手机系统设置里先**配对** `HC-06`（PIN `1234`）。App 只列已配对设备，不做扫描。
2. 打开 App → 点「刷新」→ 下拉框选 `HC-06 [xx:xx:...]` → 点「连接」。
3. 顶部显示「已连接：HC-06」后，点音符、点「播放」。

## 已知限制

- **iPhone 连不上 HC-06**：HC-06 是经典蓝牙 SPP，iOS 系统层不开放 RFCOMM，任何 App 都连不上（不是适配问题）。要上苹果得把模块换成 HC-08 之类的 BLE 模块，App 端协议一行不用改。
- App 不做扫描/自动重连，连不上先断开再连一次，或把系统蓝牙关掉重开。
- 缓冲区 128 音符上限在 STM32 侧，超出的会被丢弃。

## 目录

```
app/AndroidManifest.xml                   蓝牙权限 + Activity
app/src/com/musicbox/bt/MainActivity.java 全部逻辑（UI / BLE / SPP / 协议）
app/res/values/strings.xml                应用名
app/build.ps1                             手工编译脚本（aapt2 → javac → d8 → apksigner）
app/MusicBoxBT.apk                        现成安装包
docs/protocol.md                          协议速查（给固件端对齐用）
```

## License

MIT
