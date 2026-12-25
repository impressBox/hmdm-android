package com.hmdm.launcher.impressbox;

import static com.hmdm.launcher.impressbox.KioskResume.Blocker.NONE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KioskResumeTest {

    private final KioskResume resume = new KioskResume();

    @Test
    public void lockTaskRunningLaterStillCountsAsResumed() {
        assertEquals(KioskResume.Request.PROCEED, resume.request("click", true, 0));
        assertEquals(KioskResume.Check.CHECK_AGAIN, resume.check(true, false, NONE));
        assertEquals(KioskResume.Check.RESUMED, resume.check(true, true, NONE));
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(true, true, NONE));
    }

    @Test
    public void lockTaskNeverRunningFailsOnceAfterAllChecks() {
        resume.request("click", true, 0);
        for (int i = 1; i < KioskResume.CHECKS; i++) {
            assertEquals(KioskResume.Check.CHECK_AGAIN, resume.check(true, false, NONE));
        }
        assertEquals(KioskResume.Check.FAILED, resume.check(true, false, NONE));
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(true, false, NONE));
    }

    @Test
    public void launcherIsBroughtToFrontOnlyOnce() {
        assertEquals(KioskResume.Request.BRING_TO_FRONT, resume.request("timeout", false, 0));
        assertEquals("timeout", resume.waitingReason());
        assertEquals(KioskResume.Request.WAIT, resume.request("timeout", false, 0));
        assertEquals(KioskResume.Request.PROCEED, resume.request("timeout", true, 0));
        assertNull(resume.waitingReason());
    }

    @Test
    public void nothingIsCheckedWhileWaitingForTheLauncher() {
        resume.request("timeout", false, 0);
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(true, true, NONE));
    }

    @Test
    public void givingUpReturnsTheReasonOnceAndAllowsANewAttempt() {
        resume.request("timeout", false, 0);
        assertEquals("timeout", resume.giveUpWaiting());
        assertNull(resume.giveUpWaiting());
        assertEquals(KioskResume.Request.BRING_TO_FRONT, resume.request("timeout", false, 0));
    }

    @Test
    public void exitCancelsAWaitingResume() {
        resume.request("timeout", false, 0);
        resume.cancel();
        assertNull(resume.waitingReason());
        assertNull(resume.giveUpWaiting());
    }

    @Test
    public void exitCancelsARunningCheck() {
        resume.request("click", true, 0);
        resume.cancel();
        assertEquals(KioskResume.Check.NOTHING_PENDING, resume.check(true, false, NONE));
    }

    // A new activity instance has only the shared object to learn what it must schedule again

    @Test
    public void recreationKeepsTheSuspensionTimer() {
        assertEquals(-1, resume.timerDelayMs(1000));
        resume.setTimer(61_000);
        assertEquals(60_000, resume.timerDelayMs(1000));
        assertEquals(0, resume.timerDelayMs(90_000));
    }

    @Test
    public void resumeAndExitDropTheTimer() {
        resume.setTimer(61_000);
        resume.request("timeout", true, 0);
        assertEquals(-1, resume.timerDelayMs(0));
        resume.setTimer(61_000);
        resume.cancel();
        assertEquals(-1, resume.timerDelayMs(0));
    }

    @Test
    public void recreationKeepsTheWaitForTheLauncher() {
        resume.request("timeout", false, 1000);
        resume.request("timeout", false, 5000);
        assertEquals("timeout", resume.waitingReason());
        assertEquals(6000, resume.frontDelayMs(5000));
        assertEquals(0, resume.frontDelayMs(60_000));
        resume.request("timeout", true, 6000);
        assertEquals(-1, resume.frontDelayMs(6000));
    }

    @Test
    public void recreationKeepsTheCheck() {
        assertFalse(resume.isChecking());
        resume.request("click", true, 0);
        assertTrue(resume.isChecking());
        assertEquals("click", resume.reason());
        resume.check(true, true, NONE);
        assertFalse(resume.isChecking());
    }

    @Test
    public void failedResumeIsRetriedAlsoAfterAnExitUntilRestart() {
        assertEquals(KioskResume.FAILED_RETRY_MINUTES, KioskResume.retryMinutes(0));
        assertEquals(KioskResume.FAILED_RETRY_MINUTES, KioskResume.retryMinutes(-1));
        assertEquals(30, KioskResume.retryMinutes(30));
    }

    @Test
    public void serverLockIsNotAFailedResume() {
        resume.request("timeout", true, 0);
        assertEquals(KioskResume.Blocker.SERVER_LOCK, KioskResume.blocker(true, true));
        assertEquals(KioskResume.Check.BLOCKED, resume.check(true, false, KioskResume.blocker(true, true)));
        assertFalse(resume.isChecking());
    }

    @Test
    public void missingKioskAppIsNotAFailedResume() {
        resume.request("timeout", true, 0);
        assertEquals(KioskResume.Blocker.APP_MISSING, KioskResume.blocker(false, false));
        assertEquals(KioskResume.Check.BLOCKED, resume.check(true, false, KioskResume.blocker(false, false)));
        assertEquals(NONE, KioskResume.blocker(false, true));
    }

    @Test
    public void aRunningLockTaskWinsOverABlocker() {
        resume.request("timeout", true, 0);
        assertEquals(KioskResume.Check.RESUMED, resume.check(true, true, KioskResume.Blocker.APP_MISSING));
    }

    @Test
    public void noKioskToGoBackTo() {
        assertFalse(KioskResume.kioskWanted(false, false, false));
        assertFalse(KioskResume.kioskWanted(true, false, false));
        assertTrue(KioskResume.kioskWanted(true, true, false));
        assertTrue(KioskResume.kioskWanted(true, false, true));
    }

    @Test
    public void kioskSwitchedOffDuringTheCheckIsNotAFailedResume() {
        resume.request("timeout", true, 0);
        assertEquals(KioskResume.Check.NOT_WANTED, resume.check(false, false, NONE));
        assertFalse(resume.isChecking());
    }

    @Test
    public void wakeUpOnlyForAnOverdueTimerNobodyHandled() {
        assertFalse(resume.needsWakeUp(100_000, true));
        resume.setTimer(61_000);
        assertFalse(resume.needsWakeUp(1000, true));
        assertTrue(resume.needsWakeUp(91_000, true));
        assertFalse(resume.needsWakeUp(91_000, false));
        // An activity that handles the timer replaces it with a resume
        resume.request("timeout", false, 62_000);
        assertFalse(resume.needsWakeUp(91_000, true));
    }
}
