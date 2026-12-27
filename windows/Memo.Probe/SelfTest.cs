using System.Text;

namespace Memo.Probe;

internal static class SelfTest
{
    public static void Run()
    {
        var messages = new List<string>();
        var sent = new List<string>();
        ProbeSession NewSession() => new(bytes => sent.Add(Encoding.UTF8.GetString(bytes)), messages.Add);

        var endpoint = new BluetoothEndpoint(0x001122334455, 7);
        var address = endpoint.Serialize();
        var restored = (BluetoothEndpoint)endpoint.Create(address);
        Check(address.Size == 30 && address[2] == 0x55 && address[26] == 7 &&
              endpoint.Device == restored.Device && endpoint.Channel == restored.Channel,
              "SOCKADDR_BTH 地址和信道转换");

        var session = NewSession();
        session.Receive("PIN"u8, 0);
        Check(sent.Count == 0, "分段帧尚未完整时不回执");
        session.Receive("G android-001\nPING B_2\n"u8, 0);
        Check(sent.SequenceEqual(["ACK android-001\n", "ACK B_2\n"]), "连续多帧接收与逐帧回复");

        sent.Clear();
        messages.Clear();
        session.Ping(100);
        var request = sent.Single();
        Check(request.StartsWith("PING win-", StringComparison.Ordinal) && request.EndsWith('\n'),
            "电脑发出带唯一编号的 LF 帧");
        session.Receive("ACK wrong\n"u8, 101);
        Check(!messages.Any(s => s.Contains("[OK]")), "不匹配回执不计成功");
        var peer = new ProbeSession(frame =>
        {
            foreach (byte b in frame) session.Receive([b], 102);
        }, _ => { });
        peer.Receive(Encoding.UTF8.GetBytes(request), 101);
        peer.Receive(Encoding.UTF8.GetBytes(request), 103);
        session.CheckTimeout(20000);
        Check(sent.Count == 1 && messages.Count(s => s.Contains("[OK]")) == 1,
            "双端模拟往返，逐字节切分，重复 ACK 只计一次且不回 ACK");

        var waiting = NewSession();
        waiting.Ping(5);
        waiting.CheckTimeout(5 + ProbeSession.TimeoutMs - 1);
        Expect<TimeoutException>(() => waiting.CheckTimeout(5 + ProbeSession.TimeoutMs));
        Check(true, "未收到回执时按时超时");

        var longest = new string('A', 64);
        NewSession().Receive(Encoding.UTF8.GetBytes($"PING {longest}\n"), 0);
        Check(sent.Last() == $"ACK {longest}\n", "允许 64 字符的编号");
        foreach (var input in new[] { "\n", "ACK \n", "PING a!\n", "PING a b\n", "PONG a\n",
                                       "PING a\r\n", "PING 中文\n", $"PING {longest}a\n", new string('A', 1024) })
            Expect<InvalidDataException>(() => NewSession().Receive(Encoding.UTF8.GetBytes(input), 0));
        Check(true, "拒绝非法、超长和无结束符的超限输入");

        NewSession().Receive("PING stale"u8, 0);
        NewSession().Receive("PING fresh\n"u8, 0);
        Check(sent.Last() == "ACK fresh\n", "断线后不继承旧帧");
        Console.WriteLine("协议自测通过。未使用蓝牙设备。");
    }

    private static void Check(bool pass, string scenario)
    {
        if (!pass) throw new InvalidOperationException(scenario);
        Console.WriteLine($"[OK] {scenario}");
    }

    private static void Expect<T>(Action action) where T : Exception
    {
        try { action(); }
        catch (T) { return; }
        throw new InvalidOperationException($"预期出现 {typeof(T).Name}。");
    }
}
