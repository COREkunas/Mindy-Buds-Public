package lt.mindylab.buds;

import java.io.*;
import java.security.SecureRandom;
import org.json.JSONObject;

/** Durable host-side checkpoint for the volatile two-second R014 experiment.
 * The session is saved BEFORE START. Every complete batch is synced BEFORE its
 * ACK can be sent. Reopening trims an uncommitted tail and verifies saved bytes.
 * This protects host process-restart/resume; it cannot preserve earbud RAM
 * across a power cycle or promise filesystem durability after device failure.
 */
public final class StoredCapture {
    public final File folder,raw;
    public final String address;
    public final long session;
    public final int seconds;
    private JSONObject state;
    private StoredCapture(File folder,JSONObject state)throws Exception{
        this.folder=folder;this.raw=new File(folder,"capture.bca");this.state=state;
        Checks.require(state.getInt("version")==1&&state.getString("profile").equals("R014"),AppText.t("Unknown RAM recording session.","Neatpažinta RAM įrašo sesija."));
        address=state.getString("address");session=state.getLong("session");seconds=state.getInt("seconds");
        Checks.require(address.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}")&&session>0&&session<=0xffffffffL&&seconds>=1&&seconds<=2,AppText.t("Invalid RAM recording session.","Netinkama RAM įrašo sesija."));
        long bytes=state.getLong("bytes"),ack=state.getLong("ack");
        Checks.require(bytes>=0&&bytes<=20000&&ack>=0&&ack<=100&&raw.isFile()&&raw.length()>=bytes,AppText.t("Confirmed recording data missing.","Trūksta patvirtintų įrašo duomenų."));
        try(RandomAccessFile f=new RandomAccessFile(raw,"rw")){if(f.length()>bytes){f.setLength(bytes);f.getFD().sync();}}
        Checks.require(Checks.sha(raw).equals(state.getString("sha256")),AppText.t("Saved recording changed. No acknowledgment sent.","Pasikeitė išsaugoti įrašo duomenys; ACK nesiųsti."));
    }
    public static StoredCapture create(File folder,String address,int seconds)throws Exception{
        Checks.require(!folder.exists()&&folder.mkdir(),"RAM bandymui reikia naujo aplanko.");
        long session;do{session=new SecureRandom().nextInt()&0xffffffffL;}while(session==0);
        File raw=new File(folder,"capture.bca");Checks.atomicBytes(raw,new byte[0]);
        JSONObject state=new JSONObject().put("version",1).put("profile","R014").put("address",address).put("session",session).put("seconds",seconds)
            .put("bytes",0).put("ack",0).put("sha256",Checks.sha(raw)).put("startSent",false).put("armed",false)
            .put("complete",false).put("deviceAck",false).put("createdUtc",java.time.Instant.now().toString());
        StoredCapture result=new StoredCapture(folder,state);result.save(state);return result;
    }
    public static StoredCapture open(File folder)throws Exception{return new StoredCapture(folder,Checks.json(new File(folder,"checkpoint.json"),8192));}
    private void save(JSONObject next)throws Exception{Checks.atomicJson(new File(folder,"checkpoint.json"),next);state=next;}
    private JSONObject copy()throws org.json.JSONException{return new JSONObject(state.toString());}
    public long ack()throws org.json.JSONException{return state.getLong("ack");}
    public long bytes()throws org.json.JSONException{return state.getLong("bytes");}
    public boolean complete()throws org.json.JSONException{return state.getBoolean("complete");}
    public boolean deviceAck()throws org.json.JSONException{return state.getBoolean("deviceAck");}
    public boolean startSent()throws org.json.JSONException{return state.getBoolean("startSent");}
    void beforeStart()throws Exception{
        Checks.require(!startSent(),AppText.t("This session may have started. Choose Download.","Šiai sesijai START jau galėjo būti nusiųstas; rinkitės parsisiuntimą."));
        save(copy().put("startSent",true));
    }
    void armed()throws Exception{save(copy().put("armed",true));}
    void commit(byte[] data,long serial,boolean ended)throws Exception{
        Checks.require(!deviceAck()&&!complete()&&serial>=ack()&&serial<=100&&bytes()+data.length<=20000,AppText.t("Invalid RAM recording progress.","Netinkama RAM įrašo progreso būsena."));
        Checks.require(data.length==0?serial==ack():serial>ack(),AppText.t("Recording data doesn’t match acknowledgment.","Nesutampa įrašo ACK ir duomenys."));
        try(RandomAccessFile f=new RandomAccessFile(raw,"rw")){
            Checks.require(f.length()==bytes(),AppText.t("Recording changed during download.","Įrašo failas pasikeitė parsisiunčiant."));
            f.seek(bytes());f.write(data);f.getFD().sync();
        }
        save(copy().put("bytes",bytes()+data.length).put("ack",serial).put("complete",ended).put("sha256",Checks.sha(raw)));
    }
    void acknowledgeDevice()throws Exception{
        Checks.require(complete(),AppText.t("Recording still in progress.","Įrašas dar nebaigtas."));save(copy().put("deviceAck",true));
    }
}
