package local.dropone;

import android.content.Context;
import android.net.wifi.p2p.*;
import android.os.*;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.NetworkCapabilities;
import android.net.LinkProperties;
import android.net.wifi.WifiNetworkSpecifier;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** One temporary, non-persistent group. Never disconnect an existing group. */
final class Direct implements AutoCloseable {
 static final long THRESHOLD=10L*1024*1024;
 static final int PORT=8799;
 static final AtomicReference<Direct> live=new AtomicReference<>();
 static final ScheduledExecutorService timer=new ScheduledThreadPoolExecutor(1,r->new Thread(r,"Drop1 direct cleanup"));
 final WifiP2pManager manager;
 final WifiP2pManager.Channel channel;
 final String name;
 final String owner;
 volatile String ip;
 volatile PeerWire listener;
 volatile boolean requested,closed;
 volatile LaptopSession laptop;
 volatile Network network;
 ConnectivityManager connectivity;
 ConnectivityManager.NetworkCallback callback;
 static volatile long retryAfter;
 ScheduledFuture<?> expiry;
 Direct(Context c,String owner,String key)throws Exception{
  this.owner=owner;
  name="DIRECT-"+key.substring(0,2)+"-Drop1-"+key.substring(2,12);
  manager=Objects.requireNonNull(c.getSystemService(WifiP2pManager.class));
  channel=Objects.requireNonNull(manager.initialize(c.getApplicationContext(),Looper.getMainLooper(),null));
 }
 static String permission(){return Build.VERSION.SDK_INT>=33?"android.permission.NEARBY_WIFI_DEVICES":"android.permission.ACCESS_FINE_LOCATION";}
 static boolean supported(Context c){
  return c.checkSelfPermission(permission())==0&&c.getPackageManager().hasSystemFeature("android.hardware.wifi.direct");
 }
 interface Query<T>{void send(Consumer<T> cb);}
 static <T> T query(Query<T> q)throws Exception{
  CompletableFuture<T> result=new CompletableFuture<>();
  q.send(result::complete);return result.get(1300,TimeUnit.MILLISECONDS);
 }
 WifiP2pGroup group()throws Exception{return query(cb->manager.requestGroupInfo(channel,cb::accept));}
 static Direct open(Context c,String owner,String secret,PeerHost host)throws Exception{
  if(!supported(c)||live.get()!=null)throw new IOException("Wi-Fi Direct unavailable or busy");
  String key=LaptopSession.mac(secret,"drop1-wifi-direct-v19");
  Direct d=new Direct(c,owner,key);
  if(!live.compareAndSet(null,d)){d.channel.close();throw new IOException("Wi-Fi Direct busy");}
  try{
   if(d.group()!=null)throw new IOException("Another Wi-Fi Direct group is active");
   WifiP2pConfig.Builder builder=new WifiP2pConfig.Builder().setNetworkName(d.name)
    .setPassphrase(key.substring(12,44)).enablePersistentMode(false);
   if(host==null&&Devices.PC.equals(owner)){
    // Single-radio desktops normally host the group on their LAN channel.
    // Only use this hint for an upgrade from the same Wi-Fi network.
    android.net.wifi.WifiManager wifi=c.getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
    int frequency=wifi==null?-1:wifi.getConnectionInfo().getFrequency();
    if(frequency>=2412&&frequency<=2484)builder.setGroupOperatingFrequency(frequency);
    Thread.sleep(850);
   }
   WifiP2pConfig config=builder.build();
   CompletableFuture<Boolean> started=new CompletableFuture<>();
   WifiP2pManager.ActionListener action=new WifiP2pManager.ActionListener(){
    public void onSuccess(){started.complete(true);}
    public void onFailure(int reason){Log.i("Drop1","Direct setup unavailable ("+reason+")");started.complete(false);}
   };
   d.requested=true;
   if(host==null)d.manager.connect(d.channel,config,action);
   else d.manager.createGroup(d.channel,config,action);
   if(!started.get(2,TimeUnit.SECONDS))throw new IOException("Direct request declined");
   long end=SystemClock.elapsedRealtime()+6500;
   do{
    Thread.sleep(320);
    WifiP2pGroup group=d.group();
    if(group==null||!d.name.equals(group.getNetworkName())||group.isGroupOwner()!=(host!=null))continue;
    WifiP2pInfo info=query(cb->d.manager.requestConnectionInfo(d.channel,cb::accept));
    if(info==null||!info.groupFormed||!(info.groupOwnerAddress instanceof Inet4Address)||!info.groupOwnerAddress.isSiteLocalAddress())continue;
    d.ip=info.groupOwnerAddress.getHostAddress();
    if(host!=null){
     if(PeerHost.live!=host)throw new IOException("Listener stopped");
     d.listener=new PeerWire(host,info.groupOwnerAddress,PORT);
     d.expire(45);
    }
    Log.i("Drop1","Direct group ready");return d;
   }while(SystemClock.elapsedRealtime()<end);
   throw new IOException("Direct link timed out");
  }catch(Exception e){d.close();throw e;}
 }
 synchronized void expire(int seconds){
  if(expiry!=null)expiry.cancel(false);
  if(!closed)expiry=timer.schedule(()->{
   synchronized(this){if(expiry!=null&&expiry.getDelay(TimeUnit.MILLISECONDS)<=0)close();}
  },seconds,TimeUnit.SECONDS);
 }
 public synchronized void close(){
  if(closed)return;
  closed=true;
  if(expiry!=null)expiry.cancel(false);
  if(listener!=null)listener.close();
  try{
   if(callback!=null)connectivity.unregisterNetworkCallback(callback);
   if(requested){
    WifiP2pGroup g=group();
    if(g!=null&&name.equals(g.getNetworkName()))manager.removeGroup(channel,null);
    else if(g==null)manager.cancelConnect(channel,null);
   }
  }catch(Exception ignored){}
  finally{try{channel.close();}catch(RuntimeException ignored){}finally{live.compareAndSet(this,null);}}
 }
 static void host(PeerHost host,PeerWire.Device peer)throws Exception{
  Direct current=live.get();
  if(current!=null&&current.listener!=null&&current.owner.equals(peer.id)&&!current.closed){
   synchronized(current){if(current.expiry!=null&&!current.closed){current.expire(45);return;}}
  }
  if(host==null)throw new IOException("Enable listening first");
  try(TransferPower power=new TransferPower(host.service)){open(host.service,peer.id,peer.secret,host);}
 }
 // Windows also advertises its autonomous group as a WPA2 access point.
 // Bind just this transfer to the selected network, never the entire process.
 static Direct compatible(Link link,boolean manual)throws Exception{
  String key=LaptopSession.mac(link.token,"drop1-wifi-direct-v19");
  Direct d=new Direct(link.context,Devices.PC,key);
  if(!live.compareAndSet(null,d)){d.channel.close();throw new IOException("Wi-Fi Direct busy");}
  try{
   WifiNetworkSpecifier spec=new WifiNetworkSpecifier.Builder().setSsid(d.name)
    .setWpa2Passphrase(key.substring(12,44)).build();
   NetworkRequest request=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build();
   CompletableFuture<Network> answer=new CompletableFuture<>();
   d.connectivity=link.context.getSystemService(ConnectivityManager.class);
   d.callback=new ConnectivityManager.NetworkCallback(){
    public void onAvailable(Network n){answer.complete(n);}
    public void onUnavailable(){answer.completeExceptionally(new IOException("Direct access declined or unavailable"));}
   };
   int timeout=manual?30000:7000;
   d.connectivity.requestNetwork(request,d.callback,timeout);
   d.network=answer.get(timeout+500L,TimeUnit.MILLISECONDS);
   LinkProperties props=d.connectivity.getLinkProperties(d.network);
   if(props==null)throw new IOException("No direct network");
   InetAddress server=Build.VERSION.SDK_INT>=30?props.getDhcpServerAddress():null;
   if(server==null)for(android.net.RouteInfo route:props.getRoutes()){
    if(route.hasGateway()&&route.getGateway() instanceof Inet4Address){server=route.getGateway();break;}
   }
   d.ip=server==null?"192.168.137.1":server.getHostAddress();
   d.laptop=LaptopSession.login(d.ip,link.token,d.network::openConnection);
   link.prefs.edit().putBoolean("directCompatible",true).apply();
   retryAfter=0;
   if(manual){d.expire(45);Discovery.online(Devices.PC);}
   Log.i("Drop1","Windows Direct connection verified");
   return d;
  }catch(Exception e){d.close();throw e;}
 }
 static void setup(Link link)throws Exception{
  if(live.get()!=null)throw new IOException("Wi-Fi Direct busy");
  try{link.read(link.open("POST","/direct"));}catch(Exception ignored){}
  compatible(link,true);
 }
 static Direct joinLaptop(Link link,boolean manual)throws Exception{
  if(link.prefs.getBoolean("directCompatible",false))return compatible(link,manual);
  Direct d=open(link.context,Devices.PC,link.token,null);
  try{
   d.laptop=LaptopSession.login(d.ip,link.token);
   if(manual){d.expire(45);Discovery.online(Devices.PC);}
   return d;
  }catch(Exception e){d.close();throw e;}
 }
 static Direct laptop(Link link,long size){
  Direct existing=live.get();
  if(existing!=null&&existing.laptop!=null&&existing.laptop.owner.equals(link.token)&&existing.claim())return existing;
  if(SystemClock.elapsedRealtime()<retryAfter||size<THRESHOLD||!supported(link.context)||existing!=null)return null;
  try{
   if(!"ready".equals(link.read(link.open("POST","/direct"))))return null;
   try{return joinLaptop(link,false);}
   catch(Exception e){retryAfter=SystemClock.elapsedRealtime()+600000;finish(link);throw e;}
  }catch(Exception e){Log.i("Drop1","Direct unavailable, using LAN: "+e.getClass().getSimpleName());return null;}
 }
 synchronized boolean claim(){
  if(closed||expiry==null)return false;
  expiry.cancel(false);expiry=null;return true;
 }
 static void finish(Link link){
  try{link.read(link.open("POST","/direct/end"));}catch(Exception ignored){}
 }
 static void phone(Devices store,PeerWire.Device saved,List<PeerWire.Item> items,Sender sender)throws Exception{
  PeerWire.Device lan=null;
  try{lan=Discovery.phone(store,saved);}catch(IOException offline){if(!supported(sender))throw offline;}
  if(lan==null||(PeerWire.validate(items)>=THRESHOLD&&supported(sender))){
   Direct direct=null;PeerWire.Device peer=null;
   try{
    if(lan!=null)PeerWire.prepare(store.self(),lan,PeerWire.PORT);
    direct=open(sender,saved.id,saved.secret,null);
    peer=new PeerWire.Device(saved.id,saved.name,direct.ip,saved.secret);
    PeerWire.connect(store.self(),peer,PORT,Collections.emptyList(),null);
   }catch(Exception e){
    if(direct!=null)direct.close();direct=null;
    if(lan==null)throw new IOException("On the receiving phone, choose Host Wi-Fi Direct");
    Log.i("Drop1","Direct unavailable, using LAN");
   }
   if(direct!=null){
    try{PeerWire.connect(store.self(),peer,PORT,items,sender);}
    finally{direct.close();}
    return;
   }
  }
  PeerWire.connect(store.self(),lan,PeerWire.PORT,items,sender);
 }
}
