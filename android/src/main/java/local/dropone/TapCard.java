package local.dropone;
import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class TapCard extends HostApduService {
 public byte[] processCommandApdu(byte[] apdu,Bundle unused){
  if(!Arrays.equals(apdu,NearWire.SELECT))return new byte[]{0x6a,(byte)0x82};
  String token=Near.tap();
  if(token==null)return new byte[]{0x69,(byte)0x85};
  byte[] data=token.getBytes(StandardCharsets.US_ASCII);
  byte[] response=Arrays.copyOf(data,data.length+2);
  response[data.length]=(byte)0x90;
  return response;
 }
 public void onDeactivated(int reason){}
}
