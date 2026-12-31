package local.dropone;
import android.content.*;
import android.net.Uri;
import android.provider.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

final class Link {
 static class Revoked extends IOException {}
 final Context context;
 Direct route;
 final SharedPreferences prefs;
 final String address,token;
 Link(Context c){this(c,null);}
 Link(Context c,String destination){
  context=c.getApplicationContext();prefs=c.getSharedPreferences("laptop",0);
  address=destination!=null?destination:prefs.getString("address","");
  token=destination!=null?"":prefs.getString("token","");
 }
 static synchronized String installId(SharedPreferences prefs){
  String id=prefs.getString("install",null);
  if(id==null){id=java.util.UUID.randomUUID().toString().replace("-","");prefs.edit().putString("install",id).apply();}
  return id;
 }
 HttpURLConnection open(String method,String path) throws Exception{
  if(path.equals("/offer"))Discovery.failed(prefs.getString("address",""));
  LaptopSession session=null;android.net.Network network=null;
  if(!path.equals("/pair")){
   Direct d=route;
   if(d==null&&(path.equals("/inbox")||path.startsWith("/reject/"))){
    Direct pending=Direct.live.get();
    if(pending!=null&&pending.laptop!=null&&pending.laptop.valid(token)&&!pending.closed)d=pending;
   }
   if(d==null)session=Discovery.laptop(context,token,path.equals("/inbox"));
   else{
    network=d.network;
    if(!d.laptop.valid(token))d.laptop=LaptopSession.login(d.ip,token,network==null?null:network::openConnection);
    session=d.laptop;
   }
  }
  URL url=new URL((session==null?address:session.base)+path);
  HttpURLConnection h=(HttpURLConnection)(network==null?url.openConnection(Proxy.NO_PROXY):network.openConnection(url,Proxy.NO_PROXY));
  h.setInstanceFollowRedirects(false);
  h.setRequestMethod(method);h.setConnectTimeout(5000);h.setReadTimeout(path.startsWith("/get/")||path.startsWith("/upload/")?90000:20000);
  h.setRequestProperty("X-Drop-Code",session==null?"":session.ticket);
  if(path.equals("/inbox"))h.setRequestProperty("X-Value",installId(prefs));
  return h;
 }
 String read(HttpURLConnection h)throws Exception{
  try{
   int status=h.getResponseCode();
   InputStream data=status>=400?h.getErrorStream():h.getInputStream();
   ByteArrayOutputStream out=new ByteArrayOutputStream();
   if(data!=null)try(InputStream in=data){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()>1048576)throw new IOException("Reply too large");out.write(b,0,n);}}
   String message=out.toString("UTF-8");
   if(status==403&&!token.isEmpty())throw new IOException("Session expired. Reconnecting…");
   if(status<200||status>=300)throw new IOException(message);
   return message;
  }catch(IOException e){if(!token.isEmpty())Discovery.failed("http://"+h.getURL().getAuthority());throw e;}
  finally{h.disconnect();}
 }
 JSONArray inbox()throws Exception{
   String text=read(open("GET","/inbox"));Discovery.online(Devices.PC);
   return "[]".equals(text)?new JSONArray():new JSONArray(text);
 }

 static String description(JSONObject offer)throws Exception{
  JSONArray files=offer.optJSONArray("files");
  if(files==null)return offer.getJSONObject("file").getString("name");
  StringBuilder text=new StringBuilder();
  for(int i=0;i<Math.min(files.length(),6);i++){
   if(i>0)text.append("\n");
   text.append(files.getJSONObject(i).getString("name"));
  }
  int count=offer.getJSONObject("file").optInt("count",files.length());
  if(count>6)text.append("\n+ ").append(count-6).append(" more");
  return text.toString();
 }
 static String summary(JSONObject offer)throws Exception{
  JSONArray files=offer.optJSONArray("files");
  if(files==null)return description(offer);
  JSONObject meta=offer.getJSONObject("file");
  int dirs=meta.optInt("folders"),count=meta.optInt("count",files.length());
  return dirs>0?dirs+" folders · "+(count-dirs)+" files":count+" files";
 }
 void download(Context c,JSONObject offer)throws Exception{download(c,offer,null);}
 void download(Context c,JSONObject offer,ClipStage stage)throws Exception{
  try(TransferPower power=new TransferPower(c);Direct d=Direct.laptop(this,offer.getJSONObject("file").getLong("size"))){
   Link transfer=new Link(c);transfer.route=d;
   try{transfer.receive(c,offer,stage);}finally{if(d!=null)Direct.finish(transfer);}
  }
 }
 private void receive(Context c,JSONObject offer,ClipStage stage)throws Exception{
  JSONArray list=offer.optJSONArray("files");
  JSONObject meta=offer.getJSONObject("file");
  HttpURLConnection h=open("GET","/get/"+offer.getString("id"));
  PeerWire.Sink downloads=stage==null?new Downloads(c):stage;
  if(list!=null)h.setRequestProperty("X-Value","stream16");
  try{
   if(h.getResponseCode()!=200)throw new IOException("Request expired or selection changed");
   long size=meta.getLong("size");
   try(InputStream stream=h.getInputStream()){
    if(list==null){
     PeerWire.Item item=new PeerWire.Item(meta.getString("name"),size,null);
     if(item.name.contains("/")||h.getContentLengthLong()!=size)throw new IOException("Invalid file");
     downloads.save(item,stream);
    }else{
     if(!"application/x-drop1".equals(h.getContentType()))throw new IOException("Update Windows to Drop1 1.6");
     BatchReader.read(stream,meta.getInt("count"),size,downloads::save);
    }
   }
  }finally{h.disconnect();}
 }
}
