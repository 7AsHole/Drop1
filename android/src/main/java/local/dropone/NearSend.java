package local.dropone;
import android.app.*;
import android.content.*;
import android.os.*;

public final class NearSend extends Service {
 String id;
 NotificationManager nm;
 public IBinder onBind(Intent i){return null;}
 Notification note(String text){
  Intent stop=new Intent(this,NearSend.class).setAction("cancel").setData(android.net.Uri.parse("drop1://cancel/"+id)).putExtra("id",id);
  return new Notification.Builder(this,"near-send").setSmallIcon(R.drawable.d384)
   .setContentTitle("Drop1 Nearby").setContentText(text).setOnlyAlertOnce(true)
   .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"Cancel",
    PendingIntent.getService(this,17,stop,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)).build()).build();
 }
 public int onStartCommand(Intent intent,int flags,int startId){
  String request=intent.getStringExtra("id");
  if("cancel".equals(intent.getAction())){Near.cancel(request);if(id==null)stopSelf();return START_NOT_STICKY;}
  if(id!=null){NearShare screen=NearShare.current;if(screen!=null&&screen.id.equals(request))screen.complete(false,"Finish the active transfer first");return START_NOT_STICKY;}
  id=request;nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel("near-send","Nearby sending",NotificationManager.IMPORTANCE_LOW));
  startForeground(17,note("Preparing…"));
  Near.send(this,intent.getClipData());
  return START_NOT_STICKY;
 }
 public void onDestroy(){Near.cancel(id);super.onDestroy();}
}
