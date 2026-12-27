package io.github.Yuu518.fixhyperosfcm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FreezePolicyTest {
    private static final FreezePolicy.Window PUSH = new FreezePolicy.Window(
            "app", 10345, 10273, "broadcast", 31071, 42, 1_000, 21_000);

    @Test
    void onlyTheDispatchedPushCanProtectItsReceiver() {
        assertTrue(PUSH.matchesPush(101, 10273, "broadcast", 21_000, 1_000));
        assertFalse(PUSH.matchesPush(101, 110273, "broadcast", 21_000, 1_000));
        assertFalse(PUSH.matchesPush(101, 10273, "another", 21_000, 1_000));
        assertFalse(PUSH.matchesPush(101, 10273, null, 21_000, 1_000));
        assertFalse(PUSH.matchesPush(102, 10273, "broadcast", 31_000, 1_000));
    }

    @Test
    void renewalCannotExtendTheOriginalDeliveryOrReviveAnExpiredGrant() {
        assertTrue(PUSH.matchesPush(101, 10273, "broadcast", 21_001, 20_999));
        assertFalse(PUSH.matchesPush(101, 10273, "broadcast", 21_001, 21_000));
        assertFalse(PUSH.matchesPush(101, 10273, "broadcast", 10_000, 10_000));
    }

    @Test
    void stoppedAndReplacedProcessesCannotInheritProtection() {
        assertTrue(PUSH.matches(10345, "app", 31071, 42, false));
        assertFalse(PUSH.matches(10345, "app", 31071, 42, true));
        assertFalse(PUSH.matches(10345, "app", 31071, 43, false));
        assertFalse(PUSH.matches(10345, "app", 32000, 42, false));
        assertFalse(PUSH.matches(110345, "app", 31071, 42, false));
        assertFalse(PUSH.matches(10345, "other", 31071, 42, false));
    }

    @Test
    void delayedFreezeOnlyChangesTheTwoSchedulerReadsForThisApp() {
        FreezePolicy.Delay delay = new FreezePolicy.Delay(PUSH, 21_000);
        assertEquals(4_000, delay.adjust(110345, "app", 4_000));
        assertEquals(4_000, delay.adjust(10345, "other", 4_000));
        assertEquals(21_000, delay.adjust(10345, "app", 4_000));
        assertEquals(21_000, delay.adjust(10345, "app", 4_000));
        assertEquals(4_000, delay.adjust(10345, "app", 4_000));
    }

    @Test
    void longerDelaysAndEarlierSystemExpiryAreRespected() {
        FreezePolicy.Delay delay = new FreezePolicy.Delay(PUSH, 15_000);
        assertEquals(30_000, delay.adjust(10345, "app", 30_000));
        assertEquals(15_000, delay.adjust(10345, "app", 5_000));
    }

    @Test
    void newGrantForTheSameUidCannotExtendAnEarlierFreezeCheck() {
        FreezePolicy.Delay first = new FreezePolicy.Delay(PUSH, 31_000);
        assertEquals(21_000, first.adjust(10345, "app", 4_000));
        assertFalse(PUSH.matchesPush(101, 10273, "next", 31_000, 5_000));
        assertEquals(21_000, first.adjust(10345, "app", 4_000));
    }

    @Test
    void bootBroadcastAfterColdDispatchCanOnlyPreserveTheOriginalDeadline() {
        FreezePolicy.Window first = new FreezePolicy.Window(
                "app", 10345, 10273, "push", 15043, 1, 46_467, 66_467);
        assertFalse(first.matchesPush(200, 1000, "boot", 67_006, 51_995));
        assertTrue(first.overlaps(200, 1000, 20_000, 67_006, 51_995));
        FreezePolicy.Delay delay = new FreezePolicy.Delay(first, 67_006);
        assertEquals(66_467, delay.adjust(10345, "app", 51_995));
        assertFalse(first.overlaps(200, 1000, 20_000, 67_006, 66_467));
    }

    @Test
    void nonPushReplacementsMustStartInsideTheVerifiedWindowAndExpireLater() {
        assertTrue(PUSH.overlaps(301, 10229, 30_000, 35_000, 5_000));
        assertTrue(PUSH.overlaps(301, 10229, 30_000, 35_000, 20_999));
        assertFalse(PUSH.overlaps(301, 10229, 30_000, 35_000, 21_000));
        assertFalse(PUSH.overlaps(301, 10229, 30_000, 35_000, 4_999));
        assertFalse(PUSH.overlaps(301, 10229, 30_000, 30_999, 5_000));
        assertFalse(PUSH.overlaps(301, 10229, 16_000, 21_000, 5_000));
        assertFalse(PUSH.overlaps(301, 10229, 14_000, 19_000, 5_000));
        assertFalse(PUSH.overlaps(301, 10229, 0, 35_000, 5_000));
        assertFalse(PUSH.overlaps(301, 10229, Long.MAX_VALUE, 35_000, 5_000));
        assertFalse(PUSH.overlaps(301, -1, 30_000, 35_000, 5_000));
        assertFalse(PUSH.overlaps(0, 1000, 30_000, 35_000, 5_000));
        assertFalse(PUSH.overlaps(-1, 1000, 30_000, 35_000, 5_000));
    }

    @Test
    void unverifiedPushesCannotUseTheOverlapPath() {
        assertFalse(PUSH.overlaps(101, 10273, 30_000, 35_000, 5_000));
        assertFalse(PUSH.overlaps(101, 110273, 30_000, 35_000, 5_000));
        assertFalse(PUSH.overlaps(102, 10273, 30_000, 35_000, 5_000));
    }

    @Test
    void anInFlightDelayCannotBeReusedForAReplacementWindow() {
        FreezePolicy.Delay delay = new FreezePolicy.Delay(PUSH, 21_000);
        assertTrue(delay.belongsTo(PUSH));
        assertFalse(delay.belongsTo(null));
        assertFalse(delay.belongsTo(new FreezePolicy.Window(
                "app", 10345, 10273, "broadcast", 31071, 42, 1_000, 21_000)));
    }

    @Test
    void appIdRemovalIncludesOtherUsersOfTheSameAppOnly() {
        assertTrue(FcmPolicy.matchesAppId(10345, 10345));
        assertTrue(FcmPolicy.matchesAppId(110345, 10345));
        assertFalse(FcmPolicy.matchesAppId(110345, 110345));
        assertFalse(FcmPolicy.matchesAppId(10344, 10345));
        assertFalse(FcmPolicy.matchesAppId(-1, -1));
    }
}
