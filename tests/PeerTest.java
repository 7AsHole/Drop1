package local.dropone;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

class PeerTest implements PeerWire.Endpoint {
 final PeerWire.Device self;
 final Map<String,PeerWire.Device> paired=new ConcurrentHashMap<>();
 final Map<String,byte[]> saved=new ConcurrentHashMap<>();
 boolean approve=true,available;
 int setups;
 public boolean prepare(PeerWire.Device d){setups++;return available;}
 PeerTest(String name){self=new PeerWire.Device(PeerWire.id(),name,"127.0.0.1","");}
 public PeerWire.Device self(){return self;}
 public PeerWire.Device lookup(String id){return paired.get(id);}
 public void paired(PeerWire.Device peer){paired.put(peer.id,peer);}
 public boolean accept(PeerWire.Device d,List<PeerWire.Item> files){return approve;}
 public PeerWire.Sink receiver(){return this::save;}
 public void save(PeerWire.Item item,InputStream in)throws Exception{
  ByteArrayOutputStream data=new ByteArrayOutputStream();
  PeerWire.copy(in,data,item.size,0,null);saved.put(item.name,data.toByteArray());
 }
 public void received(int count){}
 interface Job{void run()throws Exception;}
 static void denied(Job j)throws Exception{try{j.run();throw new AssertionError("unexpected success");}catch(IOException expected){}}
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  PeerTest a=new PeerTest("Home"),b=new PeerTest("Travel"),c=new PeerTest("Other");
  InetAddress ip=InetAddress.getByName("127.0.0.1");
  try(PeerWire aa=new PeerWire(a,ip,0);PeerWire bb=new PeerWire(b,ip,0);PeerWire cc=new PeerWire(c,ip,0)){
   String secret=aa.invite();
   PeerWire.Device qr=new PeerWire.Device(a.self.id,"","127.0.0.1",secret);
   b.paired(PeerWire.connect(b.self,qr,aa.port(),null,null));
   denied(()->PeerWire.prepare(b.self,b.lookup(a.self.id),aa.port()));
   a.available=true;
   PeerWire.prepare(b.self,b.lookup(a.self.id),aa.port());
   denied(()->PeerWire.prepare(c.self,b.lookup(a.self.id),aa.port()));
   check(a.setups==2&&a.saved.isEmpty());
   System.out.println("PASS: direct setup, unavailable fallback signal, unpaired device blocked");
   check(a.lookup(b.self.id).name.equals("Travel")&&b.lookup(a.self.id).name.equals("Home"));
   denied(()->PeerWire.connect(c.self,qr,aa.port(),null,null));
   byte[] data=new byte[4096000];new Random(8).nextBytes(data);
   AtomicInteger reads=new AtomicInteger();
   List<PeerWire.Item> batch=Arrays.asList(new PeerWire.Item("photo.jpg",data.length,()->{reads.incrementAndGet();return new ByteArrayInputStream(data);}),new PeerWire.Item("two.png",1,()->new ByteArrayInputStream(new byte[]{50})));
   denied(()->PeerWire.connect(c.self,qr,aa.port(),batch,null));
   a.approve=false;denied(()->PeerWire.connect(b.self,qr,aa.port(),batch,null));
   check(reads.get()==0&&a.saved.isEmpty());a.approve=true;
   PeerWire.connect(b.self,b.lookup(a.self.id),aa.port(),batch,null);
   PeerWire.connect(a.self,a.lookup(b.self.id),bb.port(),batch,null);
   check(Arrays.equals(data,a.saved.get("photo.jpg"))&&Arrays.equals(data,b.saved.get("photo.jpg"))&&b.saved.get("two.png")[0]==50);
   check(c.saved.isEmpty());
   List<PeerWire.Item> mixed=new ArrayList<>(batch);
   mixed.add(new PeerWire.Item("Trip/",0,null));
   mixed.add(new PeerWire.Item("Trip/empty/",0,null));
   mixed.add(new PeerWire.Item("Other/",0,null));
   for(int n=0;n<40;n++)mixed.add(new PeerWire.Item("Trip/"+n,1,()->new ByteArrayInputStream(new byte[]{7})));
   PeerWire.connect(b.self,b.lookup(a.self.id),aa.port(),mixed,null);
   check(a.saved.containsKey("Trip/empty/")&&a.saved.containsKey("Other/")&&a.saved.get("Trip/39")[0]==7);
   check(new PeerWire.Item("movie",5368709120L,null).size==5368709120L);
   denied(()->PeerWire.validate(Arrays.asList(new PeerWire.Item("absent/child",0,null))));
   denied(()->new PeerWire.Item("folder/../file",1,null));
   System.out.println("PASS: mixed phone transfer with folders, 40 children, empty directory and 64-bit metadata");
   denied(()->new PeerWire.Item("../file",3,null));
   try(PeerWire relocated=new PeerWire(a,InetAddress.getByName("127.0.0.2"),0)){
    PeerWire.Device moved=new PeerWire.Device(a.self.id,"Home","127.0.0.2",b.lookup(a.self.id).secret);
    denied(()->PeerWire.connect(b.self,qr,cc.port(),Collections.emptyList(),null));
    PeerWire.connect(b.self,moved,relocated.port(),Collections.emptyList(),null);
    a.saved.clear();
    PeerWire.connect(b.self,moved,relocated.port(),batch,null);
    check(Arrays.equals(data,a.saved.get("photo.jpg"))&&a.saved.get("two.png")[0]==50);
    System.out.println("PASS: verified phone after address change and received batch without another QR");
   }
   a.paired.clear();denied(()->PeerWire.connect(b.self,qr,aa.port(),batch,null));
   System.out.println("PASS: phone-only pairing, one-use QR, decline before read, third device isolation, two-way batches, removal");
  }
 }
}
