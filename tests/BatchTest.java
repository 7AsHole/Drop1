package local.dropone;
import java.io.*;
import java.util.*;

public class BatchTest {
 public static void main(String[] args)throws Exception{
  Map<String,String> expected=new HashMap<>();
  expected.put("Trip/","");expected.put("Trip/empty/","");expected.put("Trip/photo one.jpg","alpha");
  expected.put("Other/","");expected.put("Other/sub/","");expected.put("Other/sub/two.txt","bravo");
  expected.put("empty.txt","");
  BatchReader.read(System.in,expected.size(),10,(item,in)->{
   ByteArrayOutputStream out=new ByteArrayOutputStream();
   PeerWire.copy(in,out,item.size,0,null);
   if(!out.toString("UTF-8").equals(expected.remove(item.name)))throw new IOException(item.name);
  });
  if(!expected.isEmpty())throw new AssertionError();
  System.out.println("PASS: Android reader decoded mixed Windows selection without ZIP");
 }
}
