package io.github.Yuu518.fixhyperosfcm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import android.content.pm.ServiceInfo;

import org.junit.jupiter.api.Test;

class ServiceStartPolicyTest {
    private static final ServiceStartPolicy.Request REQUEST =
            new ServiceStartPolicy.Request("app", "app.Internal", 10345, 12416, 0);

    @Test
    void onlyAnActiveColdDeliveryWithAFullPushGrantQualifies() {
        assertTrue(ServiceStartPolicy.pending(true, false, false, 0, 20_000, 101, 0));
        assertFalse(ServiceStartPolicy.pending(false, false, false, 0, 20_000, 101, 0));
        assertFalse(ServiceStartPolicy.pending(true, true, false, 0, 20_000, 101, 0));
        assertFalse(ServiceStartPolicy.pending(true, false, true, 0, 20_000, 101, 0));
        assertFalse(ServiceStartPolicy.pending(true, false, false, 4, 20_000, 101, 0));
        assertFalse(ServiceStartPolicy.pending(true, false, false, 1, 20_000, 101, 0));
        assertFalse(ServiceStartPolicy.pending(true, false, false, 0, 0, 101, 0));
        assertFalse(ServiceStartPolicy.pending(true, false, false, 0, 20_000, 102, 0));
        assertFalse(ServiceStartPolicy.pending(true, false, false, 0, 20_000, 101, 1));
    }

    @Test
    void modeCheckMustMatchTheCallerAndPreserveExplicitRestrictions() {
        assertTrue(REQUEST.matches(10345, "app", 35, 12416, false, false, false, "app"));
        assertFalse(REQUEST.matches(10345, "app", 35, 12416, true, false, false, "app"));
        assertFalse(REQUEST.matches(10345, "app", 35, 12416, false, true, false, "app"));
        assertFalse(REQUEST.matches(10345, "app", 35, 12416, false, false, true, "app"));
        assertFalse(REQUEST.matches(10345, "app", 35, 12416, false, false, false, "other"));
        assertFalse(REQUEST.matches(10345, "other", 35, 12416, false, false, false, "app"));
        assertFalse(REQUEST.matches(10345, "app", 25, 12416, false, false, false, "app"));
        assertFalse(REQUEST.matches(10345, "app", 35, 12417, false, false, false, "app"));
        assertFalse(REQUEST.matches(110345, "app", 35, 12416, false, false, false, "app"));
    }

    @Test
    void resolvedServiceMustBePrivateAndInTheReceiverProcess() {
        assertTrue(REQUEST.accepts("app", "app.Internal", "app", "app", 10345, true, false, 0));
        assertFalse(REQUEST.accepts("app", "app.Internal", "app", "app:push", 10345, true, false, 0));
        assertFalse(REQUEST.accepts("app", "app.Internal", "app", "app", 10345, true, true, 0));
        assertFalse(REQUEST.accepts("app", "app.Internal", "app", "app", 10345, false, false, 0));
        assertFalse(REQUEST.accepts("other", "app.Internal", "app", "app", 10345, true, false, 0));
        assertFalse(REQUEST.accepts("app", "app.Other", "app", "app", 10345, true, false, 0));
        assertFalse(REQUEST.accepts("app", "app.Internal", "app", "app", 110345, true, false, 0));
        for (int flag : new int[]{ServiceInfo.FLAG_EXTERNAL_SERVICE, ServiceInfo.FLAG_ISOLATED_PROCESS,
                ServiceInfo.FLAG_SINGLE_USER, ServiceInfo.FLAG_USE_APP_ZYGOTE}) {
            assertFalse(REQUEST.accepts("app", "app.Internal", "app", "app", 10345, true, false, flag));
        }
    }
}
