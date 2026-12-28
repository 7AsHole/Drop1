package local.dropone;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.*;

// Each worker owns this scope from approval through the last network write.
// A finite lease also protects against a blocked provider or a lost connection.
final class TransferPower implements AutoCloseable {
 private final PowerManager.WakeLock cpu;
 private WifiManager.WifiLock wifi;
 private long renew;
 private boolean closed;
 private static final Handler handler=new Handler(Looper.getMainLooper());
 private final Runnable watchdog=this::release;
 TransferPower(Context c){
  Context app=c.getApplicationContext();
  cpu=app.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Drop1:transfer");
  cpu.setReferenceCounted(false);
  try{
   WifiManager manager=app.getSystemService(WifiManager.class);
   if(manager!=null)wifi=manager.createWifiLock(Build.VERSION.SDK_INT>=34?
    WifiManager.WIFI_MODE_FULL_LOW_LATENCY:WifiManager.WIFI_MODE_FULL_HIGH_PERF,"Drop1:transfer");
  }catch(RuntimeException ignored){}
  PeerWire.pulse.set(this::progress);
  progress();
 }
 private void progress(){
  long now=SystemClock.elapsedRealtime();
  if(now<renew)return;
  synchronized(this){
   if(closed)return;
   renew=now+60000;
   cpu.acquire(180000);
   try{if(wifi!=null&&!wifi.isHeld())wifi.acquire();}catch(RuntimeException ignored){}
   handler.removeCallbacks(watchdog);handler.postDelayed(watchdog,180000);
  }
 }
 private synchronized void release(){
  if(wifi!=null&&wifi.isHeld())wifi.release();
  if(cpu.isHeld())cpu.release();
 }
 public synchronized void close(){
  closed=true;handler.removeCallbacks(watchdog);
  PeerWire.pulse.remove();PeerWire.buffer.remove();release();
 }
 // Waiting for a human never needs the high-performance Wi-Fi mode.
 static PowerManager.WakeLock waitForReply(Context c,int timeout){
  PowerManager.WakeLock lock=c.getSystemService(PowerManager.class)
   .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Drop1:approval");
  lock.setReferenceCounted(false);lock.acquire(timeout);return lock;
 }
}
