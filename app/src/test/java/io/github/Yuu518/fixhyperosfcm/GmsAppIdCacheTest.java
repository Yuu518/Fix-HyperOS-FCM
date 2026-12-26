package io.github.Yuu518.fixhyperosfcm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;

class GmsAppIdCacheTest {
    @Test
    void reusesAppIdAcrossUsersAndUnrelatedCalls() throws ReflectiveOperationException {
        GmsAppIdCache cache = new GmsAppIdCache();
        assertFalse(cache.matches(10456, 0, () -> 110123));
        assertTrue(cache.matches(10123, 1, () -> fail()));
        assertTrue(cache.matches(99910123, 2, () -> fail()));
        assertFalse(cache.matches(110124, 3, () -> fail()));
    }

    @Test
    void refreshesChangedAppIdAtExpiry() throws ReflectiveOperationException {
        GmsAppIdCache cache = new GmsAppIdCache();
        assertTrue(cache.matches(10123, 100, () -> 10123));
        assertTrue(cache.matches(10123, 60_099, () -> fail()));
        assertFalse(cache.matches(10123, 60_100, () -> 10456));
        assertTrue(cache.matches(10456, 60_101, () -> fail()));
    }

    @Test
    void retriesMissingPackageWithoutReusingExpiredAppId() throws ReflectiveOperationException {
        GmsAppIdCache cache = new GmsAppIdCache();
        assertTrue(cache.matches(10123, 0, () -> 10123));
        assertFalse(cache.matches(10123, 60_000, () -> -1));
        assertTrue(cache.matches(10456, 60_001, () -> 10456));
    }

    @Test
    void skipsInvalidUidWithoutResolving() throws ReflectiveOperationException {
        GmsAppIdCache cache = new GmsAppIdCache();
        assertFalse(cache.matches(-1, 0, () -> fail()));
    }
}
