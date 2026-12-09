# HC06-MusicBox-Controller

一个面向蓝牙八音盒的 **Android 控制端**参考实现：单 Activity、纯 Java、不依赖 Gradle、不使用 layout XML，界面完全由代码构建；通过 **BLE GATT 或经典蓝牙 SPP** 把音符指令下发给下位机固件，并接收状态回包。

项目只包含手机端（UI、连接管理、协议编解码、构建脚本）与一份与硬件解耦的协议说明，**不绑定任何具体板卡型号或器件参数**——音高数量、缓冲区上限、串口参数等均作为协议参数，由固件端自行配置。

![系统结构](docs/arch.svg)

## 特性

- **双通道连接**：BLE GATT 为主通道（延迟低、无需系统配对），经典 SPP 为兼容通道（适配常见透传模块）。
- **无构建系统依赖**：`aapt2 → javac → d8 → zipalign → apksigner` 七步流水线，一条命令产出已签名 APK。
- **单文件工程**：全部界面与逻辑在 `MainActivity.java`，便于裁剪、移植与二次开发。
- **按行分帧**：对 BLE 拆包、粘包做缓冲处理，不假设"一次回调即一帧"。
- **可观测**：界面内置通信日志（发送 `>` / 接收 `<`），便于联调固件。
- **协议与实现分离**：`docs/protocol.md` 独立描述帧格式与指令集，可替换为其它自定义协议。

![界面示意](docs/ui.svg)

## 系统结构

```
┌──────────────┐   BLE GATT (FFE0/FFE1)   ┌────────────┐   UART   ┌──────────────┐
│  Android App │ ───────────────────────▶ │ 蓝牙模块    │ ───────▶ │  主控固件     │
│  (本仓库)     │      或 经典 SPP (RFCOMM)  │ (透传)      │  ASCII   │ 解析 → 发声/显示│
└──────────────┘ ◀─────────────────────── └────────────┘ ◀─────── └──────────────┘
                    状态回包（可选）
```

- App 侧只关心"把一行 ASCII 发出去"和"把收到的行读回来"，链路选择对上层透明；
- 下行帧以 `\r\n` 结尾；串口参数由模块决定，默认 **9600 8N1**，可在 `MainActivity` 常量中调整；
- 上行回包为可选项，未实现时 App 仅显示本地发送记录，功能不受影响。

## 实现要点

| 关注点 | 做法 | 代码位置 |
|---|---|---|
| 界面构建 | `LinearLayout` + 权重切格，`dp()` 单位换算，统一按钮/标题样式 | `buildUi()`、`mkBtn()`、`mkCell()` |
| 连接选择 | 有 BLE 能力走 GATT，否则回退 SPP | `connectSelected()` |
| BLE 连接 | `connectGatt → discoverServices → 取 FFE0/FFE1 → 写 CCCD 开通知 → 请求高连接优先级` | `connectBle()` |
| BLE 写 | 写队列 + 串行出队，优先 `WRITE_NO_RESPONSE`，失败退化到有响应写 | `bleSend()`、`nextBleWrite()` |
| SPP 连接 | `createRfcommSocketToServiceRecord(SPP_UUID)`，独立读线程 | `connectClassic()`、`startReader()` |
| 发送出口 | 单线程池统一写入 `cmd + "\r\n"`，避免并发写 socket | `send()` |
| 收包分帧 | `StringBuilder` 累积，遇到 `\n` 切行（兼容 `\r\n`） | `feedBle()` |
| 线程模型 | 网络 I/O 在后台线程，UI 更新统一 `Handler.post` 回主线程 | `mExec`、`mUi` |
| 状态呈现 | 顶部连接状态 + 底部滚动日志（限长） | `setStatus()`、`logLine()` |

## 协议

下行（App → 固件）：ASCII 文本，`\r\n` 结尾。

| 指令 | 参数 | 含义 |
|---|---|---|
| `A` | `<音高>,<时值>` | 追加一个音符 |
| `C` | — | 清空缓冲区 |
| `R` | — | 播放缓冲区 |
| `S` | — | 停止 |
| `T` | `<bpm>` | 速度 |
| `B` | `<级别>` | 亮度 |
| `L` | `<模式>` | 灯效模式 |
| `P` | `<编号>` | 内置曲 |
| `?` | — | 查询状态 |

上行（固件 → App）：`OK <字段…>` 形式的状态行，字段含义由固件定义，App 仅原样展示。

音高编号、时值编号、缓冲区上限、有效参数范围均为**固件侧配置**，默认取值与对应关系见 [`docs/protocol.md`](docs/protocol.md)；修改固件配置时只需同步该文档与 App 内的编号表，无需改动通信层。

## 构建

依赖：JDK 17、Android SDK `build-tools`（含 `aapt2` / `d8` / `apksigner`）、`platforms/android-30`。

```powershell
$env:JAVA_HOME = "<你的 JDK17 路径>"
cd app
.\build.ps1
```

产物 `MusicBoxBT.apk`（已签名，可直接安装）。仓库内附一份现成构建结果，便于试用。

构建脚本处理的三个环境问题：

1. `aapt2` / `d8` 不支持非 ASCII 路径 —— 先复制到纯英文临时目录再编译；
2. `d8.bat` / `apksigner.bat` 读取 `%JAVA_HOME%`，需指向 JDK 11+；
3. 未提供签名密钥时自动 `keytool -genkeypair` 生成调试密钥，不随仓库分发。

## 使用

1. SPP 模式：先在系统蓝牙中完成配对（常见透传模块默认 PIN `1234`），App 仅列出已配对设备；
2. 或 BLE 模式：直接连接广播名匹配的设备，无需配对；
3. 连接成功后，选择时值、点按音符键编辑缓冲区，点「播放」下发；「状态」按钮可读取固件回报。

## 兼容性与限制

- 经典 SPP 依赖 RFCOMM，**iOS 不支持**；如需 iOS，应改用 BLE 模块（协议层无需改动）。
- App 不做设备扫描与自动重连，连接失败时先断开再重试。
- 缓冲区容量、参数取值范围由固件决定，超出范围的行为以固件实现为准。

## 目录

```
app/AndroidManifest.xml                   权限与 Activity 声明
app/src/com/musicbox/bt/MainActivity.java 界面、连接管理、协议编解码
app/res/values/strings.xml                应用名等字符串资源
app/build.ps1                             手工构建脚本
app/MusicBoxBT.apk                        构建产物（示例）
docs/arch.svg                             系统结构图
docs/ui.svg                               界面布局示意
docs/protocol.md                          协议规范（帧格式与指令集）
```

## 许可

MIT，见 [LICENSE](LICENSE)。
