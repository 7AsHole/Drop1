package local.dropone;

import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import androidx.core.content.FileProvider;
import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

// Only Copy and Save As use the private cache. Normal Save streams to Downloads.
final class ClipStage implements PeerWire.Sink {
 static final Map<String,ClipStage> pending=new ConcurrentHashMap<>();
 final Context app;
 final String id;
 final File folder;
 final List<PeerWire.Item> items=new ArrayList<>();
 volatile boolean ready,failed,discard;
 boolean copied;
 Runnable changed;
 ClipStage(Context c,String id){
  app=c.getApplicationContext();this.id=id;
  folder=new File(new File(app.getCacheDir(),"clipboard"),PeerWire.id());
 }
 static void remove(File f){
  File[] children=f.listFiles();
  if(children!=null)for(File child:children)remove(child);
  f.delete();
 }
 public void save(PeerWire.Item item,InputStream in)throws Exception{
  if(items.isEmpty()){
   if(!folder.mkdirs())throw new IOException("Cache unavailable");
   File[] old=folder.getParentFile().listFiles();
   if(old!=null)for(File entry:old)if(entry.lastModified()<System.currentTimeMillis()-86400000L)remove(entry);
  }
  File file=new File(folder,PeerWire.path(item.name));
  if(item.name.endsWith("/")){
   if(!file.mkdir())throw new IOException("Cannot create folder");
  }else{
   if(!file.createNewFile())throw new IOException("Duplicate name");
   try(OutputStream out=new FileOutputStream(file)){PeerWire.copy(in,out,item.size,0,null);}
  }
  items.add(item);
 }
 void complete(boolean success){
  pending.remove(id,this);
  new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{
   if(ready||failed)return;
   ready=success;failed=!success;
   if(discard||failed)clean();
   if(changed!=null)changed.run();
  });
 }
 void clean(){if(!copied)new Thread(()->remove(folder),"Drop1 cache cleanup").start();}
 File file(PeerWire.Item item){return new File(folder,PeerWire.path(item.name));}
 static String mime(String name){
  String type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT));
  return type==null?"application/octet-stream":type;
 }
 void copy()throws IOException{
  ClipData clip=null;
  for(PeerWire.Item item:items){
   if(item.name.endsWith("/"))continue;
   File f=file(item);
   if(!f.exists())throw new IOException("Temporary file unavailable");
   Uri uri=FileProvider.getUriForFile(app,"local.dropone.clip",f);
   if(clip==null)clip=ClipData.newUri(app.getContentResolver(),f.getName(),uri);
   else clip.addItem(new ClipData.Item(uri));
  }
  if(clip==null)throw new IOException("No files to copy. Use Save for folders.");
  app.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
  copied=true;
 }
 boolean single(){return items.size()==1&&!items.get(0).name.endsWith("/");}
 void saveTo(Uri target)throws Exception{
  Downloads downloads=target==null?new Downloads(app):null;
  ContentResolver cr=app.getContentResolver();
  Map<String,Uri> parents=new HashMap<>();
  if(target!=null&&!single())parents.put("",DocumentsContract.buildDocumentUriUsingTree(target,DocumentsContract.getTreeDocumentId(target)));
  try(TransferPower power=new TransferPower(app)){
   for(PeerWire.Item item:items){
    boolean dir=item.name.endsWith("/");
    if(downloads!=null){
     try(InputStream in=dir?new ByteArrayInputStream(new byte[0]):new FileInputStream(file(item))){downloads.save(item,in);}
     continue;
    }
    Uri dest=target;
    if(!single()){
     String path=PeerWire.path(item.name);
     int index=path.lastIndexOf('/')+1;
     Uri parent=parents.get(path.substring(0,index));
     dest=DocumentsContract.createDocument(cr,parent,dir?DocumentsContract.Document.MIME_TYPE_DIR:mime(path),path.substring(index));
     if(dest==null)throw new IOException("Cannot create destination");
     if(dir){parents.put(item.name,dest);continue;}
    }
    try(InputStream in=new FileInputStream(file(item));OutputStream out=cr.openOutputStream(dest,"wt")){
     if(out==null)throw new IOException("Cannot open destination");
     PeerWire.copy(in,out,item.size,0,null);
    }
   }
  }
 }
}
