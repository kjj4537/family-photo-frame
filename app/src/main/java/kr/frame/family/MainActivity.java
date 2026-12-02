package kr.frame.family;

import android.app.Activity;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.*;
import java.io.*;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.os.Handler;
import android.os.Looper;
import java.lang.ref.WeakReference;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
    private WebView web;
    private boolean slideshow;
    private boolean editingHours;
    private volatile boolean editingConnection;
    private boolean resumed;
    private volatile boolean resting;
    private volatile Session connecting;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private static WeakReference<MainActivity> currentScreen = new WeakReference<>(null);
    private final Runnable edge = () -> { applySchedule(false); FrameAlarms.plan(this,false); };
    private Settings settings;
    private final ExecutorService albums=Executors.newSingleThreadExecutor();
    private final ExecutorService images=Executors.newSingleThreadExecutor();
    private volatile Session active;
    private volatile boolean closed;
    private volatile int change;
    private final Object state=new Object();

    private final class Session {
        final Album remote;
        final Photos local;
        Session(Album a){remote=a; local=new Photos(new File(getCacheDir(),"album-"+Photos.hash(a.certificateHost.isEmpty() ? a.link : a.link+"|"+a.certificateHost).substring(0,24)));}
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        currentScreen=new WeakReference<>(this);
        resting=FrameAlarms.resting(this);
        settings=new Settings(getSharedPreferences("frame",MODE_PRIVATE));
        web=new WebView(this); web.setBackgroundColor(0xff172b28);
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            web.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                if (slideshow) view.setPadding(0,0,0,0);
                else view.setPadding(bars.left,bars.top,bars.right,bars.bottom);
                return insets;
            });
        }
        WebSettings w=web.getSettings(); w.setJavaScriptEnabled(true);
        w.setAllowFileAccess(false);w.setAllowContentAccess(false);
        w.setAllowFileAccessFromFileURLs(false);w.setAllowUniversalAccessFromFileURLs(false);
        w.setBlockNetworkLoads(true);w.setDefaultTextEncodingName("UTF-8");
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,String url){return true;}
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
        });
        web.addJavascriptInterface(new Bridge(),"Frame");
        setContentView(web);
        if(FrameAlarms.isWake(getIntent())) prepareWake();
        displayState();
        web.loadUrl("file:///android_asset/frame.html");
    }
    private void js(final String script) {
        runOnUiThread(new Runnable(){public void run(){if(!closed && web!=null) web.evaluateJavascript(script,null);}});
    }
    private void reply(int id,boolean ok,JSONObject result){
        JSONArray items=result.optJSONArray("items");
        if(ok && items!=null && items.length()>500) {
            result.remove("items");
            for(int offset=0;offset<items.length();offset+=500) {
                JSONArray batch=new JSONArray();
                int end=Math.min(offset+500,items.length());
                for(int i=offset;i<end;i++) batch.put(items.opt(i));
                js("window.frameItems && window.frameItems("+id+","+batch.toString()+")");
            }
        }
        js("window.frameReply && window.frameReply("+id+","+ok+","+result.toString()+")");
    }
    private static JSONObject value(String k,Object val) throws JSONException {return new JSONObject().put(k,val);}
    private void error(int id,Exception e){
        String kind="device", msg="태블릿에서 작업을 마치지 못했습니다. 다시 시도해 주세요.";
        if(e instanceof Album.Problem){kind=((Album.Problem)e).kind;msg=e.getMessage();}
        else if(e instanceof IOException){kind="network";msg="시놀로지에 연결할 수 없습니다. 와이파이와 앨범 주소를 확인해 주세요.";}
        try {reply(id,false,value("kind",kind).put("message",msg));}catch(JSONException ignore){}
    }
    private Session current() throws Album.Problem {
        Session s=active;
        if(s==null)throw new Album.Problem("link","먼저 앨범을 연결해 주세요.");
        return s;
    }
    private JSONObject boot() throws Exception {
        JSONObject result=value("seconds",settings.seconds()).put("sleeping",resting);
        JSONObject stored=settings.load();
        if(stored==null) return result;
        Session s=new Session(new Album(stored.getString("link"),stored.getString("password"),stored.optString("certificateHost")));
        synchronized(state){active=s;}
        return result.put("link",s.remote.link).put("locked",!s.remote.password.isEmpty()).put("certificateHost",s.remote.certificateHost).put("cache",s.local.cached());
    }
    private JSONObject scan(final int id, final int generation,final Session s, final boolean manual) throws Exception {
        JSONArray items=s.remote.scan(new Album.Progress(){
            public boolean cancelled(){return closed||(resting && !manual)||change!=generation;}
            public void counted(int n){js("window.frameProgress && window.frameProgress("+id+","+n+")");}
        });
        return value("items",items).put("link",s.remote.link).put("locked",!s.remote.password.isEmpty()).put("certificateHost",s.remote.certificateHost);
    }
    private JSONObject handle(int id,String op,JSONObject args,int gen) throws Exception {
        if(op.equals("boot")) return boot();
        if(op.equals("seconds")) {settings.seconds(args.getInt("value"));return value("seconds",settings.seconds());}
        if(resting && ((op.equals("connect") && !editingConnection) || op.equals("refresh") || op.equals("image")))
            throw new Album.Problem("schedule","현재 예약 대기 중입니다.");
        if(op.equals("connect")) {
            Session previous=active;
            Album input=new Album(args.getString("link"),args.optString("password"),args.optString("certificateHost"));
            if(previous!=null && previous.remote.link.equals(input.link) && previous.remote.certificateHost.equals(input.certificateHost) && args.optBoolean("useSaved"))
                input=new Album(input.link,previous.remote.password,input.certificateHost);
            Session candidate=new Session(input);
            synchronized(state) {
                if((resting && !editingConnection)||gen!=change) throw new InterruptedIOException();
                connecting=candidate;
            }
            JSONObject result;
            try {result=scan(id,gen,candidate,editingConnection);}
            finally {synchronized(state){if(connecting==candidate) connecting=null;}}
            synchronized(state) {
                if(closed||gen!=change) throw new InterruptedIOException();
                settings.save(input.link,input.password,input.certificateHost);
                active=candidate;
                if(previous!=null) {
                    if(previous.remote.link.equals(input.link) && previous.remote.certificateHost.equals(input.certificateHost)) previous.local.freeze();
                    else previous.local.retire();
                }
                candidate.local.retain(result.getJSONArray("items"));
            }
            return result;
        }
        if(op.equals("forget")) {
            synchronized(state){Session s=active;active=null;settings.clear();if(s!=null)s.local.retire();}
            return new JSONObject();
        }
        Session s=current();
        if(op.equals("refresh")){
            JSONObject result;
            try {result=scan(id,gen,s,false);} catch(Album.Problem e){
                if(e.kind.equals("access")||e.kind.equals("missing")) {
                    synchronized(state){if(active==s && gen==change){s.local.retire();active=new Session(s.remote);}}
                }
                throw e;
            }
            synchronized(state){if(active!=s||gen!=change||closed)throw new InterruptedIOException();s.local.retain(result.getJSONArray("items"));}
            return result;
        }
        if(op.equals("cache")) return value("items",s.local.cached());
        if(op.equals("image")){
            JSONArray row=args.getJSONArray("row");
            byte[] b=s.local.image(s.remote,row);
            if(active!=s || closed) throw new InterruptedIOException();
            return value("id",row.getString(0)).put("src","data:image/jpeg;base64,"+Base64.encodeToString(b,Base64.NO_WRAP));
        }
        throw new Album.Problem("request","이 작업을 실행할 수 없습니다.");
    }
    static boolean scheduleEvent() {
        MainActivity a=currentScreen.get();
        if(a==null || a.closed) return false;
        a.applySchedule(false);
        return a.resumed && ((PowerManager)a.getSystemService(POWER_SERVICE)).isInteractive();
    }

    @SuppressWarnings("deprecation")
    private void wakeWindow(boolean on) {
        if(Build.VERSION.SDK_INT>=27) setTurnScreenOn(on);
        else if(on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
    }
    @SuppressWarnings("deprecation")
    private void lockDisplay(boolean on) {
        if(Build.VERSION.SDK_INT>=27) setShowWhenLocked(on);
        else if(on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
    }

    private void prepareWake() {
        FrameHours rules=FrameAlarms.hours(this);
        if(!rules.enabled || FrameAlarms.resting(this) || !getSharedPreferences("frame",MODE_PRIVATE).contains("album")) return;
        editingHours=false;
        wakeWindow(true);
        lockDisplay(rules.showLocked);
    }

    private void displayState() {
        boolean editing=editingHours || editingConnection;
        boolean play=slideshow && !resting && !editing;
        if(play) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(resting || editing) {lockDisplay(false);wakeWindow(false);}
        else if(!FrameAlarms.hours(this).showLocked || !FrameAlarms.hours(this).enabled) lockDisplay(false);
        WindowManager.LayoutParams attrs=getWindow().getAttributes();
        float brightness=resting && !editing ? 0.015f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        if(attrs.screenBrightness!=brightness){attrs.screenBrightness=brightness;getWindow().setAttributes(attrs);}
        getWindow().getDecorView().setSystemUiVisibility(play?
                View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE:0);
        if(Build.VERSION.SDK_INT>=35) web.requestApplyInsets();
    }

    private void applySchedule(boolean startRequested) {
        if(closed) return;
        FrameHours rules=FrameAlarms.hours(this);
        Instant now=Instant.now();
        ZoneId zone=ZoneId.systemDefault();
        boolean sleep=!rules.active(now,zone);
        boolean changed=resting!=sleep;
        resting=sleep;
        if(sleep && changed) {
            slideshow=false;
            synchronized(state) {
                change++;
                if(active!=null) active.remote.cancelRequests();
                if(connecting!=null) connecting.remote.cancelRequests();
            }
        }
        displayState();
        if(changed || startRequested)
            js("window.frameHoursChanged && window.frameHoursChanged("+sleep+","+startRequested+")");
        clock.removeCallbacks(edge);
        Instant next=rules.next(now,zone);
        if(next!=null && resumed) clock.postDelayed(edge,Math.max(20,next.toEpochMilli()-System.currentTimeMillis()+20));
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);setIntent(intent);
        if(FrameAlarms.isWake(intent)){prepareWake();applySchedule(!FrameAlarms.resting(this));}
        FrameAlarms.plan(this,false);
    }

    public final class Bridge {
        @JavascriptInterface public boolean isResting(){return resting;}
        @JavascriptInterface public String hoursInfo() {
            try {
                FrameHours rules=FrameAlarms.hours(MainActivity.this);
                Instant next=rules.next(Instant.now(),ZoneId.systemDefault());
                return rules.json().put("exact",FrameAlarms.exact(MainActivity.this))
                    .put("next",next==null?0:next.toEpochMilli()).toString();
            } catch(JSONException e){return "{}";}
        }
        @JavascriptInterface public String saveHours(String json) {
            try {
                FrameAlarms.save(MainActivity.this,new JSONObject(json));
                runOnUiThread(() -> {
                    editingHours=false;
                    applySchedule(FrameAlarms.hours(MainActivity.this).enabled && !FrameAlarms.resting(MainActivity.this));
                    FrameAlarms.plan(MainActivity.this,false);
                });
                return "";
            } catch(Exception invalid){return "날짜와 시작·종료 시간을 확인해 주세요.";}
        }
        @JavascriptInterface public void editConnection(boolean edit) {
            editingConnection=edit;
            runOnUiThread(() -> {if(!closed)displayState();});
        }
        @JavascriptInterface public void editHours(boolean edit) {
            runOnUiThread(() -> {editingHours=edit;displayState();});
        }
        @JavascriptInterface public void alarmPermission() {
            if(Build.VERSION.SDK_INT>=31) runOnUiThread(() -> {
                Intent intent=new Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    android.net.Uri.parse("package:"+getPackageName()));
                try {startActivity(intent);} catch(android.content.ActivityNotFoundException ignored){}
            });
        }
        @JavascriptInterface public void call(final int id, final String op, final String json) {
            final int gen;
            synchronized(state){if(op.equals("connect")||op.equals("forget"))change++;gen=change;}
            if(closed) return;
            ExecutorService queue=(op.equals("image")||op.equals("cache"))?images:albums;
            try {queue.execute(new Runnable(){public void run(){
                try{reply(id,true,handle(id,op,new JSONObject(json),gen));}
                catch(Exception ex){error(id,ex);}
            }});}catch(RejectedExecutionException ignore){}
        }
        @JavascriptInterface public void playing(final boolean yes) {
            runOnUiThread(new Runnable(){public void run(){
                if(closed)return;
                slideshow=yes && !resting && !editingHours;
                if(!yes) lockDisplay(false);
                displayState();
            }});
        }
        @JavascriptInterface public void checkUpdate(){runOnUiThread(() -> AppUpdates.checkNow(MainActivity.this));}
        @JavascriptInterface public void exit(){runOnUiThread(new Runnable(){public void run(){finish();}});}
    }
    @Override public void onBackPressed(){js("window.frameBack ? window.frameBack() : Frame.exit()");}
    @Override public void onPause(){resumed=false;clock.removeCallbacks(edge);wakeWindow(false);js("window.frameVisible && window.frameVisible(false)");if(web!=null)web.onPause();AppUpdates.pause(this);super.onPause();}
    @Override public void onResume(){super.onResume();resumed=true;applySchedule(false);FrameAlarms.plan(this,false);AppUpdates.resume(this);if(web!=null){web.onResume();js("window.frameVisible && window.frameVisible(true)");}}
    @Override public void onDestroy(){
        clock.removeCallbacks(edge);
        if(currentScreen.get()==this)currentScreen.clear();
        synchronized(state){closed=true;change++;if(active!=null) active.remote.cancelRequests();if(connecting!=null) connecting.remote.cancelRequests();}
        albums.shutdownNow();images.shutdownNow();
        if(web!=null){web.removeJavascriptInterface("Frame");web.destroy();web=null;}
        super.onDestroy();
    }
}
