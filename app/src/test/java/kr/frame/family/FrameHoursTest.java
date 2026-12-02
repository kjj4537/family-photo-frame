package kr.frame.family;

import org.json.*;
import org.junit.Test;
import java.time.*;
import static org.junit.Assert.*;

public class FrameHoursTest {
    private static final ZoneId Z=ZoneId.of("Asia/Seoul");
    private static Instant t(String value){return LocalDateTime.parse(value).atZone(Z).toInstant();}
    private static JSONObject plan() throws Exception {return FrameHours.defaults().json().put("enabled",true);}
    @Test public void disabledAllowsExistingViewerAndCreatesNoAlarms(){
        FrameHours h=FrameHours.defaults();Instant now=t("2026-12-05T01:00");
        assertTrue(h.active(now,Z));assertNull(h.next(now,Z));
    }
    @Test public void exactWeekdayEdgesAndWeekend() throws Exception {
        FrameHours h=FrameHours.read(plan());
        assertFalse(h.active(t("2026-12-04T07:59"),Z));assertTrue(h.active(t("2026-12-04T08:00"),Z));
        assertFalse(h.active(t("2026-12-04T18:00"),Z));
        assertEquals(t("2026-12-07T08:00"),h.next(t("2026-12-04T18:00"),Z));
    }
    @Test public void overnightHolidayWinsAndRoundTrips() throws Exception {
        JSONObject json=plan();json.getJSONArray("week").put(4,new JSONArray("[1320,360]"));
        FrameHours h=FrameHours.read(json);assertTrue(h.active(t("2026-12-05T04:00"),Z));
        assertEquals(t("2026-12-05T06:00"),h.next(t("2026-12-04T23:00"),Z));
        json.getJSONObject("dates").put("2026-12-05",JSONObject.NULL);
        h=FrameHours.read(FrameHours.read(json).json());
        assertFalse(h.active(t("2026-12-05T04:00"),Z));
        assertEquals(t("2026-12-05T00:00"),h.next(t("2026-12-04T23:00"),Z));
    }
    @Test public void farFutureExceptionAndNoRepeatingAlarms() throws Exception {
        JSONObject json=plan().put("week",new JSONArray("[null,null,null,null,null,null,null]"));
        assertNull(FrameHours.read(json).next(t("2026-12-02T00:00"),Z));
        json.getJSONObject("dates").put("2027-12-24",new JSONArray("[600,720]"));
        FrameHours h=FrameHours.read(json);
        assertEquals(t("2027-12-24T10:00"),h.next(t("2026-12-02T00:00"),Z));
        assertNull(h.next(t("2027-12-24T12:00"),Z));
    }
    @Test public void dateOverridesWeeklyWindowAndLongHolidayRuns() throws Exception {
        JSONObject json=plan();JSONObject d=json.getJSONObject("dates");
        for(int i=0;i<35;i++)d.put(LocalDate.parse("2026-12-07").plusDays(i).toString(),JSONObject.NULL);
        d.put("2026-12-24",new JSONArray("[960,1020]"));FrameHours h=FrameHours.read(json);
        assertEquals(t("2026-12-24T16:00"),h.next(t("2026-12-07T09:00"),Z));
        assertEquals(t("2027-01-11T08:00"),h.next(t("2026-12-24T17:00"),Z));
    }
    @Test public void allDayAndDstUseCalendarDates() throws Exception {
        JSONObject json=plan().put("week",new JSONArray("[null,null,null,null,null,null,null]"));
        json.getJSONObject("dates").put("2026-03-08",new JSONArray("[0,0]"));
        FrameHours h=FrameHours.read(json);ZoneId ny=ZoneId.of("America/New_York");
        Instant start=Instant.parse("2026-03-08T05:00:00Z");
        assertTrue(h.active(start,ny));assertEquals(start.plus(Duration.ofHours(23)),h.next(start,ny));
    }
}
