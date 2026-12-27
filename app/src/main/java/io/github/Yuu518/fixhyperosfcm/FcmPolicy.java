package io.github.Yuu518.fixhyperosfcm;

import android.content.pm.ApplicationInfo;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class FcmPolicy {
    static final String ID_ALLOW_BROADCAST = "greeze.allowBroadcast";
    static final String ID_GMS_LIMIT = "greeze.gmsLimit";
    static final String ID_QUICK_FREEZE = "greeze.quickFreeze";
    static final String ID_GMS_NET_STATUS = "greeze.gmsNetStatus";
    static final String ID_DEFER_BROADCAST = "greeze.deferBroadcast";
    static final String ID_POWER_WHITE_LIST = "greeze.powerWhiteList";
    static final String ID_SWIPE_SCOPE = "fcm.swipeScope";
    static final String ID_SWIPE_CLEAN = "fcm.swipeClean";
    static final String ID_PRE_START = "fcm.preStart";
    static final String ID_COLD_BROADCAST = "fcm.coldBroadcast";
    static final String ID_AUTO_START = "fcm.autoStart";
    static final String ID_PUSH_DISPATCH = "fcm.pushDispatch";
    static final String ID_REMOVE_UID = "fcm.removeUid";
    static final String ID_REMOVE_APP_ID = "fcm.removeAppId";
    static final String ID_FREEZE_TIME = "fcm.freezeTime";
    static final String ID_DELAYED_FREEZE = "fcm.delayedFreeze";
    static final String ID_FREEZE_CONDITION = "fcm.freezeCondition";
    static final String ID_FREEZE_STATUS = "fcm.freezeStatus";
    static final String ID_SERVICE_START = "fcm.serviceStart";
    static final String ID_SERVICE_MODE = "fcm.serviceMode";
    static final String ID_SERVICE_IDLE = "fcm.serviceIdle";
    static final String ID_SERVICE_PENDING = "fcm.servicePending";

    static final List<String> HOOK_IDS = List.of(
            ID_ALLOW_BROADCAST,
            ID_GMS_LIMIT,
            ID_QUICK_FREEZE,
            ID_GMS_NET_STATUS,
            ID_DEFER_BROADCAST,
            ID_POWER_WHITE_LIST,
            ID_SWIPE_SCOPE,
            ID_SWIPE_CLEAN,
            ID_PRE_START,
            ID_COLD_BROADCAST,
            ID_AUTO_START,
            ID_PUSH_DISPATCH,
            ID_REMOVE_UID,
            ID_REMOVE_APP_ID,
            ID_FREEZE_TIME,
            ID_DELAYED_FREEZE,
            ID_FREEZE_CONDITION,
            ID_FREEZE_STATUS,
            ID_SERVICE_START,
            ID_SERVICE_MODE,
            ID_SERVICE_IDLE,
            ID_SERVICE_PENDING);

    static final String GMS_PACKAGE = "com.google.android.gms";
    static final String PUSH_ACTION = "com.google.android.c2dm.intent.RECEIVE";
    static final String SEND_PERMISSION = "com.google.android.c2dm.permission.SEND";
    static final String MESSAGING_EVENT = "com.google.firebase.MESSAGING_EVENT";
    static final int SWIPE_POLICY = 7;
    static final int PUSH_MESSAGING = 101;
    static final int PUSH_MESSAGING_OVER_QUOTA = 102;
    private static final int PER_USER_RANGE = 100_000;

    private static final Set<String> GCM_CONNECTION_ACTIONS = Set.of(
            "com.google.android.intent.action.GCM_RECONNECT",
            "com.google.android.gcm.CONNECTED",
            "com.google.android.gcm.DISCONNECTED",
            "com.google.android.gms.gcm.HEARTBEAT_ALARM");

    private FcmPolicy() {
    }

    static boolean isPushAction(String action) {
        return PUSH_ACTION.equals(action);
    }

    static boolean isGcmConnectionAction(String action) {
        return action != null && GCM_CONNECTION_ACTIONS.contains(action);
    }

    static boolean allowsFrozenDelivery(String action) {
        return isPushAction(action) || isGcmConnectionAction(action);
    }

    static boolean isGmsPackage(String packageName) {
        return GMS_PACKAGE.equals(packageName);
    }

    static boolean matchesAppId(int uid, int appId) {
        return uid >= 0 && uid % PER_USER_RANGE == appId;
    }

    static boolean isSwipeClean(int policy, String reason, boolean allowForceStop, String source) {
        return allowForceStop && policy == SWIPE_POLICY && "SwipeUpClean".equals(reason)
                && "ProcessSceneCleaner".equals(source);
    }

    record SwipeTarget(String packageName, int uid, List<?> isolatedPids) {
        boolean matches(String name, int ownerUid, int processUid, boolean isolated, int pid) {
            if (!packageName.equals(name) || uid != ownerUid || processUid < 0
                    || processUid / PER_USER_RANGE != uid / PER_USER_RANGE) {
                return false;
            }
            return isolated ? processUid != uid && pid > 0 && isolatedPids.contains(pid) : processUid == uid;
        }
    }

    static String solePackage(String[] packages) {
        return packages != null && packages.length == 1 ? packages[0] : null;
    }

    static boolean skipPreStart(String process, String mainProcess, boolean autoStart) {
        return !autoStart && process != null && !process.isEmpty() && process.equals(mainProcess);
    }

    static boolean isPushReceiver(boolean enabled, boolean exported, String permission) {
        return enabled && exported && SEND_PERMISSION.equals(permission);
    }

    static boolean isAvailable(boolean enabled, int flags) {
        int excluded = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                | ApplicationInfo.FLAG_STOPPED | ApplicationInfo.FLAG_SUSPENDED;
        return enabled && (flags & (excluded | ApplicationInfo.FLAG_INSTALLED)) == ApplicationInfo.FLAG_INSTALLED;
    }

    static boolean isTargetedPush(String caller, String target, String receiver,
                                  int userId, int callerUid, int receiverUid) {
        return isGmsPackage(caller) && target != null && !target.isEmpty() && target.equals(receiver)
                && userId >= 0 && callerUid >= 0 && receiverUid >= 0 && callerUid != receiverUid
                && callerUid / PER_USER_RANGE == userId && receiverUid / PER_USER_RANGE == userId;
    }

    static Set<String> staleIds(Collection<String> oldIds, Collection<String> installedIds) {
        Set<String> stale = new LinkedHashSet<>();
        for (String id : oldIds) {
            if (id != null && !installedIds.contains(id)) {
                stale.add(id);
            }
        }
        return stale;
    }
}
