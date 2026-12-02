package kr.frame.family;

import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.app.KeyguardManager;
import java.time.Instant;
import java.time.ZoneId;
import org.json.*;

public final class FrameAlarms extends BroadcastReceiver {
    private static final String WAKE="kr.frame.family.SCHEDULE_WAKE";
    private static final String LEGACY_WAKE="kr.frame.family.SCHEDULE_WAKE_LEGACY";
    private static final String EDGE="kr.frame.family.SCHEDULE_EDGE";
    private static final String ENTRY="kr.frame.family.ScheduledFrame";
    private static final int FLAGS=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
    private static FrameHours cached;

    private static SharedPreferences prefs(Context c) {return c.getSharedPreferences("frame_hours",Context.MODE_PRIVATE);}
    static synchronized FrameHours hours(Context c) {
        if(cached==null) {
            String data=prefs(c).getString("rules",null);
            try {cached=data==null?FrameHours.defaults():FrameHours.read(new JSONObject(data));}
            catch(Exception invalid){cached=FrameHours.defaults();}
        }
        return cached;
    }
    static synchronized void save(Context c,JSONObject data) throws Exception {
        FrameHours incoming=FrameHours.read(data);
        if(!prefs(c).edit().putString("rules",incoming.json().toString()).commit())
            throw new java.io.IOException("시간표를 저장하지 못했습니다.");
        cached=incoming;
    }
    static boolean resting(Context c) {return !hours(c).active(Instant.now(),ZoneId.systemDefault());}
    static boolean exact(Context c) {
        AlarmManager alarms=(AlarmManager)c.getSystemService(Context.ALARM_SERVICE);
        return Build.VERSION.SDK_INT<31 || alarms.canScheduleExactAlarms();
    }
    static boolean isWake(Intent i) {
        return i!=null && WAKE.equals(i.getAction()) && i.getComponent()!=null && ENTRY.equals(i.getComponent().getClassName());
    }
    private static Intent wakeIntent(Context c) {
        return new Intent(WAKE).setComponent(new ComponentName(c,ENTRY))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    private static PendingIntent wake(Context c) {
        if(Build.VERSION.SDK_INT<=28) {
            return PendingIntent.getBroadcast(c,510,new Intent(c,FrameAlarms.class).setAction(LEGACY_WAKE),FLAGS);
        }
        Intent i=wakeIntent(c);
        Bundle options=null;
        if(Build.VERSION.SDK_INT>=35) {
            options=ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
        }
        return PendingIntent.getActivity(c,510,i,FLAGS,options);
    }

    private static void arm(AlarmManager alarms,Context c,long when,PendingIntent event,boolean wakeScreen) {
        try {
            if(exact(c)) {
                if(wakeScreen) {
                    PendingIntent show=PendingIntent.getActivity(c,512,new Intent(c,MainActivity.class),FLAGS);
                    alarms.setAlarmClock(new AlarmManager.AlarmClockInfo(when,show),event);
                } else alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,event);
                return;
            }
        } catch(SecurityException permissionChanged) { /* Fall back if permission changed while scheduling. */ }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,event);
    }

    static synchronized void plan(Context c,boolean restoreActive) {
        AlarmManager alarms=(AlarmManager)c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent launch=wake(c);
        PendingIntent boundary=PendingIntent.getBroadcast(c,511,new Intent(c,FrameAlarms.class).setAction(EDGE),FLAGS);
        alarms.cancel(launch);alarms.cancel(boundary);
        FrameHours hours=hours(c);
        if(!hours.enabled) return;
        Instant now=Instant.now();
        ZoneId zone=ZoneId.systemDefault();
        Instant next=hours.next(now,zone);
        if(next!=null) {
            boolean starting=hours.active(next,zone);
            if(starting) arm(alarms,c,next.toEpochMilli(),launch,true);
            // Re-arm even if this device prevented the scheduled activity from opening.
            arm(alarms,c,next.toEpochMilli()+(starting?45000L:0L),boundary,false);
        }
        if(restoreActive && hours.active(now,zone) && c.getSharedPreferences("frame",Context.MODE_PRIVATE).contains("album"))
            arm(alarms,c,now.toEpochMilli()+1000L,launch,true);
    }
    @SuppressWarnings("deprecation")
    private static void wakeLegacy(Context c) {
        FrameHours rules=hours(c);
        if(!rules.enabled || resting(c) || !c.getSharedPreferences("frame",Context.MODE_PRIVATE).contains("album")) return;
        KeyguardManager lock=(KeyguardManager)c.getSystemService(Context.KEYGUARD_SERVICE);
        if(lock.isKeyguardLocked() && lock.isKeyguardSecure() && !rules.showLocked) return;
        PowerManager power=(PowerManager)c.getSystemService(Context.POWER_SERVICE);
        if(!power.isInteractive()) {
            // API 24–28 can leave an existing singleTop activity stopped until the screen is on.
            // Hold only for the handoff. The slideshow owns FLAG_KEEP_SCREEN_ON after it opens.
            PowerManager.WakeLock handoff=power.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,"FamilyFrame:schedule");
            handoff.acquire(5000L);
        }
        c.startActivity(wakeIntent(c));
    }
    @Override public void onReceive(Context c,Intent i) {
        String action=i.getAction();
        if(LEGACY_WAKE.equals(action) && Build.VERSION.SDK_INT<=28) {
            wakeLegacy(c);
            MainActivity.scheduleEvent();
            plan(c,false);
            return;
        }
        boolean visible=MainActivity.scheduleEvent();
        plan(c,!visible && !EDGE.equals(action));
    }
}
