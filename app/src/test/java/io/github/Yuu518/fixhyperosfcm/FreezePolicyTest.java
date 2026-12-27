package io.github.Yuu518.fixhyperosfcm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FreezePolicyTest {
    private static final FreezePolicy.Window PUSH = new FreezePolicy.Window(
            "app", 10345, 10273, "broadcast", 31071, 42, 21_000);

    @Test
    void onlyTheDispatchedPushCanProtectItsReceiver() {
        assertTrue(PUSH.active(101, 10273, "broadcast", 21_000, 1_000));
        assertFalse(PUSH.active(101, 110273, "broadcast", 21_000, 1_000));
        assertFalse(PUSH.active(101, 10273, "another", 21_000, 1_000));
        assertFalse(PUSH.active(101, 10273, null, 21_000, 1_000));
        assertFalse(PUSH.active(102, 10273, "broadcast", 31_000, 1_000));
    }

    @Test
    void renewalCannotExtendTheOriginalDeliveryOrReviveAnExpiredGrant() {
        assertTrue(PUSH.active(101, 10273, "broadcast", 21_001, 20_999));
        assertFalse(PUSH.active(101, 10273, "broadcast", 21_001, 21_000));
        assertFalse(PUSH.active(101, 10273, "broadcast", 10_000, 10_000));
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
        assertFalse(PUSH.active(101, 10273, "next", 31_000, 5_000));
        assertEquals(21_000, first.adjust(10345, "app", 4_000));
    }
}
