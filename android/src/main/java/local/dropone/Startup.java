package local.dropone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class Startup extends BroadcastReceiver {
 static boolean enabled(Context context){
  android.content.SharedPreferences prefs=context.getSharedPreferences("laptop",Context.MODE_PRIVATE);
  return prefs.getBoolean("listen",false);
 }
 @Override public void onReceive(Context context,Intent intent){
  String action=intent.getAction();
  if(!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))return;
  if(!enabled(context))return;
  try{
   context.startForegroundService(new Intent(context,Receiver.class));
  }catch(IllegalStateException|SecurityException e){
   Log.w("Drop1","Android prevented automatic listening",e);
  }
 }
}
