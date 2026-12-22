package lt.mindylab.buds;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;
import static lt.mindylab.buds.CoreTests.*;

/** Cross-language fixture is produced by compiled capture.c executing in Unicorn. */
final class CallAudioTests {
    static byte[] fixture;
    static List<byte[]> packets(byte[] bytes) {
        List<byte[]> rows=new ArrayList<>();int i=0;
        while(i<bytes.length){int n=48+CallAudio.u16(bytes,i+26);rows.add(Arrays.copyOfRange(bytes,i,i+n));i+=n;}
        return rows;
    }
    static byte[] join(List<byte[]> rows)throws Exception {ByteArrayOutputStream b=new ByteArrayOutputStream();for(byte[] r:rows)b.write(r);return b.toByteArray();}
    static void put32(byte[] b,int at,long n){for(int i=0;i<4;i++)b[at+i]=(byte)(n>>>(i*8));}
    static void crc(byte[] b){put32(b,44,CallAudio.crc(b,44));}
    static File destination(){return new File(root,"bca-"+UUID.randomUUID());}
    static CallAudio.Result convert(byte[] data)throws Exception{return CallAudio.convert(new ByteArrayInputStream(data),destination());}
    static void refuse(byte[] data)throws Exception{
        File target=destination();rejects(()->CallAudio.convert(new ByteArrayInputStream(data),target));
        check(target.listFiles((d,n)->n.endsWith(".wav")).length==0);
    }
    static int sample(byte[] b,int i){return (short)CallAudio.u16(b,i);}
    static void run()throws Exception{
        fixture=Files.readAllBytes(new File("../research/call-audio/synthetic-two-directions.bca").toPath());
        test("Compiled ARM stream becomes distinct stereo channels without sample changes",()->{
            CallAudio.Result r=convert(fixture);Wav.Info wav=Wav.inspect(r.wav);
            check(wav.rate==16000&&wav.channels==2&&wav.frames==32000&&!r.partial&&r.session==123);
            byte[] data=Files.readAllBytes(r.wav.toPath());
            for(int i=0;i<32000;i++){check(Math.abs(sample(data,44+i*4)-(int)(10000*Math.sin(2*Math.PI*440*i/16000)))<=1);check(Math.abs(sample(data,46+i*4)-(int)(10000*Math.sin(2*Math.PI*880*i/16000)))<=1);}
            JSONObject report=Checks.json(r.report,16384);check(!report.getBoolean("hardwareCaptureVerified")&&report.getJSONArray("channels").length()==2);
        });
        test("Receiver handles arbitrarily fragmented stream reads",()->{
            InputStream small=new ByteArrayInputStream(fixture){@Override public synchronized int read(byte[] b,int off,int n){return super.read(b,off,Math.min(n,3));}};
            CallAudio.Result r=CallAudio.convert(small,destination());check(Wav.inspect(r.wav).frames==32000);
        });
        test("Different ARM source rates retain one shared output timeline",()->{
            byte[] mixed=Files.readAllBytes(new File("../research/call-audio/synthetic-mixed-rates.bca").toPath());
            CallAudio.Result r=convert(mixed);check(Wav.inspect(r.wav).frames==16000);
            check(Wav.inspect(r.local).rate==8000&&Wav.inspect(r.remote).rate==32000);
            byte[] data=Files.readAllBytes(r.wav.toPath());
            for(int d=0;d<2;d++){double energy=0,inBand=0;for(int i=128;i<15872;i++){double s=sample(data,44+i*4+d*2);energy+=s*s;inBand+=s*Math.sin(2*Math.PI*1000*i/16000);}check(energy>1e10&&inBand>5e7);}
        });
        test("Header and PCM corruption never publish a recording",()->{
            byte[] bad=fixture.clone();bad[15]^=1;refuse(bad);bad=fixture.clone();bad[60]^=1;refuse(bad);
        });
        test("Diagnostic data, truncated packets, missing END or missing direction are rejected",()->{
            refuse("{\"state\":\"R007\"}".getBytes("UTF-8"));refuse(Arrays.copyOf(fixture,fixture.length-1));
            List<byte[]> p=packets(fixture);p.remove(p.size()-1);refuse(join(p));
            p=packets(fixture);p.removeIf(b->b[6]==1);refuse(join(p));
        });
        test("Duplicate blocks, overlaps, mixed sessions and changed rates are rejected",()->{
            List<byte[]> p=packets(fixture);p.add(2,p.get(0));refuse(join(p));
            p=packets(fixture);put32(p.get(2),16,0);crc(p.get(2));refuse(join(p));
            p=packets(fixture);put32(p.get(2),8,456);crc(p.get(2));refuse(join(p));
            p=packets(fixture);put32(p.get(2),20,8000);crc(p.get(2));refuse(join(p));
        });
        test("Lost packet preserves stereo timeline and produces explicit partial report",()->{
            List<byte[]> p=packets(fixture);p.remove(2);CallAudio.Result r=convert(join(p));
            check(r.partial&&r.wav.getName().equals("call-partial.wav")&&Wav.inspect(r.wav).frames==32000);
            JSONObject c=Checks.json(r.report,16384).getJSONArray("channels").getJSONObject(0);
            check(c.getLong("transportMissingSamples")==240&&c.getLong("missingPackets")==1);
            byte[] data=Files.readAllBytes(r.wav.toPath());for(int i=240;i<480;i++)check(sample(data,44+i*4)==0);
            check(Math.abs(sample(data,44+500*4)-(int)(10000*Math.sin(2*Math.PI*440*500/16000)))<=1);
        });
        test("Trailing device loss is retained as silence, distinct from transport loss",()->{
            List<byte[]> p=packets(fixture);p.remove(p.size()-4);byte[] end=p.get(p.size()-2);put32(end,28,80);crc(end);
            CallAudio.Result r=convert(join(p));JSONObject c=Checks.json(r.report,16384).getJSONArray("channels").getJSONObject(0);
            check(r.partial&&c.getLong("deviceDroppedSamples")==80&&c.getLong("transportMissingSamples")==0);
        });
        test("Common clock aligns directions without mixing their samples",()->{
            List<byte[]> p=packets(fixture);for(byte[] b:p)if(b[6]==1&&b[5]==1){put32(b,32,CallAudio.u32(b,32)+50000);crc(b);}
            CallAudio.Result r=convert(join(p));check(Wav.inspect(r.wav).frames==32800);byte[] b=Files.readAllBytes(r.wav.toPath());
            for(int i=0;i<800;i++)check(sample(b,46+i*4)==0);
            check(sample(b,46+801*4)==sample(Files.readAllBytes(r.remote.toPath()),46));
        });
        test("Source errors, impossible sizes, oversized duration and clock jumps fail closed",()->{
            List<byte[]> p=packets(fixture);put32(p.get(0),36,1);crc(p.get(0));refuse(join(p));
            p=packets(fixture);p.get(0)[26]=1;crc(p.get(0));refuse(join(p));
            p=packets(fixture);put32(p.get(2),16,480001);crc(p.get(2));refuse(join(p));
            p=packets(fixture);put32(p.get(2),32,1000000);crc(p.get(2));refuse(join(p));
        });
        test("Small software-clock drift across zero preserves every PCM sample",()->{
            List<byte[]> p=packets(fixture);
            for(byte[] b:p)if(b[6]==1&&b[5]==1){
                long at=CallAudio.u32(b,16);
                put32(b,32,CallAudio.u32(b,32)+3000-at*6500/32000);crc(b);
            }
            CallAudio.Result stable=convert(fixture),drift=convert(join(p));
            check(!drift.partial);
            check(Arrays.equals(Files.readAllBytes(stable.local.toPath()),Files.readAllBytes(drift.local.toPath())));
            check(Arrays.equals(Files.readAllBytes(stable.remote.toPath()),Files.readAllBytes(drift.remote.toPath())));
            JSONObject c=Checks.json(drift.report,16384).getJSONArray("channels").getJSONObject(1);
            check(c.getLong("firstSampleClockUs")==3000&&c.getLong("maxClockDeviationUs")>6000);
        });
        test("Negative initial origin and excessive negative drift remain rejected",()->{
            List<byte[]> p=packets(fixture);p.remove(1);byte[] firstRemote=p.get(2);
            check(firstRemote[6]==1&&CallAudio.u32(firstRemote,16)>0);
            put32(firstRemote,32,0);crc(firstRemote);refuse(join(p));
            p=packets(fixture);
            for(byte[] b:p)if(b[5]==1&&CallAudio.u32(b,32)>500000){put32(b,32,CallAudio.u32(b,32)-300000);crc(b);break;}
            refuse(join(p));
        });
        test("Cancellation and existing output are protected",()->{
            File target=destination();target.mkdir();File keep=new File(target,"keep");Files.write(keep.toPath(),new byte[]{3});
            rejects(()->CallAudio.convert(new ByteArrayInputStream(fixture),target));check(Files.readAllBytes(keep.toPath())[0]==3);
            Thread.currentThread().interrupt();try{refuse(fixture);}finally{Thread.interrupted();}
        });
        test("Removing a call clears only matched local audio and retains shared sources",()->{
            RecordingLibrary l=new RecordingLibrary(new File(root,"call-removal"));
            File sessions=new File(root,"test-sessions");
            File session=new File(sessions,java.util.UUID.randomUUID().toString());
            check(session.mkdirs());
            File raw=new File(session,"capture.bca");java.nio.file.Files.write(raw.toPath(),fixture);
            CallAudio.Result c=CallAudio.convert(new ByteArrayInputStream(fixture),new File(session,"wav"));
            RecordingLibrary.Recording r=l.importDecoded(c,"one"),second=l.importDecoded(c,"copy");
            File other=new File(sessions,java.util.UUID.randomUUID().toString());check(other.mkdir());
            File keep=new File(other,"capture.bca");check(keep.createNewFile());
            RecordingRemoval.remove(l,sessions,java.util.Collections.singletonList(r));
            check(c.wav.isFile()&&raw.isFile());second.verify();
            RecordingRemoval.remove(l,sessions,l.list());
            check(!raw.exists()&&!c.wav.exists()&&!c.local.exists()&&!c.remote.exists()&&keep.isFile()&&c.report.isFile());
        });
        test("Library preserves stereo listening and commits only complete BCA sessions",()->{
            RecordingLibrary library=new RecordingLibrary(new File(root,"bca-library"));
            RecordingLibrary.Recording r=library.importBca(new ByteArrayInputStream(fixture),"SYNTHETIC receiver test");
            check(r.origin.equals("imported-bca")&&!r.partial&&Wav.inspect(r.playback).channels==2);
            check(Wav.inspect(r.original).frames==32000&&r.pcmBytes==64000&&library.list().size()==1);
            check(new File(r.folder,"capture.json").isFile()&&new File(r.folder,"remote-native.wav").isFile());r.verify();
            rejects(()->library.importBca(new ByteArrayInputStream(Arrays.copyOf(fixture,fixture.length-48)),"broken"));check(library.list().size()==1);
            List<byte[]> p=packets(fixture);p.remove(2);
            RecordingLibrary.Recording partial=library.importBca(new ByteArrayInputStream(join(p)),"SYNTHETIC loss test");
            check(partial.partial&&library.list().size()==2);
        });
    }
}
