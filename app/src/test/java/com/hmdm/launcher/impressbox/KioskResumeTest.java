package com.hmdm.launcher.impressbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class KioskResumeTest {

    private final KioskResume resume = new KioskResume();

    @Test
    public void lockTaskRunningLaterStillCountsAsResumed() {
        assertEquals(KioskResume.Request.PROCEED, resume.request("click", true));
        assertEquals(KioskResume.Check.CHECK_AGAIN, resume.check(false));
        assertEquals(KioskResume.Check.RESUMED, resume.check(true));
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(true));
    }

    @Test
    public void lockTaskNeverRunningFailsOnceAfterAllChecks() {
        resume.request("click", true);
        for (int i = 1; i < KioskResume.CHECKS; i++) {
            assertEquals(KioskResume.Check.CHECK_AGAIN, resume.check(false));
        }
        assertEquals(KioskResume.Check.FAILED, resume.check(false));
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(false));
    }

    @Test
    public void launcherIsBroughtToFrontOnlyOnce() {
        assertEquals(KioskResume.Request.BRING_TO_FRONT, resume.request("timeout", false));
        assertEquals("timeout", resume.waitingReason());
        assertEquals(KioskResume.Request.WAIT, resume.request("timeout", false));
        assertEquals(KioskResume.Request.PROCEED, resume.request("timeout", true));
        assertNull(resume.waitingReason());
    }

    @Test
    public void nothingIsCheckedWhileWaitingForTheLauncher() {
        resume.request("timeout", false);
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(true));
    }

    @Test
    public void givingUpReturnsTheReasonOnceAndAllowsANewAttempt() {
        resume.request("timeout", false);
        assertEquals("timeout", resume.giveUpWaiting());
        assertNull(resume.giveUpWaiting());
        assertEquals(KioskResume.Request.BRING_TO_FRONT, resume.request("timeout", false));
    }

    @Test
    public void exitCancelsAWaitingResume() {
        resume.request("timeout", false);
        resume.cancel();
        assertNull(resume.waitingReason());
        assertNull(resume.giveUpWaiting());
    }

    @Test
    public void exitCancelsARunningCheck() {
        resume.request("click", true);
        resume.cancel();
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(false));
    }
}
