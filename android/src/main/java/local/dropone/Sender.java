package local.dropone;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class Sender extends Service implements PeerWire.Progress {
 TransferPower transfer;
 PowerManager.WakeLock waiting;
 void releaseWait(){
  if(waiting!=null&&waiting.isHeld())waiting.release();
  waiting=null;
 }
 public void approved(){
  transfer=new TransferPower(this);
  releaseWait();
 }
 final ExecutorService executor=Executors.newSingleThreadExecutor();
 NotificationManager nm;
 String title;
 int last=-1;
 public IBinder onBind(Intent i){return null;}
 Notification note(String message){
  return new Notification.Builder(this,"outgoing").setSmallIcon(R.drawable.d384)
   .setContentTitle(title).setContentText(message).setOnlyAlertOnce(true).build();
 }
 public void onCreate(){
  super.onCreate();nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel("outgoing","Sending files",NotificationManager.IMPORTANCE_LOW));
  title="Drop1";startForeground(10,note("Preparing…"));
 }
 public int onStartCommand(Intent intent,int flags,int startId){
  executor.execute(()->{
   title="Drop1";String result;
   try{
    Devices store=new Devices(this);PeerWire.Device d=store.find(intent.getStringExtra("target"));
    if(d==null)throw new IOException("Device no longer paired");
    title="Sending to "+d.name;last=-1;
    Picked picked=new Picked(getContentResolver());
    ClipData clip=intent.getClipData();
    for(int i=0;i<clip.getItemCount();i++)picked.add(clip.getItemAt(i).getUri());
    List<PeerWire.Item> items=picked.items;
    nm.notify(10,note("Connecting…"));
    waiting=TransferPower.waitForReply(this,PeerWire.RESPONSE_MS+30000);
    if(Devices.PC.equals(d.id)){
     Link link=new Link(this);
     try(Direct route=Direct.laptop(link,PeerWire.validate(items))){
      link.route=route;
      try{windows(link,items);}finally{if(route!=null)Direct.finish(link);}
     }
    }else Direct.phone(store,d,items,this);
    title="Sent to "+d.name;result=items.size()==1?items.get(0).name:items.size()+" items";
   }catch(Exception e){title="Could not send";result=e.getMessage()==null?"Check Wi-Fi and the receiving device.":e.getMessage();}
   finally{releaseWait();if(transfer!=null){transfer.close();transfer=null;}}
   nm.notify(11,note(result));stopSelf(startId);
  });
  return START_NOT_STICKY;
 }
 public void update(int index,long sent,long size){
  int p=(int)(sent*100.0/size);
  if(p/5!=last){last=p/5;nm.notify(10,note("File "+(index+1)+" · "+p+"%"));}
 }
 void windows(Link link,List<PeerWire.Item> items)throws Exception{
  long total=PeerWire.validate(items);
  JSONArray rows=new JSONArray();
  for(PeerWire.Item item:items)rows.put(new JSONArray().put(item.name).put(item.size));
  byte[] manifest=rows.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
  if(manifest.length>4194304)throw new IOException("Selection has too many long paths");
  HttpURLConnection offer=link.open("POST","/offer");
  offer.setRequestProperty("X-Tree","16");
  offer.setRequestProperty("X-Drop-Size",Long.toString(total));
  offer.setDoOutput(true);offer.setFixedLengthStreamingMode(manifest.length);
  try(OutputStream out=offer.getOutputStream()){out.write(manifest);}
  String id=link.read(offer);
  nm.notify(10,note((link.route==null?"Wi-Fi":"Wi-Fi Direct")+" · Waiting for approval…"));
  for(;;){
   Thread.sleep(800);String state=link.read(link.open("GET","/offer/"+id));
   if(state.equals("accepted"))break;
   if(!state.equals("pending"))throw new IOException(state);
  }
  approved();
  HttpURLConnection h=link.open("PUT","/upload/"+id);
  h.setDoOutput(true);h.setFixedLengthStreamingMode(total);
  try{
   try(OutputStream out=new BufferedOutputStream(h.getOutputStream(),65536)){
    for(int i=0;i<items.size();i++){
     PeerWire.Item f=items.get(i);
     if(f.name.endsWith("/"))continue;
     try(InputStream in=f.source.open()){PeerWire.copy(in,out,f.size,i,this);}
    }
   }
   link.read(h);
  }finally{h.disconnect();}
 }
 public void onDestroy(){executor.shutdownNow();super.onDestroy();}
}
