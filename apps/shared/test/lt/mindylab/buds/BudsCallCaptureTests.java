package lt.mindylab.buds;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.CRC32;
import static lt.mindylab.buds.CoreTests.*;
final class BudsCallCaptureTests {
    static byte[] frame(int property,byte[] extra){
        byte[] body=new byte[4+extra.length];body[0]=1;body[1]=0x44;body[2]=(byte)property;body[3]=(byte)(property>>8);System.arraycopy(extra,0,body,4,extra.length);
        int size=body.length+2;byte[] f=new byte[size+4];f[0]=(byte)0xfc;f[1]=(byte)size;f[2]=(byte)(size>>8);System.arraycopy(body,0,f,3,body.length);
        int crc=BudsCallCapture.crc(body,0,body.length);f[f.length-3]=(byte)crc;f[f.length-2]=(byte)(crc>>8);f[f.length-1]=(byte)0xcc;return f;
    }
    static final class Device extends OutputStream {
        byte[] data,response=new byte[0],cached;int at,pos,serial,starts,probes,polls;long session,cacheAck;
        long magic=0x31313052L;int context=9544;boolean corruptProbe,rejectProbe,slowProbe,retryOnce,failedOnce,missingBatchEnd;
        final long epoch=System.nanoTime();boolean delayRead;int probeDelayMs=370,slowProbeRound;
        final InputStream input=new InputStream(){public int read()throws IOException{
            if(delayRead){delayRead=false;try{Thread.sleep(probeDelayMs);}catch(InterruptedException e){throw new IOException(e);}}
            return pos<response.length?response[pos++]&255:-1;
        }};
        Device(byte[] fixture){data=fixture.clone();}
        String profile(){byte[] b=new byte[4];BudsCallCapture.put32(b,0,magic);return new String(b,java.nio.charset.StandardCharsets.US_ASCII);}
        int stops,token;
        int reserves,rejectsLeft;
        int window(){return magic==0x38313052L?6:magic==0x34313052L?4:magic==0x38303052L||magic==0x39303052L?1:8;}
        public void write(int b){throw new AssertionError();}
        byte[] reply(int property,int status,long seq,int flags,byte[] payload){
            byte[] e=new byte[14+payload.length];e[0]=(byte)status;e[1]=(byte)(window()>1?2:1);
            BudsCallCapture.put32(e,2,property==BudsCallCapture.CAPS||property==BudsCallCapture.TRANSPORT?0:session);BudsCallCapture.put32(e,6,seq);e[10]=(byte)payload.length;e[11]=(byte)(payload.length>>8);e[12]=(byte)flags;
            System.arraycopy(payload,0,e,14,payload.length);return frame(property,e);
        }
        public void write(byte[] request)throws IOException{
            int p=BudsCallCapture.u16(request,5);byte[] payload=new byte[0];ByteArrayOutputStream replies=new ByteArrayOutputStream();
            if(p==BudsCallCapture.CAPS){
                payload=new byte[24];BudsCallCapture.put32(payload,0,magic);BudsCallCapture.put32(payload,4,(System.nanoTime()-epoch)/1000000L);
                BudsCallCapture.put32(payload,12,context);BudsCallCapture.put32(payload,16,magic==0x34313052L?2:5);BudsCallCapture.put32(payload,20,12288);
                replies.write(reply(p,0,0,0,payload));
            }else if(p==BudsCallCapture.DIAG){
                check(request.length==11&&request[7]==0x50&&BudsCallCapture.crc(request,3,5)==BudsCallCapture.u16(request,8));
                reserves++;
                replies.write(reply(p,rejectsLeft-->0?3:0,0,0,payload));
            }else if(p==BudsCallCapture.TRANSPORT){
                probes++;delayRead=slowProbe&&(slowProbeRound==0||probes==slowProbeRound);payload=new byte[480];payload[0]=0x5a;payload[479]=(byte)0xa5;if(corruptProbe)payload[50]=1;
                if(rejectProbe){payload=new byte[8];BudsCallCapture.put32(payload,0,-520);BudsCallCapture.put32(payload,4,496);replies.write(reply(p,6,0,0,payload));}
                else for(int i=0;i<window();i++)replies.write(reply(p,0,0,0,payload));
            }else if(p==BudsCallCapture.START){
                starts++;token=request[11]&255;session=BudsCallCapture.u32(request,7);
                for(int i=0;i<data.length;){BudsCallCapture.put32(data,i+8,session);CRC32 c=new CRC32();c.update(data,i,44);BudsCallCapture.put32(data,i+44,c.getValue());i+=48+BudsCallCapture.u16(data,i+26);}
                replies.write(reply(p,0,0,0,payload));
            }else{
                if(p==BudsCallCapture.STOP)stops++;polls++;check(BudsCallCapture.u32(request,7)==session);long ack=BudsCallCapture.u32(request,11);
                if(cached!=null&&ack==cacheAck){replies.write(cached);}
                else{
                    check(ack==serial);cacheAck=ack;ByteArrayOutputStream window=new ByteArrayOutputStream();byte[] first=null;
                    for(int k=0;k<window();k++){
                        int n=Math.min(480,data.length-at);payload=Arrays.copyOfRange(data,at,at+n);at+=n;if(n>0)serial++;
                        boolean last=at==data.length||k==window()-1;int flags=(at==data.length?3:0)|(last&&!missingBatchEnd?4:0);
                        byte[] r=reply(p,0,serial,flags,payload);window.write(r);if(k==0)first=r;
                        if(last)break;
                    }
                    cached=window.toByteArray();
                    if(retryOnce&&!failedOnce&&cached.length>600){
                        failedOnce=true;replies.write(first);byte[] error=new byte[8];BudsCallCapture.put32(error,0,-520);BudsCallCapture.put32(error,4,496);
                        replies.write(reply(p,6,cacheAck+2,0,error));
                    }else replies.write(cached);
                }
            }
            response=replies.toByteArray();pos=0;
        }
    }
    static byte[] fixture()throws IOException{
        return Files.readAllBytes(new File("../research/call-audio/r011/synthetic-native-path.bca").toPath());
    }
    static void run()throws Exception{
        test("Capture commands are bounded and CRC checked",()->{
            rejects(()->BudsCallCapture.request(0x0200,0,0,0));rejects(()->BudsCallCapture.request(BudsCallCapture.START,1,6,0));
            check(BudsWire.hex(BudsCallCapture.request(BudsCallCapture.CAPS,0,0,0)).equals("fc06000144307f343dcc"));
            byte[] p=new byte[14];p[1]=1;byte[] f=frame(BudsCallCapture.POLL,p);check(BudsCallCapture.read(new ByteArrayInputStream(f),BudsCallCapture.POLL).payload.length==0);
            f[9]^=1;rejects(()->BudsCallCapture.read(new ByteArrayInputStream(f),BudsCallCapture.POLL));
        });
        test("Compiled R011 ADPCM bursts become five-second stereo WAV without missing samples",()->{
            Device d=new Device(fixture());ByteArrayOutputStream raw=new ByteArrayOutputStream();
            long n=BudsCallCapture.capture(d.input,d,raw,5);check(n==d.data.length&&Arrays.equals(raw.toByteArray(),d.data));check(d.probes==3&&d.starts==1);
            CallAudio.Result r=CallAudio.convert(new ByteArrayInputStream(raw.toByteArray()),new File(root,"r011-stream"));check(!r.partial&&Wav.inspect(r.wav).frames==80000);
            check(Arrays.equals(Arrays.copyOfRange(Files.readAllBytes(r.local.toPath()),44,80044),Files.readAllBytes(new File("../research/call-audio/r011/synthetic-decoded-0.pcm").toPath())));
            check(Arrays.equals(Arrays.copyOfRange(Files.readAllBytes(r.remote.toPath()),44,80044),Files.readAllBytes(new File("../research/call-audio/r011/synthetic-decoded-1.pcm").toPath())));
        });
        test("Mid-burst native rejection retries unchanged ACK without duplicate audio",()->{
            Device d=new Device(fixture());d.retryOnce=true;ByteArrayOutputStream raw=new ByteArrayOutputStream();
            BudsCallCapture.capture(d.input,d,raw,5);check(d.failedOnce&&d.starts==1&&Arrays.equals(raw.toByteArray(),d.data));
        });
        test("Missing batch terminator never commits partial batch data",()->{
            Device d=new Device(fixture());d.missingBatchEnd=true;ByteArrayOutputStream raw=new ByteArrayOutputStream();
            rejects(()->BudsCallCapture.capture(d.input,d,raw,5));check(raw.size()==0);
        });
        test("R008 R009 and R010 can be inspected but cannot start a new recording",()->{
            for(int v=8;v<=10;v++){
                Device d=new Device(new byte[0]);d.magic=v==8?0x38303052L:v==9?0x39303052L:0x30313052L;d.context=v==8?5876:v==9?5428:8560;
                check(BudsCallCapture.verify(d.input,d).equals(v==8?"R008":v==9?"R009":"R010"));
                rejects(()->BudsCallCapture.capture(d.input,d,new ByteArrayOutputStream(),2));check(d.starts==0);
            }
        });
        test("Rejected corrupted or slow transport probe stops before START",()->{
            Device d=new Device(new byte[0]);d.rejectProbe=true;
            try{BudsCallCapture.capture(d.input,d,new ByteArrayOutputStream(),2);throw new AssertionError();}
            catch(IOException e){check(e.getMessage().contains("code=-520")&&e.getMessage().contains("replyBytes=496"));}check(d.starts==0);
            Device bad=new Device(new byte[0]);bad.corruptProbe=true;
            rejects(()->BudsCallCapture.capture(bad.input,bad,new ByteArrayOutputStream(),2));check(bad.starts==0);
            Device slow=new Device(new byte[0]);slow.slowProbe=true;
            rejects(()->BudsCallCapture.capture(slow.input,slow,new ByteArrayOutputStream(),2));check(slow.starts==0);
        });
        test("Wrong R011 context layout fails before transport or START",()->{
            Device d=new Device(new byte[0]);d.context=5428;rejects(()->BudsCallCapture.verify(d.input,d));check(d.probes==0&&d.starts==0);
        });
        test("R011 repeats the bandwidth gate and keeps R010 at its original limit",()->{
            Device narrow=new Device(new byte[0]);narrow.slowProbe=true;narrow.probeDelayMs=250;
            check(BudsCallCapture.verify(narrow.input,narrow).equals("R011")&&narrow.probes==3);
            Device old=new Device(new byte[0]);old.magic=0x30313052L;old.context=8560;old.slowProbe=true;old.probeDelayMs=250;
            rejects(()->BudsCallCapture.verify(old.input,old));check(old.starts==0&&old.probes==1);
            Device last=new Device(new byte[0]);last.slowProbe=true;last.slowProbeRound=3;
            rejects(()->BudsCallCapture.capture(last.input,last,new ByteArrayOutputStream(),5));check(last.probes==3&&last.starts==0);
        });
        test("R011 block count and output rate contract is strict; old IMA files remain readable",()->{
            byte[] old=Files.readAllBytes(new File("../research/call-audio/r010/synthetic-native-path.bca").toPath());
            CallAudio.Result legacy=CallAudio.convert(new ByteArrayInputStream(old),new File(root,"legacy-ima"));
            check(!legacy.partial&&Wav.inspect(legacy.wav).frames==80000);
            for(int fault=0;fault<2;fault++){
                byte[] bad=fixture();if(fault==0)bad[7]=2;else BudsCallCapture.put32(bad,20,16000);
                CRC32 crc=new CRC32();crc.update(bad,0,44);BudsCallCapture.put32(bad,44,crc.getValue());
                File target=new File(root,"r011-format-"+fault);rejects(()->CallAudio.convert(new ByteArrayInputStream(bad),target));
            }
            rejects(()->ImaAdpcm.decode(new byte[517],517,1025));
        });
        test("A missing R011 block after the timing anchor preserves both channel timelines",()->{
            byte[] complete=fixture();List<byte[]> blocks=CallAudioTests.packets(complete);int removed=-1;
            for(int i=0;i<blocks.size();i++)if(blocks.get(i)[6]==0&&CallAudio.u32(blocks.get(i),16)==1024){removed=i;break;}
            check(removed>=0);blocks.remove(removed);
            CallAudio.Result r=CallAudio.convert(new ByteArrayInputStream(CallAudioTests.join(blocks)),new File(root,"r011-gap"));
            check(r.partial&&Wav.inspect(r.wav).frames==80000);
            org.json.JSONObject meta=new org.json.JSONObject(new String(Files.readAllBytes(r.report.toPath()),java.nio.charset.StandardCharsets.UTF_8));
            org.json.JSONObject local=meta.getJSONArray("channels").getJSONObject(0),remote=meta.getJSONArray("channels").getJSONObject(1);
            check(local.getInt("transportMissingSamples")==1024&&remote.getInt("transportMissingSamples")==0);
            check(local.getString("sourceCodec").equals("IMA_ADPCM_4BIT_NARROWBAND")&&local.getBoolean("bandwidthLimited"));
            byte[] pcm=Files.readAllBytes(r.local.toPath());for(int i=44+2048;i<44+4096;i++)check(pcm[i]==0);
            byte[] expected=Files.readAllBytes(new File("../research/call-audio/r011/synthetic-decoded-0.pcm").toPath());
            check(Arrays.equals(Arrays.copyOfRange(pcm,44+4096,pcm.length),Arrays.copyOfRange(expected,4096,expected.length)));
            // Missing the first timing anchor can expose a negative inferred
            // origin from millisecond clock quantization. Keep rejecting this
            // ambiguity rather than inventing an alignment for partial audio.
            int first=48+BudsCallCapture.u16(complete,26);
            rejects(()->CallAudio.convert(new ByteArrayInputStream(Arrays.copyOfRange(complete,first,complete.length)),new File(root,"r011-no-anchor")));
        });
        test("ADPCM rejects invalid lengths state and nonzero padding",()->{
            rejects(()->ImaAdpcm.decode(new byte[4],4,2));
            byte[] b=new byte[5];b[2]=(byte)89;rejects(()->ImaAdpcm.decode(b,5,2));b[2]=0;b[3]=1;rejects(()->ImaAdpcm.decode(b,5,2));
            b[3]=0;b[4]=(byte)0xf0;rejects(()->ImaAdpcm.decode(b,5,2));
            check(Arrays.equals(ImaAdpcm.decode(new byte[]{(byte)0xff,0x7f,0,0},4,1),new byte[]{(byte)0xff,0x7f}));
        });
    }
}
