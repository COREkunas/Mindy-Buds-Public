using System;
using System.IO;
using System.Runtime.InteropServices;

namespace BudsResearch {
    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] internal class MMEnumerator { }
    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IMMDeviceEnumerator {
        [PreserveSig] int EnumAudioEndpoints(int flow,uint mask,out IntPtr devices);
        [PreserveSig] int GetDefaultAudioEndpoint(int flow,int role,out IMMDevice device);
        [PreserveSig] int GetDevice([MarshalAs(UnmanagedType.LPWStr)] string id,out IMMDevice device);
        [PreserveSig] int RegisterEndpointNotificationCallback(IntPtr callback);
        [PreserveSig] int UnregisterEndpointNotificationCallback(IntPtr callback);
    }
    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IMMDevice {
        [PreserveSig] int Activate(ref Guid iid,uint context,IntPtr parameters,[MarshalAs(UnmanagedType.IUnknown)] out object instance);
        [PreserveSig] int OpenPropertyStore(uint access,out IntPtr store);
        [PreserveSig] int GetId([MarshalAs(UnmanagedType.LPWStr)] out string id);
        [PreserveSig] int GetState(out uint state);
    }
    [ComImport, Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IAudioEndpointVolume {
        [PreserveSig] int RegisterControlChangeNotify(IntPtr callback);
        [PreserveSig] int UnregisterControlChangeNotify(IntPtr callback);
        [PreserveSig] int GetChannelCount(out uint count);
        [PreserveSig] int SetMasterVolumeLevel(float level,ref Guid context);
        [PreserveSig] int SetMasterVolumeLevelScalar(float level,ref Guid context);
        [PreserveSig] int GetMasterVolumeLevel(out float level);
        [PreserveSig] int GetMasterVolumeLevelScalar(out float level);
        [PreserveSig] int SetChannelVolumeLevel(uint channel,float level,ref Guid context);
        [PreserveSig] int SetChannelVolumeLevelScalar(uint channel,float level,ref Guid context);
        [PreserveSig] int GetChannelVolumeLevel(uint channel,out float level);
        [PreserveSig] int GetChannelVolumeLevelScalar(uint channel,out float level);
        [PreserveSig] int SetMute([MarshalAs(UnmanagedType.Bool)] bool mute,ref Guid context);
        [PreserveSig] int GetMute([MarshalAs(UnmanagedType.Bool)] out bool mute);
    }
    [ComImport, Guid("1CB9AD4C-DBFA-4C32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IAudioClient {
        [PreserveSig] int Initialize(int mode,uint flags,long duration,long periodicity,IntPtr format,IntPtr session);
        [PreserveSig] int GetBufferSize(out uint frames);
        [PreserveSig] int GetStreamLatency(out long latency);
        [PreserveSig] int GetCurrentPadding(out uint frames);
        [PreserveSig] int IsFormatSupported(int mode,IntPtr format,out IntPtr closest);
        [PreserveSig] int GetMixFormat(out IntPtr format);
        [PreserveSig] int GetDevicePeriod(out long normal,out long minimum);
        [PreserveSig] int Start();
        [PreserveSig] int Stop();
        [PreserveSig] int Reset();
        [PreserveSig] int SetEventHandle(IntPtr handle);
        [PreserveSig] int GetService(ref Guid iid,[MarshalAs(UnmanagedType.IUnknown)] out object service);
    }
    [ComImport, Guid("C8ADBD64-E71E-48A0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IAudioCaptureClient {
        [PreserveSig] int GetBuffer(out IntPtr data,out uint frames,out uint flags,out ulong position,out ulong qpc);
        [PreserveSig] int ReleaseBuffer(uint frames);
        [PreserveSig] int GetNextPacketSize(out uint frames);
    }
    public sealed class BudsEndpointInfo {
        public string EndpointId {get;set;}
        public uint State {get;set;}
        public bool Muted {get;set;}
        public float Volume {get;set;}
        public int FormatTag {get;set;}
        public int Channels {get;set;}
        public int SampleRate {get;set;}
        public int BitsPerSample {get;set;}
        public int BlockAlign {get;set;}
        public string SubFormat {get;set;}
        public int ValidBits {get;set;}
        public uint ChannelMask {get;set;}
        public string FormatHex {get;set;}
    }
    public sealed class BudsCoreAudio : IDisposable {
        public const string EndpointId="{0.0.1.00000000}.{00000000-0000-0000-0000-000000000000}";
        private IMMDeviceEnumerator enumerator;
        private IMMDevice device;
        private IAudioEndpointVolume volume;
        private IAudioClient client;
        private IAudioCaptureClient capture;
        private IntPtr format;
        private byte[] formatBytes;
        private BinaryWriter writer;
        private long dataSizePosition;
        private long factPosition;
        private ulong? nextPosition;
        private bool started;
        private bool initialized;
        private bool restoreVolume;
        private float originalVolume;
        private float testVolume;
        public BudsEndpointInfo Info {get;private set;}
        public long Frames {get;private set;}
        public long SilentFrames {get;private set;}
        public int Discontinuities {get;private set;}
        public int Packets {get;private set;}
        public long DataBytes {get;private set;}
        public int PositionGaps {get;private set;}
        public int TimestampErrors {get;private set;}
        public int DiscontinuitiesAfterFirst {get;private set;}
        public bool TestVolumeChanged {get;private set;}
        static void Check(int hr){if(hr<0)Marshal.ThrowExceptionForHR(hr);}
        static void Release(object value){if(value!=null && Marshal.IsComObject(value))Marshal.ReleaseComObject(value);}
        public BudsCoreAudio() {
            try {
                enumerator=(IMMDeviceEnumerator)new MMEnumerator();
                Check(enumerator.GetDevice(EndpointId,out device));
                uint state;Check(device.GetState(out state));
                if(state!=1)throw new IOException("Observed Buds input endpoint is not active: "+state);
                object obj;Guid id=typeof(IAudioEndpointVolume).GUID;
                Check(device.Activate(ref id,23,IntPtr.Zero,out obj));volume=(IAudioEndpointVolume)obj;
                bool mute;float level;Check(volume.GetMute(out mute));Check(volume.GetMasterVolumeLevelScalar(out level));
                id=typeof(IAudioClient).GUID;Check(device.Activate(ref id,23,IntPtr.Zero,out obj));client=(IAudioClient)obj;
                Check(client.GetMixFormat(out format));
                int tag=(ushort)Marshal.ReadInt16(format,0),extra=(ushort)Marshal.ReadInt16(format,16);
                if(extra>64)throw new IOException("Unexpected mix format extension");
                formatBytes=new byte[18+extra];Marshal.Copy(format,formatBytes,0,formatBytes.Length);
                Info=new BudsEndpointInfo {EndpointId=EndpointId,State=state,Muted=mute,Volume=level,FormatTag=tag,
                    Channels=(ushort)Marshal.ReadInt16(format,2),SampleRate=Marshal.ReadInt32(format,4),
                    BitsPerSample=(ushort)Marshal.ReadInt16(format,14),BlockAlign=(ushort)Marshal.ReadInt16(format,12),
                    FormatHex=BitConverter.ToString(formatBytes).Replace("-","")};
                if(Info.Channels<1 || Info.Channels>2 || Info.SampleRate<8000 || Info.SampleRate>96000 || Info.BlockAlign<1 || Info.BlockAlign>16)
                    throw new IOException("Unexpected capture format bounds");
                int encoding=tag;
                Info.ValidBits=Info.BitsPerSample;
                if(tag==0xfffe) {
                    if(extra!=22)throw new IOException("Unexpected extensible format length");
                    byte[] sub=new byte[16];Array.Copy(formatBytes,24,sub,0,16);
                    Info.SubFormat=new Guid(sub).ToString();
                    Info.ValidBits=BitConverter.ToUInt16(formatBytes,18);
                    Info.ChannelMask=BitConverter.ToUInt32(formatBytes,20);
                    if(Info.SubFormat=="00000003-0000-0010-8000-00aa00389b71")encoding=3;
                    else if(Info.SubFormat=="00000001-0000-0010-8000-00aa00389b71")encoding=1;
                    else throw new IOException("Unsupported mix subformat: "+Info.SubFormat);
                }
                if((encoding!=1 && encoding!=3) || Info.BitsPerSample%8!=0 ||
                    Info.BlockAlign!=Info.Channels*Info.BitsPerSample/8 ||
                    BitConverter.ToInt32(formatBytes,8)!=Info.SampleRate*Info.BlockAlign ||
                    Info.ValidBits<1 || Info.ValidBits>Info.BitsPerSample ||
                    (encoding==3 && (Info.BitsPerSample!=32 || Info.ValidBits!=32)))
                    throw new IOException("Inconsistent or unsupported PCM/float capture format");
            } catch {Dispose();throw;}
        }
        public void Start(string path) {
            if(initialized)throw new InvalidOperationException("One bounded recording per instance");
            initialized=true;
            Check(client.Initialize(0,0,2500000,0,format,IntPtr.Zero));
            object obj;Guid id=typeof(IAudioCaptureClient).GUID;Check(client.GetService(ref id,out obj));capture=(IAudioCaptureClient)obj;
            writer=new BinaryWriter(new FileStream(path,FileMode.CreateNew,FileAccess.Write,FileShare.Read));
            writer.Write(System.Text.Encoding.ASCII.GetBytes("RIFF"));writer.Write(0);
            writer.Write(System.Text.Encoding.ASCII.GetBytes("WAVEfmt "));writer.Write(formatBytes.Length);writer.Write(formatBytes);
            if(formatBytes.Length%2!=0)writer.Write((byte)0);
            writer.Write(System.Text.Encoding.ASCII.GetBytes("fact"));writer.Write(4);
            factPosition=writer.BaseStream.Position;writer.Write(0);
            writer.Write(System.Text.Encoding.ASCII.GetBytes("data"));dataSizePosition=writer.BaseStream.Position;writer.Write(0);writer.Flush();
            Check(client.Start());started=true;
        }
        public bool RaiseZeroInputLevelForTest() {
            float current;Check(volume.GetMasterVolumeLevelScalar(out current));
            if(current!=0f)return false;
            originalVolume=current;testVolume=0.8f;restoreVolume=true;
            Guid context=new Guid("6F4CEFD4-A2AA-43F2-8426-2E23B07EC005");
            Check(volume.SetMasterVolumeLevelScalar(testVolume,ref context));TestVolumeChanged=true;return true;
        }
        public float GetInputLevel(){float level;Check(volume.GetMasterVolumeLevelScalar(out level));return level;}
        public void CaptureForMilliseconds(int duration) {
            if(duration<1000 || duration>25000)throw new ArgumentOutOfRangeException("duration");
            var timer=System.Diagnostics.Stopwatch.StartNew();
            while(timer.ElapsedMilliseconds<duration){Drain();System.Threading.Thread.Sleep(5);}
            Drain();Stop();
        }
        public void RestoreTestInputLevel() {
            if(!restoreVolume)return;
            float current;Check(volume.GetMasterVolumeLevelScalar(out current));
            // Preserve a volume change the user made during the experiment.
            if(Math.Abs(current-testVolume)<0.001f){Guid context=new Guid("6F4CEFD4-A2AA-43F2-8426-2E23B07EC005");Check(volume.SetMasterVolumeLevelScalar(originalVolume,ref context));}
            restoreVolume=false;
        }
        public int Drain() {
            if(!started)throw new InvalidOperationException("Capture has not started");
            int drained=0;uint size;Check(capture.GetNextPacketSize(out size));
            while(size>0) {
                IntPtr pointer;uint frames,flags;ulong position,qpc;
                Check(capture.GetBuffer(out pointer,out frames,out flags,out position,out qpc));
                try {
                    if(frames>96000 || DataBytes+(long)frames*Info.BlockAlign>16*1024*1024)throw new IOException("Capture budget exceeded");
                    byte[] data=new byte[checked((int)frames*Info.BlockAlign)];
                    if((flags&2)==0){if(pointer==IntPtr.Zero)throw new IOException("Non-silent packet has no buffer");Marshal.Copy(pointer,data,0,data.Length);}
                    else SilentFrames+=frames;
                    if((flags&1)!=0){Discontinuities++;if(Packets>0)DiscontinuitiesAfterFirst++;}
                    if((flags&4)!=0)TimestampErrors++;
                    else {
                        if(nextPosition.HasValue && position!=nextPosition.Value)PositionGaps++;
                        nextPosition=position+frames;
                    }
                    writer.Write(data);DataBytes+=data.Length;Frames+=frames;Packets++;drained++;
                } finally {Check(capture.ReleaseBuffer(frames));}
                Check(capture.GetNextPacketSize(out size));
            }
            return drained;
        }
        public void Stop(){if(started){Check(client.Stop());started=false;}FinishFile();}
        private void FinishFile(){if(writer!=null){if((DataBytes&1)!=0)writer.Write((byte)0);long end=writer.BaseStream.Position;writer.BaseStream.Position=4;writer.Write(checked((uint)(end-8)));writer.BaseStream.Position=factPosition;writer.Write(checked((uint)Frames));writer.BaseStream.Position=dataSizePosition;writer.Write(checked((uint)DataBytes));writer.Dispose();writer=null;}}
        public void Dispose(){if(started && client!=null){client.Stop();started=false;}FinishFile();try {RestoreTestInputLevel();} finally {Release(capture);capture=null;Release(client);client=null;Release(volume);volume=null;Release(device);device=null;Release(enumerator);enumerator=null;if(format!=IntPtr.Zero){Marshal.FreeCoTaskMem(format);format=IntPtr.Zero;}}}
    }
}
