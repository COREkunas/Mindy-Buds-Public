package lt.mindylab.buds;
import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Decorative ribbon, independent of the microphone and the playback timeline. */
final class SoundArt extends View {
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    SoundArt(Context context){super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
    protected void onSizeChanged(int w,int h,int oldW,int oldH){
        if(w>0)ink.setShader(new LinearGradient(0,0,w,0,new int[]{0x006beaff,0xff50b6ff,0xff56f0ca,0xffb3f6ac,0x0052d3ab},new float[]{0,.17f,.53f,.78f,1},Shader.TileMode.CLAMP));
    }
    protected void onDraw(Canvas canvas){
        int w=getWidth(),h=getHeight();ink.setStyle(Paint.Style.STROKE);
        for(int j=0;j<=32;j++){
            path.reset();double f=j/32.0;
            for(int i=0;i<=200;i++){
                double x=i/200.0,env=Math.sin(Math.PI*x);
                double y=Math.sin(x*16+f*3.7)*(.48+.37*Math.cos(x*11+f*3))+.16*Math.cos(x*32-f*5);
                float py=(float)(h*(.5+.43*env*y));
                if(i==0)path.moveTo(0,py);else path.lineTo((float)(x*w),py);
            }
            ink.setStrokeWidth(getResources().getDisplayMetrics().density*(j%8==0?1.3f:.72f));
            ink.setAlpha(j%8==0?224:96);canvas.drawPath(path,ink);
        }
    }
}