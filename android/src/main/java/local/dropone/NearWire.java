package local.dropone;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

// Metadata fits in a Nearby endpoint name. Paths and content wait for acceptance.
final class NearWire {
 static final String SERVICE="local.dropone.nearby.v17";
 static final String READY="ready", SAVED="saved";
 static final byte[] SELECT={0,(byte)0xa4,4,0,8,(byte)0xf0,0x44,0x52,0x4f,0x50,0x31,0x17,1,0};
 static final class Tap {
  private String key;
  private long when;
  String issue(long now){when=now;key=PeerWire.id();return key;}
  String take(long now){
   String current=key;key=null;
   return now>=when&&now-when<=30000?current:null;
  }
  void clear(){key=null;}
 }
 static String label(String raw){
  StringBuilder result=new StringBuilder();
  for(int i=0;i<raw.length();){
   int c=raw.codePointAt(i);i+=Character.charCount(c);
   if(c=='|'||Character.isISOControl(c)||Character.getType(c)==Character.FORMAT)continue;
   result.appendCodePoint(c);
   if(result.toString().getBytes(StandardCharsets.UTF_8).length>36){result.setLength(result.length()-Character.charCount(c));break;}
  }
  String text=result.toString().trim();
  return text.isEmpty()?"Android":text;
 }
 static final class Offer {
  final String name;final int count;final long size;final boolean tap;
  Offer(String name,int count,long size,boolean tap){
   this.name=label(name);this.count=count;this.size=size;this.tap=tap;
  }
  String describe(){return count+(count==1?" item":" items");}
  String encode(String key)throws Exception{
   String data="D17|"+count+"|"+size+"|"+name;
   return data+"|"+(key==null?"-":tag(key,data));
  }
  static Offer parse(String data,String key)throws Exception{
   String[] a=data.split("\\|",-1);
   if(a.length!=5||!"D17".equals(a[0])||!a[3].equals(label(a[3])))throw new IOException("Invalid request");
   Offer offer=new Offer(a[3],Integer.parseInt(a[1]),Long.parseLong(a[2]),!a[4].equals("-"));
   if(offer.count<1||offer.count>PeerWire.MAX_ITEMS||offer.size<0||offer.tap&&key==null||
    !MessageDigest.isEqual(data.getBytes(StandardCharsets.UTF_8),offer.encode(offer.tap?key:null).getBytes(StandardCharsets.UTF_8)))
    throw new IOException("Expired tap");
   return offer;
  }
 }
 static String tag(String key,String data)throws Exception{
  return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(PeerWire.proof(key,data),16));
 }
 static byte[] proof(String key,byte[] session,String role)throws Exception{
  return PeerWire.proof(key,role+"|"+Base64.getEncoder().encodeToString(session));
 }
 static void write(OutputStream raw,List<PeerWire.Item> items)throws Exception{
  DataOutputStream out=new DataOutputStream(new BufferedOutputStream(raw,65536));
  for(PeerWire.Item item:items){
   if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
   byte[] path=item.name.getBytes(StandardCharsets.UTF_8);
   out.writeInt(path.length);out.write(path);out.writeLong(item.size);
   if(!item.name.endsWith("/")){
    try(InputStream in=item.source.open()){PeerWire.copy(in,out,item.size,0,null);}
   }
  }
  out.flush();
 }
}
