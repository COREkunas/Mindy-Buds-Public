package lt.mindylab.buds;

import java.io.*;

/** Adaptive listening copy only. Keep the master and Forge input untouched. */
public final class CallPlayback {
    private static int sample(byte[] b,int at){
        return (b[at]&255)|(b[at+1]<<8);
    }
    private static double gains(double[] rms,boolean local){
        int n=rms.length-1;
        double[] g=new double[n];
        for(int i=0;i<n;i++){
            double near=1;
            for(int j=Math.max(0,i-3);j<=Math.min(n-1,i+3);j++)near=Math.max(near,rms[j]);
            g[i]=Math.min(local?22:1.3,4000/near);
            if(local)g[i]=Math.min(g[i],2+20*Math.min(1,Math.max(0,(near-25)/110)));
            if(i>0)g[i]=Math.min(g[i],g[i-1]*1.18);
        }
        double peak=0;
        for(int i=n-1;i>=0;i--){
            rms[i]=i==n-1?g[i]:Math.min(g[i],rms[i+1]*1.55);
            peak=Math.max(peak,rms[i]);
        }
        rms[n]=rms[n-1];
        return peak;
    }
    private static int limit(double x){
        double excess=Math.abs(x)-22000;
        if(excess>0)x=Math.copySign(22000+9000*Math.tanh(excess/9000),x);
        return (int)Math.rint(x);
    }
    public static double[] render(File master,File preview)throws IOException{
        return render(master,preview,false);
    }
    public static double[] render(File master,File preview,boolean stereo)throws IOException{
        Wav.Info info=Wav.inspect(master);
        if(info.channels!=2||info.rate!=16000||preview.exists())throw new IOException("Expected stereo 16 kHz and a new preview file");
        if(info.frames==0)throw new IOException("Empty audio");
        double[][] levels=new double[2][1+(int)((info.frames+799)/800)];
        int block=0,frame=0;
        byte[] b=new byte[3200];
        try(RandomAccessFile in=new RandomAccessFile(master,"r")){
            in.seek(info.offset);
            for(long left=info.bytes;left>0;left-=b.length){
                Checks.cancelled();
                int n=(int)Math.min(left,b.length);
                in.readFully(b,0,n);
                for(int d=0;d<2;d++){
                    long energy=0;
                    for(int i=d*2;i<n;i+=4){int v=sample(b,i);energy+=(long)v*v;}
                    levels[d][block]=Math.sqrt(energy/(n/4.0));
                }
                block++;
            }
            double l=gains(levels[0],true),r=gains(levels[1],false);
            in.seek(info.offset);
            try(OutputStream out=new BufferedOutputStream(new FileOutputStream(preview))){
                Wav.header(out,stereo?info.bytes:info.bytes/2,16000,stereo?2:1);
                for(long left=info.bytes;left>0;left-=b.length){
                    Checks.cancelled();
                    int n=(int)Math.min(left,b.length);
                    in.readFully(b,0,n);
                    for(int i=0;i<n;i+=4){
                        int t=Math.max(0,frame++-400),k=t/800;
                        double f=(t%800)/800.0;
                        int x=limit(sample(b,i)*(levels[0][k]*(1-f)+levels[0][k+1]*f));
                        int y=limit(sample(b,i+2)*(levels[1][k]*(1-f)+levels[1][k+1]*f));
                        if(stereo){out.write(x);out.write(x>>>8);}
                        int v=stereo?y:limit(x+y);
                        out.write(v);out.write(v>>>8);
                    }
                }
            }
            return new double[]{l,r};
        }
    }
    private CallPlayback(){}
}
