package lt.mindylab.buds;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
    private static final int BG=0xff0b1115,CARD=0xff172126,TEXT=0xffeff8f6,MUTED=0xffa4b7bc,ACCENT=0xff74e7ca;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Button> idleButtons = new ArrayList<>();
    private Future<?> task; private long generation; private volatile boolean destroyed;
    private volatile MindyLinkClient client; private volatile MindyLinkClient.LoginAttempt loginAttempt; private volatile BluetoothSocket socket;
    private RecordingLibrary library; private AndroidVault vault; private MindyLinkClient.Account account;
    private LinearLayout content, recordList; private TextView status, details, transcript, deviceStatus, accountStatus; private ProgressBar progress;
    private EditText server, email, password; private Spinner hosts, buds, kind;
    private Button stop; private MediaPlayer player;
    private final ArrayList<Host> hostRows = new ArrayList<>(); private final ArrayList<BluetoothDevice> budRows = new ArrayList<>();
    private RecordingLibrary.Recording selected, exporting; private int page;
    private File exportingDiagnostics;
    private boolean resumed;
    private long probeUiSince;
    private static final int HOME=3,LIB=0,SET=1,FORGE=2,DETAIL=4,LAB=5,SETUP=6;
    private static final int INK=0xff062920, LINE=0xff283439, SOFT=0xff173733, RED=0xffff908d;
    private ScrollView scroll;
    private LinearLayout nav;
    private TextView clockText,overlayText;
    private Button captureButton;
    private ImageView playIcon;
    private SeekBar seek;
    private boolean playerReady,starOnly,previousBusy,choosing;
    private String query="";
    private SharedPreferences prefs;
    private int returnPage=LIB;
    private final Runnable ticker=new Runnable(){public void run(){
        if(playerReady&&player!=null){
            if(!seek.isPressed())seek.setProgress(player.getCurrentPosition());
            clockText.setText(duration(seek.getProgress()/1000.0));
            main.postDelayed(this,250);
        }
    }};
    private final Runnable probeRefresh=new Runnable(){public void run(){
        if(page==SETUP)updateSetup();
        boolean live=BudsProbeService.running;
        if(page==HOME||page==SET||page==LAB||page==SETUP){
            if(live||previousBusy||probeUiSince>0){
                deviceStatus.setText(BudsProbeService.statusLine);
                deviceStatus.setVisibility(View.VISIBLE);
                if(!live&&SystemClock.elapsedRealtime()-probeUiSince>1500)probeUiSince=0;
            }
            if(captureButton!=null)captureStyle(live);
            if(overlayText!=null)overlayText.setText(CallButtonService.enabled?AppText.t("On · tap to hide","Įjungtas · palieskite, kad paslėptumėte"):AppText.t("Show during Buds calls","Rodyti per pokalbį su Buds"));
        }
        if(previousBusy&&!live)renderRecords();
        previousBusy=live;
        if(resumed)main.postDelayed(this,650);
    }};
    private android.graphics.drawable.GradientDrawable shape(int color,int r){
        android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();
        d.setColor(color);d.setCornerRadius(dp(r));return d;
    }
    private void hit(View v,Runnable r){
        v.setOnClickListener(x->r.run());
        v.setFocusable(true);
        v.setForeground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x287ce5cd),null,shape(Color.WHITE,18)));
    }
    private android.graphics.drawable.Drawable glyph(String name,int color,int size){
        android.graphics.drawable.Drawable d=getDrawable(getResources().getIdentifier("ic_"+name,"drawable",getPackageName())).mutate();
        d.setTint(color);d.setBounds(0,0,dp(size),dp(size));return d;
    }
    private ImageView icon(String name,int c,int size){
        ImageView v=new ImageView(this);v.setImageDrawable(glyph(name,c,size));
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));return v;
    }
    private ImageView tool(String name,String hint,int c,Runnable action){
        ImageView v=icon(name,c,48);v.setPadding(dp(13),dp(13),dp(13),dp(13));v.setContentDescription(hint);hit(v,action);return v;
    }
    private TextView bold(String s,int size,int c){
        TextView t=text(s,size,c);t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));t.setLetterSpacing(-.015f);return t;
    }
    private void flex(LinearLayout p,View v){p.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    private void add(LinearLayout p,View v,int top){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(top);p.addView(v,lp);
    }
    private LinearLayout card(int pad){
        LinearLayout box=column();box.setPadding(dp(pad),dp(pad),dp(pad),dp(pad));box.setBackground(shape(CARD,22));
        add(content,box,12);return box;
    }
    private void divider(LinearLayout box){
        View d=new View(this);d.setBackgroundColor(LINE);box.addView(d,new LinearLayout.LayoutParams(-1,Math.max(1,dp(1))));
    }
    private TextView link(String value,Runnable r){
        TextView t=bold(value,14,ACCENT);t.setMinHeight(dp(48));t.setGravity(Gravity.CENTER);t.setPadding(dp(8),0,dp(8),0);hit(t,r);return t;
    }
    private LinearLayout header(String title,boolean back){
        LinearLayout h=row();if(back)h.addView(tool("back",AppText.t("Back","Grįžti"),TEXT,this::back));
        flex(h,bold(title,back?22:29,TEXT));add(content,h,4);return h;
    }
    private void section(String s){add(content,bold(s,18,TEXT),18);}
    private Button primary(String label,String image,Runnable r){
        Button b=button(label,r,true);paintButton(b,label,image,ACCENT);return b;
    }
    private void paintButton(Button b,String label,String image,int c){
        b.setText(label);b.setBackground(shape(c,18));b.setTextColor(INK);b.setCompoundDrawablePadding(dp(9));
        b.setCompoundDrawables(glyph(image,INK,22),null,null,null);b.setPadding(dp(19),dp(12),dp(30),dp(12));b.setMinHeight(dp(56));
    }
    private TextView item(LinearLayout box,String image,String title,String subtitle,Runnable action){
        LinearLayout h=row();h.setPadding(dp(14),dp(12),dp(10),dp(12));h.addView(icon(image,ACCENT,23));
        LinearLayout info=column();info.setPadding(dp(14),0,dp(6),0);info.addView(bold(title,16,TEXT));
        TextView sub=text(subtitle,13,MUTED);if(subtitle!=null)info.addView(sub);flex(h,info);
        h.addView(icon("right",MUTED,18));hit(h,action);box.addView(h);return sub;
    }
    private void initShell(Bundle state){
        prefs=getSharedPreferences("ui",MODE_PRIVATE);
        LinearLayout root=column();root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,i)->{
            android.graphics.Insets b=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
            int side=Math.max(0,(v.getWidth()-b.left-b.right-dp(650))/2);
            v.setPadding(b.left+side,b.top+dp(6),b.right+side,b.bottom);return i;
        });
        scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);
        content=column();content.setPadding(dp(19),dp(6),dp(19),dp(24));scroll.addView(content);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(100);
        progress.setVisibility(View.GONE);root.addView(progress,new LinearLayout.LayoutParams(-1,dp(5)));
        status=text("",13,ACCENT);status.setPadding(dp(18),0,dp(18),0);
        status.setMaxLines(4);root.addView(status);
        status.addTextChangedListener(new Change(){public void onTextChanged(CharSequence s,int a,int b,int c){status.setVisibility(s.length()==0?View.GONE:View.VISIBLE);}});
        status.setText("");
        stop=button(AppText.t("Cancel action","Atšaukti veiksmą"),this::cancel,false);stop.setVisibility(View.GONE);root.addView(stop);
        divider(root);nav=row();nav.setPadding(0,dp(6),0,dp(6));root.addView(nav);
        setContentView(root);
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,this::back);
        if(state!=null){
            selecting=state.getBoolean("selecting");
            if(selecting&&state.getStringArrayList("marked")!=null)marked.addAll(state.getStringArrayList("marked"));
            stockMode=state.getBoolean("stockMode");
            starOnly=state.getBoolean("stars");query=state.getString("query","");
            returnPage=state.getInt("from",LIB);choosing=state.getBoolean("choose");
            try{for(RecordingLibrary.Recording r:library.list())if(r.id.equals(state.getString("selected")))selected=r;}catch(Exception ignored){}
        }
        int first=state==null?HOME:state.getInt("page",HOME);
        if(FirmwareService.busy)stockMode=FirmwareService.restore;
        showPage(FirmwareService.busy?SETUP:first==DETAIL&&selected==null?LIB:first);
        work.submit(()->{try{
            MindyLinkClient.Account loaded=vault.load();
            if(loaded!=null)main.post(()->{if(destroyed||account!=null)loaded.destroy();else{account=loaded;if(page==FORGE||page==SET)showPage(page);}});
        }catch(Exception ignored){}});
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        out.putBoolean("stockMode",stockMode);
        out.putBoolean("selecting",selecting&&!deleting);out.putStringArrayList("marked",new ArrayList<>(marked));
        out.putInt("page",page);out.putInt("from",returnPage);out.putBoolean("stars",starOnly);
        out.putString("query",query);out.putBoolean("choose",choosing);
        if(selected!=null)out.putString("selected",selected.id);
    }
    private abstract static class Change implements android.text.TextWatcher{
        public void beforeTextChanged(CharSequence s,int a,int b,int c){}
        public void afterTextChanged(android.text.Editable e){}
    }
    private void back(){
        if(deleting)return;
        if(selecting){selecting=false;marked.clear();showPage(LIB);return;}
        if(page==LIB&&choosing){showPage(FORGE);return;}
        if(page==HOME){moveTaskToBack(true);return;}
        showPage(page==DETAIL?returnPage:(page==LAB||page==SETUP)?SET:HOME);
    }
    @Override public void onBackPressed(){back();}
    private void showPage(int next){
        if(task!=null&&!task.isDone()&&next!=page){toast(AppText.t("Wait for the current action to finish or cancel it.","Palaukite arba atšaukite veiksmą."));return;}
        stopPlayer();
        if(getCurrentFocus()!=null)getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(getCurrentFocus().getWindowToken(),0);
        if(deleting)return;
        if(next!=LIB){choosing=false;selecting=false;marked.clear();}
        page=next;idleButtons.clear();content.removeAllViews();nav.removeAllViews();
        recordList=null;captureButton=null;overlayText=null;hosts=null;kind=null;playIcon=null;
        deviceStatus=text("",14,ACCENT);status.setText("");scroll.scrollTo(0,0);
        int[] pages={HOME,LIB,FORGE,SET};
        for(int i=0;i<4;i++){
            int dest=pages[i];boolean active=dest==(page==DETAIL?LIB:(page==LAB||page==SETUP)?SET:page);
            int c=active?ACCENT:MUTED;
            LinearLayout col=column();col.setGravity(Gravity.CENTER);col.setSelected(active);
            ImageView v=icon(new String[]{"home","library","forge","settings"}[i],c,23);
            LinearLayout pill=row();pill.setGravity(Gravity.CENTER);pill.addView(v);if(active)pill.setBackground(shape(SOFT,18));
            col.addView(pill,new LinearLayout.LayoutParams(dp(58),dp(32)));
            TextView label=bold(new String[]{AppText.t("Home","Pradžia"),AppText.t("Recordings","Įrašai"),"Forge",AppText.t("Settings","Nustatymai")}[i],12,c);
            label.setGravity(Gravity.CENTER);col.addView(label);
            hit(col,()->{if(task==null||task.isDone()){choosing=false;showPage(dest);}});flex(nav,col);
        }
        if(page==HOME)home();else if(page==LIB)recordsPage();else if(page==DETAIL)detail();else if(page==FORGE)forge();else if(page==SET)settings();else if(page==SETUP)setup();else lab();
        if(page==HOME||page==SET||page==LAB||page==SETUP){
            if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED)listBuds();
            if(BudsProbeService.running)deviceStatus.setText(BudsProbeService.statusLine);
        }
    }
    private interface Operation { void run(long epoch) throws Exception; }
    private static final class Host { final String id, name; Host(JSONObject j) throws Exception { id = j.getString("id"); name = j.getString("name"); } @Override public String toString() { return name; } }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        try { library = new RecordingLibrary(new File(getFilesDir(), "recordings")); vault = new AndroidVault(this); }
        catch (Exception e) { new AlertDialog.Builder(this).setMessage(AppText.t("Couldn’t open the local library.","Nepavyko atverti vietinės bibliotekos.")).setPositiveButton(AppText.t("Close","Uždaryti"), (d,w) -> finish()).show(); return; }
        getWindow().setDecorFitsSystemWindows(false);
        initShell(state);
    }
    private String versionName(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(PackageManager.NameNotFoundException impossible){return "?";}}
    private void home(){
        LinearLayout h=row();h.addView(icon("brand",ACCENT,29));
        TextView name=bold("Mindy Buds",24,TEXT);name.setPadding(dp(9),0,0,0);flex(h,name);
        h.addView(tool("settings",AppText.t("Settings","Nustatymai"),TEXT,()->showPage(SET)));content.addView(h);
        LinearLayout hero=card(18);
        android.graphics.drawable.GradientDrawable surface=new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,new int[]{0xff183c40,0xff12282f,0xff152329});
        surface.setCornerRadius(dp(26));surface.setStroke(dp(1),0xff2b474b);hero.setBackground(surface);
        LinearLayout device=row();device.addView(icon("buds",ACCENT,21));
        buds=new Spinner(this);buds.setMinimumHeight(dp(42));flex(device,buds);
        hero.addView(device);
        hero.addView(new SoundArt(this),new LinearLayout.LayoutParams(-1,dp(100)));
        captureButton=primary(AppText.t("Record a call","Įrašyti skambutį"),"record",()->{
            if(BudsProbeService.running)stopCapture();else startExperiment(BudsProbeService.FULL_CALL);
        });
        captureStyle(BudsProbeService.running);hero.addView(captureButton);
        deviceStatus.setText(AppText.t("Get everyone’s consent. Wait until your Buds are ready before dialing.","Gaukite dalyvių sutikimą. Skambinkite tik tada, kai ausinės bus paruoštos."));
        deviceStatus.setTextColor(0xffbed1d1);deviceStatus.setTextSize(13);deviceStatus.setGravity(Gravity.CENTER);add(hero,deviceStatus,9);
        if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED)hero.addView(link(AppText.t("Choose earbuds","Pasirinkti ausines"),this::listBuds));
        overlayText=item(card(2),"toggle",AppText.t("Floating call button","Skambučio mygtukas"),AppText.t("Show during Buds calls","Rodyti per pokalbį su Buds"),this::toggleOverlay);
        LinearLayout recent=row();flex(recent,bold(AppText.t("Recent recordings","Naujausi įrašai"),19,TEXT));
        recent.addView(link(AppText.t("View all","Visi įrašai"),()->showPage(LIB)));add(content,recent,13);
        recordList=column();content.addView(recordList);renderRecords();
    }
    private void captureStyle(boolean active){
        if(Boolean.valueOf(active).equals(captureButton.getTag()))return;
        captureButton.setTag(active);
        paintButton(captureButton,active?AppText.t("Stop","Stabdyti"):AppText.t("Record a call","Įrašyti skambutį"),active?"stop":"record",active?RED:ACCENT);
    }
    private void stopCapture(){if(BudsProbeService.running)startService(new Intent(this,BudsProbeService.class).setAction(BudsProbeService.STOP));}
    private void toggleOverlay(){
        if(CallButtonService.enabled)stopService(new Intent(this,CallButtonService.class));
        else startExperiment(CallButtonService.ENABLE);
    }
    private boolean stockMode;
    private Button fwCheck,fwInstall;
    private TextView fwStatus;
    private String fwAddress(){
        int n=buds.getSelectedItemPosition();
        return n<0||n>=budRows.size()?"":budRows.get(n).getAddress();
    }
    private void updateSetup(){
        String mac=fwAddress();
        boolean busy=FirmwareService.busy;
        buds.setEnabled(!busy);
        fwCheck.setEnabled(!busy);fwCheck.setAlpha(busy?.55f:1f);
        boolean ready=FirmwareService.ready(mac,stockMode);
        fwInstall.setEnabled(ready);fwInstall.setAlpha(ready?1:.45f);
        String msg=busy||(stockMode==FirmwareService.restore&&mac.equals(FirmwareService.target))?FirmwareService.status:"";
        if(!busy&&!ready&&msg.contains("2 min."))msg=AppText.t("Check expired. Please check again.","Patikra nebegalioja. Patikrinkite dar kartą.");
        if(msg.isEmpty()&&!mac.isEmpty()){
            SharedPreferences p=getSharedPreferences("firmware",MODE_PRIVATE);
            if(p.getBoolean("restore-"+mac,false))msg=AppText.t("Reconnect both earbuds after restoring and check again.","Po atkūrimo prijunkite abi ausines ir pakartokite patikrą.");
            else if(p.getBoolean("stock-"+mac,false))msg=AppText.t("Samsung AZD2 was previously verified.","Anksčiau patvirtintas Samsung AZD2 diegimas.");
            else if(p.getBoolean("pending-"+mac,false))msg=AppText.t("Installation unconfirmed. Check your earbuds.","Diegimas nepatvirtintas. Patikrinkite veikimą.");
            else if(FirmwareService.known(this,mac))msg=AppText.t("R018 was previously verified.","R018 anksčiau patvirtinta.");
        }
        fwStatus.setText(msg.isEmpty()?AppText.t("Checking won’t change your firmware.","Patikra nekeičia programinės įrangos."):msg);
    }
    private void setup(){
        header(stockMode?AppText.t("Restore Samsung","Samsung atkūrimas"):AppText.t("Firmware update","Ausinių naujinimas"),true);
        add(content,bold(stockMode?"Samsung AZD2":"Mindy Buds R018",22,TEXT),16);
        content.addView(text(stockMode?AppText.t("Only for Galaxy Buds4 Pro (SM-R640) running R018. Restores R640XXU0AZD2 and disables call recording from your Buds. Saved recordings stay on your phone.","Tik Galaxy Buds4 Pro (SM-R640) su veikiančia R018. Bus grąžinta R640XXU0AZD2. Skambučių įrašymas iš ausinių nebeveiks. Išsaugoti įrašai liks telefone."):AppText.t("First-time installation for Galaxy Buds4 Pro (SM-R640) only. Both earbuds must be running R640XXU0AZD2.","Pirmasis diegimas · tik Galaxy Buds4 Pro (SM-R640). Abiejų ausinių versija turi būti R640XXU0AZD2."),14,MUTED));
        LinearLayout box=card(14);buds=new Spinner(this);buds.setMinimumHeight(dp(50));box.addView(buds);
        fwStatus=text("",14,ACCENT);add(box,fwStatus,6);
        fwCheck=primary(AppText.t("Check earbuds","Patikrinti ausines"),"buds",()->{
            if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){listBuds();return;}
            if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},203);return;
            }
            if(fwAddress().isEmpty()){listBuds();toast(AppText.t("Select paired earbuds.","Pasirinkite susietas ausines."));return;}
            try{FirmwareService.request(this,fwAddress(),false,false,"",stockMode);updateSetup();}
            catch(Exception e){toast(safe(e));}
        });
        add(box,fwCheck,12);
        add(content,text(AppText.t("End calls, pause music and turn off the floating call button. Charge each earbud to at least 50% and your phone to 30%. Keep the devices close together and Bluetooth on.","Baikite pokalbį, sustabdykite muziką ir išjunkite skambučio mygtuką. Kiekviena ausinė turi būti įkrauta bent 50 %, telefonas – 30 %. Laikykite įrenginius greta ir neišjunkite Bluetooth."),14,MUTED),16);
        LinearLayout risk=card(16);risk.setBackground(shape(0xff381f23,18));
        risk.addView(bold(AppText.t("Risk of permanent damage","Negrįžtamo gedimo rizika"),17,RED));
        add(risk,text(stockMode?AppText.t("This experimental process installs the original Samsung firmware. One or both earbuds could stop working or suffer irreparable damage. This cannot repair unresponsive earbuds.","Originalus Samsung paketas diegiamas eksperimentiniu būdu. Viena arba abi ausinės gali nebeveikti ar būti nepataisomai sugadintos. Sugedusių ausinių šiuo būdu atgaivinti negalima."):AppText.t("This is unofficial, experimental firmware. One or both earbuds could lose features, malfunction or suffer irreparable damage. Recovery is unverified.","Tai neoficiali, eksperimentinė programinė įranga. Viena arba abi ausinės gali prarasti funkcijas, sugesti ar tapti nepataisomos. Atkūrimas nepatvirtintas."),14,TEXT),6);
        String action=stockMode?AppText.t("Review restore","Peržiūrėti atkūrimą"):AppText.t("Review and install R018","Peržiūrėti ir diegti R018");
        fwInstall=button(action,this::confirmFirmware,false);
        paintButton(fwInstall,action,"download",RED);add(content,fwInstall,14);
        updateSetup();
    }
    private void confirmFirmware(){
        String mac=fwAddress();
        if(!FirmwareService.ready(mac,stockMode))return;
        final boolean restore=stockMode;
        String token=restore?"STOCK":"R018";
        LinearLayout form=column();form.setPadding(dp(20),dp(10),dp(20),0);
        form.addView(text("Galaxy Buds4 Pro · "+mac+"\n"+(restore?"R018 → Samsung "+R018Update.BASE:R018Update.BASE+" → R018"),14,ACCENT));
        add(form,text(restore?AppText.t("Restoring Samsung firmware removes R018 and Buds call recording. Saved recordings stay on your phone. One or both earbuds could suffer irreparable damage. You cannot stop the transfer once it begins.","Bus pašalinta R018 ir jos skambučių įrašymo funkcija. Esami įrašai liks telefone. Atkūrimas gali nepataisomai sugadinti vieną arba abi ausines. Pradėjus perdavimo sustabdyti negalėsite."):AppText.t("This unofficial update can permanently damage one or both earbuds. Recovery is not guaranteed. You cannot stop the transfer once it begins.","Neoficialus naujinimas gali negrįžtamai sugadinti vieną ar abi ausines. Atkūrimas negarantuojamas. Pradėjus perdavimo sustabdyti negalėsite."),15,TEXT),10);
        CheckBox accept=new CheckBox(this);
        accept.setText(AppText.t("I own these earbuds. I understand the risks and accept full responsibility for any malfunction or damage, including irreparable damage.","Tai mano ausinės. Suprantu riziką ir prisiimu visą atsakomybę už galimus gedimus, įskaitant nepataisomą žalą."));
        accept.setSaveEnabled(false);add(form,accept,10);
        EditText code=field(AppText.t("Type ","Įveskite ")+token,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        code.setSaveEnabled(false);add(form,code,12);
        ScrollView body=new ScrollView(this);body.addView(form);
        AlertDialog confirm=new AlertDialog.Builder(this).setTitle(restore?AppText.t("Restore Samsung firmware?","Atkurti Samsung programinę įrangą?"):AppText.t("Install R018?","Diegti R018?")).setView(body)
            .setNegativeButton(AppText.t("Cancel","Atšaukti"),null).setPositiveButton(restore?AppText.t("Restore","Atkurti"):AppText.t("Install R018","Diegti R018"),(dialog,which)->{
                try{
                    Checks.require(restore==stockMode&&mac.equals(fwAddress())&&page==SETUP,AppText.t("Your selection changed.","Pasirinkimas pasikeitė."));
                    FirmwareService.request(this,mac,true,accept.isChecked(),code.getText().toString(),restore);
                    updateSetup();
                }catch(Exception e){toast(safe(e));}
            }).show();
        Button install=confirm.getButton(AlertDialog.BUTTON_POSITIVE);install.setEnabled(false);
        Runnable gate=()->{
            boolean ok=accept.isChecked()&&token.equals(code.getText().toString())&&FirmwareService.ready(mac,stockMode);
            install.setEnabled(ok);install.setTextColor(ok?RED:MUTED);
        };
        accept.setOnCheckedChangeListener((v,on)->gate.run());
        code.addTextChangedListener(new Change(){public void onTextChanged(CharSequence s,int a,int b,int c){gate.run();}});
    }
    private void languageDialog(){
        String[] languages={"English","Lietuvių"};
        new AlertDialog.Builder(this).setTitle(AppText.t("App language","Programėlės kalba"))
            .setSingleChoiceItems(languages,AppText.lithuanian()?1:0,(dialog,index)->{
                dialog.dismiss();
                if((index==1)==AppText.lithuanian())return;
                String code=index==1?"lt":"en";
                prefs.edit().putString("language",code).apply();
                AppText.androidLanguage(code);
                CallButtonService.refreshLanguage();
                showPage(SET);
            }).setNegativeButton(AppText.t("Cancel","Atšaukti"),null).show();
    }
    private void settings(){
        header(AppText.t("Settings","Nustatymai"),false);
        item(card(2),"language",AppText.t("App language","Programėlės kalba"),AppText.t("English","Lietuvių"),this::languageDialog);
        section(AppText.t("Earbuds","Ausinės"));
        LinearLayout box=card(12);buds=new Spinner(this);buds.setMinimumHeight(dp(52));box.addView(buds);
        divider(box);box.addView(link(AppText.t("Refresh device list","Atnaujinti ausinių sąrašą"),this::listBuds));
        box.addView(link(AppText.t("Check earbud status","Skaityti ausinių būseną"),this::probe));
        deviceStatus.setMinHeight(0);box.addView(deviceStatus);
        LinearLayout updates=card(2);
        item(updates,"download",AppText.t("Firmware update","Ausinių naujinimas"),AppText.t("First-time installation · R018","Pirmasis diegimas · R018"),()->{stockMode=false;showPage(SETUP);});
        divider(updates);
        item(updates,"back",AppText.t("Restore Samsung firmware","Atkurti Samsung programinę įrangą"),AppText.t("Return from R018 to Samsung AZD2","Grįžti iš R018 į Samsung AZD2"),()->{stockMode=true;showPage(SETUP);});
        section(AppText.t("Recording","Įrašymas"));
        LinearLayout controls=card(2);
        overlayText=item(controls,"toggle",AppText.t("Floating call button","Skambučio mygtukas"),AppText.t("Show during Buds calls","Rodyti per pokalbį su Buds"),this::toggleOverlay);
        divider(controls);item(controls,"clock",AppText.t("How do I record a call?","Kaip įrašyti skambutį?"),null,()->new AlertDialog.Builder(this).setTitle(AppText.t("Call recording","Skambučio įrašymas"))
            .setMessage(AppText.t("Get everyone’s consent. Tap “Record a call” on Home. When you see “Earbuds ready”, place a call through your Buds within 5 minutes. Audio held briefly in memory is discarded if the call isn’t confirmed. Recording stops when call audio disconnects or 4 hours after preparation.\n\nUse the floating call button to record part of a call. Green means the connection is ready. Recording starts only when you tap.","Gaukite visų dalyvių sutikimą. Pradžios ekrane spauskite „Įrašyti skambutį“. Sulaukę „Ausinės paruoštos“ per 5 min. skambinkite per Buds. Trumpai atmintyje laikomas nepatvirtintas garsas išmetamas, jei skambutis neprasideda. Įrašymas sustos atsijungus pokalbio garsui arba po 4 val. nuo paruošimo.\n\nSlankusis mygtukas leidžia įrašyti pokalbio dalį. Žalia spalva rodo, kad ryšys paruoštas. Įrašoma tik paspaudus."))
            .setPositiveButton(AppText.t("OK","Gerai"),null).show());
        divider(controls);item(controls,"forge",AppText.t("Forge account","Forge paskyra"),account==null?AppText.t("Sign in to MindyLink","Prisijungti prie MindyLink"):AppText.t("Manage account","Tvarkyti paskyrą"),()->showPage(FORGE));
        section(AppText.t("App","Programa"));
        item(card(2),"settings",AppText.t("Diagnostics","Diagnostika"),AppText.t("Advanced tests and logs","Išplėstiniai bandymai ir žurnalai"),()->showPage(LAB));
        add(content,text("Mindy Buds  ·  "+versionName()+"",13,MUTED),16);
    }
    private boolean selecting,deleting;
    private final Set<String> marked=new HashSet<>();
    private TextView removeMarked,removeAll;
    private void updateRemoval(){
        if(!selecting||removeMarked==null)return;
        removeMarked.setText(AppText.t("Delete selected (","Ištrinti pasirinktus (")+marked.size()+")");
        removeMarked.setEnabled(!marked.isEmpty()&&!deleting);
        removeMarked.setTextColor(marked.isEmpty()?MUTED:RED);
        removeAll.setEnabled(!deleting);
    }
    private void confirmRemoval(boolean all){
        if(deleting||!selecting||page!=LIB||choosing||task!=null&&!task.isDone())return;
        ArrayList<RecordingLibrary.Recording> snapshot=new ArrayList<>();
        try{
            for(RecordingLibrary.Recording r:library.list())if(all||marked.contains(r.id))snapshot.add(r);
        }catch(Exception e){toast(AppText.t("Couldn’t read the library.","Nepavyko perskaityti bibliotekos."));return;}
        if(snapshot.isEmpty()){toast(AppText.t("There are no recordings to delete.","Nėra įrašų, kuriuos galima ištrinti."));return;}
        StringBuilder message=new StringBuilder();
        if(all)message.append(AppText.t("All recordings in the library will be deleted, including favorites and items hidden by filters.","Bus ištrinti visi bibliotekos įrašai, įskaitant mėgstamiausius ir paslėptus paieškos filtrais."));
        else{
            for(int i=0;i<Math.min(4,snapshot.size());i++)message.append("• ").append(title(snapshot.get(i))).append("\n");
            if(snapshot.size()>4)message.append(AppText.t("… and ","… ir dar ")).append(snapshot.size()-4);
        }
        message.append(AppText.t("\n\nThis removes the recordings, associated audio files and local transcripts from your phone. Forge copies and exported files stay intact. This can’t be undone.","\n\nIš telefono bus pašalinti įrašai, susieti garso failai ir vietinės transkriptų kopijos. Forge kopijos ir eksportuoti failai liks. Šio veiksmo atšaukti negalėsite."));
        AlertDialog dialog=new AlertDialog.Builder(this)
            .setTitle((all?AppText.t("Delete all recordings","Ištrinti visus įrašus"):AppText.t("Delete selected recordings","Ištrinti pasirinktus įrašus"))+" ("+snapshot.size()+")?")
            .setMessage(message.toString()).setNegativeButton(AppText.t("Cancel","Atšaukti"),null)
            .setPositiveButton(all?AppText.t("Delete all","Ištrinti visus"):AppText.t("Delete","Ištrinti"),(d,w)->removeConfirmed(snapshot)).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
    }
    private void removeConfirmed(ArrayList<RecordingLibrary.Recording> snapshot){
        if(deleting||page!=LIB||!selecting||choosing||task!=null&&!task.isDone())return;
        deleting=true;stopPlayer();updateRemoval();
        status.setText(AppText.t("Deleting recordings…","Trinami įrašai…"));
        work.execute(()->{
            Set<String> removed=new HashSet<>();
            boolean failed=false;
            try{
                File sessions=getExternalFilesDir("call-audio");
                Checks.require(sessions!=null,AppText.t("Storage unavailable.","Nepasiekiama saugykla."));
                removed.addAll(RecordingRemoval.remove(library,sessions,snapshot));
            }catch(Exception e){
                failed=true;
                try{
                    Set<String> remaining=new HashSet<>();
                    for(RecordingLibrary.Recording r:library.list())remaining.add(r.id);
                    for(RecordingLibrary.Recording r:snapshot)if(!remaining.contains(r.id))removed.add(r.id);
                }catch(Exception ignored){}
            }
            SharedPreferences.Editor change=prefs.edit();
            for(String id:removed)change.remove("star"+id).remove("name"+id);
            change.apply();
            final boolean problem=failed;
            main.post(()->{
                if(destroyed)return;
                deleting=false;
                if(selected!=null&&removed.contains(selected.id))selected=null;
                if(exporting!=null&&removed.contains(exporting.id))exporting=null;
                selecting=false;marked.clear();showPage(LIB);
                toast(problem?AppText.t("Some files could not be deleted. Check your library.","Nepavyko ištrinti visų pasirinktų failų. Patikrinkite biblioteką."):AppText.t("Recordings deleted · ","Ištrinta įrašų · ")+removed.size());
            });
        });
    }
    private void recordsPage(){
        LinearLayout h=header(choosing?AppText.t("Choose a recording","Pasirinkite įrašą"):AppText.t("Recordings","Įrašai"),choosing);
        if(!choosing)h.addView(link(selecting?AppText.t("Cancel","Atšaukti"):AppText.t("Select","Pasirinkti"),()->{
            if(deleting)return;
            selecting=!selecting;marked.clear();showPage(LIB);
        }));
        if(!selecting)h.addView(tool("plus",AppText.t("Import WAV","Importuoti WAV"),ACCENT,()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("audio/*").addCategory(Intent.CATEGORY_OPENABLE),101)));
        LinearLayout search=row();search.setBackground(shape(CARD,17));search.setPadding(dp(14),0,0,0);
        search.addView(icon("search",MUTED,20));
        EditText filter=field(AppText.t("Search recordings","Ieškoti įrašų"),InputType.TYPE_CLASS_TEXT);
        filter.setBackgroundColor(Color.TRANSPARENT);filter.setText(query);flex(search,filter);
        search.addView(tool("star",AppText.t("Favorites only","Tik mėgstamiausi"),starOnly?ACCENT:MUTED,()->{starOnly=!starOnly;showPage(LIB);}));
        add(content,search,16);
        filter.addTextChangedListener(new Change(){public void onTextChanged(CharSequence s,int a,int b,int c){query=s.toString();renderRecords();}});
        if(selecting){
            LinearLayout actions=row();
            removeMarked=link("",()->confirmRemoval(false));
            removeAll=link(AppText.t("Delete all","Ištrinti visus"),()->confirmRemoval(true));
            removeAll.setTextColor(RED);
            flex(actions,removeMarked);actions.addView(removeAll);add(content,actions,8);
            updateRemoval();
        }
        recordList=column();add(content,recordList,12);renderRecords();
    }
    private boolean favorite(RecordingLibrary.Recording r){return prefs.getBoolean("star"+r.id,false);}
    private String title(RecordingLibrary.Recording r){
        String original=r.label.contains(" · skambutis")&&r.label.startsWith("Buds R")?
            (r.label.contains("(dalis)")?AppText.t("Call segment","Skambučio dalis"):AppText.t("Call","Skambutis"))+" · "+date(r,"HH:mm:ss"):r.label;
        if("imported-bca".equals(r.origin)&&r.label.startsWith("Buds ")){
            if(r.label.contains("skambučio bandymas"))original=AppText.t("Call test","Skambučio bandymas")+" · "+date(r,"HH:mm:ss");
            if(r.label.contains("RAM bandymas"))original=AppText.t("RAM test","RAM bandymas")+" · "+date(r,"HH:mm:ss");
        }
        return prefs.getString("name"+r.id,original);
    }
    private String date(RecordingLibrary.Recording r,String fmt){return new SimpleDateFormat(fmt,Locale.ROOT).format(new Date(r.createdAt));}
    private String meta(RecordingLibrary.Recording r){
        return date(r,"yyyy-MM-dd")+(r.partial?AppText.t("  ·  Audio gaps","  ·  Garso tarpai"):r.label.contains("tikrinti")?AppText.t("  ·  Check duration","  ·  Patikrinkite trukmę"):r.label.contains("nepilnas")?AppText.t("  ·  Partial","  ·  Dalinis"):r.origin.equals("imported-wav")?"  ·  WAV":"  ·  Buds");
    }
    private void renderRecords(){
        if(recordList==null)return;
        recordList.removeAllViews();
        try{
            int count=0;
            for(RecordingLibrary.Recording r:library.list()){
                if(page==LIB&&((starOnly&&!favorite(r))||!(title(r)+" "+meta(r)).toLowerCase(Locale.ROOT).contains(query.trim().toLowerCase(Locale.ROOT))))continue;
                if(count++==3&&page==HOME)break;
                LinearLayout row=row();row.setPadding(dp(12),dp(13),dp(10),dp(13));row.setBackground(shape(CARD,18));
                ImageView img=icon(favorite(r)?"star":r.origin.equals("imported-wav")?"brand":"call",ACCENT,40);
                img.setBackground(shape(SOFT,20));img.setPadding(dp(10),dp(10),dp(10),dp(10));if(!selecting)row.addView(img);
                if(selecting){
                    CheckBox box=new CheckBox(this);
                    box.setChecked(marked.contains(r.id));box.setContentDescription(title(r));
                    box.setOnCheckedChangeListener((v,on)->{
                        if(on)marked.add(r.id);else marked.remove(r.id);
                        row.setBackground(shape(on?SOFT:CARD,18));updateRemoval();
                    });
                    row.setBackground(shape(box.isChecked()?SOFT:CARD,18));row.addView(box);
                    hit(row,box::toggle);
                }
                LinearLayout info=column();info.setPadding(dp(12),0,dp(6),0);
                TextView name=bold(title(r),15,TEXT);name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);info.addView(name);
                info.addView(text(meta(r),12,MUTED));flex(row,info);
                row.addView(bold(duration(r.seconds()),14,TEXT));if(!selecting)row.addView(icon("right",MUTED,18));
                if(!selecting)hit(row,()->{selected=r;returnPage=page;showPage(choosing?FORGE:DETAIL);});add(recordList,row,8);
            }
            if(count==0)add(recordList,text(page==LIB&&(starOnly||!query.isEmpty())?AppText.t("No matching recordings.","Atitinkančių įrašų nėra."):AppText.t("Your call recordings will appear here. You can also import WAV files in Recordings.","Čia rasite skambučių įrašus. WAV failus galite importuoti skiltyje „Įrašai“."),15,MUTED),18);
        }catch(Exception e){status.setText(AppText.t("Couldn’t read the library.","Nepavyko perskaityti bibliotekos."));}
    }
    private void detail(){
        RecordingLibrary.Recording r=selected;
        LinearLayout h=header(AppText.t("Recording","Įrašas"),true);
        h.addView(tool("star",AppText.t("Favorites","Mėgstamiausi"),favorite(r)?ACCENT:MUTED,()->{prefs.edit().putBoolean("star"+r.id,!favorite(r)).apply();showPage(DETAIL);}));
        h.addView(tool("edit",AppText.t("Rename","Pervadinti"),TEXT,()->{
            EditText input=field(AppText.t("Name","Pavadinimas"),InputType.TYPE_CLASS_TEXT);input.setText(title(r));input.selectAll();
            new AlertDialog.Builder(this).setTitle(AppText.t("Rename recording","Pervadinti įrašą")).setView(input).setNegativeButton(AppText.t("Cancel","Atšaukti"),null)
                .setPositiveButton(AppText.t("Save","Išsaugoti"),(d,w)->{
                    String name=input.getText().toString().trim();
                    if(name.isEmpty()||name.length()>120){toast(AppText.t("Enter 1 to 120 characters.","Įveskite nuo 1 iki 120 ženklų."));return;}
                    prefs.edit().putString("name"+r.id,name).apply();showPage(DETAIL);
                }).show();
        }));
        add(content,bold(title(r),25,TEXT),18);content.addView(text(meta(r)+"  ·  "+r.sourceRate+" Hz  ·  "+(r.sourceChannels==2?"Stereo":"Mono"),13,MUTED));
        LinearLayout box=card(17);
        TrackView track=new TrackView(this,r.playback,work);box.addView(track,new LinearLayout.LayoutParams(-1,dp(96)));
        seek=new SeekBar(this);seek.setMax((int)(r.seconds()*1000));seek.setMinimumHeight(dp(44));box.addView(seek);
        clockText=text("0:00",13,MUTED);LinearLayout times=row();flex(times,clockText);times.addView(text(duration(r.seconds()),13,MUTED));box.addView(times);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){if(playerReady)player.seekTo(s.getProgress());}
            public void onProgressChanged(SeekBar s,int val,boolean user){track.position(val/(float)Math.max(1,s.getMax()));if(user)clockText.setText(duration(val/1000.0));}
        });
        LinearLayout buttons=row();buttons.setGravity(Gravity.CENTER);
        flex(buttons,link("−10 s",()->skip(-10000)));
        playIcon=tool("play",AppText.t("Play","Klausyti"),INK,this::play);playIcon.setBackground(shape(ACCENT,40));
        buttons.addView(playIcon,new LinearLayout.LayoutParams(dp(62),dp(62)));flex(buttons,link("+10 s",()->skip(10000)));box.addView(buttons);
        add(content,primary(AppText.t("Send to Forge","Perkelti į Forge"),"forge",()->showPage(FORGE)),20);
        item(card(2),"download",AppText.t("Export original","Eksportuoti originalą"),"WAV  ·  "+duration(r.seconds()),this::exportWav);
        if(r.partial)add(content,text(AppText.t("This recording has gaps.","Įraše yra garso tarpų."),14,RED),12);
        else if(r.label.contains("tikrinti"))add(content,text(AppText.t("Check the beginning and end of the recording.","Patikrinkite įrašo pradžią ir pabaigą."),14,MUTED),12);
    }
    private void skip(int delta){
        seek.setProgress(Math.min(seek.getMax(),Math.max(0,seek.getProgress()+delta)));
        clockText.setText(duration(seek.getProgress()/1000.0));if(playerReady)player.seekTo(seek.getProgress());
    }
    private void playing(boolean on){
        if(playIcon!=null){playIcon.setImageDrawable(glyph(on?"pause":"play",INK,26));playIcon.setContentDescription(on?AppText.t("Pause","Pristabdyti"):AppText.t("Play","Klausyti"));}
        main.removeCallbacks(ticker);if(on)main.post(ticker);
    }
    private void play(){
        try{
            if(player!=null){
                if(!playerReady)return;
                if(player.isPlaying()){player.pause();playing(false);}else{player.start();playing(true);}return;
            }
            player=new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            player.setDataSource(selected.playback.getAbsolutePath());
            player.setOnPreparedListener(p->{if(p!=player)return;playerReady=true;p.seekTo(seek.getProgress());p.start();playing(true);});
            player.setOnCompletionListener(p->{stopPlayer();seek.setProgress(0);clockText.setText("0:00");});
            player.setOnErrorListener((p,w,e)->{stopPlayer();toast(AppText.t("Couldn’t play the recording.","Nepavyko paleisti įrašo."));return true;});
            player.prepareAsync();
        }catch(Exception e){stopPlayer();toast(AppText.t("Couldn’t play the recording.","Nepavyko paleisti įrašo."));}
    }
    private void stopPlayer(){playing(false);playerReady=false;if(player!=null){player.release();player=null;}}
    private void forge(){
        header("Forge",false);
        content.addView(text(AppText.t("Send a copy to an approved computer and receive a transcript.","Siųskite įrašo kopiją į patvirtintą kompiuterį ir gaukite transkriptą."),15,MUTED));
        item(card(3),"brand",selected==null?AppText.t("Choose recording","Pasirinkti įrašą"):title(selected),selected==null?AppText.t("Open library","Atverti biblioteką"):duration(selected.seconds())+AppText.t("  ·  Change recording","  ·  Keisti įrašą"),()->{query="";starOnly=false;choosing=true;showPage(LIB);});
        accountStatus=text(account==null?AppText.t("Sign in with the MindyLink account you use for Forge.","Prisijunkite su Forge naudojama MindyLink paskyra."):AppText.t("Signed in · ","Prisijungta · ")+account.email,14,MUTED);
        if(account==null){
            section(AppText.t("MindyLink account","MindyLink paskyra"));
            LinearLayout box=card(16);box.addView(accountStatus);
            server=field(AppText.t("https://mindylink-server","https://MindyLink-serveris"),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
            email=field(AppText.t("Email","El. paštas"),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
            password=field(AppText.t("Password","Slaptažodis"),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            password.setSaveEnabled(false);
            for(EditText f:new EditText[]{server,email,password})add(box,f,10);
            add(box,primary(AppText.t("Sign in","Prisijungti"),"forge",this::login),14);
            add(content,text(AppText.t("Approve your phone in Forge after you sign in for the first time. Your password isn’t saved.","Pirmą kartą prisijungę patvirtinkite telefoną Forge kompiuteryje. Slaptažodis nesaugomas."),13,MUTED),14);
            return;
        }
        section(AppText.t("Destination","Paskirtis"));
        LinearLayout box=card(15);
        hosts=new Spinner(this);hosts.setMinimumHeight(dp(48));setHosts();box.addView(hosts);
        box.addView(link(AppText.t("Refresh computers","Atnaujinti kompiuterių sąrašą"),this::loadHosts));
        divider(box);add(box,text(AppText.t("Recording type","Įrašo tipas"),13,MUTED),10);
        kind=new Spinner(this);kind.setMinimumHeight(dp(48));kind.setAdapter(adapter(Arrays.asList(AppText.t("Call","Skambutis"),AppText.t("Meeting","Susitikimas"))));box.addView(kind);
        add(content,text(AppText.t("Forge receives a 16 kHz mono copy. The original stays on your phone. Keep the app open during the transfer.","Siunčiama 16 kHz mono kopija. Originalas lieka telefone. Siuntimo metu laikykite programą atvertą."),14,MUTED),16);
        add(content,primary(AppText.t("Send / resume in Forge","Siųsti / tęsti Forge"),"forge",this::confirmSend),12);
        transcript=text("",15,TEXT);transcript.setTextIsSelectable(true);add(content,transcript,10);
        add(content,accountStatus,18);content.addView(link(AppText.t("Sign out","Atsijungti"),this::logout));
    }
    private void confirmSend(){
        if(selected==null){toast(AppText.t("Choose a recording.","Pasirinkite įrašą."));return;}
        int n=hosts.getSelectedItemPosition();
        if(n<0||n>=hostRows.size()){loadHosts();return;}
        new AlertDialog.Builder(this).setTitle(AppText.t("Send to Forge?","Siųsti į Forge?")).setMessage(title(selected)+"  ·  "+duration(selected.seconds())+"\\n"+hostRows.get(n).name+"  ·  "+kind.getSelectedItem())
            .setNegativeButton(AppText.t("Cancel","Atšaukti"),null).setPositiveButton(AppText.t("Send","Siųsti"),(d,w)->send()).show();
    }
    private void lab(){
        header(AppText.t("Diagnostics","Diagnostika"),true);
        buds=new Spinner(this);content.addView(buds);
        deviceStatus.setText(probeResult());content.addView(deviceStatus);
        content.addView(button(AppText.t("Stop","Stabdyti"),this::stopCapture,false));
        content.addView(text(AppText.t("Call recording test","Skambučio įrašymo bandymas"),20,TEXT));
        content.addView(text(AppText.t("Records both sides of the call. Start the test, wait for the ready message and call through your Buds. Find the 5-second clip in Recordings.","Įrašomos abi skambučio pusės. Pradėkite bandymą, palaukite „paruošta“, tada skambinkite per Buds. Bus įrašytos 5 sekundės, jas rasite skiltyje „Įrašai“."),14,MUTED));
        content.addView(button(AppText.t("Record 5 seconds","Įrašyti 5 s skambučio"),()->startExperiment(BudsProbeService.CAPTURE_R008),true));
        content.addView(text(AppText.t("Earbud memory · 2 seconds","Laikina ausinių atmintis · 2 s"),20,TEXT));
        content.addView(text(AppText.t("This test saves audio in earbud memory while your call continues. Download the clip below before restarting the earbuds or letting the battery run out. Requires firmware with RAM test support.","Atskiras RAM bandymas: papildomas įrašo srautas tuo metu nesiunčiamas į telefoną. Įprastas skambutis tęsiasi. Įrašą parsisiųskite žemiau esančiu mygtuku. Ausinių perkrovimas ar išsikrovimas įrašą ištrina. Reikia RAM bandymui paruoštos pataisos."),14,MUTED));
        content.addView(button(AppText.t("Record 2 seconds to RAM","Įrašyti 2 s į ausinių RAM"),()->startExperiment(BudsProbeService.STORE_ARM),true));
        content.addView(button(AppText.t("Download RAM test","Parsisiųsti RAM bandymą"),()->startExperiment(BudsProbeService.STORE_DOWNLOAD),true));
        content.addView(button(AppText.t("Archive completed RAM test marker","Archyvuoti užbaigto RAM bandymo žymą"),this::archiveFinishedRam,false));
        content.addView(text(AppText.t("Connection diagnostics · no audio","Būsenų diagnostika · be garso įrašo"),20,TEXT));
        content.addView(text(AppText.t("This test saves only a device status log. No audio is recorded.\n\nConnect your Buds to this phone. Start the test and wait for “Connection ready” before placing a call. Monitoring runs for up to 120 seconds during the call.","Šis bandymas garso neįrašo. Jam pasibaigus perklausomo įrašo nebus; bus išsaugotas tik ausinių būsenų žurnalas.\n\nPrijunkite Buds prie šio telefono. Pradėkite bandymą ir palaukite „Ryšys paruoštas“. Tuomet skambinkite pasirinktam bandymo dalyviui. Stebėjimas truks iki 120 sekundžių ir veiks skambučio ekrane."),14,MUTED));
        content.addView(button(AppText.t("Monitor call status · 120 seconds","Stebėti skambučio būsenas · 120 s"),this::startCallProbe,true));
        content.addView(button(AppText.t("Show diagnostic results","Rodyti diagnostikos rezultatą"),()->deviceStatus.setText(probeResult()),false));
        content.addView(button(AppText.t("Export status log","Eksportuoti būsenų žurnalą"),this::exportDiagnostics,true));
        if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED)listBuds();
    }
    private String probeResult(){
        if(BudsProbeService.running)return BudsProbeService.statusLine;
        String capture=getSharedPreferences("call-probe",MODE_PRIVATE).getString("last_capture_status","");if(!capture.isEmpty()){
            if(capture.equals("Įrašas išsaugotas. Jį rasite skiltyje „Įrašai“.")||capture.equals("Recording saved. Find it in Recordings."))
                return AppText.t("Recording saved. Find it in Recordings.","Įrašas išsaugotas. Jį rasite skiltyje „Įrašai“.");
            return capture;
        }
        String result=getSharedPreferences("call-probe",MODE_PRIVATE).getString("last_status",AppText.t("Diagnostics haven’t started yet.","Būsenų diagnostika dar nepradėta."));
        return result.contains(AppText.t("No audio recording was created.","Garso įrašas nesukurtas."))?result:AppText.t("No audio recording was created.\n","Garso įrašas nesukurtas.\n")+result;
    }
    private void listBuds(){
        if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},201);return;}
        try{ BluetoothManager manager=getSystemService(BluetoothManager.class); BluetoothAdapter adapter=manager==null?null:manager.getAdapter();Checks.require(adapter!=null&&adapter.isEnabled(),AppText.t("Turn on Bluetooth in phone settings.","Įjunkite Bluetooth telefono nustatymuose."));
            budRows.clear();for(BluetoothDevice d:adapter.getBondedDevices())if(d.getName()!=null&&d.getName().toLowerCase(Locale.ROOT).contains("buds"))budRows.add(d);
            budRows.sort(java.util.Comparator.comparingInt(d->"02:00:00:00:00:01".equals(d.getAddress())?0:BudsProbeService.supported(d.getAddress())?1:2));
            java.util.List<String> names=new ArrayList<>();for(BluetoothDevice d:budRows)names.add(page==HOME?d.getName():d.getName()+" · "+d.getAddress().substring(12));
            if(names.isEmpty())names.add(AppText.t("Choose earbuds","Pasirinkite ausines"));
            buds.setAdapter(adapter(names));
            for(int i=0;i<budRows.size();i++)if(budRows.get(i).getAddress().equals(prefs.getString("buds","")))buds.setSelection(i);
            buds.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onNothingSelected(AdapterView<?> v){}
                public void onItemSelected(AdapterView<?> v,View child,int i,long id){
                    if(v==buds&&i<budRows.size())prefs.edit().putString("buds",budRows.get(i).getAddress()).apply();
                }
            });
             if(budRows.isEmpty())deviceStatus.setText(AppText.t("No paired Buds. Pair your earbuds in Bluetooth settings.","Nėra susietų Buds. Susiekite ausines telefono Bluetooth nustatymuose."));
        }catch(Exception e){toast(safe(e));}
    }
    private String notificationAction;
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] result){super.onRequestPermissionsResult(request,permissions,result);if(request==201&&result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED&&(page==SET||page==HOME||page==LAB||page==SETUP))listBuds();if(request==202&&result.length>0&&result[0]==PackageManager.PERMISSION_GRANTED&&(page==SET||page==HOME||page==LAB||page==SETUP))startExperiment(notificationAction);}
    private void probe(){
        if(FirmwareService.busy){toast(AppText.t("Wait for the update to finish.","Palaukite, kol baigsis naujinimas."));return;}
        if(BudsProbeService.running){toast(AppText.t("A call test is already reading earbud status.","Skambučio bandymas jau skaito ausinių būsenas."));return;}
        probeUiSince=0;
        if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){listBuds();return;}int index=buds.getSelectedItemPosition();if(index<0||index>=budRows.size()){toast(AppText.t("Select paired earbuds.","Pasirinkite susietas ausines."));return;}BluetoothDevice target=budRows.get(index);
        begin(AppText.t("Reading earbud status…","Skaitoma ausinių būsena…"),epoch->{BluetoothSocket local=target.createRfcommSocketToServiceRecord(BudsWire.SMEP);socket=local;Timer deadline=new Timer("Buds-Bluetooth-timeout",true);deadline.schedule(new TimerTask(){@Override public void run(){try{local.close();}catch(IOException ignored){}}},18000);
            try{local.connect();Checks.cancelled();local.getOutputStream().write(BudsWire.readStates());BudsWire.Status result=BudsWire.read(local.getInputStream());ui(epoch,()->deviceStatus.setText(result.describe()));}
            finally{deadline.cancel();local.close();if(socket==local)socket=null;}
        });
    }
    private void startCallProbe(){startExperiment(null);}
    private void archiveFinishedRam(){
        if(BudsProbeService.running){toast(AppText.t("Finish the current test first.","Pirmiausia užbaikite vykstantį bandymą."));return;}
        try{
            StoredCapture stored=BudsProbeService.pendingStored(this);
            if(stored==null){toast(AppText.t("No RAM test pending.","Laukiančio RAM bandymo nėra."));return;}
            Checks.require(!stored.startSent()||stored.deviceAck(),AppText.t("An undownloaded recording may still be on your Buds. Download it first.","Ausinėse dar gali būti neparsisiųstas įrašas. Pirmiausia rinkitės parsisiuntimą."));
            Checks.require(getSharedPreferences("call-probe",MODE_PRIVATE).edit().remove("pending_store").commit(),AppText.t("Couldn’t archive the marker.","Nepavyko archyvuoti žymos."));
            deviceStatus.setText(AppText.t("Test marker archived. Downloaded recordings stay on your phone. You can start another RAM test.","Užbaigto bandymo žyma archyvuota. Jau parsisiųsti duomenys liko telefone; galima pradėti naują RAM bandymą."));
        }catch(Exception e){toast(safe(e));}
    }
    private void startExperiment(String action){
        if(FirmwareService.busy){toast(AppText.t("Wait for the update to finish.","Palaukite, kol baigsis naujinimas."));return;}
        if(BudsProbeService.running){toast(AppText.t("A test is already running.","Bandymas jau vyksta."));return;}
        if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){listBuds();return;}
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){notificationAction=action;requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},202);return;}
        int index=buds.getSelectedItemPosition();if(index<0||index>=budRows.size()){toast(AppText.t("Select paired earbuds.","Pasirinkite susietas ausines."));return;}
        if(action!=null&&!FirmwareService.usable(this,budRows.get(index).getAddress())){
            stockMode=false;showPage(SETUP);toast(AppText.t("Check that R018 is installed first.","Pirmiausia patikrinkite, ar įdiegta R018."));return;
        }
        if(CallButtonService.ENABLE.equals(action)){
            if(!android.provider.Settings.canDrawOverlays(this)){
                toast(AppText.t("Allow Mindy Buds to appear on top, then tap the button again.","Leiskite rodyti virš kitų programų ir dar kartą spauskite mygtuką."));
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));
                return;
            }
            startForegroundService(new Intent(this,CallButtonService.class).setAction(action).putExtra("address",budRows.get(index).getAddress()));
            toast(AppText.t("The button will appear during Buds calls.","Mygtukas bus rodomas per Buds skambučius."));
            return;
        }
        try{probeUiSince=SystemClock.elapsedRealtime();startForegroundService(new Intent(this,BudsProbeService.class).setAction(action).putExtra("address",budRows.get(index).getAddress()));deviceStatus.setText(AppText.t("Connecting. Wait before calling.","Jungiamasi. Skambučio dar nepradėkite."));}
        catch(Exception e){probeUiSince=0;deviceStatus.setText(safe(e));toast(safe(e));}
    }
    private void exportDiagnostics(){
        try{exportingDiagnostics=BudsProbeService.latestReport(this);startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,exportingDiagnostics.getName()),103);}
        catch(Exception e){toast(safe(e));}
    }
    private void login(){String url=server.getText().toString(),mail=email.getText().toString();char[] secret=password.getText().toString().toCharArray();password.setText("");
        begin(AppText.t("Connecting to MindyLink…","Jungiamasi prie MindyLink…"),epoch->{MindyLinkClient.Account logged;try(MindyLinkClient.LoginAttempt attempt=new MindyLinkClient.LoginAttempt()){loginAttempt=attempt;logged=attempt.login(url,mail,secret,identity(),true);}finally{loginAttempt=null;Arrays.fill(secret,'\0');}
            try{Checks.cancelled();vault.save(logged);}catch(Exception e){logged.destroy();throw e;}ui(epoch,()->{if(account!=null)account.destroy();account=logged;hostRows.clear();showPage(FORGE);status.setText(AppText.t("Approve this device in Forge, then refresh the computer list.","Patvirtinkite įrenginį Forge, tada atnaujinkite PC sąrašą."));});});}
    private String identity()throws Exception{File f=new File(getNoBackupFilesDir(),"device-id.txt");if(f.isFile())return Checks.id(new String(java.nio.file.Files.readAllBytes(f.toPath()),StandardCharsets.US_ASCII));String id=UUID.randomUUID().toString();Checks.atomicBytes(f,id.getBytes(StandardCharsets.US_ASCII));return id;}
    private void logout(){begin(AppText.t("Signing out…","Atsijungiama…"),epoch->{vault.clear();ui(epoch,()->{if(account!=null)account.destroy();account=null;hostRows.clear();showPage(FORGE);});});}
    private void loadHosts(){if(account==null){toast(AppText.t("Sign in on the Forge tab first.","Pirmiausia prisijunkite skiltyje „Forge“."));return;}MindyLinkClient.Account current=account;
        begin(AppText.t("Looking for Forge computers…","Ieškoma Forge kompiuterių…"),epoch->{JSONArray devices;try(MindyLinkClient connection=new MindyLinkClient(current)){client=connection;devices=connection.devices();}finally{client=null;}ArrayList<Host> found=new ArrayList<>();for(int i=0;i<devices.length();i++){JSONObject d=devices.getJSONObject(i);if(d.optString("role").equals("forge")&&d.optBoolean("approved")&&d.optBoolean("online"))found.add(new Host(d));}
            ui(epoch,()->{hostRows.clear();hostRows.addAll(found);setHosts();status.setText(found.isEmpty()?AppText.t("No approved Forge computer is online. Open Forge and approve this device.","Nėra pasiekiamo patvirtinto Forge. Atverkite Forge ir patvirtinkite įrenginį."):AppText.t("Choose a Forge computer.","Pasirinkite Forge kompiuterį."));});});}
    private void setHosts(){
        if(hosts==null)return;
        hosts.setVisibility(hostRows.isEmpty()?View.GONE:View.VISIBLE);
        hosts.setAdapter(adapter(hostRows));
    }
    private void send(){int index=hosts.getSelectedItemPosition();if(selected==null||account==null||index<0||index>=hostRows.size()){toast(AppText.t("Choose a recording and an approved Forge computer.","Pasirinkite įrašą ir patvirtintą Forge kompiuterį."));return;}RecordingLibrary.Recording recording=selected;MindyLinkClient.Account current=account;Host host=hostRows.get(index);String type=kind.getSelectedItemPosition()==0?"call":"meeting";
        begin(AppText.t("Checking recording…","Tikrinamas įrašas…"),epoch->{ForgeUpload.Result result;try(MindyLinkClient connection=new MindyLinkClient(current)){client=connection;result=new ForgeUpload(connection,(s,p)->ui(epoch,()->{status.setText(s);progress.setProgress(p);})).send(recording,current.scope(host.id),host.id,type);}finally{client=null;}
            String text=result.transcript==null?null:Checks.utf8(java.nio.file.Files.readAllBytes(result.transcript.toPath()));ui(epoch,()->{if(text!=null){transcript.setText(text);status.setText(AppText.t("Verified transcript received. Audio saved in Forge.","Patikrintas transkriptas gautas. Garsas išsaugotas Forge."));}else status.setText(result.phase.equals("processing")?AppText.t("Forge is preparing the transcript. Tap “Send / resume in Forge” later.","Forge dar ruošia tekstą. Vėliau spauskite „Siųsti / tęsti Forge“."):AppText.t("Forge job incomplete (","Forge darbas nebaigtas (")+result.phase+AppText.t("). Recording saved.","). Įrašas išsaugotas."));});});}
    private void exportWav(){if(selected==null){toast(AppText.t("Choose a recording.","Pasirinkite įrašą."));return;}exporting=selected;startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/wav").putExtra(Intent.EXTRA_TITLE,"MindyBuds-"+selected.id.substring(0,8)+".wav"),102);}
    @Override protected void onActivityResult(int request,int result,Intent intent){super.onActivityResult(request,result,intent);if(result!=RESULT_OK||intent==null||intent.getData()==null)return;Uri uri=intent.getData();
        if(request==103&&exportingDiagnostics!=null){File source=exportingDiagnostics;exportingDiagnostics=null;
            begin(AppText.t("Exporting diagnostics…","Eksportuojama diagnostika…"),epoch->{try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                Checks.require(out!=null,AppText.t("Couldn’t open the export file.","Nepavyko atverti eksporto failo."));byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1){Checks.cancelled();out.write(b,0,n);}out.flush();}
                ui(epoch,()->status.setText(AppText.t("Call diagnostics exported.","Skambučio diagnostika eksportuota.")));});return;}
        if(request==101){String name=AppText.t("Imported recording","Importuotas įrašas");try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())name=c.getString(0);}catch(Exception ignored){}name=name.replaceFirst("(?i)\\.wav$","").replaceAll("[\\x00-\\x1f\\x7f]"," ").trim();if(name.isEmpty())name=AppText.t("Imported recording","Importuotas įrašas");if(name.length()>120)name=name.substring(0,120);final String title=name;
            begin(AppText.t("Importing WAV and preparing the Forge copy…","Importuojamas WAV ir ruošiama Forge kopija…"),epoch->{RecordingLibrary.Recording imported;try(InputStream in=getContentResolver().openInputStream(uri)){Checks.require(in!=null,AppText.t("Couldn’t open the selected file.","Nepavyko atverti pasirinkto failo."));imported=library.importWav(in,title);}ui(epoch,()->{selected=imported;query="";starOnly=false;showPage(LIB);status.setText(AppText.t("Original saved. You can now send the recording to Forge.","Originalas išsaugotas. Įrašą galima siųsti į Forge."));});});
        }else if(request==102&&exporting!=null){RecordingLibrary.Recording recording=exporting;exporting=null;begin(AppText.t("Exporting original WAV…","Eksportuojamas originalus WAV…"),epoch->{recording.verify();try(InputStream in=new FileInputStream(recording.original);OutputStream out=getContentResolver().openOutputStream(uri,"wt")){Checks.require(out!=null,AppText.t("Couldn’t open the export file.","Nepavyko atverti eksporto failo."));byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1){Checks.cancelled();out.write(b,0,n);}out.flush();}ui(epoch,()->status.setText(AppText.t("Original WAV exported.","Originalus WAV eksportuotas.")));});}}
    private void begin(String message,Operation operation){if(task!=null&&!task.isDone())return;long epoch=++generation;setBusy(true);status.setText(message);progress.setProgress(0);task=work.submit(()->{try{operation.run(epoch);}catch(Exception e){ui(epoch,()->status.setText(safe(e)));}finally{ui(epoch,()->setBusy(false));}});}
    private void ui(long epoch,Runnable action){main.post(()->{if(!destroyed&&generation==epoch)action.run();});}
    private void setBusy(boolean busy){progress.setVisibility(busy?View.VISIBLE:View.GONE);for(Button b:idleButtons)b.setEnabled(!busy);stop.setVisibility(busy?View.VISIBLE:View.GONE);if(hosts!=null)hosts.setEnabled(!busy);if(kind!=null)kind.setEnabled(!busy);}
    private void cancel(){if(task==null||task.isDone())return;++generation;if(loginAttempt!=null)loginAttempt.close();if(client!=null)client.close();if(socket!=null)try{socket.close();}catch(IOException ignored){}task.cancel(true);setBusy(false);status.setText(AppText.t("Action canceled. Originals and transfer progress saved.","Veiksmas sustabdytas. Originalai ir siuntimo būsena išsaugoti."));}
    @Override protected void onResume(){super.onResume();resumed=true;renderRecords();main.removeCallbacks(probeRefresh);main.post(probeRefresh);}
    @Override protected void onStop(){resumed=false;main.removeCallbacks(probeRefresh);cancel();stopPlayer();super.onStop();}
    @Override protected void onDestroy(){destroyed=true;cancel();work.shutdownNow();if(account!=null)account.destroy();super.onDestroy();}
    private Button button(String label,Runnable action,boolean idle){
        Button b=new Button(this);b.setText(label);b.setTextSize(15);b.setAllCaps(false);
        b.setStateListAnimator(null);b.setElevation(0);b.setTextColor(ACCENT);b.setMinHeight(dp(50));
        b.setBackground(shape(SOFT,16));hit(b,action);if(idle)idleButtons.add(b);return b;
    }
    private TextView text(String value,int size,int color){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setPadding(0,dp(2),0,dp(2));return t;
    }
    private EditText field(String hint,int type){
        EditText e=new EditText(this);e.setHint(hint);e.setInputType(type);e.setSingleLine(true);e.setTextColor(TEXT);e.setTextSize(15);
        e.setMinHeight(dp(50));e.setHintTextColor(MUTED);e.setPadding(dp(13),dp(10),dp(13),dp(10));e.setBackground(shape(BG,13));return e;
    }
    private LinearLayout column(){LinearLayout p=new LinearLayout(this);p.setOrientation(LinearLayout.VERTICAL);return p;}
    private LinearLayout row(){LinearLayout p=new LinearLayout(this);p.setOrientation(LinearLayout.HORIZONTAL);p.setGravity(Gravity.CENTER_VERTICAL);return p;}
    private <T> ArrayAdapter<T> adapter(java.util.List<T> rows){ArrayAdapter<T> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,rows);a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);return a;}
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+0.5f);}
    private void toast(String value){Toast.makeText(this,value,Toast.LENGTH_LONG).show();}
    private static String duration(double seconds){int n=(int)seconds;return String.format(Locale.ROOT,"%d:%02d",n/60,n%60);}
    private static String safe(Exception e){String m=e.getMessage();return m==null||m.length()>300?AppText.t("Action incomplete. Your recordings are safe.","Veiksmas nebaigtas. Įrašai išsaugoti."):m.replace('\n',' ');}
}

