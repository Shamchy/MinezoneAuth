package com.minezone.auth;

import org.junit.Test;
import static com.minezone.auth.UpdateWarnings.Notice.*;
import static org.junit.Assert.*;

public class UpdateWarningsTest {
    @Test public void requiresPromptAndExplicitConfirmationOnTheSameConnection() {
        var first = new UpdateWarnings.Schedule(true);
        var second = new UpdateWarnings.Schedule(true);
        var noUpgrade = new UpdateWarnings.Schedule(false);
        assertFalse(first.confirm(first.code()));
        for (int i = 0; i < 10; i++) {
            first.poll(true);
            second.poll(true);
            noUpgrade.poll(true);
        }
        assertFalse(noUpgrade.confirm(noUpgrade.code()));
        assertFalse(second.confirm(first.code()));
        assertFalse(first.confirm("invalid"));
        assertFalse(first.confirmed());
        assertTrue(first.confirm(first.code()));
        assertTrue(first.confirmed());
        assertFalse(first.confirm(first.code()));
        for (int i=0; i<300; i++) assertEquals(NONE, first.poll(true));
        assertFalse(second.confirmed());
    }

    @Test public void noInfoRequestNeededForBannerAndRepeatedChat() {
        var schedule = new UpdateWarnings.Schedule(true);
        for (int i=0; i<300; i++) assertEquals(NONE, schedule.poll(false));
        for (int second=1; second<=620; second++) {
            var expected = switch (second) {
                case 3 -> TITLE;
                case 10, 70, 190, 370, 550 -> CHAT;
                case 63, 183, 363, 543 -> REMINDER;
                default -> NONE;
            };
            assertEquals("second " + second, expected, schedule.poll(true));
            assertFalse(schedule.finished());
        }
    }

    @Test public void noRepeatedMessagesWhenCurrentAuthIsUnavailable() {
        var schedule = new UpdateWarnings.Schedule(false);
        for (int i=1; i<=10; i++) {
            assertEquals(i == 10 ? CHAT : NONE, schedule.poll(true));
            assertEquals(i == 10, schedule.finished());
        }
        for (int i=0; i<300; i++) assertEquals(NONE, schedule.poll(true));
    }

    @Test public void pendingAuthorizationPausesTitleAndChat() {
        var schedule = new UpdateWarnings.Schedule(true);
        for (int i=0; i<2; i++) assertEquals(NONE, schedule.poll(true));
        for (int i=0; i<30; i++) assertEquals(NONE, schedule.poll(false));
        assertEquals(TITLE, schedule.poll(true));
        for (int i=0; i<15; i++) assertEquals(NONE, schedule.poll(false));
        for (int i=0; i<6; i++) assertEquals(NONE, schedule.poll(true));
        assertEquals(CHAT, schedule.poll(true));
    }

    @Test public void pendingAuthorizationPausesReminders() {
        var schedule = new UpdateWarnings.Schedule(true);
        for (int i=0; i<62; i++) assertEquals(i == 2 ? TITLE : i == 9 ? CHAT : NONE, schedule.poll(true));
        for (int i=0; i<180; i++) assertEquals(NONE, schedule.poll(false));
        assertEquals(REMINDER, schedule.poll(true));
    }
}
