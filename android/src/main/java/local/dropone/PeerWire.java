package local.dropone;

import java.io.*;
import java.net.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/** One TCP connection per action. The QR secret never goes over the wire.
 * Authentication is mutual. File contents are plaintext on the trusted LAN. */
final class PeerWire implements Closeable {
 static final int PORT=8788;
 static final int APPROVAL_MS=5*60*1000;
 // Allow time for delivery and the return trip after a last-second decision.
 static final int RESPONSE_MS=APPROVAL_MS+30000;
 static boolean awaitDecision(BlockingQueue<Boolean> response)throws InterruptedException{
  return Boolean.TRUE.equals(response.poll(APPROVAL_MS,TimeUnit.MILLISECONDS));
 }
 static final class Device {
  final String id,name,host,secret;
  Device(String id,String name,String host,String secret){
   this.id=id;this.name=name;this.host=host;this.secret=secret;
  }
 }
 interface Input {InputStream open() throws Exception;}
 static final class Item {
  final String name;final long size;final Input source;
  Item(String name,long size,Input source)throws IOException{
   if(name==null||size<0||name.getBytes(StandardCharsets.UTF_8).length>2048||name.endsWith("/")&&size!=0)
    throw new IOException("Invalid path or size");
   String[] segments=path(name).split("/",-1);
   if(segments.length>64)throw new IOException("Folder too deep");
   for(String part:segments)leaf(part);
   this.name=name;this.size=size;this.source=source;
  }
 }
 static final int MAX_ITEMS=8192;
 static String path(String name){return name.endsWith("/")?name.substring(0,name.length()-1):name;}
 static String leaf(String s)throws IOException{
  if(s.isEmpty()||s.equals(".")||s.equals("..")||s.indexOf('/')>=0||s.indexOf('\\')>=0||s.chars().anyMatch(Character::isISOControl))
   throw new IOException("Unsafe file name");
  return s;
 }
 static class Check {
  final Set<String> folders=new HashSet<>(),seen=new HashSet<>();
  long total;int paths;
  void add(Item f)throws IOException{
   String p=path(f.name);int slash=p.lastIndexOf('/');
   paths+=f.name.length();
   if(seen.size()>=MAX_ITEMS||paths>4*1024*1024||!seen.add(p.toLowerCase(Locale.ROOT))||
      slash>=0&&!folders.contains(p.substring(0,slash))||Long.MAX_VALUE-total<f.size)
    throw new IOException("Invalid, duplicate or oversized selection");
   if(f.name.endsWith("/"))folders.add(p);
   total+=f.size;
  }
 }
 static long validate(List<Item> items)throws IOException{
  Check check=new Check();for(Item item:items)check.add(item);return check.total;
 }
 interface Sink {void save(Item file,InputStream stream)throws Exception;}
 interface Endpoint {
  default AutoCloseable activeTransfer(){return ()->{};}
  default boolean prepare(Device peer){return false;}
  default AutoCloseable direct(Device peer,int port)throws IOException{return ()->{};}
  Device self();
  Device lookup(String id);
  void paired(Device d)throws Exception;
  boolean accept(Device sender,List<Item> files)throws Exception;
  Sink receiver();
  void received(int count);
 }
 interface Progress {default void approved(){} void update(int index,long bytes,long size);}
 final Endpoint endpoint;
 private final ServerSocket server;
 private final ThreadPoolExecutor clients=new ThreadPoolExecutor(0,4,20,TimeUnit.SECONDS,new SynchronousQueue<>());
 private final Set<Socket> active=ConcurrentHashMap.newKeySet();
 private String invite="";
 private long expires;
 PeerWire(Endpoint e,InetAddress local,int port)throws IOException{
  endpoint=e;server=new ServerSocket();server.setReuseAddress(true);
  server.bind(new InetSocketAddress(local,port),8);
  new Thread(this::loop,"Drop1 listener").start();
 }
 int port(){return server.getLocalPort();}
 static String id(){return UUID.randomUUID().toString().replace("-","");}
 synchronized String invite(){
  invite=id()+id();expires=System.nanoTime()+TimeUnit.MINUTES.toNanos(5);return invite;
 }
 synchronized void cancel(){invite="";}
 private synchronized String invitation()throws IOException{
  if(invite.isEmpty()||System.nanoTime()>expires)throw new IOException("Expired QR");
  return invite;
 }
 private void loop(){
  while(!server.isClosed()){
   try{
    Socket s=server.accept();
    try{clients.execute(()->{
     active.add(s);
     try(Socket socket=s){
      if(!server.isClosed())handle(socket);
     }catch(Exception ignored){}finally{active.remove(s);}
    });}catch(RejectedExecutionException full){s.close();}
   }catch(IOException closed){break;}
  }
 }
 public void close(){
  cancel();try{server.close();}catch(IOException ignored){}
  for(Socket s:active)try{s.close();}catch(IOException ignored){}
  clients.shutdownNow();
 }
 static byte[] proof(String secret,String challenge)throws Exception{
  Mac mac=Mac.getInstance("HmacSHA256");
  mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.US_ASCII),"HmacSHA256"));
  return mac.doFinal(challenge.getBytes(StandardCharsets.UTF_8));
 }
 static void verify(DataInputStream in,byte[] expected)throws IOException{
  byte[] actual=new byte[expected.length];in.readFully(actual);
  if(!MessageDigest.isEqual(expected,actual))throw new IOException("Device verification failed");
 }
 static String identity(DataInputStream in)throws IOException{
  String id=in.readUTF();if(!id.matches("[a-f0-9]{32}"))throw new IOException("Invalid device");return id;
 }
 static String label(DataInputStream in)throws IOException{
  String name=in.readUTF().trim();if(name.isEmpty()||name.length()>32||name.chars().anyMatch(Character::isISOControl))throw new IOException("Invalid name");return name;
 }
 static DataInputStream input(Socket s)throws IOException{return new DataInputStream(new BufferedInputStream(s.getInputStream(),65536));}
 static DataOutputStream output(Socket s)throws IOException{return new DataOutputStream(new BufferedOutputStream(s.getOutputStream(),65536));}
 private void handle(Socket s)throws Exception{
  s.setSoTimeout(12000);
  DataInputStream in=input(s);DataOutputStream out=output(s);
  if(in.readInt()!=0x44315031)return;
  boolean pairing=in.readBoolean();
  String remote=identity(in),name=label(in),nonce=identity(in);
  Device me=endpoint.self(),known=endpoint.lookup(remote);
  if(remote.equals(me.id)||(!pairing&&known==null))return;
  String key=pairing?invitation():known.secret;
  String fresh=id();
  String transcript=pairing+"|"+remote+"|"+me.id+"|"+nonce+"|"+fresh+"|"+name.length()+":"+name+me.name;
  out.writeUTF(me.id);out.writeUTF(me.name);out.writeUTF(fresh);out.write(proof(key,"host|"+transcript));out.flush();
  verify(in,proof(key,"client|"+transcript));
  String address=s.getInetAddress().getHostAddress();
  if(pairing){
   synchronized(this){if(!invitation().equals(key))return;cancel();}
   endpoint.paired(new Device(remote,name,address,key));out.writeBoolean(true);out.flush();return;
  }
  int count=in.readInt();
  if(count==-1){out.writeBoolean(endpoint.prepare(known));out.flush();return;}
  if(count<1||count>MAX_ITEMS)return;
  List<Item> files=new ArrayList<>();
  Check check=new Check();
  for(int i=0;i<count;i++){
   Item entry=new Item(in.readUTF(),in.readLong(),null);
   check.add(entry);files.add(entry);
  }
  try(AutoCloseable route=endpoint.direct(known,port())){
  boolean ok=endpoint.accept(known,files);
  Device current=endpoint.lookup(remote);
  ok=ok&&current!=null&&current.secret.equals(key);
  out.writeBoolean(ok);out.flush();if(!ok)return;
  s.setSoTimeout(90000);
  try(AutoCloseable power=endpoint.activeTransfer()){
   Sink sink=endpoint.receiver();
   for(Item f:files){sink.save(f,in);out.writeBoolean(true);out.flush();}
   endpoint.received(count);
  }
  }
 }
 private static final Progress PREPARE=(i,s,n)->{};
 static void prepare(Device me,Device target,int port)throws Exception{
  connect(me,target,port,Collections.emptyList(),PREPARE);
 }
 static Device connect(Device me,Device target,int port,List<Item> files,Progress progress)throws Exception{
  boolean pairing=files==null;
  try(Socket s=new Socket()){
   boolean probe=!pairing&&files.isEmpty();
   s.connect(new InetSocketAddress(target.host,port),probe?1200:5000);s.setSoTimeout(probe?1600:12000);
   DataInputStream in=input(s);DataOutputStream out=output(s);
   String nonce=id();
   out.writeInt(0x44315031);out.writeBoolean(pairing);out.writeUTF(me.id);out.writeUTF(me.name);out.writeUTF(nonce);out.flush();
   String remote=identity(in),name=label(in),fresh=identity(in);
   if(!remote.equals(target.id))throw new IOException("Wrong device");
   String transcript=pairing+"|"+me.id+"|"+remote+"|"+nonce+"|"+fresh+"|"+me.name.length()+":"+me.name+name;
   verify(in,proof(target.secret,"host|"+transcript));
   out.write(proof(target.secret,"client|"+transcript));
   if(pairing){
    out.flush();if(!in.readBoolean())throw new IOException("Pairing failed");
    return new Device(remote,name,target.host,target.secret);
   }
   if(progress==PREPARE){s.setSoTimeout(12000);out.writeInt(-1);out.flush();if(!in.readBoolean())throw new IOException("Direct unavailable");return target;}
   if(probe){out.writeInt(0);out.flush();return target;}
   validate(files);
   out.writeInt(files.size());for(Item f:files){out.writeUTF(f.name);out.writeLong(f.size);}
   out.flush();s.setSoTimeout(RESPONSE_MS);
   if(!in.readBoolean())throw new IOException("Declined or expired");
   if(progress!=null)progress.approved();
   s.setSoTimeout(90000);
   for(int i=0;i<files.size();i++){
    Item f=files.get(i);
    if(!f.name.endsWith("/"))try(InputStream src=f.source.open()){copy(src,out,f.size,i,progress);}
    out.flush();if(!in.readBoolean())throw new IOException("Could not save "+f.name);
   }
   return target;
  }
 }
 static final ThreadLocal<Runnable> pulse=new ThreadLocal<>();
 static final ThreadLocal<byte[]> buffer=new ThreadLocal<>();
 static void copy(InputStream in,OutputStream out,long size,int index,Progress progress)throws IOException{
  if(size==0)return;
  Runnable notify=pulse.get();
  byte[] block=buffer.get();
  int capacity=(int)Math.min(256*1024,size);
  if(block==null||block.length<capacity){
   block=new byte[capacity];
   if(notify!=null)buffer.set(block);
  }
  long total=0;
  while(total<size){
   if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
   int length=(int)Math.min(size-total,block.length);
   // TCP and Android's HTTP stack can return a fraction of one packet per
   // read. Coalesce reads before crossing the storage or network boundary.
   int offset=0;
   while(offset<length){
    int n=in.read(block,offset,length-offset);
    if(n<=0)throw new EOFException("Incomplete file");
    offset+=n;
   }
   out.write(block,0,length);total+=length;
   if(notify!=null)notify.run();
   if(progress!=null)progress.update(index,total,size);
  }
 }
}
