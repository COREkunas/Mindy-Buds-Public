package lt.mindylab.buds;

import java.io.*;
import java.security.SecureRandom;
import java.util.Arrays;

/** Explicit bounded streaming profiles; R014 is a separate volatile store experiment.
 * Uses only 7f30..7f35; never flashes or reads arbitrary device memory. */
public final class BudsCallCapture {
    private BudsCallCapture() {}
    // R011 <=8.86 kB/s vs >=11.29 kB/s at this gate; four 128 ms slots per direction.
    public static final int R011_BURST_MAX_MS=340, R011_PROBE_ROUNDS=3;
    public static final int CAPS=0x7f30,START=0x7f31,POLL=0x7f32,STOP=0x7f33,DIAG=0x7f34,TRANSPORT=0x7f35;
    /** Exact compiled contracts. These are prepared profiles, not hardware approval. */
    public static final class Profile {
        public final String name;public final int version,context,maxSeconds,window,probeRounds,probeMaxMs;public final boolean stream,store;
        private Profile(String name,int version,int context,int maxSeconds,int window,int rounds,int probeMaxMs,boolean stream,boolean store){
            this.name=name;this.version=version;this.context=context;this.maxSeconds=maxSeconds;this.window=window;
            this.probeRounds=rounds;this.probeMaxMs=probeMaxMs;this.stream=stream;this.store=store;
        }
    }
    private static final Profile[] PROFILES={
        new Profile("R008",1,5876,5,1,0,0,false,false),new Profile("R009",1,5428,5,1,1,0,false,false),
        new Profile("R010",2,8560,5,8,1,150,false,false),new Profile("R011",2,9544,5,8,3,340,true,false),
        new Profile("R012",2,11832,5,8,3,480,true,false),new Profile("R013",2,9528,5,8,3,500,true,false),
        new Profile("R014",2,12080,2,4,0,0,false,true),new Profile("R015",2,11840,5,8,3,480,true,false),
        new Profile("R016",2,11840,5,8,3,480,true,false),
        new Profile("R017",2,13488,5,8,3,480,true,false),
        new Profile("R018",2,12492,5,6,3,360,true,false)
    };
    public static Profile profile(String name)throws IOException{
        for(Profile p:PROFILES)if(p.name.equals(name))return p;
        throw new IOException("Unknown capture profile");
    }
    public static final class Reply {
        public final int status,flags,version; public final long session,serial; public final byte[] payload;
        Reply(byte[] p)throws IOException{
            if(p.length<16||(p[3]!=1&&p[3]!=2)||u16(p,12)!=p.length-16)throw new IOException("Invalid capture reply length/version");
            version=p[3]&255;status=p[2]&255;flags=u16(p,14);session=u32(p,4);serial=u32(p,8);payload=Arrays.copyOfRange(p,16,p.length);
            if((flags&~(version==2?7:3))!=0)throw new IOException("Unknown capture flags");
        }
    }
    static int u16(byte[]p,int at){return (p[at]&255)|(p[at+1]&255)<<8;}
    static long u32(byte[]p,int at){return (p[at]&255L)|(p[at+1]&255L)<<8|(p[at+2]&255L)<<16|(p[at+3]&255L)<<24;}
    static void put32(byte[]p,int at,long n){for(int i=0;i<4;i++)p[at+i]=(byte)(n>>(8*i));}
    static int crc(byte[]p,int at,int n){int c=0;for(int j=at;j<at+n;j++){c^=(p[j]&255)<<8;for(int b=0;b<8;b++)c=((c<<1)^((c&0x8000)!=0?0x1021:0))&65535;}return c;}
    public static byte[] request(int property,long session,int seconds,long ack)throws IOException{
        if(property<CAPS||property>TRANSPORT)throw new IOException("Unlisted capture command");
        if(property==START&&(session==0||seconds<1||seconds>5))throw new IOException("Capture requires session and 1..5 seconds");
        return frame(property,session,seconds,ack);
    }
    private static byte[] frame(int property,long session,int seconds,long ack){
        int extra=property==CAPS||property==DIAG||property==TRANSPORT?0:property==START?6:8;
        byte[] f=new byte[10+extra];int size=6+extra;f[0]=(byte)0xfc;f[1]=(byte)size;f[2]=(byte)(size>>8);f[3]=1;f[4]=0x44;f[5]=(byte)property;f[6]=(byte)(property>>8);
        if(extra>0)put32(f,7,session);
        if(property==START){f[11]=(byte)seconds;f[12]=(byte)0xa5;}else if(extra>0)put32(f,11,ack);
        int crc=crc(f,3,size-2);f[f.length-3]=(byte)crc;f[f.length-2]=(byte)(crc>>8);f[f.length-1]=(byte)0xcc;return f;
    }
    public static Reply read(InputStream in,int property)throws IOException{
        int discarded=0;
        while(discarded<65536){
            int marker=in.read();if(marker<0)throw new EOFException("Buds connection closed");discarded++;
            if(marker!=0xfc)continue;
            int lo=in.read(),hi=in.read();if(lo<0||hi<0)throw new EOFException();int h=lo|(hi<<8),size=h&1023;
            if(size<3)throw new IOException("Invalid SMEP size");byte[] body=new byte[size+1];new DataInputStream(in).readFully(body);discarded+=size+3;
            if(body[size]!=(byte)0xcc||crc(body,0,size-2)!=u16(body,size-2))throw new IOException("SMEP CRC mismatch");
            if(size<6||body[0]!=1||body[1]!=0x44||u16(body,2)!=property)continue;
            if((h&0x2000)!=0)throw new IOException("Fragmented SMEP frame unsupported");
            return new Reply(Arrays.copyOfRange(body,2,size-2));
        }
        throw new IOException("Capture capability/reply missing");
    }
    private static final class SendRejected extends IOException {
        SendRejected(Reply r){super("Native Bluetooth send rejected: code="+(int)u32(r.payload,0)+", replyBytes="+u32(r.payload,4));}
    }
    private static Reply checked(Reply r,long session)throws IOException{
        if(r.status==6&&r.payload.length==8)throw new SendRejected(r);
        if(r.status!=0)throw new IOException("Capture status "+r.status+" (1=request, 2=busy, 3=context/RAM, 4=session, 5=ACK, 6=send)");
        if(r.session!=session)throw new IOException("Capture session mismatch");return r;
    }
    private static Reply exchange(InputStream in,OutputStream out,int p,long session,int seconds,long ack)throws IOException{
        out.write(request(p,session,seconds,ack));out.flush();Reply r=read(in,p);
        return checked(r,session);
    }
    public static String verify(InputStream in,OutputStream out)throws Exception{
        Reply first=exchange(in,out,CAPS,0,0,0);String profile=checkCaps(first);
        long start=System.nanoTime();Thread.sleep(750);Reply next=exchange(in,out,CAPS,0,0,0);
        if(!profile.equals(checkCaps(next)))throw new IOException("Capture profile changed during verification");
        long host=(System.nanoTime()-start)/1000000L,device=(u32(next.payload,4)-u32(first.payload,4))&0xffffffffL;
        if(host>2500||device<host*0.75||device>host*1.25)throw new IOException("Capture timer calibration failed: host="+host+"ms device="+device+"ms");
        Profile contract=profile(profile);
        if(contract.probeRounds>0){
          for(int round=0;round<contract.probeRounds;round++){
            long probeStart=System.nanoTime();out.write(request(TRANSPORT,0,0,0));out.flush();
            int windows=contract.window;
            for(int k=0;k<windows;k++){
                Reply probe=checked(read(in,TRANSPORT),0);
                if(probe.version!=contract.version||probe.serial!=0||probe.flags!=0||probe.payload.length!=480)throw new IOException("Invalid 496-byte transport probe");
                for(int i=0;i<480;i++)if((probe.payload[i]&255)!=(i==0?0x5a:i==479?0xa5:0))throw new IOException("Transport probe contents changed");
            }
            long elapsed=(System.nanoTime()-probeStart)/1000000L;
            int maximum=contract.probeMaxMs;
            if(maximum>0&&elapsed>maximum)throw new IOException(profile+" transport too slow: "+windows+"-frame probe took "+elapsed+" ms (maximum "+maximum+"); START not sent");
          }
        }
        return profile;
    }
    /** Reserve reusable buffers without arming capture. Only used after verified R018 CAPS. */
    public static long prepare(InputStream in,OutputStream out,String verified)throws Exception{
        if(!"R018".equals(verified))throw new IOException("R018 required to reserve memory");
        byte[] frame={(byte)0xfc,7,0,1,0x44,0x34,0x7f,0x50,0,0,(byte)0xcc};
        int check=crc(frame,3,5);
        frame[8]=(byte)check;frame[9]=(byte)(check>>8);
        for(int i=0;i<3;i++){
            out.write(frame);out.flush();
            Reply r=read(in,DIAG);
            if(r.version!=2||r.session!=0||r.flags!=0||r.serial!=0||r.payload.length!=0)
                throw new IOException("Invalid reservation reply");
            if(r.status==3){
                if(i==2)throw new IOException(AppText.t("Not enough memory on the earbuds. Don’t start the call.","Ausinėse nepakanka laisvos atminties. Skambučio nepradėkite."));
                Thread.sleep(250);continue;
            }
            checked(r,0);
            Reply caps=exchange(in,out,CAPS,0,0,0);
            if(!verified.equals(checkCaps(caps)))throw new IOException("Firmware changed during reservation");
            return u32(caps.payload,8);
        }
        throw new IOException("Reservation failed");
    }
    private static String checkCaps(Reply r)throws IOException{
        if(r.payload.length!=24||r.serial!=0||r.flags!=0||u32(r.payload,20)!=12288)throw new IOException("Unexpected capture capability contract");
        long magic=u32(r.payload,0),context=u32(r.payload,12);
        for(Profile p:PROFILES){
            long expected=0;for(int i=0;i<4;i++)expected|=(long)p.name.charAt(i)<<(8*i);
            if(r.version==p.version&&magic==expected&&context==p.context&&u32(r.payload,16)==p.maxSeconds)return p.name;
        }
        throw new IOException("Expected exact R008..R018 capture firmware and memory layout");
    }
    private static final class Batch {
        final byte[] bytes;final long serial;final int flags;
        Batch(byte[] bytes,long serial,int flags){this.bytes=bytes;this.serial=serial;this.flags=flags;}
    }
    private static Batch batch(InputStream in,OutputStream out,long session,long ack,int window)throws Exception{
        return batch(in,out,session,ack,window,POLL);
    }
    private static Batch batch(InputStream in,OutputStream out,long session,long ack,int window,int command)throws Exception{
        for(int attempt=0;attempt<3;attempt++){
            out.write(request(command,session,0,ack));out.flush();
            ByteArrayOutputStream pending=new ByteArrayOutputStream(3840);long next=ack;
            try{
                for(int i=0;i<window;i++){
                    Reply r=checked(read(in,command),session);
                    if(r.version!=2||r.payload.length>480)throw new IOException("Invalid capture batch reply");
                    if(r.payload.length>0){
                        if(r.serial!=next+1)throw new IOException("Unexpected capture stream serial");
                        pending.write(r.payload);next=r.serial;
                    }else if(r.serial!=next||i!=0||(r.flags&4)==0)throw new IOException("Invalid empty batch");
                    if((r.flags&2)!=0&&(r.flags&5)!=5)throw new IOException("END must close a stopped batch");
                    if((r.flags&4)!=0)return new Batch(pending.toByteArray(),next,r.flags);
                }
                throw new IOException("Capture batch end missing");
            }catch(SendRejected transientFailure){
                if(attempt==2)throw transientFailure;
                // Firmware retained the whole batch. No partial bytes were committed.
                Thread.sleep(10);
            }
        }
        throw new IOException("Batch retry bound");
    }
    public interface Route {
        boolean active();
        default void ready(){}
        default boolean confirmed(){return true;}
        default void timing(long elapsedMs,long batchMs,int bytes){}
    }
    // Called on the same socket that passed verify() before the call.
    // 255 is private to R016 and later; no automatic reconnect or second START.
    public static boolean wholeCall(InputStream in,OutputStream out,OutputStream raw,
                                    String verifiedProfile,Route route)throws Exception{
        if(!"R016".equals(verifiedProfile)&&!"R017".equals(verifiedProfile)&&!"R018".equals(verifiedProfile))throw new IOException("Continuous firmware required");
        int window=profile(verifiedProfile).window;
        long session;
        do{session=new SecureRandom().nextInt()&0xffffffffL;}while(session==0);
        if(!route.active())throw new IOException("Buds call route already closed");
        out.write(frame(START,session,255,0));out.flush();
        Reply start=checked(read(in,START),session);
        if(start.version!=2||start.serial!=0||start.payload.length!=0||start.flags!=0)
            throw new IOException("Unexpected call START response");
        long began=System.nanoTime(),ack=0,total=0;
        route.ready();
        boolean confirmed=route.confirmed(),discard=false;
        ByteArrayOutputStream pending=new ByteArrayOutputStream();
        long firstAudio=0;
        boolean stopping=false,limit=false;
        long drainBy=Long.MAX_VALUE;
        for(;;){
            long now=System.nanoTime();
            if(!stopping && (discard || !route.active() || now-began>=14400000000000L)){
                stopping=true;limit=now-began>=14400000000000L;
                drainBy=now+8000000000L;
            }
            if(now>drainBy)throw new IOException("Call drain timeout");
            Batch r=batch(in,out,session,ack,window,stopping?STOP:POLL);
            route.timing((now-began)/1000000L,(System.nanoTime()-now)/1000000L,r.bytes.length);
            total+=r.bytes.length;
            if(total>100000000L)throw new IOException("Call stream size exceeded");
            if(!confirmed&&!discard){
                if(firstAudio!=0&&System.nanoTime()-firstAudio>1500000000L){
                    discard=true;
                    pending.reset();
                }else if(route.confirmed()){
                    confirmed=true;
                    pending.writeTo(raw);
                    pending.reset();
                }else if(r.bytes.length!=0||firstAudio!=0){
                    if(firstAudio==0)firstAudio=System.nanoTime();
                    if(pending.size()+r.bytes.length>11000){
                        discard=true;
                        pending.reset();
                    }else pending.write(r.bytes);
                }
            }
            if(confirmed)raw.write(r.bytes);
            ack=r.serial;
            if((r.flags&2)!=0){
                Batch fin=batch(in,out,session,ack,window);
                if(fin.bytes.length!=0||fin.flags!=7||fin.serial!=ack)throw new IOException("Call final ACK");
                if(!confirmed)throw new IOException("Buds call unconfirmed. Audio discarded.");
                raw.flush();
                return !limit && (stopping || !route.active());
            }
            if(r.bytes.length==0)Thread.sleep(confirmed||stopping?10:65);
        }
    }
    /** Arms only after caller checks that the intended call is routed to Buds. */
    public static long capture(InputStream in,OutputStream out,OutputStream raw,int seconds)throws Exception{
        if(seconds<1||seconds>5)throw new IOException("Capture duration must be 1..5 seconds");
        Profile contract=profile(verify(in,out));
        if(!contract.stream)throw new IOException("Streaming firmware required; START not sent");
        if("R018".equals(contract.name))prepare(in,out,contract.name);
        long session;do{session=new SecureRandom().nextInt()&0xffffffffL;}while(session==0);
        Reply start=exchange(in,out,START,session,seconds,0);
        if(start.version!=2||start.serial!=0||start.payload.length!=0||start.flags!=0)throw new IOException("Invalid START reply");
        long ack=0,bytes=0,deadline=System.nanoTime()+(seconds+4)*1000000000L;
        while(System.nanoTime()<deadline){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            Batch r=batch(in,out,session,ack,contract.window);
            bytes+=r.bytes.length;if(bytes>1200000)throw new IOException("Capture stream exceeds bound");
            raw.write(r.bytes);ack=r.serial;
            if((r.flags&2)!=0){
                Batch finalAck=batch(in,out,session,ack,contract.window);
                if(finalAck.bytes.length!=0||finalAck.flags!=7||finalAck.serial!=ack)throw new IOException("Final capture ACK failed");
                raw.flush();return bytes;
            }
            if(r.bytes.length==0)Thread.sleep(5);
        }
        exchange(in,out,STOP,session,0,ack);throw new IOException(contract.name+" capture deadline exceeded");
    }
    /** No POLL, streaming or implicit download. Caller waits >=seconds then
     * closes the control connection. An uncertain START is never repeated. */
    public static void armStored(InputStream in,OutputStream out,StoredCapture stored)throws Exception{
        if(!profile(verify(in,out)).store)throw new IOException("RAM recording requires R014; START not sent");
        stored.beforeStart();
        Reply start=exchange(in,out,START,stored.session,stored.seconds,0);
        if(start.version!=2||start.serial!=0||start.payload.length!=0||start.flags!=0)throw new IOException("Invalid stored START reply");
        stored.armed();
    }
    /** Resume using the saved session and durable ACK; never sends START.
     * The caller connects to the original earbud address with the same phone.
     * Earbud firmware additionally checks the original Bluetooth peer address. */
    public static long downloadStored(InputStream in,OutputStream out,StoredCapture stored)throws Exception{
        if(!stored.startSent())throw new IOException("No stored START intent");
        if(stored.deviceAck())return stored.bytes();
        Profile contract=profile(verify(in,out));
        if(!contract.store)throw new IOException("Stored download requires R014; no START sent");
        long deadline=System.nanoTime()+12000000000L;
        while(System.nanoTime()<deadline){
            Checks.cancelled();Batch r=batch(in,out,stored.session,stored.ack(),contract.window);
            if(stored.complete()){
                if(r.bytes.length!=0||r.flags!=7||r.serial!=stored.ack())throw new IOException("Stored final ACK mismatch");
                stored.acknowledgeDevice();return stored.bytes();
            }
            stored.commit(r.bytes,r.serial,(r.flags&2)!=0);
            if(r.bytes.length==0)Thread.sleep(5);
        }
        throw new IOException("Stored download deadline; saved ACK retained, retry download without START");
    }
}
