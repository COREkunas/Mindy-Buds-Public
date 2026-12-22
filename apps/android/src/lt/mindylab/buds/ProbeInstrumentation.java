package lt.mindylab.buds;

import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import java.lang.reflect.*;
import java.util.*;
import java.io.*;

/** Development-only ADB instrumentation. No arbitrary Bluetooth writes or calls. */
public final class ProbeInstrumentation extends Instrumentation {
    private Bundle args;
    @Override public void onCreate(Bundle arguments){args=arguments==null?new Bundle():arguments;start();}
    private void report(String text){Bundle b=new Bundle();b.putString("stream",text+"\n");sendStatus(1,b);}
    @Override public void onStart(){
        Bundle result=new Bundle();boolean ownsProbe=false;
        try {
            String operation=args.getString("operation","probe");
            if(operation.equals("link-test")){
                Context c=getTargetContext();
                Intent overlay=new Intent(c,CallButtonService.class).setAction(CallButtonService.ENABLE)
                    .putExtra("link_test",true).putExtra("address","02:00:00:00:00:01");
                Checks.require(!BudsProbeService.running&&!BudsProbeService.onBudsCall(c),"Only while idle");
                try{
                    c.startForegroundService(overlay);
                    for(int i=0;i<130&&!PreparedLink.ready("02:00:00:00:00:01");i++)Thread.sleep(100);
                    tap(AppText.t("✓ Record","✓ Įrašyti"));
                    for(int i=0;i<100&&BudsProbeService.lastCaptureDirectory.isEmpty();i++)Thread.sleep(50);
                    for(int i=0;i<200&&BudsProbeService.running;i++)Thread.sleep(50);
                    Checks.require(!BudsProbeService.running&&BudsProbeService.lastCapsVerified&&BudsProbeService.lastCaptureWav.isEmpty(),"Link check failed");
                    result.putString("session_directory",BudsProbeService.lastCaptureDirectory);
                }finally{c.stopService(overlay);}
                finish(Activity.RESULT_OK,result);return;
            }
            if(operation.equals("button-test")){
                Context c=getTargetContext();
                Intent overlay=new Intent(c,CallButtonService.class).setAction(CallButtonService.ENABLE)
                    .putExtra("button_test",true).putExtra("address","02:00:00:00:00:01");
                Checks.require(!BudsProbeService.running&&!BudsProbeService.onBudsCall(c),"Only while idle");
                try{
                    c.startForegroundService(overlay);
                    for(int i=0;i<60&&CallButtonService.testButton==null;i++)Thread.sleep(50);
                    for(int cycle=0;cycle<2;cycle++){
                        tap(AppText.t("Record","Įrašyti"));
                        tap(AppText.t("Stop","Stabdyti"));
                        for(int i=0;i<100&&BudsProbeService.running;i++)Thread.sleep(50);
                        Checks.require(!BudsProbeService.running&&BudsProbeService.lastCaptureWav.isEmpty(),"Stop failed");
                    }
                    Thread.sleep(1000);
                    Checks.require(CallButtonService.testButton!=null,"Overlay exited");
                    result.putString("stream","Two overlay start/stop cycles, CAPS only. No audio START.");
                }finally{c.stopService(overlay);}
                finish(Activity.RESULT_OK,result);return;
            }
            if(operation.equals("replay-r008-poll")){replayRecordedPoll(result);return;}
            if(operation.equals("convert-bca")){
                String name=args.getString("input","");
                Checks.require(name.matches("[A-Za-z0-9_-]{1,80}\\.bca"),"Expected a local BCA filename");
                File base=getTargetContext().getExternalFilesDir(null);Checks.require(base!=null,"App storage unavailable");
                File input=new File(new File(base,"capture-input"),name);
                File output=new File(base,"call-audio");Checks.require(output.isDirectory()||output.mkdir(),"Cannot create output parent");
                try(InputStream in=new BufferedInputStream(new FileInputStream(input))){
                    CallAudio.Result converted=CallAudio.convert(in,new File(output,UUID.randomUUID().toString()));
                    result.putString("stream","BCA CONVERTED: "+converted.wav.getAbsolutePath()+"\nThis is file conversion, not live Bluetooth capture.\n");
                    result.putString("wav",converted.wav.getAbsolutePath());result.putBoolean("partial",converted.partial);
                }finish(Activity.RESULT_OK,result);return;
            }
            if(operation.equals("metadata-methods")){
                StringBuilder names=new StringBuilder();
                for(Method m:BluetoothDevice.class.getMethods())if(m.getName().toLowerCase(Locale.ROOT).contains("metadata")&&m.getName().startsWith("semGet"))names.append(m.toGenericString()).append('\n');
                result.putString("stream",names.length()==0?"No accessible Samsung metadata getter.\n":names.toString());finish(Activity.RESULT_OK,result);return;
            }
            boolean prepareOnly=operation.equals("prepare-r018");
            boolean capsOnly=prepareOnly||operation.equals("caps-r008"),storeArm=operation.equals("store-arm"),storeDownload=operation.equals("store-download");
            boolean capture=operation.equals("capture-r008")||storeArm||storeDownload;
            if(!operation.equals("probe")&&!capture&&!capsOnly)throw new IllegalArgumentException("Unsupported operation");
            int seconds=Integer.parseInt(args.getString("seconds",capture?"300":"120"));if(seconds<10||seconds>(capture?300:120))throw new IllegalArgumentException("Invalid bounded observation duration");
            String address=args.getString("address","02:00:00:00:00:01");
            if(!address.equals("02:00:00:00:00:01")&&!address.equals("02:00:00:00:00:02"))throw new IllegalArgumentException("Only the research Buds addresses are allowed");
            if(BudsProbeService.running)throw new IllegalStateException("A probe is already running");
            startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();
            Intent command=new Intent(getTargetContext(),BudsProbeService.class).putExtra("address",address).putExtra("duration_seconds",seconds);
            if(capture)command.setAction(BudsProbeService.CAPTURE_R008);
            if(capsOnly)command.setAction(BudsProbeService.CAPS_R008).putExtra("prepare_only",prepareOnly);
            if(storeArm)command.setAction(BudsProbeService.STORE_ARM);
            if(storeDownload)command.setAction(BudsProbeService.STORE_DOWNLOAD);
            getTargetContext().startForegroundService(command);
            ownsProbe=true;long start=SystemClock.elapsedRealtime();
            while(!BudsProbeService.running&&SystemClock.elapsedRealtime()-start<3000)Thread.sleep(50);
            boolean ready=false;
            while(BudsProbeService.running&&SystemClock.elapsedRealtime()-start<(seconds+30)*1000L){
                if(!ready&&(BudsProbeService.statusLine.startsWith(AppText.t("Earbuds ready","Ausinės paruoštos"))||BudsProbeService.statusLine.startsWith(AppText.t("Connection ready","Ryšys paruoštas"))||BudsProbeService.statusLine.matches(AppText.t("R0[0-9]{2} ready.*","R0[0-9]{2} paruošta.*")))){report((capture?"CAPTURE READY: ":"DIAGNOSTIC READY: ")+BudsProbeService.statusLine);ready=true;}
                Thread.sleep(200);
            }
            if(BudsProbeService.running)throw new IllegalStateException("Probe exceeded its deadline");
            result.putString("stream",BudsProbeService.statusLine+"\n");result.putBoolean("first_reply_received",ready);
            if(capture||capsOnly){result.putString("wav",BudsProbeService.lastCaptureWav);result.putString("session_directory",BudsProbeService.lastCaptureDirectory);result.putBoolean("caps_verified",BudsProbeService.lastCapsVerified);}
            result.putBoolean("stored_armed",BudsProbeService.lastStoredArmed);
            finish((capsOnly?BudsProbeService.lastCapsVerified:storeArm?BudsProbeService.lastStoredArmed:capture?!BudsProbeService.lastCaptureWav.isEmpty():ready)?Activity.RESULT_OK:Activity.RESULT_CANCELED,result);
        }catch(Exception e){
            if(ownsProbe&&BudsProbeService.running)getTargetContext().startService(new Intent(getTargetContext(),BudsProbeService.class).setAction(BudsProbeService.STOP));
            result.putString("stream",e.getClass().getSimpleName()+": "+e.getMessage()+"\n");finish(Activity.RESULT_CANCELED,result);
        }
    }
    private void tap(String expected)throws Exception{
        boolean[] hit={false};
        for(int i=0;i<60&&!hit[0];i++){
            runOnMainSync(()->{
                android.widget.Button b=CallButtonService.testButton;
                if(b!=null&&b.isAttachedToWindow()&&b.isEnabled()&&b.getText().toString().contains(expected))
                    hit[0]=b.performClick();
            });
            Thread.sleep(30);
        }
        Checks.require(hit[0],"Missing button "+expected+" / "+BudsProbeService.statusLine);
    }
    /** Re-read only the retained, explicitly recorded test session; never START. */
    private void replayRecordedPoll(Bundle result)throws Exception{
        File folder=new File(getTargetContext().getExternalFilesDir("call-audio"),UUID.randomUUID().toString());
        Checks.require(folder.mkdirs(),"Cannot create diagnostic folder");
        BluetoothSocket link=null;Timer limit=new Timer("Buds-replay-timeout",true);
        BudsProbeService.CaptureWire trace=new BudsProbeService.CaptureWire(folder);
        try{
            BluetoothAdapter adapter=getTargetContext().getSystemService(BluetoothManager.class).getAdapter();
            BluetoothDevice device=adapter.getRemoteDevice("02:00:00:00:00:01");
            Checks.require(device.getBondState()==BluetoothDevice.BOND_BONDED,"Research Buds not bonded");
            link=device.createRfcommSocketToServiceRecord(BudsWire.SMEP);final BluetoothSocket closing=link;
            limit.schedule(new TimerTask(){public void run(){try{closing.close();}catch(IOException ignored){}}},12000);
            link.connect();InputStream input=trace.input(link.getInputStream());OutputStream output=trace.output(link.getOutputStream());
            BudsCallCapture.verify(input,output);limit.cancel();limit=new Timer("Buds-replay-read-timeout",true);
            limit.schedule(new TimerTask(){public void run(){try{closing.close();}catch(IOException ignored){}}},2500);
            output.write(BudsCallCapture.request(BudsCallCapture.POLL,0x8905def1L,0,0));output.flush();report("REPLAY POLL SENT; no START sent");
            BudsCallCapture.Reply reply=BudsCallCapture.read(input,BudsCallCapture.POLL);
            result.putString("stream","REPLAY reply: status="+reply.status+" serial="+reply.serial+" payload="+reply.payload.length+"\n");
        }catch(Exception e){result.putString("stream","REPLAY result: "+e.getMessage()+"\n");}
        finally{
            limit.cancel();if(link!=null)try{link.close();}catch(IOException ignored){}trace.close();
            result.putString("session_directory",folder.getAbsolutePath());result.putBoolean("audio_start_sent",false);
        }
        finish(Activity.RESULT_OK,result);
    }
}
