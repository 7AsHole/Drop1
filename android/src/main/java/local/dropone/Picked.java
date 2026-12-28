package local.dropone;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;

// Inventory metadata only. Open each document lazily after approval.
final class Picked {
 final ContentResolver cr;
 final List<PeerWire.Item> items=new ArrayList<>();
 final PeerWire.Check check=new PeerWire.Check();
 final Set<String> roots=new HashSet<>();
 Picked(ContentResolver resolver){cr=resolver;}
 static final String[] COLUMNS={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE};
 String unique(String leaf,boolean dir)throws IOException{
  PeerWire.leaf(leaf);
  int dot=dir?-1:leaf.lastIndexOf('.');
  if(dot<=0)dot=leaf.length();
  String name=leaf;
  for(int i=2;!roots.add(name.toLowerCase(Locale.ROOT));i++)
   name=leaf.substring(0,dot)+" ("+i+")"+leaf.substring(dot);
  return name;
 }
 void add(Uri uri)throws Exception{
  if(DocumentsContract.isTreeUri(uri)&&uri.getPathSegments().size()==2){
   String id=DocumentsContract.getTreeDocumentId(uri);
   Uri root=DocumentsContract.buildDocumentUriUsingTree(uri,id);
   try(Cursor c=cr.query(root,COLUMNS,null,null,null)){
    if(c==null||!c.moveToFirst())throw new IOException("Folder unavailable");
    walk(uri,c,"");
   }
  }else{
   try(Cursor c=cr.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
    if(c==null||!c.moveToFirst())throw new IOException("File unavailable");
    addFile(uri,unique(c.getString(0),false),c,1);
   }
  }
 }
 void append(PeerWire.Item item)throws IOException{check.add(item);items.add(item);}
 void addFile(Uri uri,String path,Cursor c,int column)throws Exception{
  if(c.isNull(column))throw new IOException("File size unknown. Download it locally first.");
  append(new PeerWire.Item(path,c.getLong(column),()->cr.openInputStream(uri)));
 }
 void walk(Uri tree,Cursor row,String parent)throws Exception{
  String id=row.getString(0),leaf=PeerWire.leaf(row.getString(1));
  boolean dir=Document.MIME_TYPE_DIR.equals(row.getString(2));
  String name=parent.isEmpty()?unique(leaf,dir):parent+leaf;
  if(!dir){addFile(DocumentsContract.buildDocumentUriUsingTree(tree,id),name,row,3);return;}
  append(new PeerWire.Item(name+"/",0,null));
  Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
  try(Cursor c=cr.query(children,COLUMNS,null,null,null)){
   if(c==null)throw new IOException("Cannot read "+name);
   while(c.moveToNext())walk(tree,c,name+"/");
  }
 }
}
