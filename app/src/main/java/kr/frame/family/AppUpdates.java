package kr.frame.family;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;
import org.json.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

/** Checks the public repository's root APK. NAS credentials are never used by this client. */
final class AppUpdates {
    static final long PERIOD = TimeUnit.HOURS.toMillis(6);
    private static final long RETRY = TimeUnit.MINUTES.toMillis(30);
    private static final long LIMIT = 32L * 1024 * 1024;
    private static final String API = "https://api.github.com/repos/kjj4537/family-photo-frame/git/";
    private static final String NAME = "FamilyPhotoFrame.apk";
    private static final int JOB = 15412;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static WeakReference<MainActivity> screen = new WeakReference<>(null);
    private static boolean prompting;
    private static final Runnable tick = new Runnable() {
        public void run() {
            MainActivity activity = screen.get();
            if (activity != null) {
                check(activity,false,null);
                main.postDelayed(this,TimeUnit.MINUTES.toMillis(30));
            }
        }
    };

    private AppUpdates() {}
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("updates",Context.MODE_PRIVATE); }
    private static File candidate(Context c) { return new File(c.getFilesDir(),"frame-update.apk"); }

    static void resume(MainActivity activity) {
        screen = new WeakReference<>(activity);
        JobScheduler scheduler = (JobScheduler)activity.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null && scheduler.getPendingJob(JOB) == null) {
            JobInfo job = new JobInfo.Builder(JOB,new ComponentName(activity,UpdateJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(PERIOD).setPersisted(true).build();
            scheduler.schedule(job);
        }
        main.removeCallbacks(tick);
        main.post(tick);
    }

    static void pause(MainActivity activity) {
        if (screen.get() == activity) { screen.clear(); main.removeCallbacks(tick); }
    }

    static void checkNow(MainActivity activity) {
        Toast.makeText(activity,"GitHub에서 업데이트를 확인합니다.",Toast.LENGTH_SHORT).show();
        check(activity,true,null);
    }

    static void check(Context context, boolean manual, Runnable complete) {
        Context app = context.getApplicationContext();
        worker.execute(() -> {
            String problem = null;
            SharedPreferences state = prefs(app);
            long now = System.currentTimeMillis();
            long next = state.getLong("nextCheck",0);
            if (manual || next <= now || next > now + PERIOD) {
                try {
                    refresh(app);
                    state.edit().putLong("nextCheck",now + PERIOD).apply();
                } catch (Exception e) {
                    problem = "GitHub 업데이트를 확인하지 못했습니다. 인터넷 연결 후 다시 시도해 주세요.";
                    state.edit().putLong("nextCheck",now + RETRY).apply();
                }
            }
            final String message = problem;
            main.post(() -> {
                try {
                    MainActivity activity = screen.get();
                    if (activity == null || activity.isFinishing()) return;
                    File file = candidate(app);
                    if (file.exists()) offer(activity,manual);
                    else if (manual) toast(activity,message == null ? "현재 설치할 업데이트가 없습니다." : message);
                } finally {
                    if (complete != null) complete.run();
                }
            });
        });
    }

    private static HttpsURLConnection open(String part,String accept) throws IOException {
        HttpsURLConnection c = (HttpsURLConnection)new URL(API+part).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(12000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent","FamilyPhotoFrame-Android");
        c.setRequestProperty("Accept",accept);
        return c;
    }

    private static void refresh(Context context) throws Exception {
        HttpsURLConnection meta = open("trees/main","application/vnd.github+json");
        JSONObject tree;
        try {
            if (meta.getResponseCode() != 200) throw new IOException("tree");
            tree = new JSONObject(new String(Album.read(meta.getInputStream(),2*1024*1024),StandardCharsets.UTF_8));
        } finally { meta.disconnect(); }
        JSONArray rows = tree.getJSONArray("tree");
        JSONObject entry = null;
        for (int i=0; i<rows.length(); i++) {
            JSONObject item = rows.getJSONObject(i);
            if (NAME.equals(item.optString("path")) && "blob".equals(item.optString("type"))) {entry=item;break;}
        }
        if (entry == null) throw new IOException("asset");
        String sha = entry.getString("sha");
        long size = entry.getLong("size");
        if (!sha.matches("[0-9a-f]{40}") || size <= 0 || size > LIMIT) throw new IOException("invalid asset");
        SharedPreferences state = prefs(context);
        File ready = candidate(context);
        if (sha.equals(state.getString("seen","")) && (!state.getBoolean("pending",false) || ready.isFile())) return;

        File part = new File(context.getFilesDir(),"frame-update.part");
        HttpsURLConnection asset = open("blobs/"+sha,"application/vnd.github.raw+json");
        try {
            if (asset.getResponseCode() != 200) throw new IOException("download");
            MessageDigest hash = MessageDigest.getInstance("SHA-1");
            hash.update(("blob "+size+"\0").getBytes(StandardCharsets.US_ASCII));
            long count=0;
            try (InputStream in=asset.getInputStream(); FileOutputStream out=new FileOutputStream(part)) {
                byte[] buf=new byte[32768];
                int n;
                while ((n=in.read(buf)) != -1) {
                    count+=n;
                    if (count>size) throw new IOException("size");
                    hash.update(buf,0,n);out.write(buf,0,n);
                }
                out.getFD().sync();
            }
            if (count!=size || !sha.equals(hex(hash.digest()))) throw new IOException("integrity");
            int newer = comparePackage(context,part);
            if (newer > 0) {
                if (!part.renameTo(ready)) throw new IOException("save");
            } else if (ready.exists() && !ready.delete()) throw new IOException("remove");
            state.edit().putString("seen",sha).putBoolean("pending",newer>0).remove("lastPrompt").apply();
        } finally {
            asset.disconnect();
            if (part.exists()) part.delete();
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder(bytes.length*2);
        for (byte b : bytes) value.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
        return value.toString();
    }

    @SuppressWarnings("deprecation")
    private static int comparePackage(Context c,File file) throws IOException,PackageManager.NameNotFoundException {
        PackageManager pm=c.getPackageManager();
        PackageInfo installed=pm.getPackageInfo(c.getPackageName(),PackageManager.GET_SIGNATURES);
        PackageInfo incoming=pm.getPackageArchiveInfo(file.getAbsolutePath(),PackageManager.GET_SIGNATURES);
        if (incoming==null || !installed.packageName.equals(incoming.packageName) || installed.signatures==null
                || installed.signatures.length==0 || !Arrays.equals(installed.signatures,incoming.signatures))
            throw new IOException("package identity");
        if (Build.VERSION.SDK_INT >= 28) return Long.compare(incoming.getLongVersionCode(),installed.getLongVersionCode());
        return Integer.compare(incoming.versionCode,installed.versionCode);
    }

    private static void offer(MainActivity a,boolean manual) {
        if (prompting) return;
        SharedPreferences state=prefs(a);
        long now=System.currentTimeMillis();
        long last=state.getLong("lastPrompt",0);
        boolean canInstall=Build.VERSION.SDK_INT<26 || a.getPackageManager().canRequestPackageInstalls();
        boolean justAllowed=canInstall && state.getBoolean("permissionRequested",false);
        if (!manual && !justAllowed && last<=now && now-last<PERIOD) return;
        state.edit().putLong("lastPrompt",now).putBoolean("permissionRequested",!canInstall).apply();
        if (!canInstall) {
            prompting=true;
            AlertDialog dialog=new AlertDialog.Builder(a).setTitle("액자 업데이트가 준비되었습니다")
                    .setMessage("새 버전을 설치하려면 다음 화면에서 가족 사진 액자의 ‘이 출처 허용’을 켜 주세요.")
                    .setPositiveButton("설정 열기",(d,w) -> {
                        try { a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+a.getPackageName()))); }
                        catch (ActivityNotFoundException e) { toast(a,"설정에서 가족 사진 액자의 앱 설치 권한을 확인해 주세요."); }
                    }).setNegativeButton("나중에",null).create();
            dialog.setOnDismissListener(d -> prompting=false);
            dialog.show();
            return;
        }
        prompting=true;
        worker.execute(() -> install(a.getApplicationContext()));
    }

    private static void install(Context context) {
        PackageInstaller installer=context.getPackageManager().getPackageInstaller();
        File file=candidate(context);
        int sessionId=-1;
        try {
            if (comparePackage(context,file)<=0) { clear(context); main.post(() -> prompting=false); return; }
            PackageInstaller.SessionParams params=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(context.getPackageName());
            params.setSize(file.length());
            if (Build.VERSION.SDK_INT>=31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            sessionId=installer.createSession(params);
            try (PackageInstaller.Session session=installer.openSession(sessionId)) {
                try (InputStream in=new FileInputStream(file); OutputStream out=session.openWrite("base.apk",0,file.length())) {
                    byte[] buf=new byte[32768];int n;
                    while ((n=in.read(buf))!=-1) out.write(buf,0,n);
                    session.fsync(out);
                }
                Intent callback=new Intent(context,InstallResult.class).setAction("kr.frame.family.INSTALL_RESULT");
                int flags=PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT>=31) flags|=PendingIntent.FLAG_MUTABLE;
                PendingIntent result=PendingIntent.getBroadcast(context,sessionId,callback,flags);
                session.commit(result.getIntentSender());
            }
        } catch (Exception failure) {
            if (sessionId>=0) try {installer.abandonSession(sessionId);} catch (RuntimeException ignored) {}
            main.post(() -> {prompting=false;MainActivity a=screen.get();if(a!=null)toast(a,"업데이트를 설치하지 못했습니다. 설정에서 다시 확인해 주세요.");});
        }
    }

    static void result(Context context,Intent callback) {
        int status=callback.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        if (status==PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation=callback.getParcelableExtra(Intent.EXTRA_INTENT);
            MainActivity a=screen.get();
            if (a!=null && !a.isFinishing() && confirmation!=null) {
                try { a.startActivity(confirmation);return; } catch (RuntimeException ignored) {}
            }
            int id=callback.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1);
            if (id>=0) try {context.getPackageManager().getPackageInstaller().abandonSession(id);} catch(RuntimeException ignored) {}
            prefs(context).edit().remove("lastPrompt").apply();
        } else if(status==PackageInstaller.STATUS_SUCCESS) clear(context);
        prompting=false;
    }

    private static void clear(Context c) {
        candidate(c).delete();
        prefs(c).edit().putBoolean("pending",false).remove("lastPrompt").apply();
    }
    private static void toast(Context c,String text) { Toast.makeText(c,text,Toast.LENGTH_LONG).show(); }
}
