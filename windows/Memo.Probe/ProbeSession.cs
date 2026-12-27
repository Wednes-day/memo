using System.Text;

namespace Memo.Probe;

// One session per connection. Never carry a partial frame or an outstanding
// request from a previous device/connection into a new session.
internal sealed class ProbeSession(Action<byte[]> send, Action<string> log)
{
    public const int TimeoutMs = 10_000;
    private readonly byte[] line = new byte[1024];
    private int length;
    private long sentAt;
    private string? pending;

    public void Ping(long now)
    {
        if (pending != null)
        {
            log($"等待 ACK {pending}。");
            return;
        }
        pending = $"win-{Guid.NewGuid():N}";
        sentAt = now;
        Write("PING", pending);
    }

    public void CheckTimeout(long now)
    {
        if (pending != null && now - sentAt >= TimeoutMs)
            throw new TimeoutException($"10 秒内未收到 ACK {pending}。");
    }

    public void Receive(ReadOnlySpan<byte> data, long now)
    {
        CheckTimeout(now);
        foreach (var b in data)
        {
            if (b == '\n')
            {
                Handle(Encoding.ASCII.GetString(line, 0, length), now);
                length = 0;
            }
            else
            {
                // The entire grammar is an ASCII subset of UTF-8, with LF as
                // the sole delimiter. Invalid bytes must never reach the console.
                if (b is < 0x20 or > 0x7e || length >= line.Length - 1)
                    throw new InvalidDataException("收到非法字节或过长的蓝牙测试帧。");
                line[length++] = b;
            }
        }
    }

    private void Handle(string line, long now)
    {
        var isPing = line.StartsWith("PING ", StringComparison.Ordinal);
        if (!isPing && !line.StartsWith("ACK ", StringComparison.Ordinal))
            throw new InvalidDataException("收到未知的测试指令。");
        var id = line[(isPing ? 5 : 4)..];
        if (id.Length is < 1 or > 64 || !id.All(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_'))
            throw new InvalidDataException("测试帧编号无效。");

        log($"RX {line}");
        if (isPing)
        {
            Write("ACK", id);
            log("[OK] 已接收手机发起的 PING 并发出回执，请在手机上核对 ACK。");
        }
        else if (id == pending)
        {
            pending = null;
            log($"[OK] 电脑发起的探测收到匹配回执，往返 {now - sentAt} ms。");
        }
        else
            log("忽略不匹配或重复的 ACK。");
    }

    private void Write(string verb, string id)
    {
        var frame = $"{verb} {id}";
        send(Encoding.ASCII.GetBytes(frame + "\n"));
        log($"TX {frame}");
    }
}
