package local.dropone;
import java.io.*;
class LaptopTest {
 public static void main(String[] args)throws Exception{
  String token=new BufferedReader(new InputStreamReader(System.in)).readLine();
  try{
   LaptopSession.login(args[0],PeerWire.id());
   throw new AssertionError("Accepted unrelated receiver");
  }catch(IOException expected){}
  LaptopSession s=LaptopSession.login(args[0],token);
  if(!s.valid(token)||s.ticket.equals(token))throw new AssertionError();
  System.out.println(s.ticket);
 }
}
