package lt.mindylab.buds;
import java.io.*;
import java.util.*;
import java.nio.file.*;
import static lt.mindylab.buds.CoreTests.*;

final class UpdateTests {
    static void run()throws Exception{
        File asset=new File("../research/call-audio/r018/R640XXU0AZD2-call-audio-R018.EXPERIMENTAL.bin");
        Path trace=Paths.get("../research/firmware-transfers/20261217-004359-694");
        byte[] rx=Files.readAllBytes(trace.resolve("wire.rx.bin"));
        File stock=new File("../research/FOTA_R640XXU0AZD2.bin");
        test("A partial first version response cannot unlock the updater; a full subsequent report is required",()->{
            byte[] pre=Arrays.copyOf(rx,3434);
            int i=0;
            while((pre[i+3]&255)!=104)i+=((pre[i+1]&255)|((pre[i+2]&3)<<8))+4;
            int len=(pre[i+1]&255)|((pre[i+2]&3)<<8);
            pre[i+26]=0;
            int crc=BudsWire.crc(pre,i+3,len-2);
            pre[i+len+1]=(byte)crc;pre[i+len+2]=(byte)(crc>>>8);
            try(InputStream image=new FileInputStream(stock)){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                R018Update u=new R018Update(image,new ByteArrayInputStream(pre),out,true);
                check(u.inspect().contains("R640XXU0AZD2"));check(out.size()==17);
            }
        });
        test("Stock and R018 images are not interchangeable",()->{
            for(boolean restore:new boolean[]{true,false}){
                try(InputStream image=new FileInputStream(restore?asset:stock)){
                    rejects(()->new R018Update(image,new ByteArrayInputStream(rx),new ByteArrayOutputStream(),restore));
                }
            }
        });
        test("Restore requires STOCK confirmation and emits the exact saved Samsung payload",()->{
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            ByteArrayInputStream in=new ByteArrayInputStream(rx){
                public int available(){return pos==3434&&out.size()==17?0:super.available();}
            };
            try(InputStream image=new FileInputStream(stock)){
                R018Update u=new R018Update(image,in,out,true);
                rejects(()->u.transfer(true,"STOCK",p->{}));
                u.inspect();
                rejects(()->u.transfer(true,"R018",p->{}));
                rejects(()->u.transfer(false,"STOCK",p->{}));
                check(out.size()==17);
                u.transfer(true,"STOCK",p->{});
                byte[] frames=out.toByteArray(),src=Files.readAllBytes(stock.toPath());
                int bytes=0,packets=0;
                for(int at=0;at<frames.length;){
                    int len=(frames[at+1]&255)|((frames[at+2]&3)<<8);
                    int crc=BudsWire.crc(frames,at+3,len-2);
                    check((frames[at]&255)==253&&(frames[at+len+3]&255)==221);
                    check(frames[at+len+1]==(byte)crc&&frames[at+len+2]==(byte)(crc>>>8));
                    if((frames[at+3]&255)==187){
                        check(BudsCallCapture.u32(frames,at+4)==0x8be8497fL);
                        check(BudsCallCapture.u32(frames,at+14)==0x8be8497fL);
                    }
                    if((frames[at+3]&255)==189){
                        long header=BudsCallCapture.u32(frames,at+4);
                        check((header&0x7fffffffL)==bytes);
                        for(int i=0;i<len-7;i++)check(frames[at+8+i]==src[28+bytes++]);
                        check((header>>>31)==(bytes==8968752?0:1));packets++;
                    }
                    at+=len+4;
                }
                check(bytes==8968752&&packets==13799);
            }
        });
        test("Stock verification needs a result message and can never start a flash",()->{
            for(boolean result:new boolean[]{false,true}){
                byte[] pre=Arrays.copyOf(rx,result?3443:3434);
                if(result){
                    byte[] reply={(byte)253,5,0,(byte)185,0,0,0,0,(byte)221};
                    int crc=BudsWire.crc(reply,3,3);
                    reply[6]=(byte)crc;reply[7]=(byte)(crc>>>8);
                    System.arraycopy(reply,0,pre,3434,9);
                }
                try(InputStream image=new FileInputStream(stock)){
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    R018Update u=new R018Update(image,new ByteArrayInputStream(pre),out,true);
                    check(u.checkResult()==result);
                    rejects(()->u.transfer(true,"STOCK",p->{}));
                    check(out.size()==(result?25:17));
                }
            }
        });
        test("R018 corrupt package rejected before any commands",()->{
            byte[] bad=Files.readAllBytes(asset.toPath());bad[300]^=1;
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            rejects(()->new R018Update(new ByteArrayInputStream(bad),new ByteArrayInputStream(rx),out));
            check(out.size()==0);
        });
        test("R018 blocks wrong base and damaged frame",()->{
            for(boolean recalc:new boolean[]{false,true}){
                byte[] bad=rx.clone();
                int at=0;while((bad[at+3]&255)!=104)at+=((bad[at+1]&255)|((bad[at+2]&3)<<8))+4;
                bad[at+17]='9';
                int len=(bad[at+1]&255)|((bad[at+2]&3)<<8);
                int crc=BudsWire.crc(bad,at+3,len-2);
                if(recalc){bad[at+len+1]=(byte)crc;bad[at+len+2]=(byte)(crc>>>8);}
                try(InputStream image=new FileInputStream(asset)){
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    R018Update u=new R018Update(image,new ByteArrayInputStream(bad),out);
                    rejects(u::inspect);check(out.size()==17);
                }
            }
        });
        for(int field:new int[]{2,3,4})test("R018 rejects unsafe pair status field "+field,()->{
            byte[] bad=Arrays.copyOf(rx,3434);
            check((bad[3]&255)==97);bad[4+field]=(byte)(field==4?0:49);
            int len=(bad[1]&255)|((bad[2]&3)<<8);
            int crc=BudsWire.crc(bad,3,len-2);
            bad[len+1]=(byte)crc;bad[len+2]=(byte)(crc>>>8);
            try(InputStream image=new FileInputStream(asset)){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                R018Update u=new R018Update(image,new ByteArrayInputStream(bad),out);
                rejects(u::inspect);check(out.size()==17);
                rejects(()->u.transfer(true,"R018",p->{}));check(out.size()==17);
            }
        });
        test("R018 rejects early success and cannot resume a failed transfer",()->{
            ByteArrayOutputStream output=new ByteArrayOutputStream();
            byte[] bad=Arrays.copyOf(rx,3434+9+10);
            check((bad[3437]&255)==187);
            System.arraycopy(rx,rx.length-10,bad,3434+9,10);
            ByteArrayInputStream input=new ByteArrayInputStream(bad){
                public int available(){return pos==3434&&output.size()==17?0:super.available();}
            };
            try(InputStream image=new FileInputStream(asset)){
                R018Update u=new R018Update(image,input,output);u.inspect();
                rejects(()->u.transfer(true,"R018",p->{}));
                rejects(()->u.transfer(true,"R018",p->{}));check(output.size()==38);
            }
        });
        test("R018 no writes without preflight and both confirmations, exact historical replay",()->{
            ByteArrayOutputStream output=new ByteArrayOutputStream();
            ByteArrayInputStream input=new ByteArrayInputStream(rx){
                public int available(){return pos==3434&&output.size()==17?0:super.available();}

            };
            try(InputStream image=new FileInputStream(asset)){
                R018Update u=new R018Update(image,input,output);
                rejects(()->u.transfer(true,"R018",p->{}));check(output.size()==0);
                u.inspect();
                rejects(()->u.transfer(false,"R018",p->{}));
                rejects(()->u.transfer(true,"",p->{}));check(output.size()==17);

                u.transfer(true,"R018",p->{});
                check(Arrays.equals(output.toByteArray(),Files.readAllBytes(trace.resolve("wire.tx.bin"))));
                rejects(()->u.transfer(true,"R018",p->{}));
            }
        });
    }
}