package io.github.Yuu518.fixhyperosfcm;

import android.content.pm.ServiceInfo;

final class ServiceStartPolicy {
    static final int DELIVERY_PENDING = 0;
    private static final int ALLOWLIST_FOREGROUND_SERVICE_ALLOWED = 0;
    private static final int EXCLUDED_SERVICES = ServiceInfo.FLAG_ISOLATED_PROCESS
            | ServiceInfo.FLAG_EXTERNAL_SERVICE | ServiceInfo.FLAG_SINGLE_USER | ServiceInfo.FLAG_USE_APP_ZYGOTE
            | ServiceInfo.FLAG_ALLOW_SHARED_ISOLATED_PROCESS | ServiceInfo.FLAG_NATIVE_SERVICE;

    private ServiceStartPolicy() {
    }

    static boolean pending(boolean cold, boolean stopped, boolean firstLaunch, int delivery,
                           long duration, int reason, int type) {
        return cold && !stopped && !firstLaunch && delivery == DELIVERY_PENDING && duration > 0
                && reason == FcmPolicy.PUSH_MESSAGING && type == ALLOWLIST_FOREGROUND_SERVICE_ALLOWED;
    }

    record Request(String packageName, String className, int uid, int pid, int userId) {
        boolean matches(int targetUid, String target, int targetSdk, int callerPid, boolean alwaysRestrict,
                        boolean disabledOnly, boolean forcedStandby, String caller) {
            return uid == targetUid && pid == callerPid && targetSdk >= 26
                    && packageName.equals(target) && packageName.equals(caller)
                    && !alwaysRestrict && !disabledOnly && !forcedStandby;
        }

        boolean accepts(String target, String service, String receiverProcess, String serviceProcess,
                        int targetUid, boolean enabled, boolean exported, int flags) {
            return uid == targetUid && packageName.equals(target) && className.equals(service)
                    && receiverProcess != null && receiverProcess.equals(serviceProcess)
                    && enabled && !exported && (flags & EXCLUDED_SERVICES) == 0;
        }
    }
}
