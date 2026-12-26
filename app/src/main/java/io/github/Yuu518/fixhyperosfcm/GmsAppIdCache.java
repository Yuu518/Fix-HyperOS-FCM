package io.github.Yuu518.fixhyperosfcm;

final class GmsAppIdCache {
    private static final int PER_USER_RANGE = 100_000;
    private static final long TTL_MILLIS = 60_000;

    interface UidResolver {
        int resolve() throws ReflectiveOperationException;
    }

    private record Entry(int appId, long expiresAt) {
    }

    private volatile Entry entry;

    boolean matches(int uid, long now, UidResolver resolver) throws ReflectiveOperationException {
        if (uid < 0) {
            return false;
        }
        Entry current = entry;
        if (current == null || now >= current.expiresAt()) {
            int gmsUid = resolver.resolve();
            if (gmsUid < 0) {
                return false;
            }
            current = new Entry(gmsUid % PER_USER_RANGE, now + TTL_MILLIS);
            entry = current;
        }
        return uid % PER_USER_RANGE == current.appId();
    }
}
