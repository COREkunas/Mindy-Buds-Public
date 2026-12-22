package lt.mindylab.buds;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** User-started bounded diagnostics/capture, with explicit volatile RAM arming/download. */
public final class BudsProbeService extends Service {
    public static final String STOP="lt.mindylab.buds.STOP_PROBE";
    public static final String CAPTURE_R008="lt.mindylab.buds.CAPTURE_R008";
    public static final String CAPS_R008="lt.mindylab.buds.CAPS_R008";
    public static final String STORE_ARM="lt.mindylab.buds.STORE_ARM";
    public static final String STORE_DOWNLOAD="lt.mindylab.buds.STORE_DOWNLOAD";
    public static volatile boolean lastStoredArmed;
    public static volatile String lastCaptureWav="";
    public static volatile String lastCaptureDirectory="";
    public static volatile boolean lastCapsVerified;
    private static final String CHANNEL="buds-call-probe";
    private static final int NOTICE=640, DURATION_SECONDS=120;
    public static volatile boolean running;
    public static volatile String statusLine=AppText.t("Call test hasn’t started.","Skambučio bandymas dar nepradėtas.");
    private volatile BluetoothSocket socket;
    private volatile boolean stopping;
    private volatile String stopReason;
    private Thread worker;
    private ScheduledExecutorService deadlines;
    private long started;
    private int replies;
    private int durationSeconds=DURATION_SECONDS;
    public static final String FULL_CALL="lt.mindylab.buds.FULL_CALL";
    private boolean whole;
    private volatile boolean streaming;
    private volatile long lastProgress;
    private volatile boolean routeEnded;
    // Keep only slow polls in a bounded memory log. No phone IPC or log writes in the polling loop.
    private final long[] slow=new long[3*256];
    private int slowCount,polls;
    private int connects;
    private boolean reused,buttonTest;
    private long requestedAt,preparedAt,drainedAt;
    private long maxBatch,firstData,lastData,localMs,remoteMs;
    private volatile long routeTime,stopTime,armedTime;
    private boolean manual,boundary,announced;
    static volatile boolean oneCall,saving,receiving;
    private void update(String text){
        statusLine=text;
        getSystemService(NotificationManager.class).notify(NOTICE,notice(text));
    }
    private final BudsCallCapture.Route route=new BudsCallCapture.Route(){
        public void ready(){
            armedTime=SystemClock.elapsedRealtime();
            if(routeTime==0&&!stopping)update(AppText.t("Earbuds ready. Call through your Buds within 5 minutes.","Ausinės paruoštos. Skambinkite per Buds per 5 min."));
        }
        public boolean confirmed(){return routeTime!=0;}
        public boolean active(){
            lastProgress=SystemClock.elapsedRealtime();
            return !stopping&&!routeEnded;
        }
        public void timing(long at,long ms,int bytes){
            if(bytes>0){if(confirmed())receiving=true;lastData=SystemClock.elapsedRealtime();if(firstData==0)firstData=lastData;}
            polls++; maxBatch=Math.max(maxBatch,ms);
            if(ms>=250 && slowCount<slow.length){
                slow[slowCount++]=at;slow[slowCount++]=ms;slow[slowCount++]=bytes;
            }
        }
    };
    private boolean captureMode;
    private boolean capsOnly,prepareOnly;
    private long reservedFree=-1;
    private boolean storeArm,storeDownload;

