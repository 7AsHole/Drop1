package local.dropone;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;

/** An mDNS record is only a hint. Never send the pairing key to a candidate. */
final class LaptopSession {
 final String base,ticket,owner;
 final long created=System.nanoTime();
 private LaptopSession(String base,String ticket,String owner){
  this.base=base;this.ticket=ticket;this.owner=owner;
 }
 boolean valid(String token){return owner.equals(token)&&System.nanoTime()-created<TimeUnit.SECONDS.toNanos(120);}
 static String hex(byte[] bytes){
  char[] chars="0123456789abcdef".toCharArray();
  StringBuilder result=new StringBuilder(bytes.length*2);
  for(byte b:bytes)result.append(chars[(b>>4)&15]).append(chars[b&15]);
  return result.toString();
 }
 static String mac(String token,String message)throws Exception{return hex(PeerWire.proof(token,message));}
 static LaptopSession login(String ip,String token)throws Exception{
  return login(ip,token,null);
 }
 interface Connection {URLConnection open(URL url,Proxy proxy)throws IOException;}
 static LaptopSession login(String ip,String token,Connection network)throws Exception{
  if(token.isEmpty()||!ip.matches("[0-9.]+"))throw new IOException("Missing pairing");
  String base="http://"+ip+":8787";
  String nonce=PeerWire.id();
  URL url=new URL(base+"/discover");
  HttpURLConnection h=(HttpURLConnection)(network==null?url.openConnection(Proxy.NO_PROXY):network.open(url,Proxy.NO_PROXY));
  try{
   h.setInstanceFollowRedirects(false);h.setConnectTimeout(1300);h.setReadTimeout(1800);
   h.setRequestMethod("POST");h.setRequestProperty("X-Nonce",nonce);
   h.setRequestProperty("X-Proof",mac(token,"drop1-client|"+ip+"|"+nonce));
   if(h.getResponseCode()!=200||h.getContentLength()!=97)throw new IOException("No paired receiver");
   byte[] bytes=new byte[97];
   try(DataInputStream in=new DataInputStream(h.getInputStream())){in.readFully(bytes);}
   String result=new String(bytes,StandardCharsets.US_ASCII);
   if(!result.matches("[0-9a-f]{32}:[0-9a-f]{64}"))throw new IOException("Unexpected proof");
   String transcript=ip+"|"+nonce+"|"+result.substring(0,32);
   String expected=mac(token,"drop1-host|"+transcript);
   if(!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),result.substring(33).getBytes(StandardCharsets.US_ASCII)))
    throw new IOException("Receiver did not match pairing");
   return new LaptopSession(base,mac(token,"drop1-session|"+transcript),token);
  }finally{h.disconnect();}
 }
}
