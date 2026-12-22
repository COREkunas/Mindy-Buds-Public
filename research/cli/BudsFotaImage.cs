using System;
using System.IO;
using System.Security.Cryptography;
using System.Text;

namespace BudsResearch {
    // Exact reviewed images for the user's authorized staged firmware experiment.
    public sealed class FotaImage {
        public const string ExpectedSha256 = "23C2F259E7F8FAE469114BF07BB704961AD087EC97D21029DA0A7D0ED20E9DF2";
        public const int SegmentId = 6;
        public const int SegmentSize = 8968752;
        public const uint SegmentCrc = 0x71D45990;
        public string Sha256 { get; private set; }
        public string Profile { get; private set; }
        public string ExpectedInstalledVersion { get; private set; }
        public uint ImageCrc { get; private set; }
        public uint InternalCrc { get; private set; }
        private readonly byte[] segment;
        public static uint Crc32(byte[] data, int start, int length) {
            uint crc = 0xffffffff;
            for (int i=start; i<start+length; i++) {
                crc ^= data[i];
                for (int b=0; b<8; b++) crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xedb88320 : crc >> 1;
            }
            return crc ^ 0xffffffff;
        }
        public FotaImage(byte[] data) {
            using (var hash = SHA256.Create()) {
                string actual = BitConverter.ToString(hash.ComputeHash(data)).Replace("-", "");
                Sha256 = actual;
                if (actual == ExpectedSha256) {
                    Profile = "labprobe-001"; ExpectedInstalledVersion = "R640XXU0AZA9";
                    ImageCrc = SegmentCrc; InternalCrc = 0x280cc7ee;
                } else if (actual == "57B205C8B5479126BF9A93EFB1B71D899976D455DA51A10C1DB140D1B9A544A0") {
                    Profile = "name-LAB002"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0xa324af1e; InternalCrc = 0x57f95cdb;
                } else if (actual == "B91289CD445449485087AA380559EEA167E5C0009ECDB912139D11212E02749F") {
                    Profile = "stock-AZD2-control"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x8be8497f; InternalCrc = 0xc89145af;
                } else if (actual == "6D4970134092934209310B5DC90C681A2CC1E3904586364B18F45943317D2048") {
                    Profile = "dashboard-D003"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x47d0369e; InternalCrc = 0xe96a5f35;
                } else if (actual == "CF30D673FE52A6EFDA85B0838223130BA785DC687160A23C8A79253112A21B03") {
                    Profile = "instruction-I004"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x8896434b; InternalCrc = 0xd1898c00;
                } else if (actual == "7DB20684B2555FAB141330C6321BD782F965EA4BD5CF5B017894CDCAF8B232C2") {
                    Profile = "audio-state-R005"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0xb610b79b; InternalCrc = 0x27d3c784;
                } else if (actual == "0E3736457DA61574FE0894A73A1DD9B21C444D763011726B7000B1EA07F0E82C") {
                    Profile = "sco-buffers-R007"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x8caacf4e; InternalCrc = 0xaf8cc2c0;
                } else if (actual == "BC3CCAC1DF8068E184166DC9629B77019C1509E61C20B58399F9EC13C922B3FD") {
                    Profile = "call-audio-R008-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x3dde28c8; InternalCrc = 0x23ef2ddf;
                } else if (actual == "FA68A42746CBEFD233B869556EBCEBE0121B8333C5D8828665BF11A1019F47B8") {
                    Profile = "call-audio-R009-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0xe744229a; InternalCrc = 0x514b76a5;
                } else if (actual == "63D531C4EF12C565936D727387C4E2AE334DE64848AF83BB1E0B5304EDD42078") {
                    Profile = "call-audio-R010-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x4c50c627; InternalCrc = 0xabe5b17b;
                } else if (actual == "1615F5B7886E22B5721432C7626A35D9AB4BA4C269906ADDBB4303AB03E46632") {
                    Profile = "call-audio-R011-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0xaf9dd09d; InternalCrc = 0x9a8fda79;
                } else if (actual == "55BEBB76B4A8622701A55EDAD99DC0CA3B5603B27C2FE9CF393F7BDFD23B02C6") {
                    Profile = "call-audio-R012-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x2dd769cf; InternalCrc = 0x316d4fc3;
                } else if (actual == "1F936A4324F8E4323AB1BCE6A19E71DE577E39E2A50A39C3239CBBE6A6258AEF") {
                    Profile = "call-audio-R013-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0xa4d03818; InternalCrc = 0x0441caf7;
                } else if (actual == "A65D6AFAF75DA8E77F2BCE78C1510D7895C60BB7F673F5C40008105417EE32CB") {
                    Profile = "call-audio-R014-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x6b9bdd59; InternalCrc = 0xc471e0b5;
                } else if (actual == "7CE6EA0806C75A212A7ED6D7F95FD3ACBBF9E752440A3F1F9DB3A137FD035425") {
                    Profile = "call-audio-R015-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x033ebbe1; InternalCrc = 0xa66804fd;
                } else if (actual == "4DE47F0F0EC1BAB6320AA060C80DB0745A4DEE404DB7109C6236CF5AEA253CEA") {
                    Profile = "call-audio-R016-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0xcb7108bb; InternalCrc = 0x4f2287d8;
                } else if (actual == "8B0181BD7ADCA2292D9B2636393BFEA04B813570C1E897BBE9BF1FE02F59FDBD") {
                    Profile = "call-audio-R017-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0x835b4e93; InternalCrc = 0xeabecb8f;
                } else if (actual == "D3041CFFF7559F47404DE8F572D1B844E2E1D90FAA57CA60AFB5258B3B49D381") {
                    Profile = "call-audio-R018-experimental"; ExpectedInstalledVersion = "R640XXU0AZD2";
                    ImageCrc = 0xb1166b96; InternalCrc = 0x42cccfaa;
                } else throw new InvalidDataException("Unapproved image hash: " + actual);
            }
            if (data.Length != 8968784 || BitConverter.ToUInt32(data,0) != 0xcafecafe
                || BitConverter.ToInt32(data,4) != data.Length || BitConverter.ToInt32(data,8) != 1
                || BitConverter.ToInt32(data,12) != SegmentId || BitConverter.ToUInt32(data,16) != ImageCrc
                || BitConverter.ToInt32(data,20) != 28 || BitConverter.ToInt32(data,24) != SegmentSize
                || BitConverter.ToUInt32(data,data.Length-4) != ImageCrc)
                throw new InvalidDataException("Unexpected candidate container");
            if (Crc32(data,28,SegmentSize) != ImageCrc || Crc32(data,28,8968614-28) != InternalCrc
                || Encoding.ASCII.GetString(data,8968614,8) != InternalCrc.ToString("X8"))
                throw new InvalidDataException("Candidate CRC mismatch");
            segment = new byte[SegmentSize];
            Array.Copy(data,28,segment,0,SegmentSize);
        }
        public byte[] Table() {
            using (var stream = new MemoryStream())
            using (var writer = new BinaryWriter(stream)) {
                writer.Write(ImageCrc); writer.Write((byte)1); writer.Write((byte)SegmentId);
                writer.Write(SegmentSize); writer.Write(ImageCrc);
                return stream.ToArray();
            }
        }
        public byte[] Fragment(int offset, int mtu) {
            if (mtu < 1 || mtu > 650 || offset < 0 || offset >= SegmentSize)
                throw new InvalidDataException("Invalid firmware fragment bounds");
            int length = Math.Min(mtu, SegmentSize-offset);
            bool last = offset + length == SegmentSize;
            uint header = (uint)offset | (last ? 0 : 0x80000000);
            byte[] payload = new byte[length+4];
            Array.Copy(BitConverter.GetBytes(header),payload,4);
            Array.Copy(segment,offset,payload,4,length);
            return payload;
        }
    }
}
