package lt.mindylab.buds;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

/** Opt-in visible control. Observes the route only. Never starts capture without a tap. */
public final class CallButtonService extends Service {
    static final String ENABLE="lt.mindylab.buds.BUTTON";
    private final Handler main=new Handler(Looper.getMainLooper());
    private WindowManager windows;
    private Button button;
    private String address;
    private boolean attached,wasBusy,smoke,linkTest,tried;
    static volatile Button testButton;
    static volatile boolean enabled;
    private final Runnable refresh=new Runnable(){
        public void run(){
            try{
                if(!Settings.canDrawOverlays(CallButtonService.this)){stopSelf();return;}
                boolean visible=linkTest||smoke||(BudsProbeService.running&&BudsProbeService.oneCall&&attached)
                    ||BudsProbeService.onBudsCall(CallButtonService.this);
                if(visible!=attached){
                    if(visible)windows.addView(button,params);
                    else windows.removeViewImmediate(button);
                    attached=visible;
                }
                boolean busy=BudsProbeService.running;
                if(!visible){if(tried)PreparedLink.cancel();tried=false;}
                if(!smoke&&visible&&!busy&&(!tried||wasBusy)&&!(linkTest&&wasBusy)){
                    tried=true;
                    PreparedLink.begin(CallButtonService.this,address);
                }
                boolean prepared=PreparedLink.ready(address);
                if(wasBusy&&!busy&&visible)Toast.makeText(CallButtonService.this,BudsProbeService.statusLine,Toast.LENGTH_LONG).show();
                wasBusy=busy;
                boolean save=busy&&BudsProbeService.saving;
                String label=!busy?(prepared?AppText.t("✓ Record","✓ Įrašyti"):AppText.t("● Record","● Įrašyti")):save?AppText.t("Saving…","Saugoma…"):!(smoke||BudsProbeService.oneCall)?AppText.t("Busy","Užimta"):BudsProbeService.receiving?AppText.t("■ Stop","■ Stabdyti"):AppText.t("Stop…","Stabdyti…");
                if(!label.contentEquals(button.getText())){
                    button.setText(label);
                    GradientDrawable bg=new GradientDrawable();
                    bg.setColor(busy?0xffbc243d:prepared?0xff136b4e:0xff18334d);
                    bg.setCornerRadius(dp(26));
                    button.setBackground(bg);
                }
                button.setEnabled(!busy||(!save&&(smoke||BudsProbeService.oneCall)));
                main.postDelayed(this,visible?250:650);
            }catch(RuntimeException e){
                android.util.Log.w("MindyButton","Overlay refresh failed",e);
                if(button.isAttachedToWindow())windows.removeViewImmediate(button);
                attached=false;
                main.postDelayed(this,1000);
            }
        }
    };
    private static CallButtonService active;
    static void refreshLanguage(){
        if(active!=null)active.publishNotice();
    }
    private void publishNotice(){
        String channel="buds-call-button";
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(channel,AppText.t("Floating call button","Skambučio mygtukas"),NotificationManager.IMPORTANCE_LOW));
        PendingIntent hide=PendingIntent.getService(this,643,new Intent(this,CallButtonService.class).setAction("hide"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(643,new Notification.Builder(this,channel).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(AppText.t("Mindy Buds · Floating call button","Mindy Buds · skambučio mygtukas"))
            .setContentText(AppText.t("Shown during Buds calls. Hiding the button won’t stop recording.","Mygtukas rodomas per Buds skambučius. Slėpimas įrašo nestabdo."))
            .setOngoing(true).addAction(new Notification.Action.Builder(null,AppText.t("Hide","Slėpti"),hide).build()).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
    }
    private WindowManager.LayoutParams params;
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    public IBinder onBind(Intent intent){return null;}
    public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null||!ENABLE.equals(intent.getAction())){stopSelf();return START_NOT_STICKY;}
        address=intent.getStringExtra("address");
        active=this;publishNotice();
        if(button!=null)return START_NOT_STICKY;
        linkTest=intent.getBooleanExtra("link_test",false);
        smoke=intent.getBooleanExtra("button_test",false);
        windows=getSystemService(WindowManager.class);
        params=new WindowManager.LayoutParams(dp(124),dp(48),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT);
        params.gravity=Gravity.TOP|Gravity.RIGHT;
        params.x=dp(12);params.y=dp(130);
        button=new Button(this);
        button.setAllCaps(false);button.setTextSize(14);button.setTextColor(Color.WHITE);
        button.setPadding(0,0,0,0);
        button.setOnTouchListener(new View.OnTouchListener(){
            float x,y;int sx,sy;boolean moved;
            public boolean onTouch(View v,MotionEvent e){
                float dx=e.getRawX()-x,dy=e.getRawY()-y;
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:
                        x=e.getRawX();y=e.getRawY();sx=params.x;sy=params.y;moved=false;break;
                    case MotionEvent.ACTION_MOVE:
                        if(Math.hypot(dx,dy)>dp(7))moved=true;
                        if(moved&&attached){
                            Rect bounds=windows.getCurrentWindowMetrics().getBounds();
                            params.x=Math.max(0,Math.min(bounds.width()-params.width,sx-(int)dx));
                            params.y=Math.max(0,Math.min(bounds.height()-params.height,sy+(int)dy));
                            windows.updateViewLayout(button,params);
                        }break;
                    case MotionEvent.ACTION_UP:if(!moved&&v.isEnabled())v.performClick();break;
                }
                return true;
            }
        });
        button.setOnClickListener(v->{
            try{
                Intent command=new Intent(this,BudsProbeService.class).putExtra("tap_ms",SystemClock.elapsedRealtime());
                if(BudsProbeService.running){
                    if((smoke||BudsProbeService.oneCall)&&!BudsProbeService.saving)startService(command.setAction(BudsProbeService.STOP));
                }else if(linkTest||smoke||BudsProbeService.onBudsCall(this)){
                    // The overlay is already a foreground service. The recorder promotes itself immediately.
                    startService(command.putExtra("button_test",linkTest).setAction((linkTest||smoke)?BudsProbeService.CAPS_R008:BudsProbeService.FULL_CALL)
                        .putExtra("manual",true).putExtra("address",address));
                    wasBusy=true;
                    button.setEnabled(false);
                    main.removeCallbacks(refresh);
                    main.postDelayed(refresh,100);
                }
            }catch(RuntimeException e){Toast.makeText(this,AppText.t("Open Mindy Buds","Atverkite Mindy Buds"),Toast.LENGTH_LONG).show();}
        });
        if(smoke||linkTest)testButton=button;
        enabled=true;main.post(refresh);
        return START_NOT_STICKY;
    }
    public void onDestroy(){
        if(active==this)active=null;
        enabled=false;PreparedLink.cancel();
        testButton=null;
        main.removeCallbacks(refresh);
        if(attached)windows.removeViewImmediate(button);
        super.onDestroy();
    }
}
