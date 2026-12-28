package local.dropone;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

// Run two real paired sessions concurrently. One accepts in the final seconds,
// the other reaches the receiver's full five-minute deadline without sending bytes.
public final class ApprovalTest extends PeerTest {
 final BlockingQueue<Boolean> replies=new ArrayBlockingQueue<>(1);
 final CountDownLatch shown=new CountDownLatch(1);
 ApprovalTest(String name){super(name);}
 @Override public boolean accept(PeerWire.Device sender,List<PeerWire.Item> items){
  shown.countDown();
  try{return PeerWire.awaitDecision(replies);}
  catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
 }
 public static void main(String[] args)throws Exception{
  check(PeerWire.APPROVAL_MS>=300000&&PeerWire.RESPONSE_MS>PeerWire.APPROVAL_MS);
  InetAddress address=InetAddress.getByName("127.0.0.1");
  ApprovalTest late=new ApprovalTest("Late"),idle=new ApprovalTest("Idle");
  PeerTest sender=new PeerTest("Sender");
  AtomicInteger reads=new AtomicInteger();
  List<PeerWire.Item> files=Collections.singletonList(new PeerWire.Item("hello.txt",1,()->{
   reads.incrementAndGet();return new ByteArrayInputStream(new byte[]{42});
  }));
  ExecutorService work=Executors.newFixedThreadPool(2);
  try(PeerWire a=new PeerWire(late,address,0);PeerWire b=new PeerWire(idle,address,0)){
   PeerWire.Device first=PeerWire.connect(sender.self,new PeerWire.Device(late.self.id,"","127.0.0.1",a.invite()),a.port(),null,null);
   PeerWire.Device second=PeerWire.connect(sender.self,new PeerWire.Device(idle.self.id,"","127.0.0.1",b.invite()),b.port(),null,null);
   long start=System.nanoTime();
   Future<?> sent=work.submit(()->PeerWire.connect(sender.self,first,a.port(),files,null));
   Future<Boolean> expired=work.submit(()->{
    try{PeerWire.connect(sender.self,second,b.port(),files,null);return false;}
    catch(IOException e){return "Declined or expired".equals(e.getMessage())&&
      TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)>=PeerWire.APPROVAL_MS-100;}
   });
   check(late.shown.await(10,TimeUnit.SECONDS)&&idle.shown.await(10,TimeUnit.SECONDS));
   System.out.println("Waiting for both paired decisions");
   Thread.sleep(PeerWire.APPROVAL_MS-5000);
   check(reads.get()==0&&!sent.isDone()&&!expired.isDone());
   late.replies.add(true);sent.get(15,TimeUnit.SECONDS);
   check(late.saved.get("hello.txt")[0]==42&&reads.get()==1);
   System.out.println("PASS: paired upload accepted at 4m55s");
   check(expired.get(15,TimeUnit.SECONDS)&&idle.saved.isEmpty()&&reads.get()==1);
   System.out.println("PASS: unanswered request expired after 5m without opening its source");
  }finally{work.shutdownNow();}
 }
}