    static boolean supported(String address){
        return "02:00:00:00:00:01".equals(address)||"02:00:00:00:00:02".equals(address);
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null){stopSelf();return START_NOT_STICKY;}
        if(STOP.equals(intent.getAction())){requestStop("user_stop");if(worker==null)stopSelf();return START_NOT_STICKY;}
        if(worker!=null)return START_NOT_STICKY;
        String address=intent.getStringExtra("address");
        try {
            requestedAt=intent.getLongExtra("tap_ms",SystemClock.elapsedRealtime());
            buttonTest=intent.getBooleanExtra("button_test",false);
            capsOnly=CAPS_R008.equals(intent.getAction());
            prepareOnly=capsOnly&&intent.getBooleanExtra("prepare_only",false);
            storeArm=STORE_ARM.equals(intent.getAction());storeDownload=STORE_DOWNLOAD.equals(intent.getAction());
            whole=FULL_CALL.equals(intent.getAction());
            captureMode=whole||capsOnly||storeArm||storeDownload||CAPTURE_R008.equals(intent.getAction());
            NotificationManager notifications=getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(CHANNEL,AppText.t("Buds call recording","Buds skambučio bandymas"),NotificationManager.IMPORTANCE_LOW));
            startForeground(NOTICE,notice(AppText.t("Connecting to earbuds…","Jungiamasi prie ausinių…")),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            if(FirmwareService.busy)throw new IOException(AppText.t("An earbud check or update is in progress.","Vyksta ausinių patikra arba naujinimas."));
            if(captureMode&&!FirmwareService.usable(this,address))throw new IOException(AppText.t("Select compatible Buds first.","Tik bandomosios Buds ausinės."));
            durationSeconds=intent.getIntExtra("duration_seconds",captureMode?300:DURATION_SECONDS);
            if(durationSeconds<10||durationSeconds>(captureMode?300:DURATION_SECONDS))throw new IOException(AppText.t("Invalid test timeout.","Netinkama bandymo laukimo trukmė."));
            if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED)
                throw new IOException(AppText.t("Permission to connect to earbuds is required.","Reikalingas leidimas prisijungti prie ausinių."));
            if(address==null || !BluetoothAdapter.checkBluetoothAddress(address))throw new IOException(AppText.t("No paired earbuds selected.","Nepasirinktos susietos ausinės."));
            manual=whole&&intent.getBooleanExtra("manual",false);oneCall=whole;saving=false;receiving=false;running=true;statusLine=AppText.t("Connecting to earbuds. Wait before calling.","Jungiamasi prie ausinių. Skambučio dar nepradėkite.");
            deadlines=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"Buds-probe-deadline");t.setDaemon(true);return t;});
            worker=new Thread(()->{if(captureMode)runCapture(address);else runProbe(address);},"Buds-call-probe");worker.start();
        }catch(Exception e){
            statusLine=message(e);running=false;
            android.util.Log.w("MindyCapture","Start rejected",e);
            android.widget.Toast.makeText(this,statusLine,android.widget.Toast.LENGTH_LONG).show();
            stopSelf();
        }
        return START_NOT_STICKY;
    }
    private Notification notice(String text){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop=PendingIntent.getService(this,0,new Intent(this,BudsProbeService.class).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(capsOnly?AppText.t("Mindy Buds · Check without recording","Mindy Buds · patikra be įrašymo"):whole?AppText.t("Mindy Buds · Single call recording","Mindy Buds · vieno skambučio įrašymas"):captureMode?(storeArm?AppText.t("Mindy Buds · 2 seconds in earbud memory","Mindy Buds · 2 s ausinių atmintyje"):storeDownload?AppText.t("Mindy Buds · Downloading recording","Mindy Buds · parsisiunčiamas įrašas"):AppText.t("Mindy Buds · 5-second recording test","Mindy Buds · 5 s įrašymo bandymas")):AppText.t("Mindy Buds · No audio recorded","Mindy Buds · garsas neįrašomas")).setContentText(text).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null,AppText.t("Stop","Stabdyti"),stop).build()).build();
    }
    private void requestStop(String reason){
        if(whole){
            saving=true;
            if(stopTime==0&&"user_stop".equals(reason))stopTime=SystemClock.elapsedRealtime();
        }
        if(stopReason==null)stopReason=reason;stopping=true;
        if(streaming && "user_stop".equals(reason))return; // STOP, drain, then save
        BluetoothSocket s=socket;if(s!=null)try{s.close();}catch(IOException ignored){}
        Thread w=worker;if(w!=null && w!=Thread.currentThread())w.interrupt();
    }
    private void runCapture(String address){
        lastCaptureWav="";lastCaptureDirectory="";lastCapsVerified=false;lastStoredArmed=false;
        File sessionFolder=null;ScheduledFuture<?> limit=null;CaptureWire trace=null;String phase="connect",profile="";
        try{
            StoredCapture stored=null;
            if(storeDownload){stored=pendingStored(this);if(stored==null)throw new IOException(AppText.t("No RAM test pending.","Nėra laukiančio RAM bandymo."));Checks.require(stored.address.equals(address),AppText.t("Select the earbuds you used to start the RAM test.","Pasirinkite tas pačias ausines, kuriomis pradėtas RAM bandymas."));}
            if(storeArm&&pendingStored(this)!=null)throw new IOException(AppText.t("Download the previous RAM test first. A new recording won’t overwrite it.","Pirmiausia parsisiųskite ankstesnį RAM bandymą. Naujas įrašas jo nepakeis."));
            BluetoothAdapter adapter=getSystemService(BluetoothManager.class).getAdapter();
            if(adapter==null||!adapter.isEnabled())throw new IOException(AppText.t("Bluetooth is off.","Bluetooth neįjungtas."));
            BluetoothDevice device=adapter.getRemoteDevice(address);
            if(device.getBondState()!=BluetoothDevice.BOND_BONDED)throw new IOException(AppText.t("Earbuds aren’t paired.","Ausinės nesusietos."));
            File base=getExternalFilesDir("call-audio");if(base==null)throw new IOException(AppText.t("Recording storage unavailable.","Įrašų saugykla nepasiekiama."));
            sessionFolder=new File(base,UUID.randomUUID().toString());if(!sessionFolder.mkdirs())throw new IOException(AppText.t("Couldn’t create the recording folder.","Nepavyko sukurti įrašo aplanko."));
            lastCaptureDirectory=sessionFolder.getAbsolutePath();if(!whole)trace=new CaptureWire(sessionFolder);
            limit=deadlines.schedule(()->requestStop("capture_connect_timeout"),12,TimeUnit.SECONDS);
            InputStream input;
            OutputStream output;
            PreparedLink link=(whole||buttonTest)?PreparedLink.take(address):null;
            if(link!=null){
                socket=link.connection();
                connects=link.attempts;
                preparedAt=link.readyAt;
                if(stopping)throw new InterruptedIOException("Cancelled");
                // Recheck the live socket before committing to a single START.
                try{
                    reservedFree=BudsCallCapture.prepare(link.input,link.output,"R018");
                    reused=true;
                }catch(IOException stale){
                    socket.close();
                    link=null;
                }
            }
            if(link!=null){
                input=link.input;output=link.output;profile="R018";
            }else{
                socket=CallConnect.open(()->device.createRfcommSocketToServiceRecord(BudsWire.SMEP),
                    s->{socket=s;connects++;if(stopping)throw new InterruptedIOException("Cancelled");s.connect();},
                    ()->stopping);
                phase="initial_caps";
                input=new BufferedInputStream(whole?socket.getInputStream():trace.input(socket.getInputStream()),8192);
                output=whole?socket.getOutputStream():trace.output(socket.getOutputStream());
                profile=BudsCallCapture.verify(input,output);
                if(prepareOnly||whole||(!capsOnly&&"R018".equals(profile))){
                    phase="reserve";
                    Checks.require("R018".equals(profile),AppText.t("R018 is required to reserve memory in advance.","Reikia R018 išankstiniam atminties rezervavimui."));
                    Checks.require(sessionFolder.getUsableSpace()>512L*1024*1024,AppText.t("Not enough free space.","Per mažai laisvos vietos."));
                    reservedFree=BudsCallCapture.prepare(input,output,profile);
                }
            }
            lastCapsVerified=true;limit.cancel(false);
            if(prepareOnly){phase="reserve_complete";statusLine=AppText.t("R018 memory reserved. Recording is off.","R018 atmintis rezervuota. Įrašymas neįjungtas.");return;}
            BudsCallCapture.Profile contract=BudsCallCapture.profile(profile);
            if(capsOnly){phase="caps_complete";statusLine=profile+AppText.t(" capabilities and clock verified"," CAPS ir laikrodis patikrinti")+(contract.probeRounds>0?AppText.t(", speed check passed",", spartos patikra sėkminga"):"")+AppText.t(". Recording was not started.","; garso START nesiųstas.");return;}
            if((storeArm||storeDownload)?!contract.store:!contract.stream)throw new IOException(AppText.t("Incompatible firmware for this mode · ","Pasirinktam režimui netinka ausinių pataisa ")+profile+AppText.t(". Recording was not started.","; garso START nesiųstas."));
            File raw=new File(sessionFolder,"capture.bca");
            boolean endedNormally=true;
            if(whole){
                Checks.require(reservedFree>=0&&!stopping,AppText.t("Memory hasn’t been reserved.","Atmintis nerezervuota."));
                Checks.require(sessionFolder.getUsableSpace()>512L*1024*1024,AppText.t("Not enough free space.","Per mažai laisvos vietos."));
                phase="capture";
                if(manual||onBudsCall()){
                    Checks.require(onBudsCall(),AppText.t("The Buds call has already ended.","Buds skambutis jau baigtas."));
                    manual=true;
                    routeTime=SystemClock.elapsedRealtime();
                }
                lastProgress=SystemClock.elapsedRealtime();
                ScheduledFuture<?> watcher=deadlines.scheduleWithFixedDelay(()->{
                    if(routeEnded||stopping)return;
                    try{
                        boolean active=onBudsCall();
                        long now=SystemClock.elapsedRealtime();
                        if(active&&routeTime==0)routeTime=now;
                        if(routeTime!=0&&!active){
                            stopTime=now;routeEnded=true;saving=true;
                        }else if(routeTime==0&&armedTime!=0&&now-armedTime>=durationSeconds*1000L){
                            stopReason="no_call";routeEnded=true;saving=true;
                        }else if(active&&armedTime!=0&&!announced){
                            announced=true;
                            update(AppText.t("Recording both sides of the call. Tap Stop in the notification to finish.","Įrašomos abi skambučio pusės · Stabdyti galite pranešime."));
                        }
                    }catch(RuntimeException e){stopReason="route_error";routeEnded=true;saving=true;}
                },0,40,TimeUnit.MILLISECONDS);
                limit=deadlines.scheduleAtFixedRate(()->{
                    if(SystemClock.elapsedRealtime()-lastProgress>10000)requestStop("link_timeout");
                },1,1,TimeUnit.SECONDS);
                PowerManager.WakeLock cpu=getSystemService(PowerManager.class).newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,"MindyBuds:OneCall");
                cpu.acquire(14430000L);
                streaming=true;
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(raw),65536)){
                    endedNormally=BudsCallCapture.wholeCall(input,output,out,profile,route);
                }finally{streaming=false;saving=true;watcher.cancel(false);if(cpu.isHeld())cpu.release();}
                drainedAt=SystemClock.elapsedRealtime();
                if(stopTime==0)stopTime=drainedAt;
                endedNormally&=stopReason==null;
                statusLine=AppText.t("Recording finished. Preparing WAV.","Įrašymas baigtas. Ruošiamas WAV.");
                getSystemService(NotificationManager.class).notify(NOTICE,notice(statusLine));
            }else if(storeDownload){
                phase="download_ram";statusLine=AppText.t("Downloading the previous 2-second RAM test. No new recording will start.","Parsiunčiamas ankstesnis 2 s RAM bandymas. Naujas įrašymas nepradedamas.");
                getSystemService(NotificationManager.class).notify(NOTICE,notice(statusLine));
                limit=deadlines.schedule(()->requestStop("stored_download_timeout"),20,TimeUnit.SECONDS);
                BudsCallCapture.downloadStored(input,output,stored);
                java.nio.file.Files.copy(stored.raw.toPath(),raw.toPath());
                java.nio.file.Files.copy(new File(stored.folder,"checkpoint.json").toPath(),new File(sessionFolder,"stored-checkpoint.json").toPath());
            }else{
                phase="waiting_for_call";
                statusLine=profile+AppText.t(" ready. You can call now. "," paruošta — galima skambinti. ")+(storeArm?AppText.t("Two seconds will be recorded in earbud memory.","Bus įrašytos 2 sekundės į laikiną ausinių atmintį."):AppText.t("Five seconds of both channels will be recorded when Buds call audio connects.","Aptikus Buds SCO bus įrašytos 5 sekundės abiejų srautų."));
                getSystemService(NotificationManager.class).notify(NOTICE,notice(statusLine));waitForBudsCall();
                if(storeArm){
                    phase="arm_ram";File parent=new File(getFilesDir(),"stored-captures");Checks.require(parent.isDirectory()||parent.mkdir(),AppText.t("Couldn’t create the RAM test folder.","Nepavyko sukurti RAM bandymų aplanko."));
                    stored=StoredCapture.create(new File(parent,UUID.randomUUID().toString()),address,2);
                    Checks.require(getSharedPreferences("call-probe",MODE_PRIVATE).edit().putString("pending_store",stored.folder.getName()).commit(),AppText.t("Couldn’t save RAM session. Recording was not started.","Nepavyko išsaugoti RAM sesijos; START nesiųstas."));
                    limit=deadlines.schedule(()->requestStop("stored_arm_timeout"),10,TimeUnit.SECONDS);
                    BudsCallCapture.armStored(input,output,stored);statusLine=AppText.t("Recording 2 seconds in earbud memory. Both participants should speak. No audio copy is being sent to the phone.","2 s įrašymas į ausinių RAM. Kalbėkite abu; papildoma įrašo kopija į telefoną nesiunčiama.");
                    getSystemService(NotificationManager.class).notify(NOTICE,notice(statusLine));Thread.sleep(2250);
                    phase="stored_ram";lastStoredArmed=true;statusLine=AppText.t("RAM test complete. Tap “Download RAM test” to retrieve the clip. Restarting your earbuds will erase it.","2 s RAM bandymas baigtas; garso gavimas dar netikrintas. Pasirinkite „Parsisiųsti RAM bandymą“. Neperkraukite ausinių — RAM įrašas dings.");return;
                }
                phase="capture";statusLine=AppText.t("Recording 5 seconds from your Buds. Both participants should speak.","Įrašomos 5 sekundės iš Buds. Kalbėkite abu.");getSystemService(NotificationManager.class).notify(NOTICE,notice(statusLine));
                limit=deadlines.schedule(()->requestStop("capture_stream_timeout"),12,TimeUnit.SECONDS);
                try(OutputStream out=new BufferedOutputStream(new FileOutputStream(raw))){BudsCallCapture.capture(input,output,out,5);}
            }
            limit.cancel(false);socket.close();socket=null;
            phase="convert";
            CallAudio.Result converted;try(InputStream in=new BufferedInputStream(new FileInputStream(raw))){converted=CallAudio.convert(in,new File(sessionFolder,"wav"),whole);}
            RecordingLibrary library=new RecordingLibrary(new File(getFilesDir(),"recordings"));
            if(whole){
                localMs=(converted.local.length()-44)/16;
                remoteMs=(converted.remote.length()-44)/16;
                long span=stopTime-routeTime;
                boundary=manual||armedTime>=routeTime||span-Math.min(localMs,remoteMs)>250+span/1000;
            }
            String label=whole?"Buds "+profile+" · skambutis"+(manual?" (dalis)":boundary?" (tikrinti pradžią ir pabaigą)":"")+(!endedNormally||converted.partial||stopping?" (nepilnas)":""):"Buds "+(storeDownload?"RAM bandymas ":"skambučio bandymas ")+profile;
            library.importDecoded(converted,label);
            if(storeDownload)Checks.require(getSharedPreferences("call-probe",MODE_PRIVATE).edit().remove("pending_store").commit(),AppText.t("Recording saved, but the session marker remains.","Įrašas išsaugotas, bet liko sesijos žyma."));
            phase=whole&&(!endedNormally||converted.partial||stopping)?"partial":boundary?"check_edges":"complete";lastCaptureWav=converted.wav.getAbsolutePath();statusLine=AppText.t("Recording saved. Find it in Recordings.","Įrašas išsaugotas. Jį rasite skiltyje „Įrašai“.")+(converted.partial?AppText.t(" Audio gaps detected."," Yra garso tarpų."):"");
        }catch(Exception e){statusLine=AppText.t("Recording not created [","Įrašas nesukurtas [")+phase+(stopReason==null?"":", "+stopReason)+"]: "+message(e)+(sessionFolder!=null?AppText.t(" Incomplete data remains in the test folder."," Neužbaigti duomenys liko bandymo aplanke."):"");}
        finally{
            if(limit!=null)limit.cancel(false);BluetoothSocket s=socket;if(s!=null)try{s.close();}catch(IOException ignored){}socket=null;
            if(trace!=null)try{trace.close();}catch(IOException ignored){}
            if(sessionFolder!=null)try(Writer report=new OutputStreamWriter(new FileOutputStream(new File(sessionFolder,"result.json")),StandardCharsets.UTF_8)){
                JSONArray delays=new JSONArray();
                for(int i=0;i<slowCount;i+=3)delays.put(new JSONArray().put(slow[i]).put(slow[i+1]).put(slow[i+2]));
                report.write(new JSONObject().put("reserved_free_bytes",reservedFree).put("polls",polls).put("max_batch_ms",maxBatch)
                    .put("slow_batches_start_ms_duration_ms_bytes",delays).put("app_revision","R020").put("manual",manual).put("check_edges",boundary)
                    .put("connect_attempts",connects).put("prepared_link",reused).put("prepared_elapsed_ms",preparedAt)
                    .put("request_elapsed_ms",requestedAt).put("request_to_start_ack_ms",armedTime==0?-1:armedTime-requestedAt)
                    .put("drain_ms",drainedAt==0?-1:drainedAt-stopTime)
                    .put("armed_elapsed_ms",armedTime).put("route_elapsed_ms",routeTime).put("stop_elapsed_ms",stopTime)
                    .put("first_batch_elapsed_ms",firstData).put("last_batch_elapsed_ms",lastData)
                    .put("local_ms",localMs).put("remote_ms",remoteMs).put("route_ms",routeTime>0&&stopTime>routeTime?stopTime-routeTime:0).put("utc",java.time.Instant.now().toString()).put("phase",phase).put("caps_only",capsOnly).put("profile",profile).put("store_arm",storeArm).put("store_download",storeDownload)
                    .put("caps_verified",lastCapsVerified).put("stop_reason",stopReason==null?JSONObject.NULL:stopReason)
                    .put("status",statusLine).put("wav",lastCaptureWav).toString(2));
            }catch(Exception ignored){}
            getSharedPreferences("call-probe",MODE_PRIVATE).edit().putString("last_capture_status",statusLine).apply();
            if(deadlines!=null)deadlines.shutdownNow();running=false;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
        }
    }
    static StoredCapture pendingStored(Context context)throws Exception{
        String id=context.getSharedPreferences("call-probe",MODE_PRIVATE).getString("pending_store","");
        return id.isEmpty()?null:StoredCapture.open(new File(new File(context.getFilesDir(),"stored-captures"),Checks.id(id)));
    }
    private boolean onBudsCall(){return onBudsCall(this);}
    static boolean onBudsCall(Context context){
        AudioManager audio=context.getSystemService(AudioManager.class);
        AudioDeviceInfo d=audio.getCommunicationDevice();
        int mode=audio.getMode();
        return (mode==AudioManager.MODE_IN_CALL||mode==AudioManager.MODE_IN_COMMUNICATION)
            && d!=null && d.getType()==AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            && String.valueOf(d.getProductName()).toLowerCase(Locale.ROOT).contains("buds");
    }
    private void waitForBudsCall()throws Exception{
        AudioManager audio=getSystemService(AudioManager.class);long until=SystemClock.elapsedRealtime()+durationSeconds*1000L;
        while(!stopping&&SystemClock.elapsedRealtime()<until){
            AudioDeviceInfo d=audio.getCommunicationDevice();String n=d==null?"":String.valueOf(d.getProductName()).toLowerCase(Locale.ROOT);
            if((audio.getMode()==AudioManager.MODE_IN_CALL||audio.getMode()==AudioManager.MODE_IN_COMMUNICATION)&&d!=null&&d.getType()==AudioDeviceInfo.TYPE_BLUETOOTH_SCO&&n.contains("buds"))return;
            Thread.sleep(whole?10:100);
        }
        throw new IOException(AppText.t("Buds call audio wasn’t detected. Recording didn’t start.","Buds SCO skambučio maršrutas neaptiktas; garsas nepradėtas rinkti."));
    }
    /** Bounded byte-exact local evidence. Original socket still owns deadlines. */
    static final class CaptureWire implements Closeable {
        private final OutputStream rx,tx;private long received,sent;
        private final Writer events;
        private final long epoch=SystemClock.elapsedRealtimeNanos();
        private int eventCount;
        CaptureWire(File folder)throws IOException{
            rx=new BufferedOutputStream(new FileOutputStream(new File(folder,"wire.rx.bin")));
            tx=new BufferedOutputStream(new FileOutputStream(new File(folder,"wire.tx.bin")));
            events=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(new File(folder,"wire.events.jsonl")),StandardCharsets.UTF_8));
        }
        private void event(String direction,long offset,int bytes)throws IOException{
            if(++eventCount>40000)throw new IOException("Wire event limit");
            events.write("{\"direction\":\""+direction+"\",\"elapsed_ns\":"+(SystemClock.elapsedRealtimeNanos()-epoch)+",\"offset\":"+offset+",\"bytes\":"+bytes+"}\n");
        }
        InputStream input(InputStream source){return new InputStream(){
            public int read()throws IOException{int b=source.read();if(b>=0){if(++received>2000000)throw new IOException("RX evidence limit");rx.write(b);event("rx",received-1,1);}return b;}
            public int read(byte[]b,int o,int n)throws IOException{int k=source.read(b,o,n);if(k>0){received+=k;if(received>2000000)throw new IOException("RX evidence limit");rx.write(b,o,k);event("rx",received-k,k);}return k;}
        };}
        OutputStream output(OutputStream target){return new OutputStream(){
            public void write(int b)throws IOException{write(new byte[]{(byte)b},0,1);}
            public void write(byte[]b,int o,int n)throws IOException{if(sent+n>2000000)throw new IOException("TX evidence limit");target.write(b,o,n);tx.write(b,o,n);event("tx",sent,n);sent+=n;}
            public void flush()throws IOException{target.flush();tx.flush();}
        };}
        public void close()throws IOException{try{rx.close();}finally{try{tx.close();}finally{events.close();}}}
    }
    private void runProbe(String address){
        started=SystemClock.elapsedRealtime();String error=null;BufferedWriter log=null;File file=null;
        ScheduledFuture<?> overall=null;
        try {
            File folder=directory(this);if(!folder.isDirectory()&&!folder.mkdirs())throw new IOException(AppText.t("Couldn’t create the diagnostics folder.","Nepavyko sukurti diagnostikos aplanko."));
            file=new File(folder,"probe-"+UUID.randomUUID()+".jsonl");
            log=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file),StandardCharsets.UTF_8));
            getSharedPreferences("call-probe",MODE_PRIVATE).edit().putString("last_file",file.getName()).apply();
            write(log,new JSONObject().put("event","start").put("schema",1).put("address",address).put("duration_limit_seconds",durationSeconds)
                .put("protocol","SMEP READ_PROPERTY ALL_CURRENT_STATES").put("diagnostic_pcm_export",false)
                .put("android_sdk",Build.VERSION.SDK_INT).put("phone_model",Build.MODEL));
            BluetoothManager manager=getSystemService(BluetoothManager.class);BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
            if(adapter==null||!adapter.isEnabled())throw new IOException(AppText.t("Bluetooth is off on your phone.","Telefono Bluetooth neįjungtas."));
            BluetoothDevice device=adapter.getRemoteDevice(address);
            if(device.getBondState()!=BluetoothDevice.BOND_BONDED)throw new IOException(AppText.t("Earbuds aren’t paired with this phone.","Ausinės nėra susietos su telefonu."));
            String name=device.getName();if(name==null||!name.toLowerCase(Locale.ROOT).contains("buds"))throw new IOException(AppText.t("Selected device not recognized as Buds.","Pasirinktas įrenginys neatpažintas kaip Buds."));
            if(stopping)throw new InterruptedException();
            socket=device.createRfcommSocketToServiceRecord(BudsWire.SMEP);
            overall=deadlines.schedule(()->requestStop("duration_limit"),durationSeconds,TimeUnit.SECONDS);
            ScheduledFuture<?> connectLimit=deadlines.schedule(()->requestStop("connect_timeout"),12,TimeUnit.SECONDS);
            try{socket.connect();}finally{connectLimit.cancel(false);}
            if(stopping)throw new InterruptedException();
            write(log,new JSONObject().put("event","connected"));
            while(!stopping && replies<120 && SystemClock.elapsedRealtime()-started<durationSeconds*1000L){
                long tick=SystemClock.elapsedRealtime();byte[] request=BudsWire.readStates();
                ScheduledFuture<?> readLimit=deadlines.schedule(()->requestStop("response_timeout"),8,TimeUnit.SECONDS);
                BudsWire.Status state;
                try{socket.getOutputStream().write(request);socket.getOutputStream().flush();state=BudsWire.read(socket.getInputStream());}
                finally{readLimit.cancel(false);}
                replies++;
                JSONObject properties=new JSONObject();for(Map.Entry<Integer,byte[]> entry:state.properties.entrySet())
                    properties.put(String.format(Locale.ROOT,"%04x",entry.getKey()),BudsWire.hex(entry.getValue()));
                write(log,new JSONObject().put("event","state").put("index",replies).put("tx_hex",BudsWire.hex(request))
                    .put("rx_frame_hex",BudsWire.hex(state.rawFrame)).put("properties",properties)
                    .put("audio_state",new JSONObject(state.audioState())).put("phone_audio",phoneAudio(adapter)));
                statusLine=AppText.t("Connection ready. Place a test call.\nNo audio is being recorded.\nResponses received · ","Ryšys paruoštas — galima skambinti diagnostikai.\nGarsas neįrašomas; perklausomo įrašo nebus.\nAtsakymų: ")+replies+AppText.t(" · Remaining "," · liko ")+Math.max(0,durationSeconds-(SystemClock.elapsedRealtime()-started)/1000)+" s\n"+state.describe();
                if(replies==1 || replies%5==0)getSystemService(NotificationManager.class).notify(NOTICE,notice(AppText.t("Connection ready · Status messages received · ","Ryšys paruoštas · gauta būsenų: ")+replies));
                long wait=1000-(SystemClock.elapsedRealtime()-tick);if(wait>0)Thread.sleep(wait);
            }
        }catch(Exception e){
            if(!stopping)error=message(e);
        }finally{
            if(overall!=null)overall.cancel(false);
            BluetoothSocket s=socket;if(s!=null)try{s.close();}catch(IOException ignored){}socket=null;
            if(deadlines!=null)deadlines.shutdownNow();
            if(log!=null){try{write(log,new JSONObject().put("event","end").put("replies",replies).put("reason",stopReason==null?(error==null?"complete":"error"):stopReason)
                .put("error",error==null?JSONObject.NULL:error).put("diagnostic_pcm_export",false));}catch(Exception ignored){}
                try{log.close();}catch(IOException ignored){}
            }
            String outcome=error!=null?error:("connect_timeout".equals(stopReason)?AppText.t("Connection timed out.","Baigėsi prisijungimo laikas."):"response_timeout".equals(stopReason)?AppText.t("Earbuds stopped responding.","Ausinės nustojo atsakyti."):AppText.t("Test finished.","Bandymas baigtas."));
            statusLine=outcome+AppText.t(" No audio recording was created.\nStatus messages received · "," Garso įrašas nesukurtas.\nGautų būsenų: ")+replies+".\n"+(file!=null?AppText.t("Only the status log can be exported.","Galima eksportuoti tik būsenų žurnalą."):"");
            getSharedPreferences("call-probe",MODE_PRIVATE).edit().putString("last_status",statusLine).apply();
            running=false;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
        }
    }
    private void write(BufferedWriter out,JSONObject event)throws Exception{
        event.put("utc",java.time.Instant.now().toString()).put("elapsed_ms",SystemClock.elapsedRealtime()-started);
        out.write(event.toString());out.newLine();out.flush();
    }
    private JSONObject phoneAudio(BluetoothAdapter adapter)throws JSONException{
        JSONObject out=new JSONObject();AudioManager audio=getSystemService(AudioManager.class);
        try{
            out.put("mode",audio.getMode());AudioDeviceInfo communication=audio.getCommunicationDevice();
            out.put("reported_communication_device",communication==null?JSONObject.NULL:audioDevice(communication));
            JSONArray available=new JSONArray();for(AudioDeviceInfo d:audio.getDevices(AudioManager.GET_DEVICES_ALL))available.put(audioDevice(d));
            out.put("available_audio_devices",available);
        }catch(Exception e){out.put("audio_query_error",e.getClass().getSimpleName());}
        int[] profiles=Build.VERSION.SDK_INT>=33?new int[]{BluetoothProfile.HEADSET,BluetoothProfile.A2DP,BluetoothProfile.LE_AUDIO}:new int[]{BluetoothProfile.HEADSET,BluetoothProfile.A2DP};
        JSONObject connections=new JSONObject();for(int profile:profiles)try{connections.put(String.valueOf(profile),adapter.getProfileConnectionState(profile));}catch(Exception e){connections.put(String.valueOf(profile),"unavailable");}
        out.put("bluetooth_profile_states",connections);
        out.put("note","Available device capabilities do not prove actual call routing or an active PCM export.");return out;
    }
    private JSONObject audioDevice(AudioDeviceInfo d)throws JSONException{
        return new JSONObject().put("id",d.getId()).put("type",d.getType()).put("name",String.valueOf(d.getProductName())).put("source",d.isSource()).put("sink",d.isSink());
    }
    private static File directory(Context context){File folder=context.getExternalFilesDir("diagnostics");return folder!=null?folder:new File(context.getFilesDir(),"diagnostics");}
    public static File latestReport(Context context)throws IOException{
        if(running)throw new IOException(AppText.t("Stop the test first.","Pirmiausia sustabdykite bandymą."));
        String name=context.getSharedPreferences("call-probe",MODE_PRIVATE).getString("last_file","");
        if(!name.matches("probe-[0-9a-f-]{36}\\.jsonl"))throw new IOException(AppText.t("No diagnostics file yet.","Diagnostikos failo dar nėra."));
        File file=new File(directory(context),name);
        if(!file.isFile()||!file.getCanonicalFile().getParentFile().equals(directory(context).getCanonicalFile()))throw new IOException(AppText.t("Diagnostics file not found.","Diagnostikos failas nerastas."));return file;
    }
    private static String message(Exception e){String m=e.getMessage();return m==null||m.length()>240?e.getClass().getSimpleName():m.replace('\n',' ');}
    @Override public void onDestroy(){requestStop("service_destroyed");if(deadlines!=null)deadlines.shutdownNow();if(worker==null)running=false;super.onDestroy();}
}
