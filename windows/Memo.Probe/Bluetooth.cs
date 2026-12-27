using System.Buffers.Binary;
using System.ComponentModel;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

[assembly: DefaultDllImportSearchPaths(DllImportSearchPath.System32)]

namespace Memo.Probe;

// ws2bth.h packs SOCKADDR_BTH to 1 byte. The Guid between the address and
// port stays empty when binding. SDP advertises the service UUID separately.
internal sealed class BluetoothEndpoint(ulong device = 0, uint channel = uint.MaxValue) : EndPoint
{
    public const AddressFamily Family = (AddressFamily)32; // AF_BTH
    public const int AddressSize = 30;
    public override AddressFamily AddressFamily => Family;
    public ulong Device { get; } = device;
    public uint Channel { get; } = channel;

    public override SocketAddress Serialize()
    {
        var address = new SocketAddress(Family, AddressSize);
        var bytes = address.Buffer.Span;
        BinaryPrimitives.WriteUInt64LittleEndian(bytes[2..], Device);
        BinaryPrimitives.WriteUInt32LittleEndian(bytes[26..], Channel);
        return address;
    }

    public override EndPoint Create(SocketAddress address)
    {
        if (address.Family != Family || address.Size < AddressSize)
            throw new ArgumentException("无效的蓝牙套接字地址。", nameof(address));
        var bytes = address.Buffer.Span;
        return new BluetoothEndpoint(
            BinaryPrimitives.ReadUInt64LittleEndian(bytes[2..]),
            BinaryPrimitives.ReadUInt32LittleEndian(bytes[26..]));
    }
}

internal sealed class BluetoothListener : IDisposable
{
    public static readonly Guid ServiceId = new("6177b545-ef57-4ab4-b688-99a12ed6bc11");
    private const int Rfcomm = 3;
    private const SocketOptionName Authenticate = unchecked((SocketOptionName)0x80000001);
    private const SocketOptionName Encrypt = (SocketOptionName)2;
    private const int Register = 0, Delete = 2;
    private readonly Socket socket;
    private readonly BluetoothEndpoint endpoint;
    public uint Channel => endpoint.Channel;

    public BluetoothListener()
    {
        socket = new Socket(BluetoothEndpoint.Family, SocketType.Stream, (ProtocolType)Rfcomm);
        try
        {
            socket.SetSocketOption((SocketOptionLevel)Rfcomm, Authenticate, 1);
            socket.SetSocketOption((SocketOptionLevel)Rfcomm, Encrypt, 1);
            socket.Bind(new BluetoothEndpoint());
            socket.Listen(1);
            endpoint = (BluetoothEndpoint)socket.LocalEndPoint!;
            if (Channel is < 1 or > 30)
                throw new InvalidOperationException("Windows 没有分配有效的 RFCOMM 信道。");
            Advertise(Register);
        }
        catch
        {
            socket.Dispose();
            throw;
        }
    }

    public bool HasPendingConnection() => socket.Poll(200_000, SelectMode.SelectRead);
    public Socket? TryAccept() => HasPendingConnection() ? socket.Accept() : null;

    public void Dispose()
    {
        if (socket.SafeHandle.IsClosed) return;
        try { Advertise(Delete); }
        finally { socket.Dispose(); }
    }

    // CSADDR_INFO and WSAQUERYSETW use normal pointer alignment, unlike SOCKADDR_BTH.
    // Keep SOCKET_ADDRESS nested to retain the trailing padding on 64-bit Windows.
    [StructLayout(LayoutKind.Sequential)]
    private struct NativeAddress
    {
        public nint Pointer;
        public int Size;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct SocketAddressInfo
    {
        public NativeAddress Local, Remote;
        public int Type, Protocol;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct QuerySet
    {
        public int Size;
        public nint Name, ServiceId, Version, Comment;
        public int NameSpace;
        public nint Provider, Context;
        public int ProtocolCount;
        public nint Protocols, Query;
        public int AddressCount;
        public nint Addresses;
        public int Flags;
        public nint Blob;
    }

    [DllImport("ws2_32.dll", ExactSpelling = true, SetLastError = true)]
    private static extern int WSASetServiceW(ref QuerySet query, int operation, int flags);

    // Winsock consumes all four pointers synchronously. No pointer escapes this call.
    private unsafe void Advertise(int operation)
    {
        var uuid = ServiceId;
        fixed (char* name = "Memo Probe")
        fixed (byte* local = endpoint.Serialize().Buffer.Span)
        {
            var address = new SocketAddressInfo
            {
                Local = new NativeAddress { Pointer = (nint)local, Size = BluetoothEndpoint.AddressSize },
                Type = (int)SocketType.Stream, Protocol = Rfcomm
            };
            var query = new QuerySet
            {
                Size = sizeof(QuerySet), Name = (nint)name, ServiceId = (nint)(&uuid),
                NameSpace = 16, // NS_BTH
                AddressCount = 1, Addresses = (nint)(&address)
            };
            if (WSASetServiceW(ref query, operation, 0) != 0)
            {
                var error = new SocketException(Marshal.GetLastPInvokeError());
                var action = operation == Register ? "注册" : "注销";
                throw new IOException($"SDP {action}失败 ({error.ErrorCode}) {error.Message}", error);
            }
        }
    }
}

internal static class Radio
{
    [DllImport("bthprops.cpl", SetLastError = true)]
    private static extern nint BluetoothFindFirstRadio(in uint size, out SafeFileHandle radio);

    [DllImport("bthprops.cpl")]
    private static extern bool BluetoothFindRadioClose(nint search);

    [DllImport("bthprops.cpl")]
    private static extern bool BluetoothIsConnectable(nint radio);

    [DllImport("bthprops.cpl")]
    private static extern bool BluetoothIsDiscoverable(nint radio);

    public static void Diagnose()
    {
        if (!OperatingSystem.IsWindows()) throw new PlatformNotSupportedException("请在 Windows 中运行。");
        var search = BluetoothFindFirstRadio(sizeof(uint), out var first);
        var error = Marshal.GetLastPInvokeError();
        using (first)
        {
            if (search == 0)
                throw new Win32Exception(error, $"未找到可用蓝牙适配器 ({error})。请检查蓝牙开关和驱动。");
            BluetoothFindRadioClose(search);
        }
        Console.WriteLine($"[OK] 发现本机蓝牙适配器。可接收入站连接 {BluetoothIsConnectable(0)}，可被发现 {BluetoothIsDiscoverable(0)}。");
    }
}
