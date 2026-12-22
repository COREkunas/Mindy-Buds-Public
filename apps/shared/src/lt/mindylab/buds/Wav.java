package lt.mindylab.buds;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** Bounded streaming PCM16 WAV import. Original channels remain in the original file. */
public final class Wav {
    public static final long MAX_FILE = 1024L * 1024 * 1024;
    public static final long MAX_PCM = 6L * 60 * 60 * 32000;
    public static final class Info {
        public final int rate, channels;
        public final long offset, bytes, frames;
        Info(int rate, int channels, long offset, long bytes) { this.rate = rate; this.channels = channels; this.offset = offset; this.bytes = bytes; frames = bytes / (channels * 2); }
        public double seconds() { return (double) frames / rate; }
    }
    private static int u16(RandomAccessFile in) throws IOException { return in.readUnsignedByte() | in.readUnsignedByte() << 8; }
    private static long u32(RandomAccessFile in) throws IOException { return (long) u16(in) | (long) u16(in) << 16; }
    private static String tag(RandomAccessFile in) throws IOException { byte[] b = new byte[4]; in.readFully(b); return new String(b, StandardCharsets.US_ASCII); }
    public static Info inspect(File file) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            Checks.require(in.length() >= 44 && in.length() <= MAX_FILE, AppText.t("Invalid WAV size. Maximum 1 GiB.","Netinkamas WAV failo dydis (iki 1 GiB)."));
            Checks.require(tag(in).equals("RIFF"), AppText.t("A PCM WAV file is required.","Reikalingas PCM WAV failas."));
            long end = u32(in) + 8;
            Checks.require(end == in.length() && tag(in).equals("WAVE"), AppText.t("Incomplete WAV or unknown trailing data.","WAV failas neužbaigtas arba turi neatpažintą priedą."));
            int rate = 0, channels = 0; long offset = -1, bytes = 0; boolean fmt = false;
            int chunks = 0;
            while (in.getFilePointer() < end) {
                Checks.require(++chunks <= 4096 && end - in.getFilePointer() >= 8, AppText.t("Invalid WAV structure.","Sugadinta WAV struktūra."));
                String id = tag(in); long count = u32(in), begin = in.getFilePointer(), next = begin + count + (count & 1);
                Checks.require(next >= begin && next <= end, AppText.t("Truncated WAV chunk.","Nukirsta WAV dalis."));
                if (id.equals("fmt ")) {
                    Checks.require(!fmt && count >= 16 && count <= 64, AppText.t("Invalid WAV format description.","Netinkamas WAV formato aprašas.")); fmt = true;
                    int encoding = u16(in); channels = u16(in); long hz = u32(in), byteRate = u32(in); int align = u16(in), bits = u16(in);
                    Checks.require(encoding == 1 && (channels == 1 || channels == 2) && bits == 16,
                        AppText.t("Use uncompressed PCM16 WAV, mono or stereo.","Palaikomas nesuspaustas PCM16 WAV: mono arba stereo."));
                    Checks.require(hz == 8000 || hz == 16000 || hz == 32000 || hz == 48000,
                        AppText.t("Supported sample rates are 8, 16, 32 and 48 kHz.","Palaikomi 8, 16, 32 ir 48 kHz PCM16 WAV įrašai."));
                    rate = (int) hz;
                    Checks.require(align == channels * 2 && byteRate == hz * align, AppText.t("Inconsistent WAV format fields.","Nesutampa WAV formato laukai."));
                } else if (id.equals("data")) {
                    Checks.require(offset == -1 && count > 0, AppText.t("One non-empty WAV audio chunk is required.","Reikalinga viena netuščia WAV garso dalis.")); offset = begin; bytes = count;
                }
                in.seek(next);
            }
            Checks.require(fmt && offset >= 0 && bytes % (channels * 2) == 0, AppText.t("Complete WAV audio chunk missing.","Nėra pilnos WAV garso dalies."));
            Info info = new Info(rate, channels, offset, bytes);
            Checks.require(info.seconds() <= 6 * 3600, AppText.t("Recordings are limited to 6 hours each.","Vieno įrašo riba – 6 valandos."));
            return info;
        }
    }
    private static void le16(OutputStream out, int n) throws IOException { out.write(n); out.write(n >>> 8); }
    private static void le32(OutputStream out, long n) throws IOException { le16(out, (int) n); le16(out, (int) (n >>> 16)); }
    public static void header(OutputStream out, long pcmBytes, int rate, int channels) throws IOException {
        Checks.require(pcmBytes >= 0 && pcmBytes < 0xfffffff0L - 36 && pcmBytes % (channels * 2) == 0, AppText.t("Invalid PCM size.","Netinkamas PCM dydis."));
        out.write("RIFF".getBytes(StandardCharsets.US_ASCII)); le32(out, pcmBytes + 36); out.write("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        le32(out, 16); le16(out, 1); le16(out, channels); le32(out, rate); le32(out, rate * channels * 2); le16(out, channels * 2); le16(out, 16);
        out.write("data".getBytes(StandardCharsets.US_ASCII)); le32(out, pcmBytes);
    }
    public static void wrap(File pcm, File target) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(pcm)); FileOutputStream raw = new FileOutputStream(target); OutputStream out = new BufferedOutputStream(raw)) {
            header(out, pcm.length(), 16000, 1); byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) != -1) { Checks.cancelled(); out.write(b, 0, n); } out.flush(); raw.getFD().sync();
        }
    }
    /** 65-tap Blackman-windowed sinc anti-alias filter for 32/48 kHz downsampling.
     * Zero-phase offline padding preserves sample alignment. 8 kHz uses linear
     * interpolation; it cannot recreate frequencies absent in the source. */
    public static long normalize(File wav, File pcm) throws IOException {
        Info info = inspect(wav); long outputFrames = info.frames * 16000 / info.rate;
        Checks.require(outputFrames > 0 && outputFrames * 2 <= MAX_PCM, AppText.t("Recording too short or too long.","Įrašas per trumpas arba per ilgas."));
        final int radius = 32; double[] kernel = new double[65]; double sum = 0;
        double cutoff = 0.45 * 16000 / info.rate;
        for (int k = -radius; k <= radius; k++) {
            double v = k == 0 ? 2 * cutoff : Math.sin(2 * Math.PI * cutoff * k) / (Math.PI * k);
            double w = 0.42 + 0.5 * Math.cos(Math.PI * k / radius) + 0.08 * Math.cos(2 * Math.PI * k / radius);
            kernel[k + radius] = v * w; sum += v * w;
        }
        for (int i = 0; i < kernel.length; i++) kernel[i] /= sum;
        try (FileInputStream source = new FileInputStream(wav); FileOutputStream raw = new FileOutputStream(pcm); OutputStream out = new BufferedOutputStream(raw, 65536)) {
            source.getChannel().position(info.offset);
            SampleWindow samples = new SampleWindow(new BufferedInputStream(source, 65536), info);
            for (long i = 0; i < outputFrames; i++) {
                if ((i & 4095) == 0) Checks.cancelled();
                long at = i * info.rate / 16000; double value;
                if (info.rate == 16000) value = samples.at(at);
                else if (info.rate == 8000) { double a = samples.at(at); value = i % 2 == 0 ? a : (a + samples.at(at + 1)) / 2; }
                else {
                    samples.prepare(Math.min(info.frames - 1, at + radius)); value = 0;
                    for (int k = -radius; k <= radius; k++) value += samples.at(at + k) * kernel[k + radius];
                }
                int sample = (int) Math.round(value); sample = Math.max(-32768, Math.min(32767, sample)); le16(out, sample);
            }
            out.flush(); raw.getFD().sync();
        }
        return outputFrames * 2;
    }
    private static final class SampleWindow {
        final InputStream input; final Info info; final double[] ring = new double[128]; long read = -1;
        SampleWindow(InputStream in, Info info) { input = in; this.info = info; }
        int sample() throws IOException {
            int lo = input.read(), hi = input.read(); if (hi < 0 || lo < 0) throw new EOFException(AppText.t("PCM stream cut short.","Nukirstas PCM srautas."));
            return (short) (lo | hi << 8);
        }
        void prepare(long n) throws IOException {
            while (read < n) {
                int a = sample(); double value = a;
                if (info.channels == 2) value = (a + sample()) / 2.0;
                ring[(int) (++read & 127)] = value;
            }
        }
        double at(long n) throws IOException {
            if (n < 0 || n >= info.frames) return 0;
            prepare(n); Checks.require(read - n < ring.length, AppText.t("Invalid resampling window.","Netinkamas resamplingo langas.")); return ring[(int) (n & 127)];
        }
    }
}
