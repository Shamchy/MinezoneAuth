package com.minezone.auth;

import org.junit.Test;
import static com.minezone.auth.UpdateWarnings.Notice.*;
import static org.junit.Assert.*;

public class UpdateWarningsTest {
    @Test public void onlyPendingLegacyUpgradesSkipMapDependentPackets() {
        assertFalse(UpdateWarnings.awaitingUpgrade((UpdateWarnings.Schedule) null));
        assertFalse(UpdateWarnings.awaitingUpgrade(new UpdateWarnings.Schedule(false, false)));
        for (boolean inline : new boolean[]{true, false}) {
            var pending = new UpdateWarnings.Schedule(true, inline);
            assertTrue(UpdateWarnings.awaitingUpgrade(pending));
            for (int tick = 0; tick < 10; tick++) pending.poll(true);
            assertTrue(pending.confirm(pending.code()));
            assertTrue(UpdateWarnings.awaitingUpgrade(pending));
        }
        assertTrue(UpdateWarnings.instructions(false).contains("«Позже»"));
        assertTrue(UpdateWarnings.instructions(true).contains("Скачать и перезапустить"));
    }

    @Test public void inlineWarningNeedsAnAuthorizedOfferAndAClientInfoRequest() {
        var schedule = new UpdateWarnings.Schedule(true, true);
        assertFalse(schedule.acknowledgeInfoRequest());
        for (int i=0; i<30; i++) assertEquals(NONE, schedule.poll(false));
        for (int i=1; i<=9; i++) assertEquals(i == 3 ? TITLE : NONE, schedule.poll(true));
        assertFalse(schedule.canRequestFile());
        assertFalse(schedule.confirm(schedule.code()));
        assertEquals(CHAT, schedule.poll(true));
        assertFalse(schedule.acknowledgeInfoRequest());
        assertTrue(schedule.confirm(schedule.code()));
        assertFalse(schedule.canRequestFile());
        assertTrue(schedule.acknowledgeInfoRequest());
        assertTrue(schedule.canRequestFile());
        for (int i=0; i<600; i++) assertEquals(NONE, schedule.poll(true));
        assertFalse(new UpdateWarnings.Schedule(true, true).canRequestFile());
    }

    @Test public void chatFallbackRequiresPromptAndExplicitClickOnTheSameConnection() {
        var first = new UpdateWarnings.Schedule(true, false);
        var second = new UpdateWarnings.Schedule(true, false);
        var noUpgrade = new UpdateWarnings.Schedule(false, true);
        assertFalse(first.confirm(first.code()));
        assertFalse(first.acknowledgeInfoRequest());
        for (int i = 0; i < 10; i++) {
            first.poll(true);
            second.poll(true);
            noUpgrade.poll(true);
        }
        assertFalse(noUpgrade.confirm(noUpgrade.code()));
        assertFalse(second.confirm(first.code()));
        assertFalse(first.confirm("invalid"));
        assertFalse(first.canRequestFile());
        assertTrue(first.confirm(first.code()));
        assertTrue(first.canRequestFile());
        assertFalse(first.confirm(first.code()));
        for (int i=0; i<300; i++) assertEquals(NONE, first.poll(true));
        assertFalse(second.canRequestFile());
    }

    @Test public void noInfoRequestNeededForBannerAndRepeatedChat() {
        var schedule = new UpdateWarnings.Schedule(true, false);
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
        var schedule = new UpdateWarnings.Schedule(false, true);
        for (int i=1; i<=10; i++) {
            assertEquals(i == 10 ? CHAT : NONE, schedule.poll(true));
            assertEquals(i == 10, schedule.finished());
        }
        for (int i=0; i<300; i++) assertEquals(NONE, schedule.poll(true));
    }

    @Test public void pendingAuthorizationPausesTitleAndChat() {
        var schedule = new UpdateWarnings.Schedule(true, false);
        for (int i=0; i<2; i++) assertEquals(NONE, schedule.poll(true));
        for (int i=0; i<30; i++) assertEquals(NONE, schedule.poll(false));
        assertEquals(TITLE, schedule.poll(true));
        for (int i=0; i<15; i++) assertEquals(NONE, schedule.poll(false));
        for (int i=0; i<6; i++) assertEquals(NONE, schedule.poll(true));
        assertEquals(CHAT, schedule.poll(true));
    }

    @Test public void pendingAuthorizationPausesReminders() {
        var schedule = new UpdateWarnings.Schedule(true, false);
        for (int i=0; i<62; i++) assertEquals(i == 2 ? TITLE : i == 9 ? CHAT : NONE, schedule.poll(true));
        for (int i=0; i<180; i++) assertEquals(NONE, schedule.poll(false));
        assertEquals(REMINDER, schedule.poll(true));
    }
}
