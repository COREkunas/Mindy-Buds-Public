package lt.mindylab.buds;

import java.io.*;
import java.util.zip.CRC32;
import org.json.*;

/** Receiver for capture.c's BCA1 stream. No Bluetooth command or device support is implied.
 * Direction 0 = processed local microphone, direction 1 = decoded remote voice.
 * Only finalized two-direction streams publish a WAV; missing samples remain silence.
 */
public final class CallAudio {
    public static final int HEADER = 48, MAX_SAMPLES = 2048;
    private static final int MAX_PACKETS = 20000, OUTPUT_RATE = 16000;
    public static final class Result {
        public final File wav, report, local, remote;
        public final boolean partial;
        public final long session;
        Result(File wav, File report, File local, File remote, boolean partial, long session) {
            this.wav=wav; this.report=report; this.local=local; this.remote=remote; this.partial=partial; this.session=session;
        }
    }
    private static final class Channel {
        OutputStream pcm;
        int rate, packets,codec; long cursor, received, sequence=-1, dropped, gaps, missingPackets;
        long previousOriginUs;
        long originUs=Long.MIN_VALUE, maxClockDeviationUs;
        boolean ended;
    }
    static long u32(byte[] b,int i) { return (b[i]&255L)|((b[i+1]&255L)<<8)|((b[i+2]&255L)<<16)|((b[i+3]&255L)<<24); }
    static int u16(byte[] b,int i) { return (b[i]&255)|((b[i+1]&255)<<8); }
    static long crc(byte[] b,int n) { CRC32 c=new CRC32();c.update(b,0,n);return c.getValue(); }
    private static void fully(InputStream in,byte[] b,int offset,int length) throws IOException {
        while(length>0){Checks.cancelled();int n=in.read(b,offset,length);if(n<0)throw new EOFException(AppText.t("Incomplete BCA audio block.","Nebaigtas BCA garso blokas."));if(n==0){int v=in.read();if(v<0)throw new EOFException(AppText.t("Incomplete BCA audio block.","Nebaigtas BCA garso blokas."));b[offset++]=(byte)v;length--;}else{offset+=n;length-=n;}}
    }
    private static void zeros(Channel c,long frames) throws IOException {
        byte[] zero=new byte[4096];long bytes=frames*2;
        while(bytes>0){int n=(int)Math.min(bytes,zero.length);c.pcm.write(zero,0,n);bytes-=n;}
    }
    /** target must be a new directory; no existing output is replaced. Caller owns input.
     * A failed conversion leaves no published WAV. Capture timestamps are software timestamps,
     * not a measurement of acoustic delay; excessive clock inconsistency is rejected.
     */
    public static Result convert(InputStream input,File target) throws Exception {
        return convert(input,target,false);
    }
    public static Result convert(InputStream input,File target,boolean continuous) throws Exception {
        Checks.require(input!=null,AppText.t("No BCA data.","Nėra BCA duomenų."));
        Checks.require(!target.exists()&&target.mkdir(),AppText.t("A new BCA output folder is required.","BCA išvesties aplankas turi būti naujas."));
        Channel[] channels={new Channel(),new Channel()};long session=0;int packets=0;
        File staging=new File(target,"pending");Checks.require(staging.mkdir(),AppText.t("Couldn’t create temporary folder.","Nepavyko sukurti laikino aplanko."));
        try {
            for(int d=0;d<2;d++)channels[d].pcm=new BufferedOutputStream(new FileOutputStream(new File(staging,d+".raw")));
            int bound=continuous?120000:MAX_PACKETS;
            byte[] h=new byte[HEADER],payload=new byte[MAX_SAMPLES*2];
            for(;;){
                Checks.cancelled();int first=input.read();if(first<0)break;
                Checks.require(++packets<=bound,AppText.t("Too many BCA blocks.","Per daug BCA blokų."));h[0]=(byte)first;fully(input,h,1,HEADER-1);
                Checks.require(u32(h,0)==0x31414342L&&(h[4]&255)==1,AppText.t("Unknown BCA format. R007 logs contain no audio.","Neatpažintas BCA formatas. R007 būsenų žurnalas nėra garsas."));
                Checks.require(crc(h,44)==u32(h,44),AppText.t("Damaged BCA header (CRC).","Sugadinta BCA antraštė (CRC)."));
                int kind=h[5]&255,dir=h[6]&255,codec=h[7]&255;
                Checks.require((kind==1||kind==2)&&dir<2&&codec>=1&&codec<=6,AppText.t("Invalid BCA channel or codec.","Netinkamas BCA kanalas arba kodavimas."));
                long id=u32(h,8);if(session==0)session=id;
                Checks.require(id!=0&&id==session,AppText.t("Mixed BCA recording sessions.","Sumaišytos BCA įrašymo sesijos."));
                int count=u16(h,24),bytes=u16(h,26),rate=(int)u32(h,20);
                int bits=codec==4||codec==6?3:codec==5?2:4;
                int expectedBytes=kind==2?0:codec==1?count*2:4+((count-1)*bits+7)/8;
                Checks.require(count<=(codec>=4?2048:codec==3?1024:240)&&bytes==expectedBytes&&((kind==1&&count>0)||(kind==2&&count==0)),AppText.t("Invalid BCA audio block size.","Netinkamas BCA garso bloko dydis."));
                Checks.require((codec>=3?rate==8000:rate==8000||rate==16000||rate==32000||rate==48000),AppText.t("Channel sample rate unknown.","Nėra patvirtinto kanalo garso dažnio."));
                Checks.require(u32(h,36)==0,AppText.t("Earbud capture failed. Recording unverified.","Ausinių garso surinkimo klaida — įrašas nepatvirtintas."));
                fully(input,payload,0,bytes);Checks.require(crc(payload,bytes)==u32(h,40),AppText.t("Damaged BCA samples (CRC).","Sugadinti BCA garso mėginiai (CRC)."));
                Channel c=channels[dir];long seq=u32(h,12),at=u32(h,16),lost=u32(h,28);
                Checks.require(!c.ended&&(c.rate==0||c.rate==rate)&&(c.codec==0||c.codec==codec),AppText.t("Channel already ended or format changed.","Kanalas jau baigtas arba pasikeitė jo formatas."));
                Checks.require(seq>c.sequence&&seq<=bound,AppText.t("Duplicate or out-of-order BCA block.","Pasikartojusi arba netvarkinga BCA blokų seka."));
                Checks.require(at>=c.cursor&&at+count<=rate*(continuous?14400L:30L)&&(!continuous||codec==6),AppText.t("BCA sample overlap or session limit exceeded.","BCA mėginiai persidengia arba viršyta sesijos riba."));
                Checks.require(lost>=c.dropped&&lost<=at,AppText.t("Inconsistent missing sample count.","Nenuosekli prarastų mėginių apskaita."));
                long gap=at-c.cursor;
                Checks.require(seq==c.sequence+1?gap==0:gap>0,AppText.t("Sequence gaps and sample gaps differ.","Nesutampa BCA sekos ir mėginių tarpai."));
                c.missingPackets+=seq-c.sequence-1;c.gaps+=gap;
                Checks.require(lost<=c.gaps,AppText.t("Earbud loss exceeds audio gaps.","Ausinių praradimų skaičius viršija garso tarpus."));
                zeros(c,gap);c.cursor=at;c.rate=rate;c.codec=codec;c.sequence=seq;c.dropped=lost;
                if(kind==2){Checks.require(c.received>0,AppText.t("One channel contains no audio samples.","Viename iš kanalų nėra garso mėginių."));c.ended=true;continue;}
                long tick=u32(h,32),origin=tick-at*1000000L/rate;
                if(continuous && c.originUs!=Long.MIN_VALUE) {
                    // Relative device microseconds roll over about every 72 minutes.
                    origin=c.originUs+(int)(origin-c.originUs);
                }
                Checks.require(continuous||tick<=300000000L,AppText.t("Invalid BCA timestamp.","Netinkama BCA laiko žyma."));
                if(c.originUs==Long.MIN_VALUE){
                    Checks.require(origin>=0,AppText.t("Invalid initial BCA timestamp.","Netinkama pradinė BCA laiko žyma."));
                    c.originUs=c.previousOriginUs=origin;
                }
                // The inferred origin of later blocks can cross zero as the
                // software clock drifts relative to the sample clock. Keep the
                // first origin for alignment and allow 0.5% sustained skew plus jitter, while rejecting abrupt jumps.
                long deviation=Math.abs(origin-c.originUs);c.maxClockDeviationUs=Math.max(c.maxClockDeviationUs,deviation);
                Checks.require(deviation<=250000+(continuous?at*5000L/rate:0) && (!continuous||Math.abs(origin-c.previousOriginUs)<=250000),AppText.t("Audio clock and sample counts disagree.","Garso laikas nesutampa su mėginių numeracija."));
                c.previousOriginUs=origin;
                if(codec!=1){byte[] decoded=codec==6?ImaAdpcm.decodePredictive3(payload,bytes,count):codec>=4?ImaAdpcm.decodeCompact(payload,bytes,count,bits):ImaAdpcm.decode(payload,bytes,count);c.pcm.write(decoded,0,decoded.length);}
                else c.pcm.write(payload,0,bytes);
                c.cursor+=count;c.received+=count;c.packets++;
            }
            Checks.require(channels[0].ended&&channels[1].ended,AppText.t("Both channel end markers are required. No WAV created.","Negauti abiejų kanalų pabaigos blokai; WAV nesukurtas."));
            long origin=Math.min(channels[0].originUs,channels[1].originUs);
            Checks.require(Math.abs(channels[0].originUs-channels[1].originUs)<=5000000L,AppText.t("Channel start times are too far apart.","Per didelis kanalų pradžios laiko skirtumas."));
            long[] offsets=new long[2];File[] normalized=new File[2];long frames=0;boolean partial=false;
            JSONArray detail=new JSONArray();
            for(int d=0;d<2;d++){
                Channel c=channels[d];File nativeWav=new File(staging,d==0?"local.wav":"remote.wav");
                c.pcm.close();
                File samples=new File(staging,d+".raw");
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(nativeWav))){
                    Wav.header(out,samples.length(),c.rate,1);
                    java.nio.file.Files.copy(samples.toPath(),out);
                }
                java.nio.file.Files.delete(samples.toPath());
                File pcm=new File(staging,"normalized-"+d+".pcm");Wav.normalize(nativeWav,pcm);
                normalized[d]=pcm;
                offsets[d]=Math.round((c.originUs-origin)*OUTPUT_RATE/1000000.0);
                frames=Math.max(frames,offsets[d]+normalized[d].length()/2);partial|=c.gaps>0;
                detail.put(new JSONObject().put("direction",d==0?"local":"remote").put("sourceRateHz",c.rate)
                    .put("sourceCodec",c.codec==6?"BCA_ADPCM_3BIT_HALF_SLOPE_8KHZ":c.codec==5?"BCA_ADPCM_2BIT_8KHZ":c.codec==4?"BCA_ADPCM_3BIT_8KHZ":c.codec==3?"IMA_ADPCM_4BIT_NARROWBAND":c.codec==2?"IMA_ADPCM_4BIT":"PCM16LE").put("lossyCompression",c.codec!=1).put("bandwidthLimited",c.codec>=3)
                    .put("receivedSamples",c.received).put("totalSamples",c.cursor).put("silenceForMissingSamples",c.gaps)
                    .put("deviceDroppedSamples",c.dropped).put("transportMissingSamples",c.gaps-c.dropped)
                    .put("missingPackets",c.missingPackets).put("dataPackets",c.packets)
                    .put("firstSampleClockUs",c.originUs).put("alignmentOffset16kSamples",offsets[d])
                    .put("maxClockDeviationUs",c.maxClockDeviationUs));
            }
            File pendingWav=new File(staging,"stereo.wav");
            try(FileOutputStream raw=new FileOutputStream(pendingWav);OutputStream out=new BufferedOutputStream(raw);
                InputStream left=new BufferedInputStream(new FileInputStream(normalized[0]));
                InputStream right=new BufferedInputStream(new FileInputStream(normalized[1]))){
                InputStream[] inputs={left,right};
                long[] lengths={normalized[0].length(),normalized[1].length()};
                Wav.header(out,frames*4,OUTPUT_RATE,2);
                for(long i=0;i<frames;i++){
                    if((i&4095)==0)Checks.cancelled();
                    for(int d=0;d<2;d++){long pos=(i-offsets[d])*2;if(pos<0||pos>=lengths[d]){out.write(0);out.write(0);}else{
                        int lo=inputs[d].read(),hi=inputs[d].read();
                        if(hi<0)throw new EOFException();
                        out.write(lo);out.write(hi);
                    }}
                }out.flush();raw.getFD().sync();
            }
            File wav=new File(target,partial?"call-partial.wav":"call.wav");File report=new File(target,"capture.json");
            JSONObject metadata=new JSONObject().put("version",1).put("session",session).put("format","PCM16LE stereo 16000")
                .put("leftChannel","local").put("rightChannel","remote").put("partial",partial).put("frames",frames)
                .put("source","BCA1 input; device origin not authenticated by this converter")
                .put("hardwareCaptureVerified",false).put("clockAlignment","software sample timestamps; acoustic latency uncalibrated")
                .put("channels",detail).put("wavSha256",Checks.sha(pendingWav));
            Checks.atomicBytes(new File(staging,"capture.json"),metadata.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            File local=new File(target,"local.wav"),remote=new File(target,"remote.wav");
            java.nio.file.Files.move(new File(staging,"local.wav").toPath(),local.toPath());
            java.nio.file.Files.move(new File(staging,"remote.wav").toPath(),remote.toPath());
            java.nio.file.Files.move(new File(staging,"capture.json").toPath(),report.toPath());
            Checks.cancelled();java.nio.file.Files.move(pendingWav.toPath(),wav.toPath());
            return new Result(wav,report,local,remote,partial,session);
        } catch(Exception failure) {
            // Only this newly created directory is touched. Do not publish partially verified audio.
            for(File f:new File[]{new File(target,"local.wav"),new File(target,"remote.wav"),new File(target,"capture.json")})java.nio.file.Files.deleteIfExists(f.toPath());
            throw failure;
        } finally {
            for(Channel c:channels)if(c.pcm!=null)c.pcm.close();
            File[] files=staging.listFiles();if(files!=null)for(File f:files)java.nio.file.Files.deleteIfExists(f.toPath());
            java.nio.file.Files.deleteIfExists(staging.toPath());
        }
    }
    private CallAudio() {}
}
