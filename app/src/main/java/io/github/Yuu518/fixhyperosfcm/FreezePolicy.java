package io.github.Yuu518.fixhyperosfcm;

final class FreezePolicy {
    private FreezePolicy() {
    }

    record Window(String packageName, int uid, int callerUid, String reason, int pid, long startSeq,
                  long verifiedAt, long expiry) {
        boolean matchesPush(int code, int caller, String tag, long until, long now) {
            return code == FcmPolicy.PUSH_MESSAGING && callerUid == caller && reason != null && reason.equals(tag)
                    && verifiedAt <= now && now < expiry && now < until;
        }

        boolean overlaps(int code, int caller, long duration, long until, long now) {
            if (code <= 0 || code == FcmPolicy.PUSH_MESSAGING || code == FcmPolicy.PUSH_MESSAGING_OVER_QUOTA
                    || caller < 0 || now >= expiry || until <= expiry || duration <= 0 || duration > until) {
                return false;
            }
            long start = until - duration;
            return verifiedAt <= start && start <= now;
        }

        boolean matches(int processUid, String name, int processPid, long sequence, boolean killed) {
            return !killed && uid == processUid && packageName.equals(name)
                    && pid > 0 && pid == processPid && startSeq > 0 && startSeq == sequence;
        }
    }

    static final class Delay {
        private final Window window;
        private final long until;
        private int reads;

        Delay(Window window, long until) {
            this.window = window;
            this.until = Math.min(window.expiry(), until);
        }

        boolean belongsTo(Window current) {
            return window == current;
        }

        long adjust(int uid, String name, long original) {
            if (reads >= 2 || window.uid() != uid || !window.packageName().equals(name)) {
                return original;
            }
            reads++;
            return Math.max(original, until);
        }
    }
}
