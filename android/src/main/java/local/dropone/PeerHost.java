package local.dropone;
import android.app.*;
import android.content.*;
import android.net.*;
import android.provider.MediaStore;
import java.io.*;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class PeerHost implements PeerWire.Endpoint {
 static volatile PeerHost live;
 final Receiver service;
 final Devices store;
 final ConnectivityManager manager;
 final AtomicInteger next=new AtomicInteger(100);
 final ConcurrentMap<String,ArrayBlockingQueue<Boolean>> pending=new ConcurrentHashMap<>();
 volatile PeerWire wire;
 Discovery.Publisher publisher;
 Network bound;
 volatile String address;
 final ConnectivityManager.NetworkCallback changes=new ConnectivityManager.NetworkCallback(){
  public void onAvailable(Network n){bind();}
  public void onLost(Network n){bind();}
  public void onLinkPropertiesChanged(Network n,LinkProperties p){bind();}
 };
 PeerHost(Receiver s){
  service=s;store=new Devices(s);manager=s.getSystemService(ConnectivityManager.class);live=this;
  NetworkRequest request=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build();
  manager.registerNetworkCallback(request,changes);
  new Thread(this::bind,"Drop1 Wi-Fi").start();
 }
 synchronized void bind(){
  if(live!=this)return;
  InetAddress ip=null;Network wifi=null;
  for(Network n:manager.getAllNetworks()){
   NetworkCapabilities cap=manager.getNetworkCapabilities(n);LinkProperties props=manager.getLinkProperties(n);
   if(cap==null||props==null||!cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))continue;
   for(LinkAddress a:props.getLinkAddresses()){
    InetAddress candidate=a.getAddress();
    if(candidate instanceof Inet4Address&&candidate.isSiteLocalAddress()){ip=candidate;wifi=n;break;}
   }
   if(ip!=null)break;
  }
  if(ip!=null&&wifi.equals(bound)&&ip.getHostAddress().equals(address)&&wire!=null)return;
  bound=wifi;Discovery.networkChanged();if(publisher!=null)publisher.close();publisher=null;
  if(wire!=null)wire.close();wire=null;address=null;
  if(ip!=null)try{address=ip.getHostAddress();wire=new PeerWire(this,ip,PeerWire.PORT);publisher=new Discovery.Publisher(service,store.id(),address);}
  catch(IOException e){android.util.Log.w("Drop1","Can't listen on Wi-Fi",e);}
 }
 synchronized void close(){
  Direct d=Direct.live.get();
  if(d!=null&&d.listener!=null)Direct.timer.execute(d::close);
  if(publisher!=null)publisher.close();Discovery.networkChanged();live=null;manager.unregisterNetworkCallback(changes);if(wire!=null)wire.close();wire=null;
  for(ArrayBlockingQueue<Boolean> q:pending.values())q.offer(false);
 }
 public boolean prepare(PeerWire.Device peer){
  try{Direct.host(this,peer);return true;}catch(Exception unavailable){return false;}
 }
 final ThreadLocal<ClipStage> copying=new ThreadLocal<>();
 public AutoCloseable direct(PeerWire.Device peer,int port)throws IOException{
  AutoCloseable route=claim(peer,port);
  return ()->{
   ClipStage stage=copying.get();copying.remove();
   if(stage!=null)stage.complete(false);
   route.close();
  };
 }
 private AutoCloseable claim(PeerWire.Device peer,int port)throws IOException{
  if(port!=Direct.PORT)return ()->{};
  Direct d=Direct.live.get();
  if(d==null||!peer.id.equals(d.owner)||!d.claim())throw new IOException("Direct group expired");
  return d;
 }
 public PeerWire.Device self(){return store.self();}
 public PeerWire.Device lookup(String id){return store.find(id);}
 public void paired(PeerWire.Device d)throws Exception{
  store.save(d);
  service.nm.notify(6,service.note("Phone paired",d.name,"listen").setAutoCancel(true).build());
 }
 boolean decide(String id,boolean yes){
  ArrayBlockingQueue<Boolean> q=pending.get(id);return q!=null&&q.offer(yes);
 }
 public boolean accept(PeerWire.Device peer,List<PeerWire.Item> items)throws Exception{
  String id="peer-"+PeerWire.id();int number=next.incrementAndGet();
  ArrayBlockingQueue<Boolean> q=new ArrayBlockingQueue<>(1);
  pending.put(id,q);
  try{
   long total=0;StringBuilder names=new StringBuilder();
   for(PeerWire.Item item:items){total+=item.size;if(names.length()<500)names.append(item.name).append("\n");}
   String summary=items.size()==1?items.get(0).name:items.size()+" items";
   Notification n=service.options(service.incoming("From "+peer.name+" · "+android.text.format.Formatter.formatFileSize(service,total),summary)
    .setStyle(new Notification.BigTextStyle().bigText(names.toString().trim()))
    ,id,peer.name+" · "+summary)
    .setTimeoutAfter(PeerWire.APPROVAL_MS).build();
   service.nm.notify(number,n);
   boolean yes=PeerWire.awaitDecision(q);
   ClipStage stage=ClipStage.pending.get(id);
   if(stage!=null)copying.set(stage);
   return yes;
  }finally{pending.remove(id);service.nm.cancel(number);}
 }
 public AutoCloseable activeTransfer(){return new TransferPower(service);}
 public PeerWire.Sink receiver(){return copying.get()==null?new Downloads(service):copying.get();}
 public void received(int count){
  ClipStage stage=copying.get();copying.remove();
  if(stage!=null){stage.complete(true);return;}
  service.nm.notify(5,service.note("Saved in Download/Drop1",count==1?"1 item":count+" items","listen").setAutoCancel(true).build());
 }
}
