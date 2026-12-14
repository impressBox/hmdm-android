package com.hmdm.launcher.impressbox.command;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The build kind as getStatus and launcher.status report it (review-1a L5). */
public class BuildKindTest {
    @Test
    public void statusNames() {
        assertEquals("release", BuildKind.statusName("release"));
        assertEquals("lab", BuildKind.statusName("lab"));
        assertEquals("unit-test", BuildKind.UNIT_TEST.statusName());
        assertEquals("unknown", BuildKind.statusName("test"));
        assertEquals("unknown", BuildKind.statusName(null));
        assertEquals("unknown", BuildKind.statusName(""));
    }
}
