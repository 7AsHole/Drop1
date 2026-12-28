import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import javax.imageio.ImageIO;
import java.io.File;

class CheckQR {
 public static void main(String[] args) throws Exception {
  var frame=ImageIO.read(new File(args[0]));
  int w=frame.getWidth(), h=frame.getHeight();
  byte[] data=new byte[w*h];
  for(int y=0;y<h;y++)for(int x=0;x<w;x++)data[y*w+x]=(byte)(frame.getRGB(x,y)&255);
  var source=new PlanarYUVLuminanceSource(data,w,h,0,0,w,h,false);
  String url=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source))).getText();
  if(!url.matches("http://127.0.0.1:8787/#[0-9]{8}")) throw new AssertionError("Unexpected payload");
  System.out.println("Dashboard QR decoded with Android scanner library");
  String phone="drop1://192.168.1.20/"+"a".repeat(32)+"#"+"b".repeat(64);
  var bits=new com.google.zxing.qrcode.QRCodeWriter().encode(phone,BarcodeFormat.QR_CODE,720,720);
  byte[] image=new byte[720*720];
  for(int y=0;y<720;y++)for(int x=0;x<720;x++)image[y*720+x]=(byte)(bits.get(x,y)?0:255);
  var camera=new PlanarYUVLuminanceSource(image,720,720,0,0,720,720,false);
  if(!new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(camera))).getText().equals(phone))throw new AssertionError();
  System.out.println("Phone QR round trip passed");
 }
}
