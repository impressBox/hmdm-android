package com.hmdm.launcher.impressbox;

import com.hmdm.launcher.util.InstallUtils;
import com.impressbox.build.ImpressboxVersion;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WaybackVersionTest {

    private static ImpressboxVersion.Result build(String run, String label) {
        return ImpressboxVersion.compute("6.39", 1, run, "branch", label);
    }

    @Test
    public void nameAndCode() {
        ImpressboxVersion.Result back = build("300", "wayback");
        assertEquals("6.39.1-wayback.300", back.name);
        assertEquals(1_000_300, back.code);
    }

    @Test
    public void replacesEarlierBuildsAndLosesToLaterOnes() {
        ImpressboxVersion.Result back = build("300", "wayback");
        ImpressboxVersion.Result before = build("299", "zzz");
        ImpressboxVersion.Result after = build("301", "aaa");
        ImpressboxVersion.Result nextTag = ImpressboxVersion.compute("6.39", 1, "302", "tag", "6.39.2");

        assertTrue(back.code > before.code);
        assertTrue(after.code > back.code);
        assertTrue(nextTag.code > back.code);
        // by name, as the launcher and Headwind compare when the server gives no version code
        assertTrue(compare(back.name, before.name) > 0);
        assertTrue(compare(back.name, "6.39") > 0);
        assertTrue(compare(back.name, "6.39.1") > 0);
        assertTrue(compare(after.name, back.name) > 0);
        assertTrue(compare(nextTag.name, back.name) > 0);
    }

    private static int compare(String v1, String v2) {
        return InstallUtils.compareVersions(v1, 0, v2, 0);
    }
}
