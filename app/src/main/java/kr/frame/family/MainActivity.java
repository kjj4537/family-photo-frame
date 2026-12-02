package kr.frame.family;

import android.app.Activity;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.*;
import java.io.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
    private WebView web;
    private boolean slideshow;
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
        setContentView(web);web.loadUrl("file:///android_asset/frame.html");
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
        JSONObject result=value("seconds",settings.seconds());
        JSONObject stored=settings.load();
        if(stored==null) return result;
        Session s=new Session(new Album(stored.getString("link"),stored.getString("password"),stored.optString("certificateHost")));
        synchronized(state){active=s;}
        return result.put("link",s.remote.link).put("locked",!s.remote.password.isEmpty()).put("certificateHost",s.remote.certificateHost).put("cache",s.local.cached());
    }
    private JSONObject scan(final int id, final int generation,final Session s) throws Exception {
        JSONArray items=s.remote.scan(new Album.Progress(){
            public boolean cancelled(){return closed||change!=generation;}
            public void counted(int n){js("window.frameProgress && window.frameProgress("+id+","+n+")");}
        });
        return value("items",items).put("link",s.remote.link).put("locked",!s.remote.password.isEmpty()).put("certificateHost",s.remote.certificateHost);
    }
    private JSONObject handle(int id,String op,JSONObject args,int gen) throws Exception {
        if(op.equals("boot")) return boot();
        if(op.equals("seconds")) {settings.seconds(args.getInt("value"));return value("seconds",settings.seconds());}
        if(op.equals("connect")) {
            Session previous=active;
            Album input=new Album(args.getString("link"),args.optString("password"),args.optString("certificateHost"));
            if(previous!=null && previous.remote.link.equals(input.link) && previous.remote.certificateHost.equals(input.certificateHost) && args.optBoolean("useSaved"))
                input=new Album(input.link,previous.remote.password,input.certificateHost);
            Session candidate=new Session(input);
            JSONObject result=scan(id,gen,candidate);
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
            try {result=scan(id,gen,s);} catch(Album.Problem e){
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
    public final class Bridge {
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
                slideshow=yes;
                if (android.os.Build.VERSION.SDK_INT>=35) web.requestApplyInsets();
                if(yes)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                getWindow().getDecorView().setSystemUiVisibility(yes?
                    (View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
                     View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE):0);
            }});
        }
        @JavascriptInterface public void checkUpdate(){runOnUiThread(() -> AppUpdates.checkNow(MainActivity.this));}
        @JavascriptInterface public void exit(){runOnUiThread(new Runnable(){public void run(){finish();}});}
    }
    @Override public void onBackPressed(){js("window.frameBack ? window.frameBack() : Frame.exit()");}
    @Override public void onPause(){js("window.frameVisible && window.frameVisible(false)");if(web!=null)web.onPause();AppUpdates.pause(this);super.onPause();}
    @Override public void onResume(){super.onResume();AppUpdates.resume(this);if(web!=null){web.onResume();js("window.frameVisible && window.frameVisible(true)");}}
    @Override public void onDestroy(){
        synchronized(state){closed=true;change++;}
        albums.shutdownNow();images.shutdownNow();
        if(web!=null){web.removeJavascriptInterface("Frame");web.destroy();web=null;}
        super.onDestroy();
    }
}
