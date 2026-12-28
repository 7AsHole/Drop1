package local.dropone;

import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;

public final class NearbyTest {
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 interface Job {void run()throws Exception;}
 static void reject(Job job)throws Exception{
  try{job.run();throw new AssertionError("expected rejection");}catch(IOException expected){}
 }
 public static void main(String[] args)throws Exception{
  NearWire.Tap ticket=new NearWire.Tap();
  String key=ticket.issue(100);
  check(key.equals(ticket.take(200))&&ticket.take(201)==null);
  ticket.issue(300);check(ticket.take(30301)==null);
  ticket.issue(50);ticket.clear();check(ticket.take(51)==null);
  NearWire.Offer offer=new NearWire.Offer("Home|phone\n",3,5368709120L,true);
  String header=offer.encode(key);
  check(NearWire.Offer.parse(header,key).size==5368709120L);
  check(!NearWire.Offer.parse(offer.encode(null),null).tap);
  reject(()->NearWire.Offer.parse(header,null));
  reject(()->NearWire.Offer.parse(header,PeerWire.id()));
  reject(()->NearWire.Offer.parse(header.replace("5368709120","1"),key));
  reject(()->NearWire.Offer.parse("D17|0|0|x|-",null));
  check(!Arrays.equals(NearWire.proof(key,new byte[]{1},"ready"),NearWire.proof(key,new byte[]{2},"ready")));
  check(!Arrays.equals(NearWire.proof(key,new byte[]{1},"ready"),NearWire.proof(key,new byte[]{1},"sender")));
  System.out.println("PASS: one-use NFC, expiry, changed offers, independent session and role proofs");
  AtomicInteger opened=new AtomicInteger();
  long size=128L*1024*1024;
  List<PeerWire.Item> items=Arrays.asList(new PeerWire.Item("Folder/",0,null),
   new PeerWire.Item("Folder/empty/",0,null),
   new PeerWire.Item("Folder/movie.mp4",size,()->{
    opened.incrementAndGet();return new InputStream(){
     public int read(){return 81;}
     public int read(byte[] b,int start,int n){Arrays.fill(b,start,start+n,(byte)81);return n;}
    };
   }));
  check(PeerWire.validate(items)==size&&opened.get()==0);
  PipedInputStream pipe=new PipedInputStream(65536);
  PipedOutputStream out=new PipedOutputStream(pipe);
  FutureTask<Void> write=new FutureTask<>(()->{try(OutputStream s=out){NearWire.write(s,items);}return null;});
  new Thread(write).start();
  ByteArrayOutputStream preview=new ByteArrayOutputStream();
  AtomicInteger count=new AtomicInteger();
  try(InputStream raw=pipe){
   BatchReader.read(raw,3,size,(f,in)->{
    int index=count.getAndIncrement();
    check(items.get(index).name.equals(f.name));
    PeerWire.copy(in,new OutputStream(){
     public void write(int b){check(b==81);}
     public void write(byte[] bytes,int start,int n){check(bytes[start]==81&&bytes[start+n-1]==81);}
    },f.size,0,null);
   });
  }
  write.get();check(opened.get()==1&&count.get()==3);
  NearWire.write(preview,Collections.singletonList(new PeerWire.Item("short",2,()->new ByteArrayInputStream(new byte[2]))));
  byte[] shortData=Arrays.copyOf(preview.toByteArray(),preview.size()-1);
  reject(()->BatchReader.read(new ByteArrayInputStream(shortData),1,2,(f,in)->PeerWire.copy(in,new ByteArrayOutputStream(),f.size,0,null)));
  System.out.println("PASS: 128 MiB mixed stream, empty directories, lazy reads, incomplete file rejection");
 }
}
