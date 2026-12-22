package lt.mindylab.buds;
import java.io.*;

/** Offline conversion only. Input must contain BCA1 samples, not R007 diagnostics. */
public final class CallAudioCli {
    public static void main(String[] args)throws Exception {
        Checks.require(args.length==2,"Naudojimas: CallAudioCli input.bca naujas-išvesties-aplankas");
        try(InputStream in=new BufferedInputStream(new FileInputStream(args[0]))){
            CallAudio.Result result=CallAudio.convert(in,new File(args[1]));
            System.out.println("WAV: "+result.wav.getAbsolutePath());
            System.out.println("Report: "+result.report.getAbsolutePath());
            System.out.println("Partial: "+result.partial+". Input provenance is not authenticated; this command does not access earbuds.");
        }
    }
}
