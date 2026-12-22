package lt.mindylab.buds;
import java.io.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.CRC32;

/** Repeated synthetic frames test receiver memory and wrapping timestamps only. */
public final class LongCallCheck {
    static void send(OutputStream out,byte[] block,int sequence,int index) throws Exception {
        BudsCallCapture.put32(block,12,sequence);
        BudsCallCapture.put32(block,16,index);
        BudsCallCapture.put32(block,32,index*125L*996875/1000000);
        CRC32 crc=new CRC32();crc.update(block,0,44);
        BudsCallCapture.put32(block,44,crc.getValue());
        out.write(block);
    }
    public static void main(String[] args)throws Exception{
        File folder=Files.createTempDirectory(new File(args[0]).toPath(),"long-test-").toFile();
        File stream=new File(folder,"synthetic.bca");
        byte[] source=Files.readAllBytes(new File(args[1]).toPath());
        int blocks=56250;
        try(OutputStream out=new BufferedOutputStream(new FileOutputStream(stream))){
            byte[] a=Arrays.copyOfRange(source,0,820), b=Arrays.copyOfRange(source,820,1640);
            for(int i=0;i<blocks;i++){
                send(out,a,i,i*2048);send(out,b,i,i*2048);
            }
            for(int i=source.length-96;i<source.length;i+=48)
                send(out,Arrays.copyOfRange(source,i,i+48),blocks,blocks*2048);
        }
        try(InputStream in=new BufferedInputStream(new FileInputStream(stream))){
            CallAudio.Result r=CallAudio.convert(in,new File(folder,"decoded"),true);
            long frames=Wav.inspect(r.wav).frames;
            if(r.partial || frames!=blocks*4096L)throw new AssertionError();
            File copy=new File(folder,"decoded/listen.wav");
            CallPlayback.render(r.wav,copy,true);
            if(Wav.inspect(copy).frames!=frames)throw new AssertionError();
            System.out.println("Verified "+frames+" stereo frames with heap limit "+Runtime.getRuntime().maxMemory());
        }finally{
            for(File f:new File(folder,"decoded").listFiles())Files.delete(f.toPath());
            Files.delete(new File(folder,"decoded").toPath());
            Files.delete(stream.toPath());Files.delete(folder.toPath());
        }
    }
}
