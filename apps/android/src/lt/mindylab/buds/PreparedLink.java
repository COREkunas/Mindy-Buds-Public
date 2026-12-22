package lt.mindylab.buds;

import android.bluetooth.*;
import android.content.Context;
import android.os.SystemClock;
import java.io.*;
import java.util.concurrent.*;

/** One verified, short-lived RFCOMM connection. No audio commands here. */
final class PreparedLink {
    private static PreparedLink slot;
    private static final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
    private final String address;
    private final CountDownLatch done=new CountDownLatch(1);
    private volatile boolean closed,ready;
    private volatile BluetoothSocket socket;
    private ScheduledFuture<?> expiry;
    InputStream input;
    OutputStream output;
    long reserved=-1,readyAt;
    int attempts;

    private PreparedLink(String address){this.address=address;}
    static synchronized void begin(Context context,String address){
        if(slot!=null||!FirmwareService.usable(context,address)||FirmwareService.busy||BudsProbeService.running)return;
        PreparedLink link=new PreparedLink(address);
        slot=link;
        link.expiry=timer.schedule(link::close,12,TimeUnit.SECONDS);
        new Thread(()->link.prepare(context.getApplicationContext()),"Buds-check").start();
    }
    static synchronized boolean ready(String address){
        return slot!=null&&slot.address.equals(address)&&slot.ready&&!slot.closed;
    }
    static synchronized void cancel(){
        if(slot!=null)slot.close();
        slot=null;
    }
    private synchronized void close(){
        closed=true;
        if(expiry!=null)expiry.cancel(false);
        if(socket!=null)try{socket.close();}catch(IOException ignored){}
    }
    private void prepare(Context c){
        try{
            BluetoothDevice device=c.getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice(address);
            if(device.getBondState()!=BluetoothDevice.BOND_BONDED)return;
            socket=CallConnect.open(()->device.createRfcommSocketToServiceRecord(BudsWire.SMEP),
                s->{socket=s;attempts++;if(closed)throw new IOException("Cancelled");s.connect();},
                ()->closed);
            input=new BufferedInputStream(socket.getInputStream(),8192);
            output=socket.getOutputStream();
            String profile=BudsCallCapture.verify(input,output);
            reserved=BudsCallCapture.prepare(input,output,profile);
            synchronized(this){
                if(closed)return;
                if(!expiry.cancel(false))return;
                expiry=timer.schedule(this::close,60,TimeUnit.SECONDS);
                readyAt=SystemClock.elapsedRealtime();
                ready=true;
            }
        }catch(Exception e){
            if(!closed)android.util.Log.w("MindyLink","Preparation failed",e);
        }finally{
            if(!ready)close();
            done.countDown();
        }
    }
    static PreparedLink take(String address)throws InterruptedException{
        PreparedLink link;
        synchronized(PreparedLink.class){
            link=slot;slot=null;
        }
        if(link==null)return null;
        boolean claimed=false;
        try{
            if(!link.address.equals(address)||!link.done.await(6,TimeUnit.SECONDS))return null;
            synchronized(link){
                if(link.closed||!link.ready||!link.socket.isConnected()||!link.expiry.cancel(false))return null;
                claimed=true;
                return link;
            }
        }finally{if(!claimed)link.close();}
    }
    BluetoothSocket connection(){return socket;}
}
