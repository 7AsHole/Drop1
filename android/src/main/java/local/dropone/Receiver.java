package local.dropone;
import android.app.*;
import android.content.*;
import android.os.*;
import java.util.concurrent.*;
import org.json.*;

public class Receiver extends Service {
 final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
 PeerHost phones;
 String last="";
 Notification.Builder options(Notification.Builder note,String id,String title){
  return note.setContentIntent(ReceiveSheet.pending(this,id,title,"review"))
   .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"Save",decision(id,"accept")).build())
   .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"Copy",ReceiveSheet.pending(this,id,title,"copy")).build())
   .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"Cancel",decision(id,"decline")).build());
 }
 PendingIntent decision(String id,String action){
  Intent i=new Intent(this,Receiver.class).setAction(action).setData(android.net.Uri.parse("drop1://offer/"+id));
  return PendingIntent.getService(this,0,i,PendingIntent.FLAG_IMMUTABLE);
 }
 public int onStartCommand(Intent i,int flags,int startId){
  if(!Startup.enabled(this)){stopSelf();return START_NOT_STICKY;}
  if(i!=null&&i.getData()!=null){
   String id=i.getData().getLastPathSegment();
   boolean accept="accept".equals(i.getAction());
   if(id.startsWith("near-")){Near.decide(id,accept);return START_STICKY;}
   if(id.startsWith("peer-")){if(!phones.decide(id,accept)){ClipStage stage=ClipStage.pending.get(id);if(stage!=null)stage.complete(false);}return START_STICKY;}
   worker.execute(()->{
    if(!id.equals(last))return;
    nm.cancel(2);last="";
    try{
     Link link=new Link(this);
     JSONArray list=link.inbox();
     for(int n=0;n<list.length();n++){
      JSONObject item=list.getJSONObject(n);
      if(!id.equals(item.getString("id")))continue;
      if(!accept){link.read(link.open("POST","/reject/"+id));return;}
      nm.notify(3,note("Receiving…",Link.summary(item),"listen").build());
      link.download(this,item);
      nm.notify(3,note("Saved in Download/Drop1",Link.summary(item),"listen").setAutoCancel(true).build());
      return;
     }
    }catch(Exception e){nm.notify(3,note("Transfer failed","Check your laptop and Wi-Fi.","listen").setAutoCancel(true).build());}
   });
  }
  return START_STICKY;
 }
 NotificationManager nm;
 public IBinder onBind(Intent intent){return null;}
 Notification.Builder note(String title,String text,String channel){
  Intent open=new Intent(this,Main.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
  return new Notification.Builder(this,channel).setSmallIcon(R.drawable.d384)
    .setContentTitle(title).setContentText(text)
    .setContentIntent(PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_IMMUTABLE));
 }
 // Respect the user's lock-screen privacy setting. The public version deliberately
 // omits file names, sender identity, verification digits and approval actions.
 Notification.Builder incoming(String title,String text){
  Notification redacted=new Notification.Builder(this,"files")
   .setSmallIcon(R.drawable.d384).setContentTitle("Drop1 · Incoming transfer")
   .setContentText("Unlock to review the request").setVisibility(Notification.VISIBILITY_PUBLIC).build();
  return note(title,text,"files").setContentIntent(null)
   .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(redacted);
 }
 final BroadcastReceiver awake=new BroadcastReceiver(){
  public void onReceive(Context context,Intent intent){
   if(!Startup.enabled(context))return;
   Near.refresh();
   // Resume immediately after sleep without a wake lock or alarms.
   if(laptopPoll!=null)scheduleLaptop();
  }
 };
 public void onCreate(){
  super.onCreate();nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel("listen","Listening",NotificationManager.IMPORTANCE_LOW));
  nm.createNotificationChannel(new NotificationChannel("files","Incoming files",NotificationManager.IMPORTANCE_HIGH));
  Updater.ensureChannel(this);
  startForeground(1,note("Drop1","Listening for transfers","listen").setOngoing(true).build());
  phones=new PeerHost(this);
  Near.attach(this);
  IntentFilter screen=new IntentFilter(Intent.ACTION_SCREEN_ON);
  if(Build.VERSION.SDK_INT>=33)registerReceiver(awake,screen,Context.RECEIVER_NOT_EXPORTED);
  else registerReceiver(awake,screen);
  getSharedPreferences("laptop",0).registerOnSharedPreferenceChangeListener(changed);
  scheduleLaptop();
  worker.scheduleWithFixedDelay(()->{
   if(Startup.enabled(this)&&Updater.shouldCheck(this))Updater.checkAsync(this,false,null);
  },15,21600,TimeUnit.SECONDS);
 }
 ScheduledFuture<?> laptopPoll;
 final SharedPreferences.OnSharedPreferenceChangeListener changed=(prefs,key)->{
  if("paused".equals(key)||"token".equals(key))scheduleLaptop();
  if("deviceName".equals(key))Near.renamed();
 };
 void scheduleLaptop(){
  if(worker.isShutdown())return;
  if(laptopPoll!=null)laptopPoll.cancel(false);
  if(new Devices(this).find(Devices.PC)==null){
   worker.execute(()->{last="";nm.cancel(2);});
   return;
  }
  laptopPoll=worker.scheduleWithFixedDelay(()->{
   try{
    if(!Startup.enabled(this)){stopSelf();return;}
    Devices store=new Devices(this);
    PeerWire.Device laptop=store.find(Devices.PC);
    if(laptop==null){last="";nm.cancel(2);return;}
    JSONArray offers=new Link(this).inbox();
    if(offers.length()==0){last="";nm.cancel(2);return;}
    JSONObject o=offers.getJSONObject(0);
    if(last.equals(o.getString("id")))return;
    last=o.getString("id");
    JSONObject file=o.getJSONObject("file");
    nm.notify(2,options(incoming("From "+laptop.name+" · "+android.text.format.Formatter.formatFileSize(this,file.getLong("size")),Link.summary(o))
    .setStyle(new Notification.BigTextStyle().bigText(Link.summary(o)+(o.has("files")?"\n"+Link.description(o):"")))
    ,last,laptop.name+" · "+Link.summary(o))
    .setTimeoutAfter(600000).build());
   }catch(Link.Revoked e){new Devices(this).remove(Devices.PC);}catch(Exception ignored){}
  },0,3,TimeUnit.SECONDS);
 }
 public void onDestroy(){unregisterReceiver(awake);getSharedPreferences("laptop",0).unregisterOnSharedPreferenceChangeListener(changed);Near.detach(this);if(phones!=null)phones.close();worker.shutdownNow();nm.cancel(2);super.onDestroy();}
}
