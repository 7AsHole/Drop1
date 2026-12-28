package local.dropone;
import android.content.*;
import android.content.pm.*;
import android.graphics.drawable.Icon;
import android.os.Build;
import java.util.*;
import org.json.*;

final class Devices {
 static final String PC="windows",CATEGORY="local.dropone.SEND";
 final Context context;
 final SharedPreferences p;
 Devices(Context c){context=c.getApplicationContext();p=c.getSharedPreferences("laptop",0);}
 String name(){return p.getString("deviceName","");}
 String id(){return Link.installId(p);}
 PeerWire.Device self(){return new PeerWire.Device(id(),name(),"","");}
 PeerWire.Device find(String id){
  if(id==null)return null;
  if(PC.equals(id)){
   if(p.getString("token","").isEmpty()||p.getBoolean("paused",false))return null;
   return new PeerWire.Device(PC,p.getString("pcName","Laptop"),p.getString("address",""),"");
  }
  try{
   JSONObject o=new JSONObject(p.getString("peer."+id,""));
   return new PeerWire.Device(id,o.getString("name"),o.getString("host"),o.getString("key"));
  }catch(Exception e){return null;}
 }
 List<PeerWire.Device> list(){
  List<PeerWire.Device> devices=new ArrayList<>();
  for(String k:p.getAll().keySet())if(k.startsWith("peer.")){
   PeerWire.Device d=find(k.substring(5));if(d!=null)devices.add(d);
  }
  devices.sort(Comparator.comparing(d->d.name,String.CASE_INSENSITIVE_ORDER));
  PeerWire.Device laptop=find(PC);if(laptop!=null)devices.add(0,laptop);
  return devices;
 }
 String unique(String name,String id){
  Set<String> used=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
  for(PeerWire.Device d:list())if(!d.id.equals(id))used.add(d.name);
  String label=name;
  for(int i=2;used.contains(label);i++)label=name+" ("+i+")";
  return label;
 }
 void move(PeerWire.Device d,String ip)throws Exception{
  String k="peer."+d.id;
  JSONObject entry=new JSONObject(p.getString(k,"{}"));
  if(d.secret.equals(entry.optString("key")))p.edit().putString(k,entry.put("host",ip).toString()).apply();
 }
 void save(PeerWire.Device d)throws Exception{
  JSONObject o=new JSONObject().put("name",unique(d.name,d.id)).put("host",d.host).put("key",d.secret);
  p.edit().putString("peer."+d.id,o.toString()).apply();publish();
 }
 void rename(PeerWire.Device d,String n)throws Exception{
  if(PC.equals(d.id)){p.edit().putString("pcName",unique(n,d.id)).apply();publish();}
  else save(new PeerWire.Device(d.id,n,d.host,d.secret));
 }
 void remove(String id){
  SharedPreferences.Editor e=p.edit();
  if(PC.equals(id))e.remove("token").remove("pcName").remove("paused");else e.remove("peer."+id);
  if(id.equals(p.getString("preferred","")))e.remove("preferred");
  e.apply();publish();
 }
 void publish(){
  try{
   ShortcutManager sm=context.getSystemService(ShortcutManager.class);
   List<ShortcutInfo> shortcuts=new ArrayList<>();
   for(PeerWire.Device d:list()){
    if(shortcuts.size()>=sm.getMaxShortcutCountPerActivity())break;
    Intent intent=new Intent(context,Share.class).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_SHORTCUT_ID,d.id);
    shortcuts.add(new ShortcutInfo.Builder(context,d.id).setShortLabel(d.name)
      .setLongLabel("Send to "+d.name).setIcon(Icon.createWithResource(context,local.dropone.R.drawable.d384))
      .setCategories(Collections.singleton(CATEGORY)).setIntent(intent).setRank(shortcuts.size()).build());
   }
   sm.setDynamicShortcuts(shortcuts);
  }catch(RuntimeException e){android.util.Log.w("Drop1","Share shortcuts unavailable",e);}
 }
}
