package local.dropone;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public class Share extends Activity {
 final java.util.concurrent.ExecutorService checks=java.util.concurrent.Executors.newFixedThreadPool(2);
 public void onDestroy(){checks.shutdownNow();super.onDestroy();}
 final ArrayList<Uri> files=new ArrayList<>();
 Devices store;
 void add(Uri u){if(u!=null&&"content".equals(u.getScheme())&&!files.contains(u))files.add(u);}
 @Override public void onCreate(Bundle state){
  super.onCreate(state);store=new Devices(this);
  Intent in=getIntent();
  if(Intent.ACTION_SEND.equals(in.getAction()))add(in.getParcelableExtra(Intent.EXTRA_STREAM));
  else if(Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())){
   ArrayList<Uri> items=in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
   if(items!=null)for(Uri item:items)add(item);
  }
  if(files.isEmpty()&&in.getClipData()!=null)for(int i=0;i<in.getClipData().getItemCount();i++)add(in.getClipData().getItemAt(i).getUri());
  if(files.isEmpty()||files.size()>256){fail("Choose 1–256 items to share.");return;}
  List<PeerWire.Device> all=store.list();

  String shortcut=in.getStringExtra(Intent.EXTRA_SHORTCUT_ID);
  if(shortcut!=null&&store.find(shortcut)==null){fail("Device no longer paired.");return;}
  PeerWire.Device direct=store.find(shortcut!=null?shortcut:store.p.getString("preferred",""));
  if(!in.getBooleanExtra("choose",false)){
   if(direct!=null){send(direct);return;}
   if(all.size()==1){send(all.get(0));return;}
  }
  requestWindowFeature(Window.FEATURE_NO_TITLE);
  getWindow().setGravity(Gravity.BOTTOM);
  getWindow().setBackgroundDrawableResource(android.R.color.transparent);
  ScrollView scroll=new ScrollView(this);
  LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
  int dp=(int)(getResources().getDisplayMetrics().density*18);
  body.setPadding(dp,dp,dp,dp*2);
  android.graphics.drawable.GradientDrawable panel=new android.graphics.drawable.GradientDrawable();
  panel.setColor(0xff101010);panel.setCornerRadius(dp);body.setBackground(panel);
  TextView title=new TextView(this);title.setText("Send "+files.size()+(files.size()==1?" item":" items")+" to");title.setTextColor(0xffeeeeee);title.setTextSize(21);body.addView(title);
  Button near=new Button(this);near.setAllCaps(false);near.setText("Drop1 Nearby  ·  Send once");
  near.setTextColor(0xffeeeeee);near.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff303030));
  near.setOnClickListener(v->{
   Intent i=new Intent(this,NearShare.class).setAction(Intent.ACTION_SEND_MULTIPLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
   ClipData clip=ClipData.newRawUri("Drop1",files.get(0));
   for(int n=1;n<files.size();n++)clip.addItem(new ClipData.Item(files.get(n)));
   i.setClipData(clip);startActivityForResult(i,17);
  });
  body.addView(near,new LinearLayout.LayoutParams(-1,dp*3));
  for(PeerWire.Device d:all){
   Button b=new Button(this);b.setAllCaps(false);b.setText(d.name+"  ·  Checking…");
   checks.execute(()->{boolean online=Discovery.seen(d.id)||Discovery.probe(store,d);runOnUiThread(()->{
    if(!isFinishing()&&!isDestroyed())b.setText(d.name+(online?"  ·  Online":"  ·  Offline"));
   });});b.setTextColor(0xffeeeeee);
   b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff303030));
   b.setOnClickListener(v->send(d));body.addView(b,new LinearLayout.LayoutParams(-1,dp*3));
  }
  scroll.addView(body);setContentView(scroll);
  getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
  setFinishOnTouchOutside(true);
 }
 protected void onActivityResult(int request,int result,Intent data){
  super.onActivityResult(request,result,data);
  if(request==17&&result==RESULT_OK){setResult(result);finish();}
 }
 void fail(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();finish();}
 void send(PeerWire.Device d){
  Intent job=new Intent(this,Sender.class).putExtra("target",d.id).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  ClipData data=ClipData.newRawUri("Drop1",files.get(0));
  for(int i=1;i<files.size();i++)data.addItem(new ClipData.Item(files.get(i)));
  job.setClipData(data);
  try{startForegroundService(job);getSystemService(android.content.pm.ShortcutManager.class).reportShortcutUsed(d.id);}
  catch(RuntimeException e){fail("Could not start transfer.");return;}
  setResult(RESULT_OK);finish();
 }
}
