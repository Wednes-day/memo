using System.Collections.Concurrent;
using System.Net.Sockets;

namespace Memo.Probe;

internal static class Server
{
    private static readonly ConcurrentQueue<string> Commands = new();
    private static volatile bool stop;

    private static void Log(string message) => Console.WriteLine($"[{DateTimeOffset.Now:HH:mm:ss.fff}] {message}");

    public static void Run()
    {
        Radio.Diagnose();
        Console.CancelKeyPress += (_, args) => { args.Cancel = true; stop = true; };
        using var listener = new BluetoothListener();
        Log($"已监听 RFCOMM 信道 {listener.Channel}。服务 UUID {BluetoothListener.ServiceId}。");
        Log("等待手机连接。首次连接需确认，退出本程序后清除关联。输入 q 回车退出。");
        _ = Task.Run(ReadInput);
        ulong? trusted = null;
        while (!stop)
        {
            if (Commands.TryDequeue(out _)) Log("尚未连接，请先在手机上选择本机。");
            try
            {
                using var client = listener.TryAccept();
                if (client == null) continue;
                if (client.RemoteEndPoint is not BluetoothEndpoint { Device: > 0 } remote ||
                    (trusted.HasValue && remote.Device != trusted))
                {
                    Log("已拒绝未识别的其他设备。");
                    continue;
                }
                if (trusted == null && !Confirm(remote.Device)) continue;
                trusted = remote.Device;
                Log("已连接。自动发送一次探测。输入 p 回车再发，d 回车断开以测试重连，q 回车退出。");
                HandleClient(client);
            }
            catch (Exception e) when (e is SocketException or IOException or InvalidDataException or TimeoutException)
            {
                Log($"[FAIL] {e.Message}");
                Thread.Sleep(500);
            }
            if (!stop) Log("连接已断开，等待手机重新连接。");
        }
    }

    private static void ReadInput()
    {
        while (Console.ReadLine() is { } input)
        {
            var command = input.Trim().ToLowerInvariant();
            if (command == "q") break;
            Commands.Enqueue(command);
        }
        stop = true;
    }

    private static bool Confirm(ulong device)
    {
        Commands.Clear();
        Log($"新设备地址尾号 {device & 0xffff:X4}。请核对系统配对提示和手机，确认输入 y，拒绝输入 n，均需回车。");
        var until = Environment.TickCount64 + 30_000;
        while (!stop && Environment.TickCount64 < until)
        {
            if (Commands.TryDequeue(out var response))
            {
                if (response is "y" or "yes") return true;
                break;
            }
            Thread.Sleep(100);
        }
        Log("未获确认，已拒绝连接。");
        return false;
    }

    private static void HandleClient(Socket client)
    {
        client.SendTimeout = ProbeSession.TimeoutMs;
        var session = new ProbeSession(frame =>
        {
            int offset = 0;
            while (offset < frame.Length)
            {
                var sent = client.Send(frame.AsSpan(offset));
                if (sent == 0) throw new IOException("蓝牙连接已关闭，测试帧未发完。");
                offset += sent;
            }
        }, Log);
        var buffer = new byte[1024];
        session.Ping(Environment.TickCount64);
        while (!stop)
        {
            session.CheckTimeout(Environment.TickCount64);
            if (Commands.TryDequeue(out var command))
            {
                if (command == "d") return;
                if (command == "p") session.Ping(Environment.TickCount64);
                else Log("输入 p 发送探测、d 断开、q 退出，均需回车。");
            }
            if (!client.Poll(100_000, SelectMode.SelectRead)) continue;
            var count = client.Receive(buffer);
            if (count == 0) return;
            session.Receive(buffer.AsSpan(0, count), Environment.TickCount64);
        }
    }
}
