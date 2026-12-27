package io.github.Yuu518.fixhyperosfcm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import android.content.pm.ApplicationInfo;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class FcmPolicyTest {
    @Test
    void hookIdsAreUnique() {
        assertEquals(FcmPolicy.HOOK_IDS.size(), new HashSet<>(FcmPolicy.HOOK_IDS).size());
    }

    @Test
    void onlySingleTaskSwipeCanDowngradeForceStop() {
        assertTrue(FcmPolicy.isSwipeClean(7, "SwipeUpClean", true, "ProcessSceneCleaner"));
        assertFalse(FcmPolicy.isSwipeClean(7, "SwipeUpClean", false, "ProcessSceneCleaner"));
        assertFalse(FcmPolicy.isSwipeClean(1, "SwipeUpClean", true, "ProcessSceneCleaner"));
        assertFalse(FcmPolicy.isSwipeClean(7, "ForceClean", true, "ProcessSceneCleaner"));
        assertFalse(FcmPolicy.isSwipeClean(7, "SwipeUpClean", true, "ProcessManagerService"));
        assertFalse(FcmPolicy.isSwipeClean(7, null, true, null));
    }

    @Test
    void swipeProtectsTheOwnerAndItsIsolatedWorkersInEitherOrder() {
        FcmPolicy.SwipeTarget target = new FcmPolicy.SwipeTarget("app", 10330, List.of(14108, 14109));
        assertTrue(target.matches("app", 10330, 90000, true, 14108));
        assertTrue(target.matches("app", 10330, 10330, false, 11863));
        assertTrue(target.matches("app", 10330, 10330, false, 11864));
        assertTrue(target.matches("app", 10330, 90001, true, 14109));
    }

    @Test
    void swipeRejectsForeignPackagesUsersAndUnverifiedIsolatedProcesses() {
        FcmPolicy.SwipeTarget target = new FcmPolicy.SwipeTarget("app", 10330, List.of(14108));
        assertFalse(target.matches("other", 10330, 10330, false, 11863));
        assertFalse(target.matches("app", 10331, 90000, true, 14108));
        assertFalse(target.matches("app", 10330, 190000, true, 14108));
        assertFalse(target.matches("app", 10330, 90000, false, 14108));
        assertFalse(target.matches("app", 10330, 90000, true, 14110));
        assertFalse(target.matches("app", 10330, 90000, true, 0));
        assertFalse(target.matches("app", 10330, 10330, true, 14108));
        assertFalse(target.matches("app", 10330, -1, true, 14108));
    }

    @Test
    void preStartRequiresAnUnambiguousOwnerAndTheDefaultProcess() {
        assertEquals("app", FcmPolicy.solePackage(new String[]{"app"}));
        assertNull(FcmPolicy.solePackage(new String[]{"app", "other"}));
        assertNull(FcmPolicy.solePackage(new String[0]));
        assertNull(FcmPolicy.solePackage(null));
        assertTrue(FcmPolicy.skipPreStart("app", "app", false));
        assertFalse(FcmPolicy.skipPreStart("app", "app", true));
        assertFalse(FcmPolicy.skipPreStart("app:worker", "app", false));
        assertFalse(FcmPolicy.skipPreStart(null, null, false));
    }

    @Test
    void onlyEnabledExportedReceiversWithSendPermissionQualify() {
        String permission = "com.google.android.c2dm.permission.SEND";
        assertTrue(FcmPolicy.isPushReceiver(true, true, permission));
        assertFalse(FcmPolicy.isPushReceiver(false, true, permission));
        assertFalse(FcmPolicy.isPushReceiver(true, false, permission));
        assertFalse(FcmPolicy.isPushReceiver(true, true, null));
        assertFalse(FcmPolicy.isPushReceiver(true, true, "com.google.android.c2dm.permission.RECEIVE"));
    }

    @Test
    void stoppedDisabledSuspendedAndSystemAppsAreExcluded() {
        int installed = ApplicationInfo.FLAG_INSTALLED;
        assertTrue(FcmPolicy.isAvailable(true, installed | ApplicationInfo.FLAG_HAS_CODE));
        assertFalse(FcmPolicy.isAvailable(false, installed));
        assertFalse(FcmPolicy.isAvailable(true, 0));
        assertFalse(FcmPolicy.isAvailable(true, installed | ApplicationInfo.FLAG_STOPPED));
        assertFalse(FcmPolicy.isAvailable(true, installed | ApplicationInfo.FLAG_SUSPENDED));
        assertFalse(FcmPolicy.isAvailable(true, installed | ApplicationInfo.FLAG_SYSTEM));
        assertFalse(FcmPolicy.isAvailable(true, installed | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP));
    }

    @Test
    void pushMustTargetTheResolvedPackageFromGmsInTheSameUser() {
        String gms = FcmPolicy.GMS_PACKAGE;
        assertTrue(FcmPolicy.isTargetedPush(gms, "app", "app", 0, 10273, 10300));
        assertTrue(FcmPolicy.isTargetedPush(gms, "app", "app", 10, 1010273, 1010300));
        assertFalse(FcmPolicy.isTargetedPush(gms, "app", "app", 10, 10273, 1010300));
        assertFalse(FcmPolicy.isTargetedPush(gms, "app", "app", 0, 10273, 1010300));
        assertFalse(FcmPolicy.isTargetedPush(gms, "app", "app", -1, 10273, 10300));
        assertFalse(FcmPolicy.isTargetedPush(gms, "app", "app", 0, -1, 10300));
        assertFalse(FcmPolicy.isTargetedPush(gms, "app", "app", 0, 10273, 10273));
        assertFalse(FcmPolicy.isTargetedPush("com.google.android.gsf", "app", "app", 0, 10273, 10300));
        assertFalse(FcmPolicy.isTargetedPush(gms, null, "app", 0, 10273, 10300));
        assertFalse(FcmPolicy.isTargetedPush(gms, "app", "other", 0, 10273, 10300));
    }

    @Test
    void pushActionMatchesOnlyC2dmReceive() {
        assertTrue(FcmPolicy.isPushAction("com.google.android.c2dm.intent.RECEIVE"));
        assertFalse(FcmPolicy.isPushAction("com.google.android.c2dm.intent.REGISTRATION"));
        assertFalse(FcmPolicy.isPushAction(null));
    }

    @Test
    void gcmConnectionActionsMatchDomesticDeferList() {
        assertTrue(FcmPolicy.isGcmConnectionAction("com.google.android.intent.action.GCM_RECONNECT"));
        assertTrue(FcmPolicy.isGcmConnectionAction("com.google.android.gcm.CONNECTED"));
        assertTrue(FcmPolicy.isGcmConnectionAction("com.google.android.gcm.DISCONNECTED"));
        assertTrue(FcmPolicy.isGcmConnectionAction("com.google.android.gms.gcm.HEARTBEAT_ALARM"));
        assertFalse(FcmPolicy.isGcmConnectionAction("android.intent.action.SCREEN_OFF"));
        assertFalse(FcmPolicy.isGcmConnectionAction(null));
    }

    @Test
    void frozenDeliveryCoversPushAndConnectionActions() {
        assertTrue(FcmPolicy.allowsFrozenDelivery("com.google.android.c2dm.intent.RECEIVE"));
        assertTrue(FcmPolicy.allowsFrozenDelivery("com.google.android.gms.gcm.HEARTBEAT_ALARM"));
        assertFalse(FcmPolicy.allowsFrozenDelivery("android.net.conn.CONNECTIVITY_CHANGE"));
        assertFalse(FcmPolicy.allowsFrozenDelivery(null));
    }

    @Test
    void gmsPackageMatchesExactly() {
        assertTrue(FcmPolicy.isGmsPackage("com.google.android.gms"));
        assertFalse(FcmPolicy.isGmsPackage("com.google.android.gms.policy_sidecar_aps"));
        assertFalse(FcmPolicy.isGmsPackage("com.google.android.gsf"));
        assertFalse(FcmPolicy.isGmsPackage(null));
    }

    @Test
    void staleIdsAreOldIdsMissingFromInstalled() {
        Set<String> stale = FcmPolicy.staleIds(
                Arrays.asList("a", "b", null, "c"), List.of("a", "c", "d"));
        assertEquals(Set.of("b"), stale);
    }

    @Test
    void everyOldIdIsStaleWhenNothingInstalled() {
        assertEquals(Set.of("a", "b"), FcmPolicy.staleIds(List.of("a", "b"), Set.of()));
    }
}
