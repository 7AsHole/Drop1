package local.dropone;

import android.content.*;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.*;
import java.util.*;

// One instance per accepted selection. Publish each complete file independently.
final class Downloads implements PeerWire.Sink {
 private final ContentResolver cr;
 private final Map<String,String> folders=new HashMap<>();
 Downloads(Context context){
  cr=context.getContentResolver();
  folders.put("",Environment.DIRECTORY_DOWNLOADS+"/Drop1/");
 }
 private Uri create(String parent,String name)throws IOException{
  ContentValues v=new ContentValues();
  v.put(MediaStore.Downloads.DISPLAY_NAME,name);
  v.put(MediaStore.Downloads.RELATIVE_PATH,parent);
  v.put(MediaStore.Downloads.IS_PENDING,1);
  Uri uri=cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,v);
  if(uri==null)throw new IOException("Cannot create "+name);
  return uri;
 }
 private static synchronized String directory(ContentResolver cr,String parent,String leaf)throws Exception{
  File root=Environment.getExternalStorageDirectory();
  String relative=parent+leaf;
  for(int i=2;new File(root,relative).exists();i++){
   if(i>10000)throw new IOException("Too many duplicate folders");
   relative=parent+leaf+" ("+i+")";
  }
  // On scoped storage, create the directory through a pending Downloads entry.
  // Remove that entry immediately so even an empty directory has no visible file.
  ContentValues v=new ContentValues();
  v.put(MediaStore.Downloads.DISPLAY_NAME,"drop1-"+UUID.randomUUID()+".tmp");
  v.put(MediaStore.Downloads.RELATIVE_PATH,relative+"/");
  v.put(MediaStore.Downloads.IS_PENDING,1);
  Uri marker=cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,v);
  if(marker==null||cr.delete(marker,null,null)!=1)throw new IOException("Could not create "+relative);
  return relative+"/";
 }
 public void save(PeerWire.Item item,InputStream in)throws Exception{
  String path=PeerWire.path(item.name);
  int slash=path.lastIndexOf('/');
  String parent=folders.get(path.substring(0,slash+1));
  if(parent==null)throw new IOException("Missing parent folder");
  String leaf=path.substring(slash+1);
  if(item.name.endsWith("/")){
   folders.put(item.name,directory(cr,parent,leaf));return;
  }
  Uri uri=create(parent,leaf);
  boolean done=false;
  try{
   try(OutputStream out=cr.openOutputStream(uri)){
    if(out==null)throw new IOException("Cannot open download");
    PeerWire.copy(in,out,item.size,0,null);
   }
   ContentValues v=new ContentValues();v.put(MediaStore.Downloads.IS_PENDING,0);
   if(cr.update(uri,v,null,null)!=1)throw new IOException("Could not save "+leaf);
   done=true;
  }finally{if(!done)cr.delete(uri,null,null);}
 }
}
