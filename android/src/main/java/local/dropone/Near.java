package local.dropone;

import android.Manifest;
import android.app.*;
import android.bluetooth.BluetoothAdapter;
import android.content.*;
import android.os.*;
import com.google.android.gms.nearby.Nearby;
import com.google.android.gms.nearby.connection.*;
import com.google.android.gms.tasks.Task;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

// All transitions run on the main looper. One disposable endpoint owns the radios at a time.
final class Near {
 static Receiver listener;
 static Near active;
 static final Handler main=new Handler(Looper.getMainLooper());
 static final int PROMPT=170,RESULT=171;
 static final BroadcastReceiver radio=new BroadcastReceiver(){
  public void onReceive(Context c,Intent i){
   int state=i.getIntExtra(BluetoothAdapter.EXTRA_STATE,-1);
   if(state==BluetoothAdapter.STATE_ON)refresh();
   if(state==BluetoothAdapter.STATE_OFF&&active!=null)active.end("Bluetooth is off");
  }
 };
 static String[] missing(Context c){
  ArrayList<String> p=new ArrayList<>();
  if(Build.VERSION.SDK_INT>=31)Collections.addAll(p,Manifest.permission.BLUETOOTH_CONNECT,
   Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.BLUETOOTH_SCAN);
  if(Build.VERSION.SDK_INT>=33)Collections.addAll(p,Manifest.permission.NEARBY_WIFI_DEVICES,Manifest.permission.POST_NOTIFICATIONS);
  else Collections.addAll(p,Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION);
  p.removeIf(s->c.checkSelfPermission(s)==0);return p.toArray(new String[0]);
 }
 static void attach(Receiver r){
  listener=r;
  IntentFilter f=new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
  if(Build.VERSION.SDK_INT>=33)r.registerReceiver(radio,f,Context.RECEIVER_EXPORTED);
  else r.registerReceiver(radio,f);
  refresh();
 }
 static void detach(Receiver r){
  if(listener!=r)return;
  listener=null;r.unregisterReceiver(radio);
  if(active!=null&&active.sender==null)active.end(null);
 }
 static boolean enabled(){
  return listener!=null&&Startup.enabled(listener)&&listener.getSharedPreferences("laptop",0).getBoolean("nearby",false)
   &&missing(listener).length==0&&listener.nm.areNotificationsEnabled();
 }
 static void renamed(){
  if(active!=null&&active.sender==null&&active.endpoint==null)active.end(null);
 }
 static void refresh(){
  if(active!=null){
   if(active.sender==null&&!enabled())active.end(null);
   return;
  }
  if(enabled()){
   Near n=new Near(listener,null);active=n;n.advertise();
  }
 }
 static void send(NearSend service,ClipData clip){
  NearShare screen=NearShare.current;
  if(screen==null||!screen.id.equals(service.id)){service.stopSelf();return;}
  if(active!=null){
   if(active.sender!=null||active.endpoint!=null){
    screen.complete(false,"Finish the active transfer first");service.stopSelf();return;
   }
   active.end(null);
  }
  Near n=new Near(service,service);active=n;n.prepare(clip);
 }
 static Near outgoing(String id){
  return active!=null&&active.sender!=null&&active.sender.id.equals(id)?active:null;
 }
 static void cancel(String id){Near n=outgoing(id);if(n!=null)n.end("Cancelled");}
 static void choose(String id,String endpoint,String key){
  Near n=outgoing(id);if(n!=null)n.request(endpoint,key);
 }
 static void confirm(String id){
  Near n=outgoing(id);
  if(n!=null&&n.pending){n.screenMessage("Waiting for recipient…");n.accept();}
 }
 static void decide(String id,boolean yes){
  Near n=active;
  if(n==null||n.sender!=null||!n.prompt.equals(id)||!n.pending){
   ClipStage stage=ClipStage.pending.get(id);if(stage!=null)stage.complete(false);return;
  }
  if(yes&&SystemClock.elapsedRealtime()<n.approveUntil)n.accept();else n.end(null);
 }
 static String tap(){
  Near n=active;
  if(n==null||n.sender!=null||!n.advertising||n.endpoint!=null||!enabled())return null;
  String key=n.ticket.issue(SystemClock.elapsedRealtime());
  main.removeCallbacks(n.expireTap);main.postDelayed(n.expireTap,30000);
  return n.beacon+key;
 }
 static void tapped(String id,String token){
  Near n=outgoing(id);if(n==null||n.endpoint!=null)return;
  n.tapped=token;n.screenMessage("Phone tapped · locating receiver…");n.found();
 }

