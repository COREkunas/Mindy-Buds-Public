package lt.mindylab.buds;

import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.*;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.*;

/** Private service. No image, authorization or address can be supplied by an external intent. */
public final class FirmwareService extends Service {
    private static final UUID SPP=UUID.fromString("2e73a4ad-332d-41fc-90e2-16bef06523f2");
    private static final String CHANNEL="buds-setup";
    static volatile boolean busy;
    static volatile String status="",target="";
    static volatile int percent=-1;
    private static String eligible="";
    static volatile boolean restore;
    private static long validUntil;
    private static Request queued;
    private volatile BluetoothSocket current;
    private static final class Request {
        final String address,typed;
        final boolean install,stock;
        final long created=SystemClock.elapsedRealtime();
        Request(String a,boolean i,String t,boolean stock){address=a;install=i;typed=t;this.stock=stock;}
    }
    static boolean ready(String address,boolean stock){
        return !busy&&restore==stock&&!address.isEmpty()&&eligible.equals(address)&&SystemClock.elapsedRealtime()<validUntil;
    }
    static boolean known(Context c,String address){
        return c.getSharedPreferences("firmware",MODE_PRIVATE).getBoolean("verified-"+address,false);
    }
    static boolean usable(Context c,String address){
        SharedPreferences p=c.getSharedPreferences("firmware",MODE_PRIVATE);
        return !p.getBoolean("restore-"+address,false)&&!p.getBoolean("stock-"+address,false)
            &&(BudsProbeService.supported(address)||known(c,address));
    }
    static void idle(Context c)throws IOException{
        AudioManager audio=c.getSystemService(AudioManager.class);
        Checks.require(!BudsProbeService.running&&!CallButtonService.enabled,AppText.t("Turn off the floating call button and stop recording.","Išjunkite skambučio mygtuką ir sustabdykite įrašymą."));
        Checks.require(audio.getMode()==AudioManager.MODE_NORMAL&&!audio.isMusicActive(),AppText.t("End the call and pause music.","Baikite pokalbį ir pristabdykite muziką."));
        Checks.require(c.getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)>=30,AppText.t("Charge your phone to at least 30%.","Įkraukite telefoną bent iki 30 %."));
    }
    static synchronized void request(Context c,String address,boolean install,boolean accepted,String typed,boolean stock)throws Exception{
        Checks.require(!busy&&BluetoothAdapter.checkBluetoothAddress(address),AppText.t("Check the selected earbuds.","Patikrinkite pasirinktas ausines."));
        idle(c);
        if(install)Checks.require(ready(address,stock)&&accepted&&(stock?"STOCK":"R018").equals(typed),AppText.t("Repeat the check and confirmation.","Pakartokite patikrą ir patvirtinimą."));
        eligible="";restore=stock;busy=true;target=address;status=AppText.t("Checking…","Tikrinama…");percent=-1;
        queued=new Request(address,install,typed,stock);
        try{c.startForegroundService(new Intent(c,FirmwareService.class));}
        catch(RuntimeException e){busy=false;queued=null;status=AppText.t("Couldn’t start.","Nepavyko pradėti.");throw e;}
    }
    private Notification notice(){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(restore?"Mindy Buds · Samsung AZD2":"Mindy Buds · R018").setContentText(status).setOnlyAlertOnce(true)
            .setProgress(100,Math.max(percent,0),percent<0).setOngoing(true).setContentIntent(open).build();
    }
    private void update(String s){
        status=s;
        try{getSystemService(NotificationManager.class).notify(648,notice());}catch(RuntimeException ignored){}
    }
    public IBinder onBind(Intent intent){return null;}
    public int onStartCommand(Intent intent,int flags,int startId){
        Request r;
        synchronized(FirmwareService.class){r=queued;queued=null;}
        if(r==null){if(!busy)stopSelf();return START_NOT_STICKY;}
        try{
            getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,AppText.t("Firmware update","Ausinių naujinimas"),NotificationManager.IMPORTANCE_LOW));
            startForeground(648,notice(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            new Thread(()->run(r,startId),"Buds-setup").start();
        }catch(Exception e){status=AppText.t("Check Bluetooth and notification permissions.","Patikrinkite Bluetooth ir pranešimų leidimus.");busy=false;stopSelf();}
        return START_NOT_STICKY;
    }
    private void close(){BluetoothSocket s=current;if(s!=null)try{s.close();}catch(IOException ignored){}}
    private BluetoothSocket connect(BluetoothDevice d,UUID service)throws Exception{
        long until=SystemClock.elapsedRealtime()+12000;
        if(SPP.equals(service))Thread.sleep(450);
        try{
            return CallConnect.open(()->d.createRfcommSocketToServiceRecord(service),
                s->{current=s;s.connect();},()->SystemClock.elapsedRealtime()>=until);
        }catch(IOException e){
            throw new IOException(AppText.t("Couldn’t connect. Check both earbuds and close other earbud management apps.","Nepavyko prisijungti. Patikrinkite abi ausines ir užverkite kitas ausinių valdymo programas."),e);
        }
    }
    private boolean installed(BluetoothDevice device,ScheduledExecutorService timer)throws Exception{
        BluetoothSocket s=connect(device,BudsWire.SMEP);
        ScheduledFuture<?> timeout=timer.schedule(()->{try{s.close();}catch(IOException ignored){}},6,TimeUnit.SECONDS);
        try{
            InputStream in=new BufferedInputStream(s.getInputStream());
            OutputStream out=s.getOutputStream();
            out.write(BudsCallCapture.request(BudsCallCapture.CAPS,0,0,0));out.flush();
            long until=SystemClock.elapsedRealtime()+2500;
            while(in.available()==0&&SystemClock.elapsedRealtime()<until)Thread.sleep(40);
            if(in.available()==0)return false;
            BudsCallCapture.Reply first=BudsCallCapture.read(in,BudsCallCapture.CAPS);
            Checks.require(first.status==0,AppText.t("Unrecognized response from the earbuds.","Neatpažintas ausinių atsakymas."));
            return "R018".equals(BudsCallCapture.verify(in,out));
        }finally{timeout.cancel(false);close();}
    }
    private void run(Request r,int startId){
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        ScheduledFuture<?> deadline=timer.schedule(this::close,45,TimeUnit.SECONDS);
        PowerManager.WakeLock cpu=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"MindyBuds:Setup");
        boolean attempted=false;
        SharedPreferences prefs=getSharedPreferences("firmware",MODE_PRIVATE);
        String pending="pending-"+r.address;
        String restoring="restore-"+r.address,restored="stock-"+r.address,verified="verified-"+r.address;
        try{
            cpu.acquire(1300000);
            Checks.require(SystemClock.elapsedRealtime()-r.created<10000,AppText.t("Request expired.","Užklausa nebegalioja."));
            idle(this);
            BluetoothDevice device=getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice(r.address);
            Checks.require(device.getBondState()==BluetoothDevice.BOND_BONDED,AppText.t("Pair your earbuds first.","Pirmiausia susiekite ausines."));
            update(AppText.t("Checking for R018…","Tikrinama, ar jau įdiegta R018…"));
            boolean active=installed(device,timer);
            boolean checkingStock=prefs.getBoolean(restoring,false);
            if(checkingStock){
                Checks.require(!r.install,AppText.t("Check the restore result first.","Pirmiausia patikrinkite atkūrimo rezultatą."));
                Checks.require(!active,AppText.t("R018 is still active. Restore unconfirmed. Don’t repeat the installation.","R018 vis dar aptinkama. Atkūrimas nepatvirtintas. Nekartokite diegimo."));
            }else if(active){
                Checks.require(prefs.edit().putBoolean(verified,true).remove(pending).remove(restored).commit(),AppText.t("Couldn’t save the status.","Nepavyko įrašyti būsenos."));
                if(!r.stock){status=AppText.t("R018 is already running. No update needed.","R018 jau veikia. Naujinimo nereikia.");return;}
            }else{
                Checks.require(!r.stock,AppText.t("R018 not detected. Restore requires a verified, working R018 installation.","R018 neaptikta. Atkurti galima tik patvirtinus veikiančią R018."));
                Checks.require(!usable(this,r.address)&&!prefs.getBoolean(pending,false),
                    AppText.t("Couldn’t verify R018. Reinstallation is blocked.","Nepavyko patvirtinti R018. Pakartotinis diegimas užblokuotas."));
            }
            update(AppText.t("Checking model, both firmware versions and battery levels…","Tikrinami modelis, abi versijos ir baterijos…"));
            BluetoothSocket s=connect(device,SPP);
            R018Update updater;
            boolean useStock=r.stock||checkingStock;
            try(InputStream asset=getAssets().open(useStock?"stock-azd2.bin":"r018.bin")){
                updater=new R018Update(asset,new BufferedInputStream(s.getInputStream()),s.getOutputStream(),useStock);
            }
            if(checkingStock){
                boolean reported=updater.checkResult();
                Checks.require(reported,AppText.t("AZD2 detected, but restore is unconfirmed. Don’t repeat installation.","AZD2 aptikta, tačiau nėra atkūrimo patvirtinimo. Nekartokite diegimo."));
                Checks.require(prefs.edit().remove(restoring).remove(verified).remove(pending).putBoolean(restored,true).commit(),AppText.t("Couldn’t save the status.","Nepavyko įrašyti būsenos."));
                status=AppText.t("The earbuds reported a successful installation. Both show AZD2 and R018 was not detected. Check normal functions.","Ausinės pranešė apie sėkmingą diegimą. Abi rodo AZD2, R018 neaptikta. Patikrinkite įprastas funkcijas.");
                return;
            }
            String details=updater.inspect();
            if(!r.install){
                status=details+(r.stock?AppText.t("\nR018 detected. Restore check valid for 2 min.","\nR018 aptikta. Atkūrimo patikra galioja 2 min."):AppText.t("\nCheck valid for 2 min. R018 not detected.","\nGalima tęsti 2 min. R018 neaptikta."));
                eligible=r.address;validUntil=SystemClock.elapsedRealtime()+120000;return;
            }
            idle(this);
            Checks.require(prefs.edit().putBoolean(r.stock?restoring:pending,true).commit(),AppText.t("Couldn’t save update status.","Nepavyko išsaugoti naujinimo būsenos."));
            Checks.require(deadline.cancel(false),AppText.t("Check timed out.","Baigėsi patikros laikas."));
            deadline=timer.schedule(this::close,1200,TimeUnit.SECONDS);
            attempted=true;
            updater.transfer(true,r.typed,p->{percent=p;update(AppText.t("Transferring ","Perduodama ")+p+AppText.t("% · Keep earbuds connected."," % · Neatjunkite ausinių."));});
            update(AppText.t("Package accepted. Waiting for the earbuds to restart.","Paketas priimtas. Laukiama ausinių paleidimo."));
            Thread.sleep(10000);
            status=r.stock?AppText.t("Package accepted. Reconnect both earbuds after restart and tap “Check earbuds”. Restore is still unconfirmed.","Paketas priimtas. Po paleidimo prijunkite abi ausines ir spauskite „Patikrinti ausines“. Atkūrimas dar nepatvirtintas."):AppText.t("Package accepted. When both earbuds reconnect, tap “Check earbuds”. R018 is still unverified.","Paketas priimtas. Kai abi ausinės vėl prisijungs, spauskite „Patikrinti ausines“. R018 veikimas dar nepatvirtintas.");
        }catch(Exception e){
            status=attempted?AppText.t("Installation status unknown. Don’t repeat installation. Wait for the earbuds to reconnect, then check their status.","Diegimo būsena nežinoma. Nekartokite diegimo. Palaukite, kol ausinės vėl prisijungs, ir patikrinkite būseną."):
                AppText.t("Check failed. ","Patikra nepavyko. ")+(e.getMessage()==null?AppText.t("Check your Bluetooth connection.","Patikrinkite Bluetooth ryšį."):e.getMessage());
        }finally{
            close();deadline.cancel(false);timer.shutdownNow();if(cpu.isHeld())cpu.release();
            prefs.edit().putString("last-"+r.address,status).apply();
            stopForeground(STOP_FOREGROUND_REMOVE);busy=false;stopSelf(startId);
        }
    }
}