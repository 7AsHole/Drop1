package local.dropone;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInfo;
import android.net.Uri;
import androidx.core.content.FileProvider;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

final class Updater {
 static final String RELEASES_API = "https://api.github.com/repos/7AsHole/Drop1/releases/latest";
 static final String ASSET_NAME = "Drop1-Android.apk";
 static final String CHANNEL_ID = "updates";
 static final int NOTIFICATION_ID = 4;
 static final long CHECK_INTERVAL_MS = 6L * 3600L * 1000L;
 static final int MAX_API_BYTES = 512 * 1024;
 static final long MAX_APK_BYTES = 64L * 1024L * 1024L;
 static final long MIN_APK_BYTES = 100L * 1024L;
 static final Set<String> ALLOWED_HOSTS = new HashSet<>(Arrays.asList(
  "api.github.com",
  "github.com",
  "objects.githubusercontent.com",
  "release-assets.githubusercontent.com"
 ));
 static final AtomicBoolean CHECKING = new AtomicBoolean(false);

 interface Progress {
  void onPercent(int percent);
 }

 static final class Release {
  final String tag;
  final String name;
  final String url;
  final String htmlUrl;
  final long size;
  final String sha256;

  Release(String tag, String name, String url, String htmlUrl, long size, String sha256) {
   this.tag = tag;
   this.name = name;
   this.url = url;
   this.htmlUrl = htmlUrl;
   this.size = size;
   this.sha256 = sha256;
  }
 }

 static int[] parseVersion(String raw) {
  if (raw == null) return null;
  String s = raw.trim();
  if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
  int cut = s.indexOf('-');
  if (cut >= 0) s = s.substring(0, cut);
  cut = s.indexOf('+');
  if (cut >= 0) s = s.substring(0, cut);
  String[] parts = s.split("\\.", -1);
  if (parts.length == 0 || parts.length > 3) return null;
  int[] out = new int[3];
  for (int i = 0; i < parts.length; i++) {
   String p = parts[i];
   if (p.isEmpty()) return null;
   for (int j = 0; j < p.length(); j++) {
    char ch = p.charAt(j);
    if (ch < '0' || ch > '9') return null;
   }
   try {
    out[i] = Integer.parseInt(p);
   } catch (NumberFormatException e) {
    return null;
   }
  }
  return out;
 }

 static boolean isNewer(String remote, String local) {
  int[] r = parseVersion(remote), l = parseVersion(local);
  if (r == null || l == null) return false;
  for (int i = 0; i < 3; i++) {
   if (r[i] != l[i]) return r[i] > l[i];
  }
  return false;
 }

 static String displayVersion(String raw) {
  int[] v = parseVersion(raw);
  if (v == null) return raw == null ? "" : raw;
  return v[2] == 0 ? (v[0] + "." + v[1]) : (v[0] + "." + v[1] + "." + v[2]);
 }

 static boolean isAllowedHttps(String raw) {
  try {
   URL url = new URL(raw);
   if (!"https".equalsIgnoreCase(url.getProtocol())) return false;
   if (url.getUserInfo() != null) return false;
   int port = url.getPort();
   if (port != -1 && port != 443) return false;
   String host = url.getHost();
   return host != null && ALLOWED_HOSTS.contains(host.toLowerCase(java.util.Locale.ROOT));
  } catch (MalformedURLException e) {
   return false;
  }
 }

 static Release parseRelease(String json) {
  try {
   JSONObject data = new JSONObject(json);
   if (data.optBoolean("draft") || data.optBoolean("prerelease")) return null;
   String tag = data.optString("tag_name", "").trim();
   if (parseVersion(tag) == null) return null;
   String name = data.optString("name", "").trim();
   if (name.isEmpty()) name = tag;
   String htmlUrl = data.optString("html_url", "https://github.com/7AsHole/Drop1/releases/latest");
   if (!htmlUrl.startsWith("https://github.com/7AsHole/Drop1/")) {
    htmlUrl = "https://github.com/7AsHole/Drop1/releases/latest";
   }
   JSONArray assets = data.optJSONArray("assets");
   if (assets == null) return null;
   for (int i = 0; i < assets.length(); i++) {
    JSONObject asset = assets.getJSONObject(i);
    if (!ASSET_NAME.equals(asset.optString("name"))) continue;
    String url = asset.optString("browser_download_url", "");
    if (!isAllowedHttps(url)) return null;
    long size = asset.optLong("size", 0L);
    if (size < 0 || size > MAX_APK_BYTES) return null;
    String digest = asset.optString("digest", "");
    String sha256 = null;
    if (digest.startsWith("sha256:") && digest.length() == 71) {
     String hex = digest.substring(7);
     if (hex.matches("[0-9a-fA-F]{64}")) sha256 = hex.toLowerCase(java.util.Locale.ROOT);
    }
    return new Release(tag, name, url, htmlUrl, size, sha256);
   }
   return null;
  } catch (JSONException e) {
   return null;
  }
 }

