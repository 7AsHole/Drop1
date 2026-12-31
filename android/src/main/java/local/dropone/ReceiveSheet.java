package local.dropone;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;

public final class ReceiveSheet extends Activity {
 static Intent intent(Context c,String id,String title,String action){
  return new Intent(c,ReceiveSheet.class).setData(Uri.parse("drop1://receive/"+id))
   .setAction(action).putExtra("title",title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
 }
 static PendingIntent pending(Context c,String id,String title,String action){
  return PendingIntent.getActivity(c,0,intent(c,id,title,action),PendingIntent.FLAG_IMMUTABLE);
 }
 String id,action;
 TextView status;
 Button[] buttons=new Button[4];
 ClipStage stage;
 boolean saving;
 int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 public void onCreate(Bundle state){
  super.onCreate(state);
  setFinishOnTouchOutside(false);
  id=getIntent().getData().getLastPathSegment();
  LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
  box.setPadding(dp(18),dp(16),dp(18),dp(16));box.setBackgroundColor(0xff101010);
  TextView title=new TextView(this);title.setText(getIntent().getStringExtra("title"));
  title.setMaxLines(6);title.setTextColor(0xffeeeeee);title.setTextSize(18);box.addView(title);
  status=new TextView(this);status.setText("Choose what to do with this transfer.");
  status.setPadding(0,dp(12),0,dp(12));box.addView(status);
  String[] labels={"Save","Save as…","Copy","Cancel"};
  LinearLayout row=null;
  for(int i=0;i<4;i++){
   if(i%2==0){row=new LinearLayout(this);box.addView(row);}
   Button b=buttons[i]=new Button(this);b.setAllCaps(false);b.setText(labels[i]);b.setTextColor(0xffeeeeee);
   b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(i==0?0xff383838:0xff242424));
   int choice=i;b.setOnClickListener(v->choose(choice));
   row.addView(b,new LinearLayout.LayoutParams(0,dp(54),1));
  }
  setContentView(box);getWindow().setLayout(Math.min(dp(370),getResources().getDisplayMetrics().widthPixels-dp(32)),-2);
  if("copy".equals(getIntent().getAction()))choose(2);
  if("as".equals(getIntent().getAction()))choose(1);
 }
 void busy(boolean yes){for(int i=0;i<3;i++)buttons[i].setEnabled(!yes);}
 void choose(int choice){
  if(saving)return;
  if(choice==3){
   if(stage==null)decide(false);
   finish();return;
  }
  action=choice==0?"save":choice==1?"as":"copy";
  if(stage!=null){apply();return;}
  if(choice==0){decide(true);finish();return;}
  ClipStage next=new ClipStage(this,id);
  if(ClipStage.pending.putIfAbsent(id,next)!=null){status.setText("Already receiving.");return;}
  stage=next;busy(true);status.setText("Receiving files…");
  stage.changed=()->{
   if(stage.failed){status.setText("Transfer failed or expired. Please send again.");return;}
   busy(false);apply();
  };
  decide(true);
 }
 void decide(boolean yes){
  if(id.startsWith("peer-")||id.startsWith("near-")){
   startService(new Intent(this,Receiver.class).setData(Uri.parse("drop1://offer/"+id)).setAction(yes?"accept":"decline"));
   return;
  }
  Context app=getApplicationContext();ClipStage receive=stage;
  new Thread(()->{
   try{
    Link link=new Link(app);org.json.JSONArray list=link.inbox();
    for(int i=0;i<list.length();i++){
     org.json.JSONObject entry=list.getJSONObject(i);
     if(!id.equals(entry.getString("id")))continue;
     if(!yes){link.read(link.open("POST","/reject/"+id));return;}
     link.download(app,entry,receive);
     if(receive!=null)receive.complete(true);
     else runOnUiThread(()->Toast.makeText(app,"Saved in Download/Drop1",Toast.LENGTH_SHORT).show());
     return;
    }
    throw new IOException("Expired");
   }catch(Exception e){
    if(receive!=null)receive.complete(false);
    else runOnUiThread(()->Toast.makeText(app,"Transfer expired or unavailable",Toast.LENGTH_SHORT).show());
   }
  },"Drop1 receive").start();
 }
 public void onWindowFocusChanged(boolean focus){
  super.onWindowFocusChanged(focus);
  if(focus&&stage!=null&&stage.ready&&action!=null)apply();
 }
 void apply(){
  if(!hasWindowFocus()||action==null||!stage.ready)return;
  String todo=action;action=null;
  try{
   if(todo.equals("copy")){
    stage.copy();status.setText("Copied. Paste in a compatible app, or save the files.");
   }else if(todo.equals("save"))save(null);
   else{
    Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
    if(stage.single()){
     String name=stage.items.get(0).name;
     picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
      .setType(ClipStage.mime(name)).putExtra(Intent.EXTRA_TITLE,name);
    }
    status.setText("Choose a destination.");startActivityForResult(picker,7);
   }
  }catch(Exception e){status.setText("Unable to complete action. Try Save instead.");}
 }
 protected void onActivityResult(int code,int result,Intent data){
  super.onActivityResult(code,result,data);
  if(code==7&&result==RESULT_OK&&data!=null&&data.getData()!=null)save(data.getData());
  else status.setText("Choose Save, Copy or Cancel.");
 }
 void save(Uri target){
  saving=true;busy(true);buttons[3].setEnabled(false);status.setText("Saving…");
  new Thread(()->{
   try{stage.saveTo(target);runOnUiThread(()->{saving=false;finish();});}
   catch(Exception e){runOnUiThread(()->{saving=false;busy(false);buttons[3].setEnabled(true);status.setText("Save failed. Check storage or try another folder.");});}
  },"Drop1 save").start();
 }
 public void onBackPressed(){if(!saving)choose(3);}
 protected void onDestroy(){
  if(stage!=null){
   stage.changed=null;stage.discard=true;
   if(stage.ready&&!saving)stage.clean();
  }
  super.onDestroy();
 }
}