 final Context context;
 final NearSend sender;
 final ConnectionsClient client;
 final NotificationManager nm;
 final String beacon=PeerWire.id().substring(0,12),prompt="near-"+PeerWire.id();
 final Map<String,String> names=new LinkedHashMap<>(),tags=new HashMap<>();
 String endpoint,tapped,tapKey,other;
 final NearWire.Tap ticket=new NearWire.Tap();
 long streamId,ackId,approveUntil;
 boolean advertising,pending,approved,streaming,saved,temporary;
 byte[] auth;
 NearWire.Offer offer;
 List<PeerWire.Item> items;
 volatile Closeable stream;
 volatile Thread worker;
 final Runnable expireTap=ticket::clear;
 final Runnable expiry=()->end("Nearby timed out");
 Near(Context c,NearSend s){
  context=c.getApplicationContext();sender=s;
  nm=context.getSystemService(NotificationManager.class);
  client=Nearby.getConnectionsClient(context);
 }
 String name(){return NearWire.label(context.getSharedPreferences("laptop",0).getString("deviceName",Build.MODEL));}
 NearShare screen(){
  NearShare ui=NearShare.current;
  return ui!=null&&sender!=null&&ui.id.equals(sender.id)?ui:null;
 }
 void screenMessage(String text){if(screen()!=null)screen().message(text);}
 void timeout(long ms){main.removeCallbacks(expiry);main.postDelayed(expiry,ms);}
 void watch(Task<Void> task,String failure){
  task.addOnFailureListener(e->{if(active==this)end(failure);});
 }
 void advertise(){
  AdvertisingOptions opts=new AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).setLowPower(true).build();
  try{
   Task<Void> start=client.startAdvertising(beacon+"|"+name(),NearWire.SERVICE,connections,opts);
   start.addOnSuccessListener(v->{if(active==this)advertising=true;});
   start.addOnFailureListener(e->{
    if(active!=this)return;
    // Radio unavailable. Retry on the next Bluetooth state change or user action.
    end("Nearby unavailable. Check Bluetooth, permissions and Google Play services.",false);
   });
  }catch(RuntimeException e){end("Nearby unavailable",false);}
 }
 void prepare(ClipData clip){
  timeout(120000);
  worker=new Thread(()->{
   try{
    Picked picked=new Picked(context.getContentResolver());
    for(int i=0;i<clip.getItemCount();i++)picked.add(clip.getItemAt(i).getUri());
    main.post(()->{if(active==this){items=picked.items;discover();}});
   }catch(Exception e){fail("Cannot read selection");}
  },"Nearby selection");worker.start();
 }
 void discover(){
  timeout(30000);found();
  if(endpoint!=null)return;
  DiscoveryOptions opts=new DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build();
  watch(client.startDiscovery(NearWire.SERVICE,new EndpointDiscoveryCallback(){
   public void onEndpointFound(String id,DiscoveredEndpointInfo info){
    if(active!=Near.this||endpoint!=null||!NearWire.SERVICE.equals(info.getServiceId()))return;
    String value=info.getEndpointName();
    if(value.length()<14||value.charAt(12)!='|'||!value.substring(0,12).matches("[0-9a-f]{12}"))return;
    names.put(id,NearWire.label(value.substring(13)));tags.put(id,value.substring(0,12));found();
   }
   public void onEndpointLost(String id){
    if(active!=Near.this||endpoint!=null)return;
    names.remove(id);tags.remove(id);found();
   }
  },opts),"Cannot search. Check Bluetooth, permissions and Google Play services.");
 }
 void found(){
  if(tapped!=null){
   for(String id:tags.keySet())if(tapped.startsWith(tags.get(id))){request(id,tapped.substring(12));return;}
   return;
  }
  if(screen()!=null)screen().list(names);
 }
 void request(String id,String key){
  if(endpoint!=null||!names.containsKey(id)||items==null)return;
  endpoint=id;other=names.get(id);tapKey=key;tapped=null;
  client.stopDiscovery();timeout(30000);screenMessage("Connecting to "+other+"…");
  try{
   offer=new NearWire.Offer(name(),items.size(),PeerWire.validate(items),key!=null);
   watch(client.requestConnection(offer.encode(key),id,connections),"Could not reach that phone");
  }catch(Exception e){end("Invalid selection");}
 }
 final ConnectionLifecycleCallback connections=new ConnectionLifecycleCallback(){
  public void onConnectionInitiated(String id,ConnectionInfo info){
   if(active!=Near.this)return;
   if(sender==null){
    if(!enabled()||endpoint!=null||!info.isIncomingConnection()){client.rejectConnection(id);return;}
    try{
     tapKey=ticket.take(SystemClock.elapsedRealtime());
     offer=NearWire.Offer.parse(info.getEndpointName(),tapKey);
     if(!offer.tap)tapKey=null;
    }catch(Exception e){client.rejectConnection(id);return;}
    other=offer.name;endpoint=id;advertising=false;client.stopAdvertising();
   }else if(!id.equals(endpoint)||info.isIncomingConnection()||pending||approved){client.rejectConnection(id);return;}
   auth=info.getRawAuthenticationToken();
   pending=true;approveUntil=SystemClock.elapsedRealtime()+60000;timeout(60000);
   String digits=info.getAuthenticationDigits();
   if(sender==null){
    String summary=offer.describe()+" · "+android.text.format.Formatter.formatFileSize(context,offer.size);
    String title=other+" · "+(offer.tap?"NFC tap":"Check "+digits);
    Notification.Builder b=listener.options(listener.incoming(title,summary)
      .setTimeoutAfter(60000)
      ,prompt,title+" · "+summary);
    nm.notify(PROMPT,b.build());
   }else if(offer.tap){screenMessage("Waiting for "+other+"…");accept();}
   else if(screen()!=null)screen().confirm(other,digits);
   else end(null);
  }
  public void onConnectionResult(String id,ConnectionResolution result){
   if(active!=Near.this||!id.equals(endpoint))return;
   if(!approved||!result.getStatus().isSuccess()){end("Declined or disconnected");return;}
   timeout(60000);
   if(sender==null){
    try{control(signal(NearWire.READY));}catch(Exception e){end("Verification failed");}
   }
  }
  public void onDisconnected(String id){
   if(active==Near.this&&id.equals(endpoint))end(saved?"Saved in Download/Drop1":"Disconnected");
  }
 };
 void accept(){
  if(!pending)return;
  pending=false;approved=true;nm.cancel(PROMPT);timeout(65000);
  watch(client.acceptConnection(endpoint,payloads),"Could not accept connection");
 }
 byte[] signal(String role)throws Exception{
  return offer.tap?NearWire.proof(tapKey,auth,role):role.getBytes(StandardCharsets.US_ASCII);
 }
 void control(byte[] message){
  Payload p=Payload.fromBytes(message);
  if(saved)ackId=p.getId();
  watch(client.sendPayload(endpoint,p),"Could not confirm transfer");
 }
 final PayloadCallback payloads=new PayloadCallback(){
  public void onPayloadReceived(String id,Payload p){
   if(active!=Near.this||!id.equals(endpoint)||!approved)return;
   try{
    if(sender!=null&&p.getType()==Payload.Type.BYTES){
     if(!streaming&&MessageDigest.isEqual(signal(NearWire.READY),p.asBytes())){upload();return;}
     if(streaming&&MessageDigest.isEqual(signal(NearWire.SAVED),p.asBytes())){end("Sent to "+other);return;}
    }else if(sender==null&&!streaming&&p.getType()==Payload.Type.STREAM){
     download(p);return;
    }
    end("Unexpected transfer");
   }catch(Exception e){end("Could not verify transfer");}
  }
  public void onPayloadTransferUpdate(String id,PayloadTransferUpdate update){
   if(active!=Near.this||!id.equals(endpoint))return;
   if(update.getStatus()==PayloadTransferUpdate.Status.FAILURE||update.getStatus()==PayloadTransferUpdate.Status.CANCELED){
    end(saved?"Saved in Download/Drop1":"Transfer interrupted");return;
   }
   if(saved&&update.getPayloadId()==ackId&&update.getStatus()==PayloadTransferUpdate.Status.SUCCESS){
    end("Saved in Download/Drop1");return;
   }
   if(update.getPayloadId()==streamId)timeout(120000);
  }
 };
 void fail(String reason){main.post(()->{if(active==this)end(reason);});}
 void upload()throws Exception{
  streaming=true;timeout(120000);
  byte[] prefix=signal("sender");
  ParcelFileDescriptor[] pipe=ParcelFileDescriptor.createPipe();
  OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);stream=out;
  List<PeerWire.Item> selected=items;
  Payload data=Payload.fromStream(pipe[0]);streamId=data.getId();
  watch(client.sendPayload(endpoint,data),"Unable to send");
  nm.notify(17,sender.note("Sending "+offer.describe()+" to "+other));
  if(screen()!=null)screen().complete(true,null);
  worker=new Thread(()->{
   try(TransferPower power=new TransferPower(context);OutputStream target=out){
    target.write(prefix);NearWire.write(target,selected);
   }catch(Exception e){fail("File unavailable or transfer interrupted");}
  },"Nearby upload");worker.start();
 }
 void download(Payload p)throws Exception{
  streaming=true;timeout(120000);streamId=p.getId();
  byte[] expected=signal("sender");
  InputStream raw=p.asStream().asInputStream();stream=raw;
  nm.notify(PROMPT,listener.note("Receiving "+offer.describe(),other,"listen").setContentIntent(null).build());
  NearWire.Offer accepted=offer;
  worker=new Thread(()->{
   try(TransferPower power=new TransferPower(context);InputStream in=raw){
    PeerWire.verify(new DataInputStream(in),expected);
    ClipStage stage=ClipStage.pending.get(prompt);
    PeerWire.Sink sink=stage==null?new Downloads(context):stage;
    BatchReader.read(in,accepted.count,accepted.size,sink::save);
    main.post(()->{
     if(active!=this)return;
     saved=true;if(stage!=null){stage.complete(true);temporary=true;}timeout(10000);
     try{control(signal(NearWire.SAVED));}catch(Exception e){end("Saved in Download/Drop1");}
    });
   }catch(Exception e){fail("Transfer incomplete. Check storage and retry.");}
  },"Nearby download");worker.start();
 }
 void end(String text){end(text,true);}
 void end(String text,boolean restart){
  if(active!=this)return;
  ClipStage stage=ClipStage.pending.get(prompt);if(stage!=null)stage.complete(false);
  active=null;main.removeCallbacks(expiry);main.removeCallbacks(expireTap);
  if(pending&&endpoint!=null)client.rejectConnection(endpoint);
  client.stopDiscovery();client.stopAdvertising();client.stopAllEndpoints();
  if(worker!=null)worker.interrupt();
  if(stream!=null)try{stream.close();}catch(IOException ignored){}
  ticket.clear();names.clear();tags.clear();tapped=null;tapKey=null;auth=null;
  nm.cancel(PROMPT);
  if(sender!=null){
   if(screen()!=null)screen().complete(false,text);
   else if(text!=null)nm.notify(RESULT,new Notification.Builder(context,"near-send").setSmallIcon(R.drawable.d384)
     .setContentTitle("Drop1 Nearby").setContentText(text).setAutoCancel(true).build());
   sender.stopSelf();
  }else if(listener!=null&&text!=null&&!temporary){
   nm.notify(RESULT,listener.note("Drop1 Nearby",text,"listen").setContentIntent(null).setAutoCancel(true).build());
  }
  other=null;endpoint=null;items=null;offer=null;
  if(restart)main.postDelayed(Near::refresh,750);
 }
}
