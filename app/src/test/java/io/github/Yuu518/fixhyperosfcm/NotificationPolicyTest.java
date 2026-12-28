package io.github.Yuu518.fixhyperosfcm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class NotificationPolicyTest {
    private static final NotificationPolicy.Identity PRIVATE = new NotificationPolicy.Identity(null, "chat", false);
    private static final NotificationPolicy.Identity SUMMARY = new NotificationPolicy.Identity("group", null, true);

    @Test
    void retainsOnlyAChannelTransitionWithinTheSameConversation() {
        var source = new NotificationPolicy.Source(PRIVATE, "private", true);
        var retained = NotificationPolicy.retain(source, null, PRIVATE, "silent");
        assertEquals(new NotificationPolicy.Retained(source, "silent"), retained);
        assertEquals(retained, NotificationPolicy.retain(source, retained, PRIVATE, "silent"));
        assertNull(NotificationPolicy.retain(null, null, PRIVATE, "silent"));
        assertNull(NotificationPolicy.retain(source, null, PRIVATE, "private"));
        assertNull(NotificationPolicy.retain(source, retained, PRIVATE, "muted"));
        assertNull(NotificationPolicy.retain(source, retained,
                new NotificationPolicy.Identity(null, "another", false), "silent"));
    }

    @Test
    void preservesTheSourceWhenRankingArrivesBeforeTheCoalescedPost() {
        var source = new NotificationPolicy.Source(PRIVATE, "private", true);
        var pending = NotificationPolicy.pending(source, "silent");
        var retained = pending.confirm(PRIVATE, "private", PRIVATE, "silent");
        assertEquals(new NotificationPolicy.Retained(source, "silent"), retained);
        assertEquals(retained, NotificationPolicy.retain(source, retained, PRIVATE, "silent"));
        assertNull(NotificationPolicy.pending(null, "silent"));
        assertNull(NotificationPolicy.pending(source, "private"));
        assertNull(NotificationPolicy.pending(source, null));
    }

    @Test
    void coalescedPostsMustMatchBothEndsOfThePendingChannelChange() {
        var source = new NotificationPolicy.Source(PRIVATE, "private", false);
        var pending = NotificationPolicy.pending(source, "silent");
        var other = new NotificationPolicy.Identity(null, "another", false);
        assertNull(pending.confirm(other, "private", PRIVATE, "silent"));
        assertNull(pending.confirm(PRIVATE, "groups", PRIVATE, "silent"));
        assertNull(pending.confirm(PRIVATE, "private", other, "silent"));
        assertNull(pending.confirm(PRIVATE, "private", PRIVATE, "muted"));
        assertNull(pending.confirm(PRIVATE, "private", SUMMARY, "silent"));
        assertFalse(pending.confirm(PRIVATE, "private", PRIVATE, "silent").source().keyguard());
    }

    @Test
    void summaryCannotTransferItsPermissionsToAChildOrAnotherGroup() {
        var source = new NotificationPolicy.Source(SUMMARY, "groups", true);
        var retained = NotificationPolicy.retain(source, null, SUMMARY, "silent");
        assertEquals(new NotificationPolicy.Retained(source, "silent"), retained);
        assertNull(NotificationPolicy.retain(source, retained,
                new NotificationPolicy.Identity("group", null, false), "silent"));
        assertNull(NotificationPolicy.retain(source, retained,
                new NotificationPolicy.Identity("other", null, true), "silent"));
        assertNull(NotificationPolicy.retain(source, retained, PRIVATE, "silent"));
    }

    @Test
    void requiresBothTheEntryAndItsSummaryToFinishAlertProcessing() {
        assertTrue(NotificationPolicy.ready(true, false, false, false));
        assertTrue(NotificationPolicy.ready(true, false, true, true));
        assertFalse(NotificationPolicy.ready(true, false, true, false));
        assertFalse(NotificationPolicy.ready(false, false, true, true));
        assertFalse(NotificationPolicy.ready(true, true, true, true));
    }

    @Test
    void onlyUntouchedQuietChannelsQualify() {
        assertTrue(NotificationPolicy.quiet(2, 2, false, false, false, true, false));
        assertFalse(NotificationPolicy.quiet(3, 2, false, false, false, true, false));
        assertFalse(NotificationPolicy.quiet(2, 4, false, false, false, true, false));
        assertFalse(NotificationPolicy.quiet(2, 2, true, false, false, true, false));
        assertFalse(NotificationPolicy.quiet(2, 2, false, true, false, true, false));
        assertFalse(NotificationPolicy.quiet(2, 2, false, false, true, true, false));
        assertFalse(NotificationPolicy.quiet(2, 2, false, false, false, false, false));
        assertFalse(NotificationPolicy.quiet(2, 2, false, false, false, true, true));
    }

    @Test
    void onlyTheStatusBarMayIncludeAnExtraSilentIcon() {
        assertTrue(NotificationPolicy.statusBar(false, false, false, false, true, null));
        assertFalse(NotificationPolicy.statusBar(false, true, false, false, false, null));
        assertFalse(NotificationPolicy.statusBar(false, true, false, false, true, null));
        assertFalse(NotificationPolicy.statusBar(true, true, true, true, true, null));
        assertFalse(NotificationPolicy.statusBar(false, false, false, false, true, "promoted"));
    }

    @Test
    void waitsForWakeAndScreenAndExcludesEveryDozeOrPulsePhase() {
        for (int wake = 0; wake < 4; wake++) {
            for (int screen = 0; screen < 4; screen++) {
                assertEquals(wake == 2 && screen == 2,
                        NotificationPolicy.awake(wake, screen, false, false, 0f));
            }
        }
        assertFalse(NotificationPolicy.awake(2, 2, true, false, 0f));
        assertFalse(NotificationPolicy.awake(2, 2, false, true, 0f));
        assertFalse(NotificationPolicy.awake(2, 2, false, false, 0.01f));
        assertFalse(NotificationPolicy.awake(2, 2, true, true, 1f));
    }

    @Test
    void inheritsOnlyAnExplicitGrantWhenTheNewChannelHasNoSetting() {
        assertTrue(NotificationPolicy.keyguardAllowed(true, null, null, null));
        assertTrue(NotificationPolicy.keyguardAllowed(false, null, true, null));
        assertFalse(NotificationPolicy.keyguardAllowed(false, null, null, null));
        assertFalse(NotificationPolicy.keyguardAllowed(false, null, true, false));
        assertFalse(NotificationPolicy.keyguardAllowed(false, false, true, null));
        assertFalse(NotificationPolicy.keyguardAllowed(true, null, false, null));
        assertFalse(NotificationPolicy.keyguardAllowed(true, null, true, false));
    }
}