 static SharedPreferences prefs(Context c) {
  return c.getApplicationContext().getSharedPreferences("updates", Context.MODE_PRIVATE);
 }

 static String currentVersion(Context c) {
  try {
   PackageInfo info = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
   return info.versionName == null ? "0.0" : info.versionName;
  } catch (Exception e) {
   return "0.0";
  }
 }

 static Release saved(Context c) {
  SharedPreferences p = prefs(c);
  String tag = p.getString("tag", null);
  String url = p.getString("url", null);
  if (tag == null || url == null || !isAllowedHttps(url)) return null;
  if (!isNewer(tag, currentVersion(c))) {
   p.edit().remove("tag").remove("name").remove("url").remove("htmlUrl").remove("size").remove("sha256").apply();
   cleanup(c);
   return null;
  }
  return new Release(
   tag,
   p.getString("name", tag),
   url,
   p.getString("htmlUrl", "https://github.com/7AsHole/Drop1/releases/latest"),
   p.getLong("size", 0L),
   p.getString("sha256", null)
  );
 }

 static boolean shouldCheck(Context c) {
  long last = prefs(c).getLong("checkedAt", 0L);
  return Math.abs(System.currentTimeMillis() - last) >= CHECK_INTERVAL_MS;
 }

 static HttpsURLConnection openFollow(String startUrl, boolean api) throws IOException {
  String current = startUrl;
  for (int hop = 0; hop < 6; hop++) {
   if (!isAllowedHttps(current)) throw new IOException("Blocked unexpected update host");
   URL url = new URL(current);
   HttpsURLConnection conn = (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
   conn.setInstanceFollowRedirects(false);
   conn.setConnectTimeout(10000);
   conn.setReadTimeout(api ? 15000 : 30000);
   conn.setRequestProperty("User-Agent", "Drop1-Android");
   if (api && "api.github.com".equalsIgnoreCase(url.getHost())) {
    conn.setRequestProperty("Accept", "application/vnd.github+json");
   }
   int code = conn.getResponseCode();
   if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
    String next = conn.getHeaderField("Location");
    conn.disconnect();
    if (next == null || next.isEmpty()) throw new IOException("Redirect missing location");
    current = next;
    continue;
   }
   if (code != 200) {
    conn.disconnect();
    throw new IOException("Update server returned HTTP " + code);
   }
   return conn;
  }
  throw new IOException("Too many redirects");
 }

 static Release check(Context c, boolean manual) throws Exception {
  Context app = c.getApplicationContext();
  String body;
  HttpsURLConnection conn = openFollow(RELEASES_API, true);
  try (InputStream in = conn.getInputStream()) {
   ByteArrayOutputStream out = new ByteArrayOutputStream();
   byte[] buf = new byte[8192];
   int n;
   while ((n = in.read(buf)) != -1) {
    if (out.size() + n > MAX_API_BYTES) throw new IOException("Update response too large");
    out.write(buf, 0, n);
   }
   body = out.toString(StandardCharsets.UTF_8.name());
  } finally {
   conn.disconnect();
  }

  SharedPreferences p = prefs(app);
  SharedPreferences.Editor edit = p.edit().putLong("checkedAt", System.currentTimeMillis());
  Release rel = parseRelease(body);
  if (rel != null && isNewer(rel.tag, currentVersion(app))) {
   edit.putString("tag", rel.tag)
    .putString("name", rel.name)
    .putString("url", rel.url)
    .putString("htmlUrl", rel.htmlUrl)
    .putLong("size", rel.size)
    .putString("sha256", rel.sha256);
   String notified = p.getString("notifiedTag", "");
   if (manual || !rel.tag.equals(notified)) {
    edit.putString("notifiedTag", rel.tag);
    edit.apply();
    notifyUpdate(app, rel);
   } else {
    edit.apply();
   }
   return rel;
  }
  edit.remove("tag").remove("name").remove("url").remove("htmlUrl").remove("size").remove("sha256").apply();
  cleanup(app);
  return null;
 }

 static void checkAsync(Context c, boolean manual, Runnable onDone) {
  if (!CHECKING.compareAndSet(false, true)) return;
  Context app = c.getApplicationContext();
  new Thread(() -> {
   try {
    check(app, manual);
   } catch (Exception ignored) {
   } finally {
    CHECKING.set(false);
    if (onDone != null) onDone.run();
   }
  }, "Drop1 update check").start();
 }

