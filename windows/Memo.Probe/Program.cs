using System.ComponentModel;
using System.Net.Sockets;
using System.Text;
using Memo.Probe;

Console.OutputEncoding = Encoding.UTF8;
try
{
    if (args is ["--self-test"])
    {
        SelfTest.Run();
        return 0;
    }
    if (args is [] or ["--listen"])
    {
        Server.Run();
        Console.WriteLine("已注销服务并停止监听。");
        return 0;
    }
    if (args is ["--diagnose"])
    {
        Radio.Diagnose();
        return 0;
    }
    if (args is ["--smoke"])
    {
        Radio.Diagnose();
        using (var probe = new BluetoothListener())
        {
            Console.WriteLine($"[OK] RFCOMM 信道 {probe.Channel} 已监听，已要求身份验证和链路加密。");
            Console.WriteLine($"[OK] 已注册 SDP {BluetoothListener.ServiceId}。");
            _ = probe.HasPendingConnection();
        }
        Console.WriteLine("[OK] SDP 已注销，监听已关闭。未检查手机通信。");
        return 0;
    }
    Console.WriteLine("Memo.Probe [--diagnose | --smoke | --self-test | --listen]");
    return args is ["--help"] ? 0 : 2;
}
catch (Exception error) when (error is IOException or Win32Exception or InvalidOperationException
                              or ArgumentException or NotSupportedException or DllNotFoundException
                              or TimeoutException or InvalidDataException)
{
    var code = error is SocketException ex ? $" ({ex.ErrorCode})" : "";
    Console.Error.WriteLine($"[FAIL]{code} {error.Message}");
    return 1;
}
