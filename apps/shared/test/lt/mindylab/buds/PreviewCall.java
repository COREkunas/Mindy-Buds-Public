package lt.mindylab.buds;
import java.io.File;
public final class PreviewCall {
    public static void main(String[] args)throws Exception{
        System.out.println(java.util.Arrays.toString(CallPlayback.render(new File(args[0]),new File(args[1]),args.length>2)));
    }
}
