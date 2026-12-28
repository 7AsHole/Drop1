package local.dropone;

import android.content.*;
import android.net.nsd.*;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

@SuppressWarnings("deprecation")
final class Discovery {
 static final String TYPE="_drop1._tcp";
 private static final Object PC_LOCK=new Object(),BROWSE_LOCK=new Object();
 private static volatile LaptopSession current;
 private static volatile long retryAfter;
 private static volatile long generation;
 private static final Map<String,Long> recent=new ConcurrentHashMap<>();
 private static final Map<String,String> hints=new ConcurrentHashMap<>();
 private static volatile long hintTime;
 private static long now(){return SystemClock.elapsedRealtime();}
 static void networkChanged(){
  generation++;current=null;retryAfter=0;hintTime=0;hints.clear();recent.clear();
 }
 static void failed(String base){
  LaptopSession old=current;
  if(old!=null&&old.base.equals(base)){current=null;recent.remove(Devices.PC);}
 }
 static void online(String id){recent.put(id,now());}
 static boolean seen(String id){Long when=recent.get(id);return when!=null&&now()-when<18000;}
 static String tag(String id){
  try{return "Drop1-P-"+LaptopSession.hex(MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.US_ASCII))).substring(0,24);}
  catch(Exception e){throw new IllegalStateException(e);}
 }

 static final class Publisher implements NsdManager.RegistrationListener {
  final NsdManager manager;
  volatile boolean closed;
  Publisher(Context c,String id,String ip){
   manager=c.getSystemService(NsdManager.class);
   NsdServiceInfo info=new NsdServiceInfo();
   info.setServiceType(TYPE);info.setServiceName(tag(id));info.setPort(PeerWire.PORT);info.setAttribute("v4",ip);
   try{manager.registerService(info,NsdManager.PROTOCOL_DNS_SD,this);}catch(RuntimeException ignored){}
  }
  public void close(){closed=true;try{manager.unregisterService(this);}catch(RuntimeException ignored){}}
  public void onRegistrationFailed(NsdServiceInfo i,int code){}
  public void onUnregistrationFailed(NsdServiceInfo i,int code){}
  public void onServiceRegistered(NsdServiceInfo i){if(closed)close();}
  public void onServiceUnregistered(NsdServiceInfo i){}
 }

 static boolean privateIP(String ip){
  if(ip==null||!ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))return false;
  try{return InetAddress.getByName(ip).isSiteLocalAddress();}catch(Exception e){return false;}
 }
 static final class Browse implements NsdManager.DiscoveryListener{
  final BlockingQueue<NsdServiceInfo> found=new ArrayBlockingQueue<>(32);
  public void onServiceFound(NsdServiceInfo i){if(i.getServiceName().startsWith("Drop1-"))found.offer(i);}
  public void onServiceLost(NsdServiceInfo i){}
  public void onDiscoveryStarted(String type){}
  public void onDiscoveryStopped(String type){}
  public void onStartDiscoveryFailed(String t,int code){}
  public void onStopDiscoveryFailed(String t,int code){}
 }
 private static String resolve(NsdManager manager,NsdServiceInfo info)throws InterruptedException{
  ArrayBlockingQueue<String> result=new ArrayBlockingQueue<>(1);
  manager.resolveService(info,new NsdManager.ResolveListener(){
   public void onResolveFailed(NsdServiceInfo i,int code){result.offer("");}
   public void onServiceResolved(NsdServiceInfo i){
    String ip="";
    if(i.getPort()==8787||i.getPort()==PeerWire.PORT){
     InetAddress a=i.getHost();
     if(a instanceof Inet4Address)ip=a.getHostAddress();
     else if(i.getAttributes().containsKey("v4"))ip=new String(i.getAttributes().get("v4"),StandardCharsets.US_ASCII);
    }
    result.offer(ip);
   }
  });
  return result.poll(1500,TimeUnit.MILLISECONDS);
 }
 // Serialize resolves for older Android versions. Never keep a multicast scan running at idle.
 static List<String> candidates(Context c,String prefix)throws InterruptedException{
  synchronized(BROWSE_LOCK){
   Set<String> ips=new LinkedHashSet<>();
   long start=now(),epoch=generation;
   if(hintTime!=0&&start-hintTime<12000){
    for(Map.Entry<String,String> e:hints.entrySet())if(e.getKey().startsWith(prefix))ips.add(e.getValue());
    if(!ips.isEmpty())return new ArrayList<>(ips);
   }
   NsdManager manager=c.getSystemService(NsdManager.class);
   Browse listener=new Browse();
   try{
    manager.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,listener);
    long until=start+4200;
    Set<String> tried=new HashSet<>();
    while(epoch==generation&&now()<until){
     NsdServiceInfo info=listener.found.poll(Math.max(1,until-now()),TimeUnit.MILLISECONDS);
     if(info==null)break;
     String n=info.getServiceName();
     if(!n.startsWith(prefix)||!tried.add(n))continue;
     String ip=resolve(manager,info);
     if(privateIP(ip)&&epoch==generation){
      ips.add(ip);hints.put(n,ip);
      if(prefix.startsWith("Drop1-P"))break;
      until=Math.min(until,now()+650);
     }
    }
    if(epoch==generation)hintTime=now();
   }catch(RuntimeException ignored){}finally{
    try{manager.stopServiceDiscovery(listener);}catch(RuntimeException ignored){}
   }
   return new ArrayList<>(ips);
  }
 }
 static LaptopSession laptop(Context c,String token,boolean background)throws Exception{
  synchronized(PC_LOCK){
   LaptopSession cached=current;
   if(cached!=null&&cached.valid(token))return cached;
   if(background&&now()<retryAfter)throw new IOException("Laptop offline");
   SharedPreferences prefs=c.getSharedPreferences("laptop",0);
   long epoch=generation;
   String saved=android.net.Uri.parse(prefs.getString("address","")).getHost();
   for(int pass=0;pass<2;pass++){
    List<String> ips=pass==0?Collections.singletonList(saved):candidates(c,"Drop1-W-");
    for(String ip:ips){
     if(!privateIP(ip))continue;
     LaptopSession next;
     try{next=LaptopSession.login(ip,token);}catch(IOException e){continue;}
     if(epoch!=generation||!token.equals(prefs.getString("token","")))throw new IOException("Connection changed");
     if(!next.base.equals(prefs.getString("address","")))prefs.edit().putString("address",next.base).apply();
     current=next;retryAfter=0;online(Devices.PC);return next;
    }
   }
   retryAfter=now()+20000;
   throw new IOException("Laptop offline. Check Wi-Fi and Drop1 v1.4.");
  }
 }
 static PeerWire.Device phone(Devices store,PeerWire.Device saved)throws Exception{
  long epoch=generation;
  for(int pass=0;pass<2;pass++){
   List<String> ips=pass==0?Collections.singletonList(saved.host):candidates(store.context,tag(saved.id));
   for(String ip:ips){
    if(!privateIP(ip))continue;
    PeerWire.Device candidate=new PeerWire.Device(saved.id,saved.name,ip,saved.secret);
    try{PeerWire.connect(store.self(),candidate,PeerWire.PORT,Collections.emptyList(),null);}
    catch(IOException e){continue;}
    PeerWire.Device latest=store.find(saved.id);
    if(epoch!=generation||latest==null||!saved.secret.equals(latest.secret))throw new IOException("Pairing changed");
    if(!ip.equals(latest.host))store.move(latest,ip);
    online(saved.id);return candidate;
   }
  }
  throw new IOException(saved.name+" offline. Check Wi-Fi and background listening.");
 }
 static boolean probe(Devices store,PeerWire.Device d){
  try{
   if(Devices.PC.equals(d.id)){
    Link l=new Link(store.context);l.read(l.open("GET","/ping"));online(d.id);
   }else phone(store,d);
   return true;
  }catch(Exception e){return false;}
 }
}
