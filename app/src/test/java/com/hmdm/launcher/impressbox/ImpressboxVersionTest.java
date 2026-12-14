package com.hmdm.launcher.impressbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.impressbox.build.ImpressboxVersion;

import org.junit.Test;

import java.util.Locale;

public class ImpressboxVersionTest {
    private static final int SHIPPED_6_24 = 16240;
    private static final int SHIPPED_6_39 = 16390;
    private static final int EARLIER_CI = 16391;

    /** Headwind's mdm_app_version_comparison_index: digits of each dot part, left-padded to 10, concatenated. */
    private static String rank(String v) {
        StringBuilder sb = new StringBuilder();
        for (String part : v.split("\\.", -1)) {
            String d = part.replaceAll("\\D", "");
            sb.append(String.format(Locale.ROOT, "%10s", d).replace(' ', '0'));
        }
        return sb.toString();
    }

    private static ImpressboxVersion.Result branch(String ref, int run) {
        return ImpressboxVersion.compute("6.39", 1, String.valueOf(run), "branch", ref);
    }

    @Test
    public void ciCodeGrowsWithRunNumberAndBeatsAllEarlierBuilds() {
        int prev = EARLIER_CI;
        for (int run : new int[]{1, 2, 9, 10, 99, 100, 5000}) {
            int code = branch("zilvaras/hmdm-parity", run).code;
            assertTrue(code > prev);
            prev = code;
        }
        assertTrue(branch("main", 1).code > SHIPPED_6_39);
    }

    @Test
    public void tagAndBranchShareOneCounter() {
        int tag = ImpressboxVersion.compute("6.39", 1, "50", "tag", "6.39.2").code;
        assertTrue(branch("x", 51).code > tag);
        assertTrue(branch("x", 49).code < tag);
    }

    @Test
    public void localBuildInstallsOverShippedButBelowCi() {
        ImpressboxVersion.Result r = ImpressboxVersion.compute("6.39", 1, null, null, null);
        assertTrue(r.code > SHIPPED_6_39 && r.code > EARLIER_CI);
        assertTrue(r.code < branch("a", 1).code);
        assertEquals("6.39.1-local.0", r.name);
        assertEquals(r.code, ImpressboxVersion.compute("6.39", 1, "", "branch", "a").code);
    }

    @Test
    public void tagName() {
        assertEquals("6.39.2", ImpressboxVersion.compute("6.39", 1, "7", "tag", "6.39.2").name);
        assertEquals("6.39.12", ImpressboxVersion.compute("6.39", 1, "7", "tag", "v6.39.12").name);
        assertEquals(1_000_007, ImpressboxVersion.compute("6.39", 1, "7", "tag", "6.39.2").code);
    }

    @Test
    public void badTagsFailTheBuild() {
        for (String t : new String[]{"6.38.1", "6.39", "6.39.", "6.39.1-rc", "7.0.1", "6.39.12345", ""}) {
            try {
                ImpressboxVersion.compute("6.39", 1, "7", "tag", t);
                fail("accepted " + t);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    @Test
    public void branchNameHasNoDigits() {
        assertEquals("6.39.1-zilvaras-hmdm-parity.12", branch("zilvaras/hmdm-parity", 12).name);
        assertEquals("6.39.1-zilvaras-hmdm-p.12", branch("zilvaras/hmdm-P0.3", 12).name);
        assertEquals("6.39.1-build.12", branch("123", 12).name);
        assertEquals("6.39.1-build.12", branch(null, 12).name);
        for (String ref : new String[]{"a1b2", "feature/x-9", "0.0.1", "ÄŽ-ok"}) {
            String name = branch(ref, 3).name;
            String label = name.substring(name.indexOf('-') + 1, name.lastIndexOf('.'));
            assertTrue(name, label.matches("[a-z-]+"));
        }
        assertTrue(branch("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", 1).name.length() < 40);
    }

    @Test
    public void headwindRankingMatchesBuildOrder() {
        String shipped24 = "6.24";
        String shipped39 = "6.39";
        String rel1 = "6.39.1";
        String rel2 = "6.39.2";
        String b9 = branch("zilvaras", 9).name;
        String b10 = branch("zilvaras", 10).name;
        String b100 = branch("other", 100).name;
        assertTrue(rank(shipped24).compareTo(rank(shipped39)) < 0);
        assertTrue(rank(shipped39).compareTo(rank(b9)) < 0);
        assertTrue(rank(rel1).compareTo(rank(b9)) < 0);
        assertTrue(rank(b9).compareTo(rank(b10)) < 0);
        assertTrue(rank(b10).compareTo(rank(b100)) < 0);
        assertTrue(rank(b100).compareTo(rank(rel2)) < 0);
        assertTrue(rank(ImpressboxVersion.compute("6.39", 1, null, null, null).name).compareTo(rank(rel2)) < 0);
    }

    private static ImpressboxVersion.Result lab(String ref, int run) {
        return ImpressboxVersion.compute("6.39", 1, String.valueOf(run), "branch", ref, true);
    }

    @Test
    public void labBuildHasLabInTheNameAndNoExtraDigits() {
        assertEquals("6.39.1-zilvaras-lab.12", lab("zilvaras", 12).name);
        assertEquals("6.39.1-build-lab.12", lab("123", 12).name);
        assertEquals("6.39.1-local-lab.0", ImpressboxVersion.compute("6.39", 1, null, null, null, true).name);
        for (String ref : new String[]{"zilvaras/hmdm-P0.3", "a1b2", "main", null}) {
            String plain = branch(ref, 12).name;
            String labName = lab(ref, 12).name;
            assertTrue(labName, labName.contains("-lab."));
            assertFalse(plain, plain.contains("-lab"));
            assertEquals(rank(plain), rank(labName));
            assertEquals(branch(ref, 12).code, lab(ref, 12).code);
        }
        assertEquals(branch("main", 5).name, ImpressboxVersion.compute("6.39", 1, "5", "branch", "main", false).name);
    }

    @Test
    public void labBuildRanksBetweenReleasesLikeABranchBuild() {
        String rel1 = "6.39.1";
        String rel2 = "6.39.2";
        assertTrue(rank(rel1).compareTo(rank(lab("zilvaras", 9).name)) < 0);
        assertTrue(rank(lab("zilvaras", 9).name).compareTo(rank(lab("zilvaras", 10).name)) < 0);
        assertTrue(rank(lab("zilvaras", 100).name).compareTo(rank(rel2)) < 0);
        assertTrue(rank(ImpressboxVersion.compute("6.39", 1, null, null, null, true).name).compareTo(rank(rel2)) < 0);
    }

    @Test
    public void labTagBuildIsRefused() {
        for (String t : new String[]{"6.39.2", "v6.39.2", "garbage"}) {
            try {
                ImpressboxVersion.compute("6.39", 1, "7", "tag", t, true);
                fail("lab tag accepted: " + t);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("release"));
            }
        }
        // a release tag still builds
        assertEquals("6.39.2", ImpressboxVersion.compute("6.39", 1, "7", "tag", "6.39.2", false).name);
    }

    @Test
    public void rejectsBadInput() {
        for (String run : new String[]{"0", "-1", "abc", "2100000000"}) {
            try {
                branch("a", 1);
                ImpressboxVersion.compute("6.39", 1, run, "branch", "a");
                fail("accepted " + run);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }
}