 static void ensureChannel(Context c) {
  NotificationManager nm = c.getSystemService(NotificationManager.class);
  if (nm == null) return;
  nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT));
 }

 static void notifyUpdate(Context c, Release rel) {
  NotificationManager nm = c.getSystemService(NotificationManager.class);
  if (nm == null || !nm.areNotificationsEnabled()) return;
  ensureChannel(c);
  Intent open = new Intent(c, Main.class)
   .putExtra("openUpdate", true)
   .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
  PendingIntent pending = PendingIntent.getActivity(
   c,
   NOTIFICATION_ID,
   open,
   PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
  );
  Notification note = new Notification.Builder(c, CHANNEL_ID)
   .setSmallIcon(R.drawable.d384)
   .setContentTitle("Drop1 " + rel.tag + " available")
   .setContentText("Tap to download and install the update.")
   .setContentIntent(pending)
   .setAutoCancel(true)
   .build();
  nm.notify(NOTIFICATION_ID, note);
 }

 static File updatesDir(Context c) {
  return new File(c.getCacheDir(), "updates");
 }

 static void cleanup(Context c) {
  File dir = updatesDir(c);
  File[] files = dir.listFiles();
  if (files == null) return;
  for (File f : files) f.delete();
 }

 static String hex(byte[] bytes) {
  char[] digits = "0123456789abcdef".toCharArray();
  char[] out = new char[bytes.length * 2];
  for (int i = 0; i < bytes.length; i++) {
   int v = bytes[i] & 0xff;
   out[i * 2] = digits[v >>> 4];
   out[i * 2 + 1] = digits[v & 0x0f];
  }
  return new String(out);
 }

 static File download(Context c, Release rel, Progress progress) throws Exception {
  Context app = c.getApplicationContext();
  if (!isAllowedHttps(rel.url)) throw new IOException("Blocked unexpected update URL");
  File dir = updatesDir(app);
  if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create update cache");
  File part = new File(dir, "Drop1-Android.apk.part");
  File target = new File(dir, "Drop1-Android.apk");
  if (part.exists()) part.delete();
  if (target.exists()) target.delete();

  MessageDigest sha = MessageDigest.getInstance("SHA-256");
  byte[] magic = new byte[4];
  int magicLen = 0;
  long total = 0;
  int lastPercent = -1;

  HttpsURLConnection conn = openFollow(rel.url, false);
  try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
   byte[] buf = new byte[32 * 1024];
   int n;
   while ((n = in.read(buf)) != -1) {
    total += n;
    if (total > MAX_APK_BYTES) throw new IOException("Downloaded APK is too large");
    if (magicLen < 4) {
     int take = Math.min(4 - magicLen, n);
     System.arraycopy(buf, 0, magic, magicLen, take);
     magicLen += take;
    }
    sha.update(buf, 0, n);
    out.write(buf, 0, n);
    if (progress != null && rel.size > 0) {
     int pct = (int) Math.min(100L, (total * 100L) / rel.size);
     if (pct != lastPercent) {
      lastPercent = pct;
      progress.onPercent(pct);
     }
    }
   }
   out.getFD().sync();
  } catch (Exception e) {
   part.delete();
   throw e;
  } finally {
   conn.disconnect();
  }

  try {
   if (total < MIN_APK_BYTES || magicLen < 4 || magic[0] != 'P' || magic[1] != 'K' || magic[2] != 3 || magic[3] != 4) {
    throw new IOException("Downloaded file is not a valid APK");
   }
   if (rel.size > 0 && total != rel.size) {
    throw new IOException("Downloaded APK size did not match release");
   }
   if (rel.sha256 != null) {
    String actual = hex(sha.digest());
    if (!actual.equalsIgnoreCase(rel.sha256)) {
     throw new IOException("Downloaded APK checksum did not match release");
    }
   }
   PackageInfo info = app.getPackageManager().getPackageArchiveInfo(part.getAbsolutePath(), 0);
   if (info == null || !app.getPackageName().equals(info.packageName)) {
    throw new IOException("Downloaded APK does not match Drop1");
   }
   if (!part.renameTo(target)) throw new IOException("Could not finalize update file");
   return target;
  } catch (Exception e) {
   part.delete();
   throw e;
  }
 }

 static void installApk(Context c, File apk) {
  Uri uri = FileProvider.getUriForFile(c, "local.dropone.clip", apk);
  Intent install = new Intent(Intent.ACTION_VIEW)
   .setDataAndType(uri, "application/vnd.android.package-archive")
   .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
  c.startActivity(install);
 }
}
