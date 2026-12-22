package lt.mindylab.buds;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.CRC32;

/** Pinned R018 and Samsung packages and the AZD2 transfer contract. No generic command interface. */
public final class R018Update {
    public static final String BASE="R640XXU0AZD2";
    public static final String HASH="d3041cfff7559f47404de8f572d1b844e2e1d90faa57ca60afb5258b3b49d381";
    public static final String STOCK_HASH="b91289cd445449485087aa380559eea167e5c0009ecdb912139d11212e02749f";
    private final boolean stock;
    private final int imageCrc;
    private boolean verifying,successResult;
    static final int SIZE=8968752;
    private final byte[] image=new byte[SIZE+32];
    private final DataInputStream in;
    private final OutputStream out;
    private boolean started,checked,manager,debug,model;
    private int left=-1,right=-1;
    private boolean paired;
    private int versions;
    private long checkedAt;
    public interface Progress{void percent(int percent);}
    public R018Update(InputStream asset,InputStream input,OutputStream output)throws Exception{
        this(asset,input,output,false);
    }
    public R018Update(InputStream asset,InputStream input,OutputStream output,boolean stock)throws Exception{
        this.stock=stock;
        imageCrc=stock?0x8be8497f:0xb1166b96;
        new DataInputStream(asset).readFully(image);
        StringBuilder digest=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(image))digest.append(String.format(Locale.ROOT,"%02x",b&255));
        CRC32 crc=new CRC32();crc.update(image,28,SIZE);
        Checks.require(asset.read()==-1&&(stock?STOCK_HASH:HASH).contentEquals(digest)&&crc.getValue()==(imageCrc&0xffffffffL),AppText.t("Invalid firmware package.","Netinkamas programinės įrangos paketas."));
        in=new DataInputStream(input);out=output;
    }
    private static int u16(byte[] p,int i){return (p[i]&255)|((p[i+1]&255)<<8);}
    private static void put(byte[] p,int i,int value){for(int j=0;j<4;j++)p[i+j]=(byte)(value>>>(j*8));}
    private void send(int id,byte[] payload)throws IOException{
        int flags=id==189?0x3000:id==188||id==190||id==185?0x1000:0;
        int n=payload.length+3;
        byte[] b=new byte[n+4];
        b[0]=(byte)253;b[1]=(byte)n;b[2]=(byte)((flags|n)>>>8);b[3]=(byte)id;
        System.arraycopy(payload,0,b,4,payload.length);
        int crc=BudsWire.crc(b,3,n-2);b[n+1]=(byte)crc;b[n+2]=(byte)(crc>>>8);b[n+3]=(byte)221;
        out.write(b);out.flush();
    }
    private int id;
    private byte[] read()throws IOException{
        Checks.require(in.readUnsignedByte()==253,AppText.t("Invalid SPP frame start.","SPP pradžios klaida."));
        int n=(in.readUnsignedByte()|(in.readUnsignedByte()<<8))&1023;
        Checks.require(n>=3,AppText.t("Invalid SPP frame size.","SPP dydžio klaida."));
        byte[] b=new byte[n];in.readFully(b);
        Checks.require(in.readUnsignedByte()==221&&BudsWire.crc(b,0,n-2)==u16(b,n-2),AppText.t("SPP checksum error.","SPP CRC klaida."));
        id=b[0]&255;
        return Arrays.copyOfRange(b,1,n-2);
    }
    private void observe(byte[] p)throws IOException{
        String s=new String(p,StandardCharsets.US_ASCII);
        if(id==97||id==96){
            int a=id==97?2:1;
            Checks.require(p.length>=a+6,AppText.t("Battery data missing.","Trūksta baterijų duomenų."));
            left=p[a]&255;right=p[a+1]&255;paired=p[a+2]!=0;
        }else if(id==104){
            Matcher m=Pattern.compile("R640[A-Z0-9]{8}").matcher(s);
            versions=0;
            while(m.find()){Checks.require(BASE.equals(m.group()),AppText.t("Incompatible earbud firmware.","Nesuderinama ausinių versija."));versions++;}
            Checks.require(versions<=2,AppText.t("Ambiguous earbud versions.","Neaiškios ausinių versijos."));
        }else if(id==136){manager=p.length>0&&p[0]==0;}
        else if(id==38){debug=s.contains(BASE);}
        else if(id==34){model=s.contains("SM-R640");}
        else if(id==185&&verifying){
            Checks.require(p.length==2&&u16(p,0)==0,AppText.t("Earbuds didn’t confirm installation.","Ausinės nepatvirtino diegimo."));
            successResult=true;
        }
        else if(id>=185&&id<=190)throw new IOException(AppText.t("Previous update incomplete.","Ankstesnis naujinimas nebaigtas."));
    }
    private void eligible()throws IOException{
        Checks.require(manager&&debug&&model&&versions==2,AppText.t("Couldn’t confirm the SM-R640 model and AZD2 on both earbuds.","Nepatvirtintas SM-R640 modelis arba abiejų ausinių AZD2 versija."));
        Checks.require(paired&&left>=50&&right>=50&&left<=100&&right<=100,AppText.t("Both earbuds must be paired and each charged to at least 50%.","Reikia abiejų susietų ausinių ir bent 50 % kiekvienos baterijos."));
    }
    /** Post-reboot status only. This instance can never initiate a transfer. */
    public boolean checkResult()throws Exception{
        Checks.require(stock&&!checked&&!started,AppText.t("Invalid check.","Netinkama patikra."));
        verifying=true;inspect();
        if(successResult)send(185,new byte[]{1});
        return successResult;
    }
    public String inspect()throws Exception{
        Checks.require(!started&&!checked,AppText.t("Check already performed.","Patikra jau atlikta."));
        send(136,new byte[]{1,2,34});send(38,new byte[0]);
        long start=System.nanoTime();
        do{
            if(in.available()>0)observe(read());else Thread.sleep(25);
            long ms=(System.nanoTime()-start)/1000000;
            if(ms>=8000&&in.available()==0&&manager&&debug&&model&&versions==2&&left>=0)break;
            if(ms>=15000){
                throw new IOException(AppText.t("Check both earbuds. AZD2 versions ","Patikrinkite abi ausines. AZD2 versijos ")+versions+"/2 · SM-R640 "+(model?"✓":"–")
                    +AppText.t(" · Link "," · ryšys ")+(manager&&debug?"✓":"–")+AppText.t(" · Pair "," · pora ")+(paired?"✓":"–")+".");
            }
        }while(true);
        eligible();checked=true;checkedAt=System.nanoTime();
        return "SM-R640 · "+BASE+AppText.t("\nLeft ","\nKairė ")+left+AppText.t("%   ·   Right "," %   ·   Dešinė ")+right+" %";
    }
    public void transfer(boolean accepted,String typed,Progress progress)throws Exception{
        Checks.require(!verifying&&accepted&&(stock?"STOCK":"R018").equals(typed)&&checked&&!started&&System.nanoTime()-checkedAt<5000000000L,AppText.t("Confirmation or check expired.","Patvirtinimas arba patikra negalioja."));
        while(in.available()>0)observe(read());
        eligible();started=true;
        byte[] table=new byte[14];put(table,0,imageCrc);table[4]=1;table[5]=6;put(table,6,SIZE);put(table,10,imageCrc);
        send(187,table);
        boolean open=false,segment=false;
        int mtu=0,covered=0,total=0,last=-1;
        long deadline=System.nanoTime()+20000000000L;
        for(;;){
            Checks.require(System.nanoTime()<deadline,AppText.t("Transfer timed out.","Baigėsi perdavimo laikas."));
            if(in.available()==0){Thread.sleep(5);continue;}
            byte[] p=read();
            if(id==187){
                Checks.require(!open&&p.length>=1&&p[0]==0,AppText.t("Earbuds rejected the update.","Ausinės atmetė naujinimą."));open=true;
            }else if(id==188){
                Checks.require(open&&p.length==3,AppText.t("Invalid transfer sequence.","Netinkama perdavimo seka."));
                int v=u16(p,1);
                if(p[0]==0){
                    Checks.require(!segment&&v>0&&v<=32767,AppText.t("Invalid MTU.","Netinkamas MTU."));
                    mtu=Math.min(650,v);p[1]=(byte)mtu;p[2]=(byte)(mtu>>>8);
                }else{Checks.require(p[0]==1&&v==6&&mtu>0,AppText.t("Invalid segment.","Netinkamas segmentas."));segment=true;}
                send(188,p);
            }else if(id==189){
                Checks.require(segment&&p.length==5,AppText.t("Invalid data request.","Netinkama duomenų užklausa."));
                int offset=u16(p,0)|((u16(p,2)&32767)<<16),count=p[4]&255;
                Checks.require(count>0&&offset<SIZE&&offset<=covered,AppText.t("Invalid data range.","Netinkamas duomenų intervalas."));
                for(int i=0;i<count&&offset<SIZE;i++){
                    int n=Math.min(mtu,SIZE-offset);
                    Checks.require((total+=n)<=SIZE*3,AppText.t("Too many retries.","Per daug pakartojimų."));
                    byte[] data=new byte[n+4];put(data,0,offset|(offset+n<SIZE?0x80000000:0));
                    System.arraycopy(image,28+offset,data,4,n);send(189,data);
                    offset+=n;covered=Math.max(covered,offset);
                }
                int pct=covered*100/SIZE;if(pct!=last){progress.percent(pct);last=pct;}
            }else if(id==190||id==185){
                Checks.require(open&&p.length>=(id==190?3:2),AppText.t("Incomplete update response.","Nepilnas naujinimo atsakymas."));
                if(id==190&&p[0]==0){Checks.require((p[1]&255)<=100&&p[2]==0,AppText.t("Earbud update error.","Ausinių naujinimo klaida."));}
                else{
                    Checks.require(covered==SIZE&&(id==185?u16(p,0)==0:p[0]==1&&u16(p,1)==0),AppText.t("Earbuds didn’t confirm the complete package.","Ausinės nepatvirtino viso paketo."));
                    send(id,new byte[]{1});return;
                }
            }else continue;
            deadline=System.nanoTime()+(covered==SIZE?180:60)*1000000000L;
        }
    }
}