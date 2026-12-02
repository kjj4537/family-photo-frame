package kr.frame.family;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.time.*;
import java.util.concurrent.Callable;

/** Uses an offline test album on the emulator. No real NAS or photos are accessed. */
public final class FrameScheduleInstrumentation extends Instrumentation {
    private ActivityMonitor activities;
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}

    @Override public void onStart() {
        Bundle result=new Bundle();
        try {
            Context c=getTargetContext();
            PowerManager power=(PowerManager)c.getSystemService(Context.POWER_SERVICE);
            String link="https://127.0.0.1:9/mo/sharing/fixture";
            Settings credentials=new Settings(c.getSharedPreferences("frame",Context.MODE_PRIVATE));
            credentials.save(link,"fixture-password","");
            JSONObject saved=new Settings(c.getSharedPreferences("frame",Context.MODE_PRIVATE)).load();
            if(!link.equals(saved.getString("link")) || !"fixture-password".equals(saved.getString("password")))
                throw new AssertionError("Saved album credentials after reopening");
            Photos local=new Photos(new File(c.getCacheDir(),"album-"+Photos.hash(link).substring(0,24)));
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            Bitmap b=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);
            b.compress(Bitmap.CompressFormat.JPEG,80,bytes);b.recycle();
            local.put("1-"+Photos.hash("fixture").substring(0,16)+".jpg",bytes.toByteArray(),local.version());

            FrameAlarms.save(c,FrameHours.defaults().json());
            Intent i=new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activities=addMonitor(MainActivity.class.getName(),null,false);
            if(startActivitySync(i)==null) throw new AssertionError("Initial activity");
            await(() -> cachedPhotoVisible(c),30000,"open saved album without entering password");
            status("saved album cold start showed a photo without password entry");
            ZonedDateTime now=ZonedDateTime.now();
            ZonedDateTime start=now.plusMinutes(1).withSecond(0).withNano(0);
            if(Duration.between(now,start).getSeconds()<45) start=start.plusMinutes(1);
            ZonedDateTime end=start.plusMinutes(1);
            JSONObject rules=FrameHours.defaults().json().put("enabled",true)
                    .put("week",new JSONArray("[null,null,null,null,null,null,null]"));
            rules.getJSONObject("dates").put(start.toLocalDate().toString(),new JSONArray()
                    .put(start.getHour()*60+start.getMinute()).put(end.getHour()*60+end.getMinute()));
            FrameAlarms.save(c,rules);
            runOnMainSync(() -> { MainActivity.scheduleEvent(); FrameAlarms.plan(c,false); });
            await(() -> !power.isInteractive(),38000,"display timed out during standby");
            status("standby screen turned off");
            long toStart=start.toInstant().toEpochMilli()-System.currentTimeMillis();
            await(() -> power.isInteractive(),toStart+22000,"scheduled screen wake");
            status("scheduled alarm woke the screen");
            await(() -> cachedPhotoVisible(c),18000,"photo playback on scheduled wake");
            status("visible photo after scheduled wake");
            await(() -> !power.isInteractive(),Math.max(15000,end.toInstant().toEpochMilli()-System.currentTimeMillis()+45000),"screen slept after scheduled end");
            result.putString("frame_result","passed");
            finish(Activity.RESULT_OK,result);
        } catch(Throwable e){
            result.putString("frame_result","failed: "+e.toString());finish(Activity.RESULT_CANCELED,result);
        }
    }

    private void status(String phase){Bundle data=new Bundle();data.putString("frame_phase",phase);sendStatus(1,data);}

    private boolean cachedPhotoVisible(Context c) {
        java.util.concurrent.atomic.AtomicReference<String> state=new java.util.concurrent.atomic.AtomicReference<>();
        runOnMainSync(() -> {
            Activity activity=activities.getLastActivity();
            if(activity==null) {state.set("false");return;}
            android.view.View content=activity.findViewById(android.R.id.content);
            android.view.View child=((android.view.ViewGroup)content).getChildAt(0);
            if(!(child instanceof android.webkit.WebView)){state.set("false");return;}
            ((android.webkit.WebView)child).evaluateJavascript(
                    "document.getElementById('setup').hidden && !document.getElementById('stage').hidden && !document.getElementById('picture').hidden",
                    state::set);
        });
        for(int i=0;i<20 && state.get()==null;i++)SystemClock.sleep(50);
        return "true".equals(state.get());
    }
    private void await(Callable<Boolean> condition,long millis,String goal) throws Exception {
        long deadline=SystemClock.elapsedRealtime()+millis;
        do {if(condition.call())return;SystemClock.sleep(400);}while(SystemClock.elapsedRealtime()<deadline);
        throw new AssertionError(goal);
    }
}
