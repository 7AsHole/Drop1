package local.dropone;

import android.app.Activity;
import android.content.Intent;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.concurrent.*;

@SuppressWarnings("deprecation")
public class Scanner extends Activity implements SurfaceHolder.Callback {
 private Camera camera;
 private SurfaceView preview;
 private final ExecutorService decoder=Executors.newSingleThreadExecutor();

 public void onCreate(Bundle state){
  super.onCreate(state);
  LinearLayout panel=new LinearLayout(this);
  panel.setOrientation(LinearLayout.VERTICAL);
  panel.setBackgroundColor(0xff0a0a0a);
  TextView title=new TextView(this);
  title.setText("Scan the QR code on your laptop");
  title.setTextColor(0xffeeeeee);title.setTextSize(20);
  title.setGravity(Gravity.CENTER);title.setPadding(24,130,24,64);
  panel.addView(title);
  preview=new SurfaceView(this);
  panel.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
  preview.getHolder().addCallback(this);
  setContentView(panel);
 }
 public void surfaceChanged(SurfaceHolder h,int f,int w,int height){}
 public void surfaceCreated(SurfaceHolder holder){startCamera();}
 public void surfaceDestroyed(SurfaceHolder holder){releaseCamera();}
 public void onResume(){super.onResume();if(preview.getHolder().getSurface().isValid())startCamera();}
 public void onPause(){releaseCamera();super.onPause();}
 public void onDestroy(){decoder.shutdownNow();super.onDestroy();}
 private void releaseCamera(){if(camera!=null){camera.release();camera=null;}}
 private void startCamera(){
  if(camera!=null)return;
  try{
   camera=Camera.open();
   Camera.Parameters p=camera.getParameters();
   if(p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
    p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
   p.setPreviewFormat(android.graphics.ImageFormat.NV21);
   camera.setParameters(p);camera.setDisplayOrientation(90);
   camera.setPreviewDisplay(preview.getHolder());camera.startPreview();scan(camera);
  }catch(Exception e){Toast.makeText(this,"Camera unavailable. Enter the pairing code instead.",Toast.LENGTH_LONG).show();finish();}
 }
 private void scan(Camera current){
  if(current!=camera)return;
  current.setOneShotPreviewCallback((bytes,c)->{
   if(camera!=c||decoder.isShutdown())return;
   Camera.Size s=c.getParameters().getPreviewSize();
   decoder.execute(()->{
    try{
     PlanarYUVLuminanceSource image=new PlanarYUVLuminanceSource(bytes,s.width,s.height,0,0,s.width,s.height,false);
     String url=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
     if(url.matches("drop1://[0-9.]+/[a-f0-9]{32}#[a-f0-9]{64}") || url.matches("http://[0-9.]+:8787/#[0-9]{8}")){
      runOnUiThread(()->{if(camera==c){setResult(RESULT_OK,new Intent().putExtra("pair",url));finish();}});
      return;
     }
    }catch(Exception ignored){}
    preview.postDelayed(()->scan(c),150);
   });
  });
 }
}
