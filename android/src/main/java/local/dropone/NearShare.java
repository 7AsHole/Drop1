package local.dropone;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.nfc.*;
import android.nfc.tech.IsoDep;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class NearShare extends Activity {
 static NearShare current;
 final String id=PeerWire.id();
 LinearLayout choices;
 TextView status;
 NfcAdapter adapter;
 boolean running;
 ClipData clip;
 int dp(int n){return (int)(n*getResources().getDisplayMetrics().density);}
 Button button(String label){
  Button b=new Button(this);b.setAllCaps(false);b.setText(label);b.setTextColor(0xffeeeeee);
  b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff303030));
  choices.addView(b,new LinearLayout.LayoutParams(-1,dp(54)));return b;
 }
 void message(String text){choices.removeAllViews();status.setText(text);}
 void list(Map<String,String> names){
  message(adapter!=null&&adapter.isEnabled()?"Touch the backs of the phones or choose one below. If NFC doesn’t respond, unlock the receiver.":"Choose a nearby phone. Turn on NFC for tap sharing.");
  for(Map.Entry<String,String> e:names.entrySet()){
   String endpoint=e.getKey(),name=e.getValue();
   button(name).setOnClickListener(v->Near.choose(id,endpoint,null));
  }
 }
 void confirm(String name,String digits){
  message("Compare with "+name+"’s notification\n\n"+digits);
  button("Codes match · Send once").setOnClickListener(v->Near.confirm(id));
 }
 void complete(boolean ok,String result){
  running=false;if(ok)setResult(RESULT_OK);
  if(result!=null)Toast.makeText(this,result,Toast.LENGTH_LONG).show();
  finish();
 }
 void add(ArrayList<Uri> uris,Uri u){
  if(u!=null&&"content".equals(u.getScheme())&&!uris.contains(u))uris.add(u);
 }
 public void onCreate(Bundle state){
  super.onCreate(state);
  if(current!=null){finish();return;}
  current=this;
  Intent in=getIntent();
  ArrayList<Uri> uris=new ArrayList<>();
  if(Intent.ACTION_SEND.equals(in.getAction()))add(uris,in.getParcelableExtra(Intent.EXTRA_STREAM));
  if(Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())){
   ArrayList<Uri> many=in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
   if(many!=null)for(Uri u:many)add(uris,u);
  }
  if(uris.isEmpty()&&in.getClipData()!=null)for(int i=0;i<in.getClipData().getItemCount();i++)add(uris,in.getClipData().getItemAt(i).getUri());
  if(uris.isEmpty()||uris.size()>256){complete(false,"Choose 1–256 files or folders");return;}
  clip=ClipData.newRawUri("Drop1",uris.get(0));
  for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));
  requestWindowFeature(Window.FEATURE_NO_TITLE);
  getWindow().setGravity(Gravity.BOTTOM);
  getWindow().setBackgroundDrawableResource(android.R.color.transparent);
  LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
  box.setPadding(dp(22),dp(22),dp(22),dp(24));box.setBackgroundColor(0xff101010);
  TextView title=new TextView(this);title.setText("Drop1 Nearby");title.setTextColor(Color.WHITE);title.setTextSize(23);box.addView(title);
  status=new TextView(this);status.setTextColor(0xffcccccc);status.setTextSize(16);status.setPadding(0,dp(12),0,dp(12));box.addView(status);
  choices=new LinearLayout(this);choices.setOrientation(LinearLayout.VERTICAL);box.addView(choices);
  Button cancel=new Button(this);cancel.setAllCaps(false);cancel.setText("Cancel");cancel.setBackgroundColor(Color.TRANSPARENT);cancel.setOnClickListener(v->finish());box.addView(cancel);
  ScrollView scroll=new ScrollView(this);scroll.addView(box);setContentView(scroll);
  getWindow().setLayout(-1,-2);
  adapter=NfcAdapter.getDefaultAdapter(this);
  String[] permissions=Near.missing(this);
  if(permissions.length>0)requestPermissions(permissions,17);else start();
 }
 public void onRequestPermissionsResult(int code,String[] names,int[] values){
  super.onRequestPermissionsResult(code,names,values);
  if(code!=17)return;
  if(Near.missing(this).length==0)start();else complete(false,"Nearby permissions required");
 }
 void start(){
  message("Preparing selection…");running=true;
  Intent service=new Intent(this,NearSend.class).putExtra("id",id).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  service.setClipData(clip);
  try{startForegroundService(service);}catch(RuntimeException e){complete(false,"Could not start Nearby");}
 }
 void read(Tag tag){
  IsoDep card=IsoDep.get(tag);if(card==null)return;
  try(IsoDep tap=card){
   tap.connect();tap.setTimeout(2500);
   byte[] response=tap.transceive(NearWire.SELECT);
   if(response.length!=46||response[44]!=(byte)0x90||response[45]!=0)return;
   String token=new String(response,0,44,StandardCharsets.US_ASCII);
   if(token.matches("[0-9a-f]{44}"))runOnUiThread(()->Near.tapped(id,token));
  }catch(Exception ignored){}
 }
 protected void onResume(){
  super.onResume();
  if(adapter!=null&&adapter.isEnabled())try{
   adapter.enableReaderMode(this,this::read,NfcAdapter.FLAG_READER_NFC_A|NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,null);
  }catch(RuntimeException ignored){}
 }
 protected void onPause(){
  if(adapter!=null)try{adapter.disableReaderMode(this);}catch(RuntimeException ignored){}
  super.onPause();
 }
 protected void onDestroy(){
  if(current==this)current=null;
  if(running)Near.cancel(id);
  super.onDestroy();
 }
}
