package io.github.Yuu518.fixhyperosfcm;

final class FreezePolicy {
    private static final int PUSH_MESSAGING = 101;

    private FreezePolicy() {
    }

    record Window(String packageName, int uid, int callerUid, String reason, int pid, long startSeq, long expiry) {
        boolean active(int code, int caller, String tag, long until, long now) {
            return code == PUSH_MESSAGING && callerUid == caller && reason != null && reason.equals(tag)
                    && now < expiry && now < until;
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

        long adjust(int uid, String name, long original) {
            if (reads >= 2 || window.uid() != uid || !window.packageName().equals(name)) {
                return original;
            }
            reads++;
            return Math.max(original, until);
        }
    }
}
