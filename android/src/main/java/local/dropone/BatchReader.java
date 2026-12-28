package local.dropone;
import java.io.*;
import java.nio.charset.StandardCharsets;

// Drop1 1.6 streams from Windows. The caller owns the connection.
final class BatchReader {
 interface Sink {void save(PeerWire.Item file,InputStream data)throws Exception;}
 static void read(InputStream raw,int count,long expected,Sink sink)throws Exception{
  if(count<1||count>PeerWire.MAX_ITEMS||expected<0)throw new IOException("Invalid selection");
  DataInputStream in=new DataInputStream(new BufferedInputStream(raw,65536));
  PeerWire.Check check=new PeerWire.Check();
  for(int i=0;i<count;i++){
   int len=in.readInt();
   if(len<1||len>2048)throw new IOException("Invalid path");
   byte[] name=new byte[len];in.readFully(name);
   PeerWire.Item item=new PeerWire.Item(new String(name,StandardCharsets.UTF_8),in.readLong(),null);
   check.add(item);
   if(check.total>expected)throw new IOException("File larger than offered");
   sink.save(item,in);
  }
  if(check.total!=expected||in.read()!=-1)throw new IOException("Incomplete or changed transfer");
 }
}
