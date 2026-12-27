# 阶段一 · 蓝牙验证指南

目标是确认两端各自发起的消息都能收到匹配回执，并确认手机回到桌面、锁屏和重连后仍能收发。仅使用随机测试编号，不发送真实备忘录。测试进度见 [PROGRESS.md](../PROGRESS.md)。

## 通信路径

Windows 11 使用 .NET 10 调用 Winsock，申请带认证和链路加密的 RFCOMM 通道并注册 SDP 服务。Android 通过系统伴生设备选择器或已配对设备列表选择电脑，使用同一服务 UUID 建立安全连接。信道由系统分配。

```text
Android / Kotlin                             Windows / C#
      |    6177b545-ef57-4ab4-b688-99a12ed6bc11    |
      |------------ RFCOMM 建立连接 -------------->|
      |<----------- PING win-001 -----------------|
      |------------ ACK win-001 ----------------->|
      |------------ PING android-001 ------------>|
      |<----------- ACK android-001 --------------|
```

每帧是 UTF-8 的 ASCII 子集，格式为 `PING <id>\n` 或 `ACK <id>\n`，仅用 LF 结尾。编号须匹配 `[a-zA-Z0-9_-]{1,64}`，含 LF 的帧长上限为 1024 字节。收到 PING 回复同编号 ACK，收到 ACK 只匹配本次连接的请求。Windows 等待 10 秒未获回执会断开本次连接。Android 在服务运行期间按 2、4、8 秒等间隔重试，最长间隔 30 秒。

## 构建与自测

在项目根目录使用 PowerShell。需 JDK 17 或 21、Android SDK 平台 36、构建工具 35.0.0 和 .NET 10 SDK。测试应用最低 Android 12，此限制仅用于本轮探测。

```powershell
# 按本机 SDK 位置设置 ANDROID_HOME
if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = "$HOME\AppData\Local\Android\Sdk" }
.\android\gradlew.bat -p android assembleDebug testDebugUnitTest lintDebug
$dotnet = if (Test-Path .\.tools\dotnet\dotnet.exe) { '.\.tools\dotnet\dotnet.exe' } else { 'dotnet' }
& $dotnet build .\windows\Memo.Probe -c Release
$probe = '.\windows\Memo.Probe\bin\Release\net10.0\Memo.Probe.dll'
& $dotnet $probe --self-test
.\tests\interop\run.ps1
& $dotnet $probe --diagnose
& $dotnet $probe --smoke
```

[跨语言测试](../tests/interop/README.md) 使用匿名管道连接 Kotlin 与 C# 的实际编解码器。单机蓝牙检查仅覆盖适配器、监听和服务注册与注销。这两项都无法证明手机已收到消息。

## 真机操作

1. 在电脑上执行 `& $dotnet $probe --listen`，保持窗口打开。测试结束输入 `q` 回车注销服务。
2. 将 `android/app/build/outputs/apk/debug/app-debug.apk` 装到测试手机，打开「Memo 蓝牙验证」。USB 可用于安装和观察日志。收发走蓝牙。
3. 授权附近设备和通知。电脑应可被发现。点击「搜索附近电脑」，选中目标并在两端核对配对码。已配对时可以直接选择电脑。若系统配对超时，先在两端蓝牙设置完成配对，再用已配对列表复测，单独记录首次配对问题。
4. Windows 出现入站提示后，核对发起连接的手机，30 秒内输入 `y` 回车。未知请求输入 `n`。当前进程仅接受首次确认的设备。退出程序后会清除临时信任。
5. 连接时两端各自发起一次探测。手机可以再点「发送 PING」发起新请求。检查两边日志中的同编号回执。
6. 依次退到桌面、锁屏，每次都在电脑上输入 `p` 回车发出新请求。不要提前重新打开手机应用。
7. 输入 `d` 回车让电脑关闭当前连接但保留监听。观察手机是否自动重连、是否收到新回执。另行测量蓝牙开关、系统省电、进程清理、设备重启等情形。
8. 手机点击「停止验证」，电脑输入 `q` 回车，确认服务已注销。

## 证据要求

| 场景 | 通过依据 |
| --- | --- |
| 电脑主动发送 | Android 显示 RX PING 和 TX ACK，Windows 在超时前收到同编号 ACK |
| 手机主动发送 | Windows 显示 RX PING 和 TX ACK，手机显示匹配回执与往返成功 |
| 退到桌面 | 手机收到新请求时记录 `visible=false`，电脑收到同编号回执 |
| 锁屏接收 | 手机收到新请求时记录 `visible=false`、`screen=false` 和 `locked=true`，电脑收到同编号回执 |
| 自动重连 | 断开后无人重新选择设备，连接恢复，新请求收到匹配回执 |

手机可用 `adb -d logcat -s MemoProbe:I` 查看本程序的诊断日志。只提交脱敏结论。原始日志、设备地址、序列号、配对码及构建产物不入库。

若日志输出受限，在服务运行时执行 `adb -d shell dumpsys activity service dev.memo.probe/.ProbeService`。调试包会显示当前进程内最近 80 条诊断消息，最新的在前。系统若报告进程冻结，记录当时的超时结果。唤起程序后才补发的回执不能计为后台成功。

### 首次配对和复测

伴生设备选择器返回的关联与系统蓝牙配对是独立状态。手机先检查配对状态，未配对时主动发起系统配对，等待两端确认，再连接服务。失败时结束本次尝试，避免反复弹出配对框。

Android 13 及以上的调试包还提供仅限具备系统 DUMP 权限的调试入口。测试人员可用 ADB 指定本应用中已由用户选定的关联编号，复测同一台电脑。先核对完整地址匹配，只向预期设备发送请求。此入口不接受任意地址，也不代替系统授权或配对确认。

当前探测由用户在前台发起，使用带通知、可停止的 `connectedDevice` 前台服务。首次试验仅测这一配置。即使短时锁屏通过，也不能推断长时间休眠、系统清理或重启后仍可直接收发。最终后台方案、记录级同步协议及持久化设备关联仍需后续验证。

## 官方技术参考

- [Android 蓝牙连接与 RFCOMM](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices)
- [Android 伴生设备配对](https://developer.android.com/develop/connectivity/bluetooth/companion-device-pairing)
- [Android 前台服务类型](https://developer.android.com/develop/background-work/services/fgs/service-types)
- [Windows 蓝牙服务注册](https://learn.microsoft.com/en-us/windows/win32/bluetooth/bluetooth-and-wsasetservice)
