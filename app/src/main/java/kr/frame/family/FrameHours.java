package kr.frame.family;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Local calendar rules. Week starts Monday; a date override owns its whole calendar day. */
final class FrameHours {
    final boolean enabled;
    final boolean showLocked;
    private final Window[] week = new Window[7];
    private final Map<LocalDate, Window> dates = new TreeMap<>();

    static final class Window {
        final int start, end;
        Window(int start, int end) {
            if (start < 0 || start >= 1440 || end < 0 || end >= 1440)
                throw new IllegalArgumentException("잘못된 재생 시간입니다.");
            this.start = start;
            this.end = end;
        }
        Instant startOn(LocalDate day, ZoneId zone) {
            return start == end ? day.atStartOfDay(zone).toInstant() : at(day,start,zone);
        }
        Instant endOn(LocalDate day, ZoneId zone) {
            if (start == end) return day.plusDays(1).atStartOfDay(zone).toInstant();
            return at(start > end ? day.plusDays(1) : day,end,zone);
        }
        boolean includes(LocalDate day, ZoneId zone, Instant now) {
            return !now.isBefore(startOn(day,zone)) && now.isBefore(endOn(day,zone));
        }
        private static Instant at(LocalDate day,int minute,ZoneId zone) {
            return day.atTime(minute/60,minute%60).atZone(zone).toInstant();
        }
    }

    static FrameHours defaults() {
        FrameHours hours = new FrameHours(false,false);
        for (int i=0; i<5; i++) hours.week[i] = new Window(480,1080);
        return hours;
    }

    private FrameHours(boolean enabled, boolean showLocked) {
        this.enabled = enabled;
        this.showLocked = showLocked;
    }

    static FrameHours read(JSONObject json) throws JSONException {
        FrameHours hours = new FrameHours(json.getBoolean("enabled"),json.optBoolean("showLocked"));
        JSONArray week = json.getJSONArray("week");
        if (week.length()!=7) throw new JSONException("요일 설정을 확인해 주세요.");
        for(int i=0;i<7;i++) hours.week[i] = decode(week.get(i));
        JSONObject dates = json.getJSONObject("dates");
        for(Iterator<String> it=dates.keys();it.hasNext();) {
            String key=it.next();
            hours.dates.put(LocalDate.parse(key),decode(dates.get(key)));
        }
        return hours;
    }

    private static Window decode(Object value) throws JSONException {
        if (value == JSONObject.NULL) return null;
        if (!(value instanceof JSONArray)) throw new JSONException("시간 범위를 확인해 주세요.");
        JSONArray a=(JSONArray)value;
        if(a.length()!=2) throw new JSONException("시간을 두 개 입력해 주세요.");
        return new Window(a.getInt(0),a.getInt(1));
    }

    private static Object encode(Window win) {
        return win==null ? JSONObject.NULL : new JSONArray().put(win.start).put(win.end);
    }

    JSONObject json() throws JSONException {
        JSONArray days = new JSONArray();
        for(Window win:week) days.put(encode(win));
        JSONObject overrides = new JSONObject();
        for(Map.Entry<LocalDate,Window> e:dates.entrySet())
            overrides.put(e.getKey().toString(),encode(e.getValue()));
        return new JSONObject().put("enabled",enabled).put("showLocked",showLocked)
                .put("week",days).put("dates",overrides);
    }

    private Window window(LocalDate d) {
        return dates.containsKey(d) ? dates.get(d) : week[d.getDayOfWeek().getValue()-1];
    }

    boolean active(Instant now, ZoneId zone) {
        if(!enabled) return true;
        LocalDate day=now.atZone(zone).toLocalDate();
        Window today=window(day);
        if(today!=null && today.includes(day,zone,now)) return true;
        if(dates.containsKey(day)) return false;
        LocalDate prior=day.minusDays(1);
        Window yesterday=window(prior);
        return yesterday!=null && yesterday.start>yesterday.end && yesterday.includes(prior,zone,now);
    }

    Instant next(Instant now, ZoneId zone) {
        if(!enabled) return null;
        LocalDate today=now.atZone(zone).toLocalDate();
        TreeSet<LocalDate> candidates=new TreeSet<>();
        for(int i=-1;i<=8;i++) candidates.add(today.plusDays(i));
        // A nonrepeating exception may be months away, or span a run of consecutive days off.
        for(LocalDate day:dates.keySet()) {
            if(day.isBefore(today.minusDays(1))) continue;
            for(int i=-1;i<=8;i++) candidates.add(day.plusDays(i));
        }
        TreeSet<Instant> edges=new TreeSet<>();
        for(LocalDate d:candidates) {
            edges.add(d.atStartOfDay(zone).toInstant());
            Window w=window(d);
            if(w!=null) {edges.add(w.startOn(d,zone));edges.add(w.endOn(d,zone));}
        }
        for(Instant edge:edges.tailSet(now,false)) {
            if(active(edge.minusMillis(1),zone)!=active(edge,zone)) return edge;
        }
        return null;
    }
}
