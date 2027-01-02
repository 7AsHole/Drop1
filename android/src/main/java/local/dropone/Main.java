package local.dropone;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class Main extends Activity {
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 final Handler handler=new Handler(Looper.getMainLooper());
 final ArrayList<Uri> selection=new ArrayList<>();
 LinearLayout page,queue;
 Devices devices;
 Runnable afterGrant;
 AlertDialog qr;
 PeerWire generating;
 TextView message;

 Link link;
 Updater.Release pendingUpdate;
 boolean busy=false,visible=false;
 String rendered="";

 int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 TextView label(String s,int size){
  TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(size<16?0xffaaaaaa:Color.WHITE);
  t.setPadding(0,dp(12),0,dp(12));page.addView(t);return t;
 }
 Button button(String s,Runnable action){
  Button b=new Button(this);b.setText(s);b.setAllCaps(false);
  boolean primary=s.startsWith("Show")||s.startsWith("Scan")||s.startsWith("Choose")||s.startsWith("Send")||s.startsWith("Update")||s.equals("Accept");
  android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
  bg.setColor(primary?0xff303030:0xff191919);bg.setCornerRadius(dp(14));bg.setStroke(dp(1),primary?0xff505050:0xff343434);
  b.setBackgroundTintList(null);b.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),bg,null));
  b.setTextColor(0xffeeeeee);b.setTextSize(16);b.setElevation(0);b.setStateListAnimator(null);
  b.setOnClickListener(v->action.run());
  LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,dp(52));params.setMargins(0,dp(10),0,0);
  page.addView(b,params);return b;
 }
 EditText field(String hint){
  EditText e=new EditText(this);e.setSingleLine();e.setHint(hint);e.setTextColor(Color.WHITE);
  e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.GRAY));page.addView(e);return e;
 }

 public void onCreate(Bundle state){
  super.onCreate(state);
  if(state!=null&&state.containsKey("selection"))selection.addAll(state.getParcelableArrayList("selection"));
  devices=new Devices(this);link=new Link(this);
  if(Startup.enabled(this))startListening();
  devices.publish();
  if(Updater.shouldCheck(this))Updater.checkAsync(this,false,()->runOnUiThread(()->{if(visible&&qr==null)layout();}));
 }
 protected void onNewIntent(Intent intent){
  super.onNewIntent(intent);
  setIntent(intent);
 }
 void maybeOpenUpdate(Intent intent){
  if(intent==null||!intent.getBooleanExtra("openUpdate",false))return;
  intent.removeExtra("openUpdate");
  Updater.Release rel=Updater.saved(this);
  if(rel!=null)startUpdate(rel);
 }
 Bitmap logo;
 void layout(){
  ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(0xff0a0a0a);
  page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);
  page.setPadding(dp(22),dp(44),dp(22),dp(56));scroll.addView(page);setContentView(scroll);
  LinearLayout brand=new LinearLayout(this);brand.setGravity(Gravity.CENTER_VERTICAL);
  ImageView icon=new ImageView(this);
  if(logo==null){
   BitmapFactory.Options options=new BitmapFactory.Options();
   options.inScaled=false;options.inSampleSize=dp(52)<=192?2:1;
   logo=BitmapFactory.decodeResource(getResources(),R.drawable.d384,options);
  }
  icon.setImageBitmap(logo);
  brand.addView(icon,dp(52),dp(52));TextView title=new TextView(this);
  title.setText("  Drop1");title.setTextSize(28);title.setTextColor(Color.WHITE);brand.addView(title);page.addView(brand);
  message=label("",15);message.setVisibility(View.GONE);
  Updater.Release update=Updater.saved(this);
  if(update!=null){
   label("Update available: Drop1 "+update.tag+(update.size>0?" · "+android.text.format.Formatter.formatFileSize(this,update.size):""),16);
   button("Update to "+update.tag,()->startUpdate(update));
  }
  if(devices.name().isEmpty()){
   label("Name this phone",27);
   label("This is the name other devices will see when you pair.",15);
   EditText name=field("e.g. Alex’s phone");name.setSingleLine();name.setText(Build.MODEL);name.selectAll();
   button("Continue",()->{String n=valid(name);if(n!=null){link.prefs.edit().putString("deviceName",n).apply();layout();}});
   return;
  }
  TextView mine=label(devices.name()+"   ·   Rename",16);
  mine.setOnClickListener(v->rename(null));
  queue=new LinearLayout(this);queue.setOrientation(LinearLayout.VERTICAL);page.addView(queue);rendered="";
  List<PeerWire.Device> all=devices.list();
  {
   button("Add files",()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true),1));
   button("Add folder",()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),2));
   if(!selection.isEmpty()){
    int dirs=0;for(Uri u:selection)if(android.provider.DocumentsContract.isTreeUri(u)&&u.getPathSegments().size()==2)dirs++;
    label((selection.size()-dirs)+" files · "+dirs+" folders",16);
    button("Send to…",this::sendSelection);
    button("Clear selection",()->{selection.clear();layout();});
   }
   if(!all.isEmpty())label("Devices",22);
   for(PeerWire.Device d:all){
    boolean preferred=d.id.equals(link.prefs.getString("preferred",""));
    button(d.name+(preferred?"   ★":"")+"     ·     "+(d.id.equals(Devices.PC)?"Laptop":"Phone"),()->manage(d));
   }
   if(!all.isEmpty())label("Tap a device to rename it, set a default or use Wi-Fi Direct without a router.",14);
  }
  if(!link.token.isEmpty()&&link.prefs.getBoolean("paused",false)){
   button("Reconnect laptop",()->runJob(()->{
    link.read(link.open("GET","/ping"));link.prefs.edit().putBoolean("paused",false).apply();
    runOnUiThread(()->{layout();devices.publish();});
   }));
  }
  label("Drop1 Nearby",22);
  boolean enabled=Startup.enabled(this)&&link.prefs.getBoolean("nearby",false)&&Near.missing(this).length==0;
  label(enabled?"Nearby receiving enabled as "+NearWire.label(devices.name())+". Requests last 60 seconds.":"Receive one-time transfers without saving a pairing.",15);
  button(enabled?"Turn off Nearby":"Receive nearby",()->{
   if(enabled){
    link.prefs.edit().putBoolean("nearby",false).apply();Near.refresh();layout();
   }else enableNearby();
  });
  label("Pair a device",22);
  if(checkSelfPermission(Direct.permission())!=0)button("Enable Wi-Fi Direct",()->requestPermissions(new String[]{Direct.permission()},19));
  button("Show my QR",()->ensureListening(()->showQr(0)));
  button("Scan QR",()->ensureListening(this::scan));
  button("Enter laptop code",this::manual);
  boolean on=Startup.enabled(this);
  label(on?"Listening on Wi-Fi · resumes after restart":"Background listening is off",15);
  button(on?"Stop listening":"Listen in background",()->{
    if(on){link.prefs.edit().putBoolean("listen",false).putBoolean("nearby",false).apply();stopService(new Intent(this,Receiver.class));layout();}
    else ensureListening(this::layout);
  });
  if(on){
   label("Paired phones wait 5 minutes for approval. Your laptop waits 10 minutes. If alerts arrive late, check lock-screen notifications and battery settings.",14);
   button("Drop1 system settings",()->{
    try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
    catch(ActivityNotFoundException e){say("Open Settings → Apps → Drop1.");}
   });
  }
  label("Updates",22);
  label("Drop1 v"+Updater.displayVersion(Updater.currentVersion(this))+(update!=null?" · "+update.tag+" available":""),15);
  button("Check for updates",this::checkForUpdates);
  label("Paired LAN transfers are unencrypted. Use trusted Wi-Fi. Nearby uses encrypted connections.",14);
 }
 String valid(EditText field){
  String n=field.getText().toString().trim();
  if(n.isEmpty()||n.length()>32||n.chars().anyMatch(Character::isISOControl)){say("Choose a name of 1–32 characters.");return null;}
  return n;
 }
 void rename(PeerWire.Device d){
  EditText field=new EditText(this);field.setSingleLine();field.setText(d==null?devices.name():d.name);
  new AlertDialog.Builder(this).setTitle(d==null?"Name for new pairings":"Display name").setView(field)
   .setNegativeButton("Cancel",null).setPositiveButton("Save",(dialog,w)->{
    String name=valid(field);if(name==null)return;
    try{if(d==null)link.prefs.edit().putString("deviceName",name).apply();else devices.rename(d,name);layout();}
    catch(Exception e){say(e.getMessage());}
   }).show();
 }
 void manage(PeerWire.Device d){
  boolean pc=Devices.PC.equals(d.id),fav=d.id.equals(link.prefs.getString("preferred",""));
  ArrayList<String> actions=new ArrayList<>(Arrays.asList("Rename",fav?"Always ask where to send":"Use by default",pc?"Forget laptop":"Remove from this phone"));
  if(pc)actions.add("Disconnect laptop");
  actions.add(pc?"Connect to laptop Direct group":"Host Wi-Fi Direct for 45 seconds");
  new AlertDialog.Builder(this).setTitle(d.name).setItems(actions.toArray(new String[0]),(dialog,i)->{
   if(i==actions.size()-1){
    if(checkSelfPermission(Direct.permission())!=0){requestPermissions(new String[]{Direct.permission()},19);return;}
    ensureListening(()->runJob(()->{
     if(pc)Direct.setup(new Link(this));
     else Direct.host(PeerHost.live,d);
     say("Wi-Fi Direct ready · send within 45 seconds");
    }));return;
   }
   if(i==0){rename(d);return;}
   if(i==1){link.prefs.edit().putString("preferred",fav?"":d.id).apply();layout();return;}
   if(i==3){link.prefs.edit().putBoolean("paused",true).apply();devices.publish();layout();return;}
   new AlertDialog.Builder(this).setMessage("Remove "+d.name+"?").setNegativeButton("Cancel",null).setPositiveButton("Remove",(x,y)->{
    if(pc)runJob(()->{
     try{link.read(link.open("POST","/unpair"));runOnUiThread(this::forget);}
     catch(IOException offline){runOnUiThread(()->new AlertDialog.Builder(this).setMessage("Laptop unavailable. Forget locally? Remove the phone on the laptop separately.").setNegativeButton("Cancel",null).setPositiveButton("Forget locally",(a,b)->forget()).show());}
    });
    else{devices.remove(d.id);layout();}
   }).show();
  }).show();
 }
 void forget(){devices.remove(Devices.PC);link=new Link(this);layout();}
 void enableNearby(){
  String[] missing=Near.missing(this);
  if(missing.length>0){requestPermissions(missing,17);return;}
  if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){say("Enable Drop1 notifications to receive nearby.");return;}
  link.prefs.edit().putBoolean("nearby",true).apply();
  ensureListening(()->{Near.refresh();layout();});
 }
 void ensureListening(Runnable next){
  if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0){
   afterGrant=next;requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},3);return;
  }
  if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){say("Allow Drop1 notifications to receive transfer requests.");return;}
  link.prefs.edit().putBoolean("listen",true).apply();
  if(startListening())next.run();
 }
 boolean startListening(){
  try{startForegroundService(new Intent(this,Receiver.class));return true;}
  catch(RuntimeException e){say("Android blocked background listening. Check permissions.");return false;}
 }
 void showQr(int retry){
  if(!visible||isFinishing())return;
  PeerHost host=PeerHost.live;
  if(host==null||host.wire==null){
   if(retry<12){handler.postDelayed(()->showQr(retry+1),200);return;}
   say("Connect both phones to the same private Wi-Fi and try again.");return;
  }
  try{
   generating=host.wire;
   String url="drop1://"+host.address+"/"+devices.id()+"#"+generating.invite();
   int width=720;
   com.google.zxing.common.BitMatrix bits=new com.google.zxing.qrcode.QRCodeWriter().encode(url,com.google.zxing.BarcodeFormat.QR_CODE,width,width);
   int[] pixels=new int[width*width];
   for(int y=0;y<width;y++)for(int x=0;x<width;x++)pixels[y*width+x]=bits.get(x,y)?Color.BLACK:Color.WHITE;
   ImageView image=new ImageView(this);image.setAdjustViewBounds(true);
   image.setImageBitmap(Bitmap.createBitmap(pixels,width,width,Bitmap.Config.ARGB_8888));
   qr=new AlertDialog.Builder(this).setTitle(devices.name()).setMessage("On the other phone, tap Scan QR in Drop1. This code works once for five minutes.")
    .setView(image).setNegativeButton("Close",null).create();
   PeerWire owner=generating;AlertDialog current=qr;
   Runnable expire=()->{if(qr==current)current.dismiss();};
   current.setOnDismissListener(d->{handler.removeCallbacks(expire);owner.cancel();if(qr==current){qr=null;layout();}});
   current.show();handler.postDelayed(expire,300000);
  }catch(Exception e){say("Could not create QR. Check Wi-Fi.");}
 }
 void scan(){
  if(checkSelfPermission("android.permission.CAMERA")!=0){requestPermissions(new String[]{"android.permission.CAMERA"},4);return;}
  startActivityForResult(new Intent(this,Scanner.class),4);
 }
 public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
  super.onRequestPermissionsResult(code,permissions,grants);
  if(grants.length==0||grants[0]!=0){say("Grant permission to use this feature.");return;}
  if(code==4)scan();
  if(code==19){say("Wi-Fi Direct enabled. Choose the device again.");return;}
  if(code==17){if(Near.missing(this).length==0)enableNearby();else say("Allow nearby permissions to receive.");return;}
  if(code==3&&afterGrant!=null){Runnable r=afterGrant;afterGrant=null;ensureListening(r);}
 }
 void say(String text){runOnUiThread(()->{message.setVisibility(View.VISIBLE);message.setText(text);});}
 interface Job{void execute()throws Exception;}
 void runJob(Job job){
  if(busy)return;busy=true;
  worker.execute(()->{try{job.execute();}catch(Link.Revoked e){runOnUiThread(this::forget);}catch(Exception e){say("Drop1 · "+(e.getMessage()==null?"Connection failed. Check Wi-Fi.":e.getMessage()));}
  finally{runOnUiThread(()->busy=false);}});
 }
 void manual(){
  LinearLayout fields=new LinearLayout(this);fields.setOrientation(LinearLayout.VERTICAL);
  EditText host=new EditText(this),pin=new EditText(this);host.setHint("Laptop IP address");pin.setHint("8-digit code");pin.setInputType(2);
  host.setText(link.prefs.getString("address","").replace("http://","").replace(":8787",""));fields.addView(host);fields.addView(pin);
  new AlertDialog.Builder(this).setTitle("Pair laptop").setView(fields).setNegativeButton("Cancel",null).setPositiveButton("Pair",(x,y)->{
    String ip=host.getText().toString().trim(),code=pin.getText().toString().trim();
    ensureListening(()->pairAt(ip,code));
  }).show();
 }
 void pairAt(String ip,String code){
  if(ip==null||code==null||!ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")||!code.matches("[0-9]{8}")){say("Enter the laptop IP and 8 digits.");return;}
  runJob(()->{
   if(!InetAddress.getByName(ip).isSiteLocalAddress())throw new IOException("Use a private Wi-Fi address");
   Link next=new Link(this,"http://"+ip+":8787");
   HttpURLConnection h=next.open("POST","/pair");h.setRequestProperty("X-Drop-Code",code);
   h.setRequestProperty("X-Device",Uri.encode(devices.name()));h.setRequestProperty("X-Value",devices.id());
   String key=next.read(h);if(!key.matches("[a-f0-9]{32}"))throw new IOException("Invalid laptop response");
   Discovery.networkChanged();link.prefs.edit().putString("address",next.address).putString("token",key).putBoolean("paused",false).apply();
   Link paired=new Link(this);String friendly="Laptop";
   try{friendly=paired.read(paired.open("GET","/name"));}catch(Exception ignored){}
   devices.p.edit().putString("pcName",devices.unique(friendly,Devices.PC)).apply();
   runOnUiThread(()->{link=paired;devices.publish();layout();say("Paired with "+devices.find(Devices.PC).name);});
  });
 }
 void checkForUpdates(){
  say("Checking for updates…");
  runJob(()->{
   Updater.Release rel=Updater.check(this,true);
   runOnUiThread(()->{
    layout();
    if(rel!=null)say("Drop1 "+rel.tag+" is available. Tap Update to install.");
    else say("Drop1 v"+Updater.displayVersion(Updater.currentVersion(this))+" is up to date.");
   });
  });
 }
 void startUpdate(Updater.Release rel){
  if(!getPackageManager().canRequestPackageInstalls()){
   pendingUpdate=rel;
   new AlertDialog.Builder(this)
    .setTitle("Allow app installs")
    .setMessage("To update Drop1 from inside the app, allow Drop1 to install unknown apps, then return here.")
    .setNegativeButton("Cancel",(d,w)->pendingUpdate=null)
    .setPositiveButton("Open settings",(d,w)->{
     try{startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())),25);}
     catch(ActivityNotFoundException e){pendingUpdate=null;say("Enable Install unknown apps for Drop1 in Settings.");}
    }).show();
   return;
  }
  pendingUpdate=null;
  say("Downloading Drop1 "+rel.tag+"…");
  runJob(()->{
   File apk=Updater.download(this,rel,pct->say("Downloading Drop1 "+rel.tag+"… "+pct+"%"));
   runOnUiThread(()->{
    say("Opening installer for Drop1 "+rel.tag+"…");
    try{Updater.installApk(this,apk);}
    catch(ActivityNotFoundException e){say("Could not open installer. Download from GitHub releases.");}
   });
  });
 }
 public void onActivityResult(int req,int result,Intent data){
  super.onActivityResult(req,result,data);
  if(req==25){
   Updater.Release rel=pendingUpdate;pendingUpdate=null;
   if(rel!=null&&getPackageManager().canRequestPackageInstalls())startUpdate(rel);
   else say("Allow Install unknown apps to update Drop1.");
   return;
  }
  if(result!=RESULT_OK||(data==null&&req!=3))return;
  if(req==3&&result==RESULT_OK){selection.clear();layout();return;}
  if(req==4){
   Uri uri=Uri.parse(data.getStringExtra("pair"));
   if("drop1".equals(uri.getScheme())){
    runJob(()->{
     String ip=uri.getHost();
     if(ip==null||!ip.matches("[0-9.]+")||!InetAddress.getByName(ip).isSiteLocalAddress())throw new IOException("Use a private Wi-Fi address");
     PeerWire.Device target=new PeerWire.Device(uri.getLastPathSegment(),"",ip,uri.getFragment());
     PeerWire.Device d=PeerWire.connect(devices.self(),target,PeerWire.PORT,null,null);
     devices.save(d);runOnUiThread(()->{layout();say("Paired with "+d.name);});
    });
   }else pairAt(uri.getHost(),uri.getFragment());
  }else if(req==1||req==2){
   ClipData clip=data.getClipData();
   if(clip==null&&data.getData()!=null)clip=ClipData.newRawUri("Drop1",data.getData());
   if(clip==null)return;
   ArrayList<Uri> next=new ArrayList<>(selection);
   for(int i=0;i<clip.getItemCount();i++){
    Uri u=clip.getItemAt(i).getUri();
    if(u!=null&&!next.contains(u))next.add(u);
   }
   if(next.size()>256){Toast.makeText(this,"Choose up to 256 items",Toast.LENGTH_LONG).show();return;}
   selection.clear();selection.addAll(next);layout();
  }
 }
 protected void onSaveInstanceState(Bundle state){
  super.onSaveInstanceState(state);state.putParcelableArrayList("selection",selection);
 }
 void sendSelection(){
  ClipData clip=ClipData.newRawUri("Drop1",selection.get(0));
  for(int i=1;i<selection.size();i++)clip.addItem(new ClipData.Item(selection.get(i)));
  Intent chooser=new Intent(this,Share.class).setAction(Intent.ACTION_SEND_MULTIPLE).putExtra("choose",true);
  chooser.setClipData(clip);startActivityForResult(chooser,3);
 }
 void refresh(JSONArray list)throws Exception{
  if(rendered.equals(list.toString()))return;
  rendered=list.toString();queue.removeAllViews();
  for(int i=0;i<list.length();i++){
   JSONObject entry=list.getJSONObject(i),file=entry.getJSONObject("file");
   TextView t=new TextView(this);t.setText(Link.summary(entry)+" · "+android.text.format.Formatter.formatFileSize(this,file.getLong("size"))+(entry.has("files")?"\n"+Link.description(entry):""));queue.addView(t);
   String id=entry.getString("id"),title=Link.summary(entry);
   for(String mode:new String[]{"copy","as"}){
    Button extra=button(mode.equals("copy")?"Copy":"Save as…",()->startActivity(ReceiveSheet.intent(this,id,title,mode)));
    page.removeView(extra);queue.addView(extra);
   }
   for(boolean accept:new boolean[]{true,false}){
    Button action=button((accept?"Save":"Cancel")+(entry.has("files")?" all":""),()->{});page.removeView(action);queue.addView(action);
    action.setOnClickListener(v->runJob(()->{
     if(accept){say("Receiving…");link.download(this,entry);say("Saved in Download/Drop1");}
     else{link.read(link.open("POST","/reject/"+entry.getString("id")));say("Declined");}
    }));
   }
  }
 }
 final Runnable poll=new Runnable(){public void run(){
  if(!visible)return;
  if(queue!=null&&!busy&&!link.prefs.getBoolean("paused",false)&&!link.token.isEmpty())worker.execute(()->{
   try{JSONArray data=link.inbox();runOnUiThread(()->{try{refresh(data);}catch(Exception ignored){}});}
   catch(Link.Revoked e){runOnUiThread(Main.this::forget);}
   catch(Exception e){if(!busy)say("Laptop unavailable · "+e.getMessage());}
  });
  handler.postDelayed(this,4000);
 }};
 final SharedPreferences.OnSharedPreferenceChangeListener changed=(prefs,key)->{
  if(key!=null&&key.startsWith("peer.")&&qr!=null){qr.dismiss();say("Phone paired");}
 };
 public void onResume(){super.onResume();visible=true;devices.p.registerOnSharedPreferenceChangeListener(changed);if(qr==null)layout();maybeOpenUpdate(getIntent());handler.post(poll);}
 public void onPause(){visible=false;devices.p.unregisterOnSharedPreferenceChangeListener(changed);handler.removeCallbacks(poll);super.onPause();}
 public void onDestroy(){if(qr!=null)qr.dismiss();handler.removeCallbacksAndMessages(null);worker.shutdownNow();super.onDestroy();}
}
