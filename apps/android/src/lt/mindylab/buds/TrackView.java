package lt.mindylab.buds;
import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.io.*;
import java.util.concurrent.Executor;

/** Sample the listening copy at bounded intervals, even for four-hour files. */
final class TrackView extends View {
    private final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] bars;
    private float position;
    TrackView(Context c,File source,Executor work){
        super(c);
        pen.setStrokeCap(Paint.Cap.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        work.execute(()->{
            try(RandomAccessFile in=new RandomAccessFile(source,"r")){
                Wav.Info info=Wav.inspect(source);
                float[] levels=new float[80];
                byte[] block=new byte[16384];
                float max=1;
                for(int i=0;i<levels.length;i++){
                    if(Thread.currentThread().isInterrupted())return;
                    long start=info.frames*i/levels.length,end=info.frames*(i+1)/levels.length;
                    int width=info.channels*2;
                    int n=(int)Math.min(block.length,(end-start)*width);
                    in.seek(info.offset+((start+end-n/width)/2)*width);in.readFully(block,0,n);
                    double sum=0;
                    for(int j=0;j<n;j+=2){
                        int sample=(block[j]&255)|(block[j+1]<<8);sum+=(double)sample*sample;
                    }
                    levels[i]=(float)Math.pow(sum/Math.max(1,n/2),.26);
                    max=Math.max(max,levels[i]);
                }
                for(int i=0;i<levels.length;i++)levels[i]/=max;
                post(()->{bars=levels;invalidate();});
            }catch(IOException ignored){}
        });
    }
    void position(float value){position=value;invalidate();}
    protected void onDraw(Canvas c){
        if(bars==null)return;
        float step=getWidth()/(float)bars.length,y=getHeight()/2f;
        pen.setStrokeWidth(.63f*step);
        for(int i=0;i<bars.length;i++){
            float x=step*(i+.5f),h=1+bars[i]*y*.8f;
            pen.setColor(x<position*getWidth()?0xff74e7ca:0xff638e94);
            c.drawLine(x,y-h,x,y+h,pen);
        }
    }
}