package com.minezone.auth;

import org.junit.Test;
import static com.minezone.auth.UpdateWarnings.Notice.*;
import static org.junit.Assert.*;

public class UpdateWarningsTest {
    @Test public void modernClientWithoutReportIgnoresLegacyManifest() {
        var schedule = new UpdateWarnings.Schedule(true);
        for (int i=0; i<300; i++) assertEquals(NONE,schedule.poll(true));
    }

    @Test public void legacyInfoRequestActivatesOnceEvenBeforeAuthorization() {
        var schedule = new UpdateWarnings.Schedule(true);
        schedule.onInfoRequest();
        for (int i=0; i<30; i++) assertEquals(NONE,schedule.poll(false));
        assertEquals(NONE,schedule.poll(true));
        assertEquals(NONE,schedule.poll(true));
        schedule.onInfoRequest();
        assertEquals(TITLE,schedule.poll(true));
    }

    @Test public void lateInfoRequestStartsAtFirstSecond() {
        var schedule = new UpdateWarnings.Schedule(true);
        for (int i=0; i<12; i++) assertEquals(NONE,schedule.poll(true));
        schedule.onInfoRequest();
        assertEquals(NONE,schedule.poll(true));
        assertEquals(NONE,schedule.poll(true));
        assertEquals(TITLE,schedule.poll(true));
    }

    @Test public void delayedUntilAuthorizedAndBoundedPerSession() {
        var schedule = new UpdateWarnings.Schedule(false);
        for (int i=0; i<300; i++) assertEquals(NONE,schedule.poll(false));
        for (int second=1; second<=300; second++) {
            var expected = switch (second) {
                case 3 -> TITLE;
                case 10 -> CHAT;
                case 63, 183 -> REMINDER;
                default -> NONE;
            };
            assertEquals("second "+second,expected,schedule.poll(true));
            assertEquals(second >= 183,schedule.finished());
        }
    }

    @Test public void waitingDoesNotAdvanceTheGapBetweenTitleAndChat() {
        var schedule = new UpdateWarnings.Schedule(false);
        for (int i=0; i<2; i++) assertEquals(NONE,schedule.poll(true));
        assertEquals(TITLE,schedule.poll(true));
        for (int i=0; i<15; i++) assertEquals(NONE,schedule.poll(false));
        for (int i=0; i<6; i++) assertEquals(NONE,schedule.poll(true));
        assertEquals(CHAT,schedule.poll(true));
    }

    @Test public void pendingAuthorizationPausesReminders() {
        var schedule = new UpdateWarnings.Schedule(false);
        for (int i=0; i<62; i++) schedule.poll(true);
        for (int i=0; i<180; i++) assertEquals(NONE,schedule.poll(false));
        assertEquals(REMINDER,schedule.poll(true));
    }
}
