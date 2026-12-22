using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace BudsResearch {
    public static class BluetoothInventory {
        [StructLayout(LayoutKind.Sequential)]
        public struct SystemTime { public ushort Year, Month, DayOfWeek, Day, Hour, Minute, Second, Milliseconds; }
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        public struct DeviceInfo {
            public uint Size;
            public ulong Address;
            public uint ClassOfDevice;
            public int Connected, Remembered, Authenticated;
            public SystemTime LastSeen, LastUsed;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 248)] public string Name;
        }
        [DllImport("bthprops.cpl")] private static extern IntPtr BluetoothFindFirstRadio(ref uint size, out IntPtr radio);
        [DllImport("bthprops.cpl")] private static extern bool BluetoothFindNextRadio(IntPtr find, out IntPtr radio);
        [DllImport("bthprops.cpl")] private static extern bool BluetoothFindRadioClose(IntPtr find);
        [DllImport("bthprops.cpl")] private static extern uint BluetoothGetDeviceInfo(IntPtr radio, ref DeviceInfo info);
        [DllImport("kernel32.dll")] private static extern bool CloseHandle(IntPtr handle);
        public static DeviceInfo Get(string address) {
            uint size = 4;
            IntPtr radio;
            IntPtr finder = BluetoothFindFirstRadio(ref size, out radio);
            if (finder == IntPtr.Zero) throw new IOException("No Bluetooth radio returned");
            try {
                do {
                    try {
                        var info = new DeviceInfo { Size = (uint)Marshal.SizeOf(typeof(DeviceInfo)),
                            Address = Convert.ToUInt64(address.Replace(":", "").Replace("-", ""), 16) };
                        if (BluetoothGetDeviceInfo(radio, ref info) == 0) return info;
                    } finally { CloseHandle(radio); }
                } while (BluetoothFindNextRadio(finder, out radio));
            } finally { BluetoothFindRadioClose(finder); }
            throw new IOException("Target device not found on local radios");
        }
    }
    // Protocol references are recorded in README.md. No third-party binaries required.
    public sealed class Frame {
        public byte Id { get; set; }
        public ushort Header { get; set; }
        public byte[] Payload { get; set; }
        public byte[] Raw { get; set; }
        public bool Fragment { get { return (Header & 0x2000) != 0; } }
    }

    public static class Protocol {
        public static ushort Crc(byte[] data) {
            ushort crc = 0;
            foreach (byte b in data) {
                crc ^= (ushort)(b << 8);
                for (int i = 0; i < 8; i++)
                    crc = (ushort)((crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1);
            }
            return crc;
        }
        public static void ValidateRequest(byte id, byte[] payload) {
            bool valid = false;
            switch (id) {
                case 36: case 38: case 40: case 49: case 51: case 54: case 58: case 59: case 60:
                case 211: // GET_PERSONAL_NAME, empty read request only.
                    valid = payload.Length == 0; break;
                case 52: valid = payload.Length == 1 && payload[0] == 0; break;
                case 50: case 53:
                    valid = payload.Length == 8 && BitConverter.ToInt32(payload, 0) >= 0
                        && BitConverter.ToInt32(payload, 4) > 0
                        && BitConverter.ToInt32(payload, 4) <= 16 * 1024 * 1024; break;
                case 136: valid = payload.Length == 3 && payload[0] == 1
                        && payload[1] == 2 && payload[2] == 34; break;
                // Temporary host-only hidden session, with GET operations only.
                case 18: valid = payload.Length == 1 && payload[0] <= 1; break;
                case 19:
                    string cmd = Encoding.ASCII.GetString(payload);
                    valid = cmd == "0004" || cmd == "0005" || cmd == "0006" || cmd == "F012"; break;
            }
            if (!valid) throw new InvalidOperationException("Request not in the diagnostic allowlist: " + id);
        }
        public static byte[] Encode(byte id, byte[] payload) {
            ValidateRequest(id, payload);
            return EncodeFrame(id, payload, 0);
        }
        // Separate, narrowly scoped updater entry point. Diagnostic Encode still
        // refuses firmware commands. Added after the user's explicit install request.
        public static byte[] EncodeFirmware(byte id, byte[] payload) {
            if (payload == null) throw new ArgumentNullException("payload");
            bool valid = false;
            ushort flags = 0x1000;
            switch (id) {
                case 187:
                    byte[] expected = {0x90,0x59,0xD4,0x71,1,6,0x30,0xDA,0x88,0,0x90,0x59,0xD4,0x71};
                    byte[] named = {0x1E,0xAF,0x24,0xA3,1,6,0x30,0xDA,0x88,0,0x1E,0xAF,0x24,0xA3};
                    byte[] stock = {0x7F,0x49,0xE8,0x8B,1,6,0x30,0xDA,0x88,0,0x7F,0x49,0xE8,0x8B};
                    byte[] dashboard = {0x9E,0x36,0xD0,0x47,1,6,0x30,0xDA,0x88,0,0x9E,0x36,0xD0,0x47};
                    byte[] instruction = {0x4B,0x43,0x96,0x88,1,6,0x30,0xDA,0x88,0,0x4B,0x43,0x96,0x88};
                    byte[] audioState = {0x9B,0xB7,0x10,0xB6,1,6,0x30,0xDA,0x88,0,0x9B,0xB7,0x10,0xB6};
                    byte[] scoBuffers = {0x4E,0xCF,0xAA,0x8C,1,6,0x30,0xDA,0x88,0,0x4E,0xCF,0xAA,0x8C};
                    byte[] callAudio = {0xC8,0x28,0xDE,0x3D,1,6,0x30,0xDA,0x88,0,0xC8,0x28,0xDE,0x3D};
                    byte[] callAudioR009 = {0x9A,0x22,0x44,0xE7,1,6,0x30,0xDA,0x88,0,0x9A,0x22,0x44,0xE7};
                    byte[] callAudioR010 = {0x27,0xC6,0x50,0x4C,0x01,0x06,0x30,0xDA,0x88,0x00,0x27,0xC6,0x50,0x4C};
                    bool first = payload.Length == expected.Length, second = payload.Length == named.Length;
                    bool control = payload.Length == stock.Length;
                    bool marker = payload.Length == dashboard.Length;
                    bool codeProbe = payload.Length == instruction.Length;
                    bool stateProbe = payload.Length == audioState.Length;
                    bool bufferProbe = payload.Length == scoBuffers.Length;
                    bool capture = payload.Length == callAudio.Length;
                    bool captureR009 = payload.Length == callAudioR009.Length;
                    byte[] callAudioR011 = {0x9D,0xD0,0x9D,0xAF,0x01,0x06,0x30,0xDA,0x88,0x00,0x9D,0xD0,0x9D,0xAF};
                    bool captureR011 = payload.Length == callAudioR011.Length;
                    byte[] callAudioR012 = {0xCF,0x69,0xD7,0x2D,1,6,0x30,0xDA,0x88,0,0xCF,0x69,0xD7,0x2D};
                    byte[] callAudioR013 = {0x18,0x38,0xD0,0xA4,1,6,0x30,0xDA,0x88,0,0x18,0x38,0xD0,0xA4};
                    byte[] callAudioR014 = {0x59,0xDD,0x9B,0x6B,1,6,0x30,0xDA,0x88,0,0x59,0xDD,0x9B,0x6B};
                    byte[] callAudioR015 = {0xE1,0xBB,0x3E,0x03,1,6,0x30,0xDA,0x88,0,0xE1,0xBB,0x3E,0x03};
                    byte[] callAudioR016 = {0xBB,0x08,0x71,0xCB,1,6,0x30,0xDA,0x88,0,0xBB,0x08,0x71,0xCB};
                    byte[] callAudioR017 = {0x93,0x4E,0x5B,0x83,1,6,0x30,0xDA,0x88,0,0x93,0x4E,0x5B,0x83};
                    byte[] callAudioR018 = {0x96,0x6B,0x16,0xB1,1,6,0x30,0xDA,0x88,0,0x96,0x6B,0x16,0xB1};
                    bool captureR012 = payload.Length == callAudioR012.Length;
                    bool captureR013 = payload.Length == callAudioR013.Length;
                    bool captureR014 = payload.Length == callAudioR014.Length;
                    bool captureR015 = payload.Length == callAudioR015.Length;
                    bool captureR016 = payload.Length == callAudioR016.Length;
                    bool captureR017 = payload.Length == callAudioR017.Length;
                    bool captureR018 = payload.Length == callAudioR018.Length;
                    bool captureR010 = payload.Length == callAudioR010.Length;
                    for (int i=0; first && i<expected.Length; i++) first = payload[i] == expected[i];
                    for (int i=0; second && i<named.Length; i++) second = payload[i] == named[i];
                    for (int i=0; control && i<stock.Length; i++) control = payload[i] == stock[i];
                    for (int i=0; marker && i<dashboard.Length; i++) marker = payload[i] == dashboard[i];
                    for (int i=0; codeProbe && i<instruction.Length; i++) codeProbe = payload[i] == instruction[i];
                    for (int i=0; stateProbe && i<audioState.Length; i++) stateProbe = payload[i] == audioState[i];
                    for (int i=0; bufferProbe && i<scoBuffers.Length; i++) bufferProbe = payload[i] == scoBuffers[i];
                    for (int i=0; capture && i<callAudio.Length; i++) capture = payload[i] == callAudio[i];
                    for (int i=0; captureR009 && i<callAudioR009.Length; i++) captureR009 = payload[i] == callAudioR009[i];
                    for (int i=0; captureR010 && i<callAudioR010.Length; i++) captureR010 = payload[i] == callAudioR010[i];
                    for (int i=0; captureR011 && i<callAudioR011.Length; i++) captureR011 = payload[i] == callAudioR011[i];
                    for (int i=0; captureR012 && i<callAudioR012.Length; i++) captureR012 = payload[i] == callAudioR012[i];
                    for (int i=0; captureR013 && i<callAudioR013.Length; i++) captureR013 = payload[i] == callAudioR013[i];
                    for (int i=0; captureR014 && i<callAudioR014.Length; i++) captureR014 = payload[i] == callAudioR014[i];
                    for (int i=0; captureR015 && i<callAudioR015.Length; i++) captureR015 = payload[i] == callAudioR015[i];
                    for (int i=0; captureR016 && i<callAudioR016.Length; i++) captureR016 = payload[i] == callAudioR016[i];
                    for (int i=0; captureR017 && i<callAudioR017.Length; i++) captureR017 = payload[i] == callAudioR017[i];
                    for (int i=0; captureR018 && i<callAudioR018.Length; i++) captureR018 = payload[i] == callAudioR018[i];
                    valid = first || second || control || marker || codeProbe || stateProbe || bufferProbe || capture || captureR009 || captureR010 || captureR011 || captureR012 || captureR013 || captureR014 || captureR015 || captureR016 || captureR017 || captureR018;
                    flags = 0;
                    break;
                case 188:
                    if (payload.Length == 3) {
                        int parameter = BitConverter.ToUInt16(payload, 1);
                        valid = (payload[0] == 0 && parameter > 0 && parameter <= 650)
                            || (payload[0] == 1 && parameter == 6);
                    }
                    break;
                case 189:
                    if (payload.Length >= 5 && payload.Length <= 654) {
                        uint header = BitConverter.ToUInt32(payload, 0);
                        uint offset = header & 0x7fffffff;
                        uint end = offset + (uint)payload.Length - 4;
                        valid = end <= 8968752 && ((header & 0x80000000) == 0 ? end == 8968752 : end < 8968752);
                    }
                    flags = 0x3000;
                    break;
                case 185: case 190:
                    valid = payload.Length == 1 && payload[0] == 1;
                    break;
            }
            if (!valid) throw new InvalidOperationException("Firmware request rejected: " + id);
            return EncodeFrame(id, payload, flags);
        }
        public static byte[] EncodeSmepRead(ushort property) {
            if (property != 0x0100 && property != 0x0200 && property != 0x7f30 && property != 0x7f34 && property != 0x7f35)
                throw new InvalidOperationException("Only SMEP feature/state/capture-capability/diagnostic/transport-probe reads are allowed");
            byte[] packet = EncodeFrame(1, new byte[] {68, (byte)property, (byte)(property >> 8)}, 0);
            packet[0] = 0xFC;
            packet[packet.Length - 1] = 0xCC;
            return packet;
        }
        private static byte[] EncodeFrame(byte id, byte[] payload, ushort flags) {
            int size = payload.Length + 3;
            if (size > 1023) throw new ArgumentException("SPP payload too large");
            byte[] packet = new byte[size + 4];
            packet[0] = 0xFD;
            packet[1] = (byte)size;
            packet[2] = (byte)((size >> 8) | (flags >> 8));
            packet[3] = id;
            Array.Copy(payload, 0, packet, 4, payload.Length);
            byte[] crcInput = new byte[payload.Length + 1];
            Array.Copy(packet, 3, crcInput, 0, crcInput.Length);
            ushort crc = Crc(crcInput);
            packet[packet.Length - 3] = (byte)crc;
            packet[packet.Length - 2] = (byte)(crc >> 8);
            packet[packet.Length - 1] = 0xDD;
            return packet;
        }
    }

    public sealed class Parser {
        private readonly List<byte> pending = new List<byte>();
        private readonly byte start, end;
        public Parser() : this(false) { }
        public Parser(bool smep) { start = smep ? (byte)0xFC : (byte)0xFD; end = smep ? (byte)0xCC : (byte)0xDD; }
        public int RejectedCandidates { get; private set; }
        public int DiscardedBytes { get; private set; }
        public int PendingBytes { get { return pending.Count; } }
        public Frame[] Feed(byte[] data) {
            if (pending.Count + data.Length > 65536) throw new InvalidDataException("Parser buffer limit");
            pending.AddRange(data);
            var frames = new List<Frame>();
            while (pending.Count > 0) {
                if (pending[0] != start) { pending.RemoveAt(0); DiscardedBytes++; continue; }
                if (pending.Count < 3) break;
                ushort header = (ushort)(pending[1] | (pending[2] << 8));
                int size = header & 0x3FF;
                // AZA9 uses upper header bits beyond 0x1000/0x2000. Preserve
                // them verbatim; the length remains the low ten bits.
                if (size < 3) {
                    pending.RemoveAt(0); RejectedCandidates++; continue;
                }
                int total = size + 4;
                if (pending.Count < total) break;
                byte[] raw = pending.GetRange(0, total).ToArray();
                byte[] crcInput = new byte[size - 2];
                Array.Copy(raw, 3, crcInput, 0, crcInput.Length);
                ushort crc = (ushort)(raw[total - 3] | (raw[total - 2] << 8));
                if (raw[total - 1] != end || crc != Protocol.Crc(crcInput)) {
                    pending.RemoveAt(0); RejectedCandidates++; continue;
                }
                byte[] payload = new byte[size - 3];
                Array.Copy(raw, 4, payload, 0, payload.Length);
                frames.Add(new Frame { Id = raw[3], Header = header, Payload = payload, Raw = raw });
                pending.RemoveRange(0, total);
            }
            return frames.ToArray();
        }
    }

    public sealed class Rfcomm : IDisposable {
        [StructLayout(LayoutKind.Sequential, Pack = 1)]
        private struct BthAddress { public ushort Family; public ulong Address; public Guid Service; public uint Port; }
        [StructLayout(LayoutKind.Sequential)]
        private struct TimeVal { public int Seconds; public int Microseconds; }
        [DllImport("ws2_32.dll")] private static extern int WSAStartup(ushort version, byte[] data);
        [DllImport("ws2_32.dll")] private static extern int WSACleanup();
        [DllImport("ws2_32.dll")] private static extern int WSAGetLastError();
        [DllImport("ws2_32.dll")] private static extern IntPtr socket(int family, int type, int protocol);
        [DllImport("ws2_32.dll")] private static extern int closesocket(IntPtr s);
        [DllImport("ws2_32.dll")] private static extern int ioctlsocket(IntPtr s, uint cmd, ref uint arg);
        [DllImport("ws2_32.dll")] private static extern int connect(IntPtr s, ref BthAddress a, int length);
        [DllImport("ws2_32.dll")] private static extern int getsockopt(IntPtr s, int level, int option, out int value, ref int size);
        [DllImport("ws2_32.dll")] private static extern int select(int nfds, byte[] read, byte[] write, byte[] error, ref TimeVal timeout);
        [DllImport("ws2_32.dll")] private static extern int send(IntPtr s, byte[] bytes, int count, int flags);
        [DllImport("ws2_32.dll")] private static extern int recv(IntPtr s, byte[] bytes, int count, int flags);
        private IntPtr handle = new IntPtr(-1);
        private bool started;
        private readonly Parser parser;
        private readonly bool smep;
        public Rfcomm() : this(false) { }
        public Rfcomm(bool smep) { this.smep = smep; parser = new Parser(smep); }
        public Parser Parser { get { return parser; } }
        public long ReceivedBytes { get; private set; }
        public long SentBytes { get; private set; }
        public bool Connected { get; private set; }
        public byte[] LastRead { get; private set; } = new byte[0];
        public static int AddressStructSize { get { return Marshal.SizeOf(typeof(BthAddress)); } }
        private byte[] FdSet() {
            byte[] set = new byte[IntPtr.Size == 8 ? 520 : 260];
            set[0] = 1;
            byte[] val = IntPtr.Size == 8 ? BitConverter.GetBytes(handle.ToInt64()) : BitConverter.GetBytes(handle.ToInt32());
            Array.Copy(val, 0, set, IntPtr.Size, IntPtr.Size);
            return set;
        }
        private bool Wait(bool reading, int ms) {
            byte[] active = FdSet(), errors = FdSet();
            TimeVal tv = new TimeVal { Seconds = ms / 1000, Microseconds = (ms % 1000) * 1000 };
            int n = select(0, reading ? active : null, reading ? null : active, errors, ref tv);
            if (n < 0) throw new IOException("select WSA=" + WSAGetLastError());
            if (BitConverter.ToUInt32(errors, 0) > 0) {
                int err, len = 4;
                if (getsockopt(handle, 0xFFFF, 0x1007, out err, ref len) != 0) err = WSAGetLastError();
                throw new IOException("socket WSA=" + err);
            }
            return n > 0 && BitConverter.ToUInt32(active, 0) > 0;
        }
        public void Connect(string address, int timeoutMs) {
            if (started) throw new InvalidOperationException("Already initialized");
            int status = WSAStartup(0x202, new byte[512]);
            if (status != 0) throw new IOException("WSAStartup=" + status);
            started = true;
            try {
                handle = socket(32, 1, 3);
                if (handle == new IntPtr(-1)) throw new IOException("socket WSA=" + WSAGetLastError());
                uint nonblocking = 1;
                if (ioctlsocket(handle, 0x8004667E, ref nonblocking) != 0) throw new IOException("ioctl WSA=" + WSAGetLastError());
                var endpoint = new BthAddress { Family = 32,
                    Address = Convert.ToUInt64(address.Replace(":", "").Replace("-", ""), 16),
                    Service = new Guid(smep ? "f8620674-a1ed-41ab-a8b9-de9ad655729d" : "2e73a4ad-332d-41fc-90e2-16bef06523f2"), Port = 0 };
                int ret = connect(handle, ref endpoint, AddressStructSize);
                if (ret != 0) {
                    int err = WSAGetLastError();
                    if (err != 10035 && err != 10036) throw new IOException("connect WSA=" + err);
                    if (!Wait(false, timeoutMs)) throw new TimeoutException("RFCOMM connect timeout");
                    int len = 4;
                    if (getsockopt(handle, 0xFFFF, 0x1007, out err, ref len) != 0) throw new IOException("SO_ERROR WSA=" + WSAGetLastError());
                    if (err != 0) throw new IOException("connect WSA=" + err);
                }
                Connected = true;
            } catch { Dispose(); throw; }
        }
        public byte[] Send(byte id, byte[] payload) {
            if (smep) throw new InvalidOperationException("SMEP mode only allows SendSmepRead");
            byte[] packet = Protocol.Encode(id, payload);
            return SendPacket(packet);
        }
        public byte[] SendFirmware(byte id, byte[] payload) {
            if (smep) throw new InvalidOperationException("No firmware commands on SMEP");
            byte[] packet = Protocol.EncodeFirmware(id, payload);
            return SendPacket(packet);
        }
        public byte[] SendSmepRead(ushort property) {
            if (!smep) throw new InvalidOperationException("Not connected in SMEP read mode");
            return SendPacket(Protocol.EncodeSmepRead(property));
        }
        private byte[] SendPacket(byte[] packet) {
            if (!Connected) throw new IOException("Not connected");
            int offset = 0;
            var timer = Stopwatch.StartNew();
            while (offset < packet.Length) {
                if (timer.ElapsedMilliseconds >= 3000 || !Wait(false, (int)(3000 - timer.ElapsedMilliseconds)))
                    throw new TimeoutException("send timeout");
                byte[] rest = new byte[packet.Length - offset];
                Array.Copy(packet, offset, rest, 0, rest.Length);
                int sent = send(handle, rest, rest.Length, 0);
                if (sent < 0) {
                    int err = WSAGetLastError();
                    if (err == 10035) continue;
                    throw new IOException("send WSA=" + err);
                }
                if (sent == 0) throw new EndOfStreamException("Zero-length send");
                offset += sent;
                SentBytes += sent;
            }
            return packet;
        }
        public Frame[] Read(int timeoutMs) {
            LastRead = new byte[0];
            if (!Connected) throw new IOException("Not connected");
            if (!Wait(true, timeoutMs)) return new Frame[0];
            byte[] buf = new byte[8192];
            int n = recv(handle, buf, buf.Length, 0);
            if (n == 0) { Connected = false; throw new EndOfStreamException("Peer closed RFCOMM"); }
            if (n < 0) {
                int err = WSAGetLastError();
                if (err == 10035) return new Frame[0];
                throw new IOException("recv WSA=" + err);
            }
            ReceivedBytes += n;
            if (ReceivedBytes > 32L * 1024 * 1024) throw new IOException("Receive byte budget exceeded");
            Array.Resize(ref buf, n);
            LastRead = buf;
            return parser.Feed(buf);
        }
        public void Dispose() {
            Connected = false;
            if (handle != new IntPtr(-1)) { closesocket(handle); handle = new IntPtr(-1); }
            if (started) { WSACleanup(); started = false; }
        }
    }
}
