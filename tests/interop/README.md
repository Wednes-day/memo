# Kotlin 与 C# 协议互操作测试

在项目根目录用 PowerShell 执行以下命令。

~~~powershell
.\tests\interop\run.ps1
~~~

需要 JDK 17 或 21、.NET SDK 10，以及 Android 项目使用的 Gradle 发行包。脚本优先读取 GRADLE_HOME，未设置时查找 Gradle Wrapper 缓存。首次使用且没有缓存时，先运行 **.\android\gradlew.bat --version** 下载项目指定的发行包。也可用 **-GradleHome** 指向已有 Gradle 目录，用 **-DotNet** 指定 dotnet.exe 路径。

脚本直接编译 [Android 编解码器与会话处理器](../../android/app/src/main/java/dev/memo/probe/ProbeWire.kt) 和 [Windows 会话处理器](../../windows/Memo.Probe/ProbeSession.cs)。两个进程各自发起一次 PING，经匿名管道交换字节，C# 逐字节解析。双方都必须收到编号匹配的 ACK。末行出现 **PASS** 且退出码为 0 表示通过。

运行时只使用本机管道，无需启动蓝牙或连接手机。蓝牙配对、实际传输、断线恢复和后台接收仍需真机验证。
