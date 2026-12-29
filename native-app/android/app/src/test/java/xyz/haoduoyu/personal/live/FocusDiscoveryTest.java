package xyz.haoduoyu.personal.live;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.live.FocusWorker.needsDiscovery;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FocusDiscoveryTest {
    @Test public void onlyReuseConfirmedIdleOnSameDayAndBoot() throws Exception {
        String day = "2026-12-30";
        JSONObject snapshot = new JSONObject().put("today",new JSONObject().put("date",day))
                .put("boot",2).put("elapsed",1000);
        assertTrue(needsDiscovery(snapshot,2,2000,day));
        snapshot.put("session",JSONObject.NULL);
        assertFalse(needsDiscovery(snapshot,2,61000,day));
        assertTrue(needsDiscovery(snapshot,2,111000,day));
        assertTrue(needsDiscovery(snapshot,3,2000,day));
        assertTrue(needsDiscovery(snapshot,-1,2000,day));
        assertTrue(needsDiscovery(snapshot,2,999,day));
        assertTrue(needsDiscovery(snapshot,2,2000,"2026-12-31"));
        snapshot.put("session",new JSONObject().put("status","running"));
        assertFalse(needsDiscovery(snapshot,2,200000,day));
    }
}
