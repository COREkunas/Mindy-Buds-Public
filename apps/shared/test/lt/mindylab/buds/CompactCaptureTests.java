package lt.mindylab.buds;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;
import static lt.mindylab.buds.CoreTests.*;

final class CompactCaptureTests {
    static byte[] fixture(String profile)throws Exception{return Files.readAllBytes(new File("../research/call-audio/"+profile.toLowerCase(Locale.ROOT)+"/synthetic-native-path.bca").toPath());}
    static BudsCallCaptureTests.Device device(String profile)throws Exception{
        BudsCallCaptureTests.Device d=new BudsCallCaptureTests.Device(fixture(profile));
        d.magic=BudsCallCapture.u32(profile.getBytes("US-ASCII"),0);d.context=BudsCallCapture.profile(profile).context;return d;
    }
    static void run()throws Exception{
        test("R020 fresh socket after EOF and no retry after success",()->{
            int[] attempts={0},closed={0};
            Closeable s=CallConnect.open(()->(Closeable)()->closed[0]++,x->{
                if(++attempts[0]==1)throw new EOFException("read ret: -1");
            },()->false);
            check(attempts[0]==2&&closed[0]==1);s.close();check(closed[0]==2);
        });
        test("R020 stop during connection closes socket and prevents retry",()->{
            int[] attempts={0},closed={0};
            try{
                CallConnect.open(()->(Closeable)()->closed[0]++,x->{attempts[0]++;throw new IOException();},()->attempts[0]>0);
                check(false);
            }catch(IOException expected){check(attempts[0]==1&&closed[0]==1);}
        });
        test("R016 single session, retry, STOP drain and 36-second decoded stereo",()->{
            byte[] raw=Files.readAllBytes(new File("../research/call-audio/r016/continuous.bca").toPath());
            BudsCallCaptureTests.Device d=new BudsCallCaptureTests.Device(raw);
            d.context=11840;d.magic=BudsCallCapture.u32("R016".getBytes("US-ASCII"),0);d.retryOnce=true;
            String name=BudsCallCapture.verify(d.input,d);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            check(BudsCallCapture.wholeCall(d.input,d,out,name,()->d.at<d.data.length-3840));
            check(d.token==255&&d.starts==1&&d.stops==1&&d.failedOnce&&Arrays.equals(out.toByteArray(),d.data));
            CallAudio.Result r=CallAudio.convert(new ByteArrayInputStream(out.toByteArray()),new File(root,"full-call"),true);
            check(!r.partial && Wav.inspect(r.wav).frames==36*16000L);
        });
        test("R017 single session, retry, STOP drain and 36-second decoded stereo",()->{
            byte[] raw=Files.readAllBytes(new File("../research/call-audio/r017/continuous.bca").toPath());
            BudsCallCaptureTests.Device d=new BudsCallCaptureTests.Device(raw);
            d.context=13488;d.magic=BudsCallCapture.u32("R017".getBytes("US-ASCII"),0);d.retryOnce=true;
            String name=BudsCallCapture.verify(d.input,d);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            check(BudsCallCapture.wholeCall(d.input,d,out,name,()->d.at<d.data.length-3840));
            check(d.token==255&&d.starts==1&&d.stops==1&&d.failedOnce&&Arrays.equals(out.toByteArray(),d.data));
            CallAudio.Result r=CallAudio.convert(new ByteArrayInputStream(out.toByteArray()),new File(root,"full-call-17"),true);
            check(!r.partial && Wav.inspect(r.wav).frames==36*16000L);
        });
        test("R018 single session, retry, STOP drain and 36-second decoded stereo",()->{
            byte[] raw=Files.readAllBytes(new File("../research/call-audio/r018/continuous.bca").toPath());
            BudsCallCaptureTests.Device d=new BudsCallCaptureTests.Device(raw);
            d.context=12492;d.magic=BudsCallCapture.u32("R018".getBytes("US-ASCII"),0);d.retryOnce=true;
            String name=BudsCallCapture.verify(d.input,d);
            d.rejectsLeft=1;
            BudsCallCapture.prepare(d.input,d,name);
            check(d.reserves==2&&d.starts==0);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            check(BudsCallCapture.wholeCall(d.input,d,out,name,()->d.at<d.data.length-2880));
            check(d.token==255&&d.starts==1&&d.stops==1&&d.failedOnce&&Arrays.equals(out.toByteArray(),d.data));
            CallAudio.Result r=CallAudio.convert(new ByteArrayInputStream(out.toByteArray()),new File(root,"full-call-18"),true);
            check(!r.partial && Wav.inspect(r.wav).frames==36*16000L);
        });
        for(boolean confirm:new boolean[]{true,false})test("R019 early buffer confirmation="+confirm,()->{
            byte[] raw=Arrays.copyOf(Files.readAllBytes(new File("../research/call-audio/r018/continuous.bca").toPath()),13940);
            BudsCallCaptureTests.Device d=new BudsCallCaptureTests.Device(raw);
            d.context=12492;d.magic=BudsCallCapture.u32("R018".getBytes("US-ASCII"),0);
            String name=BudsCallCapture.verify(d.input,d);
            BudsCallCapture.prepare(d.input,d,name);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            BudsCallCapture.Route route=new BudsCallCapture.Route(){
                boolean ready;
                public void ready(){check(d.starts==1);ready=true;}
                public boolean active(){return d.at<d.data.length-2880;}
                public boolean confirmed(){
                    check(ready);
                    if(!confirm||d.at<=2880)check(out.size()==0);
                    return confirm&&d.at>2880;
                }
            };
            try{
                check(BudsCallCapture.wholeCall(d.input,d,out,name,route));
                check(confirm&&Arrays.equals(out.toByteArray(),d.data));
            }catch(IOException e){check(!confirm&&e.getMessage().contains("unconfirmed")&&out.size()==0);}
            check(d.starts==1&&d.stops==1);
        });
        test("R018 memory refusal never starts audio",()->{
            BudsCallCaptureTests.Device d=device("R018");d.rejectsLeft=3;
            rejects(()->BudsCallCapture.prepare(d.input,d,"R017"));
            check(d.reserves==0);
            rejects(()->BudsCallCapture.prepare(d.input,d,"R018"));
            check(d.reserves==3&&d.starts==0);
        });
        test("R019 playback levels unequal voices without changing the source",()->{
            File source=new File(root,"levels.wav"),copy=new File(root,"leveled.wav");
            try(DataOutputStream out=new DataOutputStream(new FileOutputStream(source))){
                Wav.header(out,64000,16000,2);
                for(int i=0;i<16000;i++){
                    int sign=i%2==0?1:-1;
                    out.writeShort(Short.reverseBytes((short)(i<8000?sign*200:0)));
                    out.writeShort(Short.reverseBytes((short)(i<8000?0:sign*8000)));
                }
            }
            String hash=Checks.sha(source);
            CallPlayback.render(source,copy);
            byte[] pcm=Files.readAllBytes(copy.toPath());
            check(Wav.inspect(copy).frames==16000&&Checks.sha(source).equals(hash));
            check(BudsCallCapture.u16(pcm,44)==4000&&BudsCallCapture.u16(pcm,44+16000)==4000);
        });
        test("R016 refuses R015 and absent route before START",()->{
            BudsCallCaptureTests.Device d=device("R015");
            for(String name:new String[]{"R015","R016"}){
                try{BudsCallCapture.wholeCall(d.input,d,new ByteArrayOutputStream(),name,()->name.equals("R015"));throw new AssertionError();}
                catch(IOException expected){check(d.starts==0);}
            }
        });
        test("R012 R013 R015 ARM fixtures decode bit-exactly and use their own repeated gates",()->{
            for(String profile:new String[]{"R012","R013","R015"}){
                BudsCallCaptureTests.Device d=device(profile);ByteArrayOutputStream out=new ByteArrayOutputStream();d.retryOnce=true;
                check(BudsCallCapture.capture(d.input,d,out,5)==d.data.length&&d.starts==1&&d.probes==3&&d.failedOnce);
                check(Arrays.equals(out.toByteArray(),d.data));
                CallAudio.Result r=CallAudio.convert(new ByteArrayInputStream(out.toByteArray()),new File(root,profile+"-compact"));
                check(!r.partial&&Wav.inspect(r.wav).frames==80000);
                for(int channel=0;channel<2;channel++)check(Arrays.equals(Files.readAllBytes((channel==0?r.local:r.remote).toPath()),Files.readAllBytes(new File("../research/call-audio/"+profile.toLowerCase(Locale.ROOT)+"/synthetic-"+channel+".wav").toPath())));
                BudsCallCaptureTests.Device slow=device(profile);slow.slowProbe=true;slow.slowProbeRound=3;slow.probeDelayMs=BudsCallCapture.profile(profile).probeMaxMs+35;
                rejects(()->BudsCallCapture.capture(slow.input,slow,new ByteArrayOutputStream(),5));check(slow.starts==0&&slow.probes==3);
            }
        });
        test("Compact block bounds padding state rate and codec are strict",()->{
            for(int bits:new int[]{2,3}){
                rejects(()->ImaAdpcm.decodeCompact(new byte[4],4,2,bits));
                byte[] b={0,0,0,0,(byte)128};rejects(()->ImaAdpcm.decodeCompact(b,5,2,bits));
                b[4]=0;b[2]=(byte)89;rejects(()->ImaAdpcm.decodeCompact(b,5,2,bits));b[2]=0;b[3]=1;rejects(()->ImaAdpcm.decodeCompact(b,5,2,bits));
                check(Arrays.equals(ImaAdpcm.decodeCompact(new byte[]{0,(byte)128,88,0},4,1,bits),new byte[]{0,(byte)128}));
                rejects(()->ImaAdpcm.decodeCompact(new byte[2000],2000,2049,bits));
            }
            rejects(()->ImaAdpcm.decodeCompact(new byte[4],4,1,4));
            for(int fault=0;fault<3;fault++){
                byte[] b=fixture("R012");if(fault==0)b[7]=5;else if(fault==1)BudsCallCapture.put32(b,20,16000);else b[7]=7;
                CRC32 c=new CRC32();c.update(b,0,44);BudsCallCapture.put32(b,44,c.getValue());CallAudioTests.refuse(b);
            }
        });
        test("Store arming emits no POLL and streaming cannot arm the store profile",()->{
            BudsCallCaptureTests.Device d=device("R014");StoredCapture s=StoredCapture.create(new File(root,"store-arm"),"02:00:00:00:00:01",2);
            BudsCallCapture.armStored(d.input,d,s);check(d.starts==1&&d.polls==0&&d.probes==0&&s.startSent());
            rejects(()->BudsCallCapture.armStored(d.input,d,s));check(d.starts==1&&d.polls==0);
            rejects(()->BudsCallCapture.capture(d.input,d,new ByteArrayOutputStream(),2));check(d.starts==1);
            BudsCallCaptureTests.Device other=device("R012");StoredCapture nope=StoredCapture.create(new File(root,"store-wrong"),"02:00:00:00:00:01",2);
            rejects(()->BudsCallCapture.armStored(other.input,other,nope));check(other.starts==0&&!nope.startSent());
        });
        test("Stored download resumes after disconnect without another START or duplicate audio",()->{
            BudsCallCaptureTests.Device d=device("R014");StoredCapture s=StoredCapture.create(new File(root,"store-resume"),"02:00:00:00:00:01",2);
            BudsCallCapture.armStored(d.input,d,s);
            OutputStream cutoff=new OutputStream(){int polls;public void write(int b){throw new AssertionError();}public void write(byte[] b)throws IOException{
                if(BudsCallCapture.u16(b,5)==BudsCallCapture.POLL&&++polls==2)throw new IOException("SIMULATED disconnect before ACK");d.write(b);
            }};
            rejects(()->BudsCallCapture.downloadStored(d.input,cutoff,s));check(s.ack()==4&&s.bytes()==1920&&!s.complete());
            // Crash after appending a batch but before committing its checkpoint.
            Files.write(s.raw.toPath(),new byte[]{9,8,7},StandardOpenOption.APPEND);
            StoredCapture reopened=StoredCapture.open(s.folder);check(reopened.raw.length()==1920);
            check(BudsCallCapture.downloadStored(d.input,d,reopened)==d.data.length&&reopened.deviceAck()&&reopened.complete());
            check(d.starts==1&&Arrays.equals(Files.readAllBytes(s.raw.toPath()),d.data));
            CallAudio.Result r=CallAudio.convert(new FileInputStream(s.raw),new File(root,"store-resume-wav"));check(!r.partial&&Wav.inspect(r.wav).frames==32000);
            int polls=d.polls;BudsCallCapture.downloadStored(d.input,d,StoredCapture.open(s.folder));check(d.polls==polls&&d.starts==1);
        });
        test("Stored checkpoint detects missing or changed acknowledged bytes before any radio ACK",()->{
            StoredCapture s=StoredCapture.create(new File(root,"store-corrupt"),"02:00:00:00:00:01",2);s.beforeStart();s.commit(new byte[]{1,2,3},1,false);
            Files.write(s.raw.toPath(),new byte[]{1,2,4});rejects(()->StoredCapture.open(s.folder));
            Files.write(s.raw.toPath(),new byte[]{1,2});rejects(()->StoredCapture.open(s.folder));
            rejects(()->StoredCapture.create(s.folder,"02:00:00:00:00:01",2));
        });
    }
}
