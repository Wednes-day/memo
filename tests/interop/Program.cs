using System.Diagnostics;
using System.Text;
using Memo.Probe;

if (args.Length != 2)
    throw new ArgumentException("Run tests/interop/run.ps1 to compile and launch both sides.");

using var peer = Process.Start(new ProcessStartInfo(args[0])
{
    RedirectStandardInput = true,
    RedirectStandardOutput = true,
    UseShellExecute = false,
    ArgumentList = { "-cp", args[1], "dev.memo.probe.InteropKt" }
}) ?? throw new InvalidOperationException("Could not start the Kotlin peer.");

try
{
    using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
    var input = peer.StandardInput.BaseStream;
    var output = peer.StandardOutput.BaseStream;
    var sent = new List<string>();
    var session = new ProbeSession(frame =>
    {
        sent.Add(Encoding.UTF8.GetString(frame));
        foreach (var b in frame) input.WriteByte(b);
        input.Flush();
    }, message =>
    {
        if (message.StartsWith("RX ") || message.StartsWith("TX "))
            Console.WriteLine($"[C#] {message}");
    });

    // Kotlin initiates its own PING before reading ours. Feed C# one byte
    // at a time so the test cannot depend on pipe write/read boundaries.
    long started = Environment.TickCount64;
    session.Ping(started);
    var one = new byte[1];
    for (int frames = 0; frames < 2;)
    {
        await output.ReadExactlyAsync(one, deadline.Token);
        session.Receive(one, Environment.TickCount64);
        if (one[0] == '\n') frames++;
    }
    peer.StandardInput.Close();
    await peer.WaitForExitAsync(deadline.Token);
    // A wrong or missing ACK would leave the request pending at its deadline.
    session.CheckTimeout(started + ProbeSession.TimeoutMs);
    if (peer.ExitCode != 0 || await output.ReadAsync(one, deadline.Token) != 0 ||
        sent.Count != 2 || !sent[1].StartsWith("ACK android-", StringComparison.Ordinal))
        throw new InvalidDataException("Unexpected frame or unsuccessful peer.");

    Console.WriteLine("PASS  Kotlin <-> C# over local pipes. Bluetooth was not exercised.");
}
finally
{
    if (!peer.HasExited) peer.Kill();
}
