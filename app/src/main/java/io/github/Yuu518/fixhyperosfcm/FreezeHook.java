package io.github.Yuu518.fixhyperosfcm;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;
import android.util.Pair;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.Chain;

final class FreezeHook {
    private static final String AM = "com.android.server.am.";
    private static final String GREEZE = "com.miui.server.greeze.";

    private final MainHook module;
    private final ClassLoader loader;
    private final ConcurrentHashMap<Integer, Delivery> deliveries = new ConcurrentHashMap<>();
    private final ThreadLocal<FreezePolicy.Delay> delay = new ThreadLocal<>();

    private record Delivery(FreezePolicy.Window window, WeakReference<Object> process, Object allowlist) {
    }

    private final class Access {
        final Class<?> queue = type(AM + "BroadcastProcessQueue");
        final Class<?> record = type(AM + "BroadcastRecord");
        final Class<?> process = type(AM + "ProcessRecord");
        final Class<?> service = type(AM + "ActivityManagerService");
        final Class<?> item = type(AM + "ActivityManagerService$FgsTempAllowListItem");
        final Field app = field(queue, "app");
        final Field intent = field(record, "intent");
        final Field receivers = field(record, "receivers");
        final Field caller = field(record, "callerPackage");
        final Field callingUid = field(record, "callingUid");
        final Field realCallingUid = field(record, "realCallingUid");
        final Field user = field(record, "userId");
        final Method tag = method(record, "toShortString");
        final Field manager = field(process, "mService");
        final Field info = field(process, "info");
        final Field uid = process.getField("uid");
        final Field pid = field(process, "mPid");
        final Field sequence = field(process, "mStartSeq");
        final Field thread = field(process, "mThread");
        final Method killed = process.getMethod("isKilled");
        final Method killedByAm = process.getMethod("isKilledByAm");
        final Field context = field(service, "mContext");
        final Field allowlist = field(service, "mFgsStartTempAllowList");
        final Method get = method(allowlist.getType(), "get", int.class);
        final Field code = field(item, "mReasonCode");
        final Field sender = field(item, "mCallingUid");
        final Field reason = field(item, "mReason");
        final Field duration;

        Access(boolean trackRemovals) throws ReflectiveOperationException {
            uid.setAccessible(true);
            killed.setAccessible(true);
            killedByAm.setAccessible(true);
            Field length = null;
            if (trackRemovals) {
                try {
                    length = field(item, "mDuration");
                } catch (NoSuchFieldException | SecurityException ignored) {
                }
            }
            duration = length;
        }

        boolean live(FreezePolicy.Window window, Object target) throws ReflectiveOperationException {
            if (target == null || thread.get(target) == null) {
                return false;
            }
            ApplicationInfo app = (ApplicationInfo) info.get(target);
            if (app == null || app.uid != window.uid() || !FcmPolicy.isAvailable(app.enabled, app.flags)) {
                return false;
            }
            boolean dead = (boolean) killed.invoke(target) || (boolean) killedByAm.invoke(target);
            return window.matches(uid.getInt(target), app.packageName, pid.getInt(target),
                    sequence.getLong(target), dead);
        }

        boolean matchesPush(FreezePolicy.Window window, Pair<?, ?> grant, long now) throws IllegalAccessException {
            return window.matchesPush(code.getInt(grant.second), sender.getInt(grant.second),
                    (String) reason.get(grant.second), (long) grant.first, now);
        }

        long protectedUntil(FreezePolicy.Window window, Pair<?, ?> grant, long now) throws IllegalAccessException {
            if (grant == null || !(grant.first instanceof Long expiry) || !item.isInstance(grant.second)) {
                return 0;
            }
            if (matchesPush(window, grant, now)) {
                return Math.min(window.expiry(), expiry);
            }
            if (duration != null && window.overlaps(code.getInt(grant.second), sender.getInt(grant.second),
                    duration.getLong(grant.second), expiry, now)) {
                return window.expiry();
            }
            return 0;
        }
    }

    private Access access;

    FreezeHook(MainHook module, ClassLoader loader) {
        this.module = module;
        this.loader = loader;
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(Class<?> type, String name, Class<?>... args) throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, args);
        method.setAccessible(true);
        return method;
    }

    private void intercept(String id, Method method, XposedInterface.Hooker hooker) {
        module.hook(method).setId(id).setPriority(XposedInterface.PRIORITY_LOWEST).intercept(hooker);
    }

    void installRemoveUid() throws ReflectiveOperationException {
        Method remove = method(type(AM + "FgsTempAllowList"), "removeUid", int.class);
        intercept(FcmPolicy.ID_REMOVE_UID, remove, chain -> {
            int uid = (int) chain.getArg(0);
            Delivery delivery = deliveries.get(uid);
            if (delivery != null && delivery.allowlist() == chain.getThisObject()) {
                deliveries.remove(uid, delivery);
            }
            return chain.proceed();
        });
    }

    void installRemoveAppId() throws ReflectiveOperationException {
        Method remove = method(type(AM + "FgsTempAllowList"), "removeAppId", int.class);
        intercept(FcmPolicy.ID_REMOVE_APP_ID, remove, chain -> {
            Object allowlist = chain.getThisObject();
            int appId = (int) chain.getArg(0);
            deliveries.forEach((uid, delivery) -> {
                if (delivery.allowlist() == allowlist && FcmPolicy.matchesAppId(uid, appId)) {
                    deliveries.remove(uid, delivery);
                }
            });
            return chain.proceed();
        });
    }

    void installDispatch(boolean trackRemovals) throws ReflectiveOperationException {
        access = new Access(trackRemovals);
        Method dispatch = method(type(AM + "BroadcastQueueImpl"), "dispatchReceivers",
                access.queue, access.record, int.class, Intent.class);
        intercept(FcmPolicy.ID_PUSH_DISPATCH, dispatch, chain -> {
            Object result = chain.proceed();
            if (Boolean.TRUE.equals(result)) {
                try {
                    Object record = chain.getArg(1);
                    Intent intent = (Intent) access.intent.get(record);
                    if (intent != null && FcmPolicy.isPushAction(intent.getAction())) {
                        dispatched(chain, record, intent);
                    }
                } catch (ReflectiveOperationException | PackageManager.NameNotFoundException
                         | RuntimeException | LinkageError ignored) {
                }
            }
            return result;
        });
    }

    private void dispatched(Chain chain, Object record, Intent intent)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        Object receiver = ((List<?>) access.receivers.get(record)).get((int) chain.getArg(2));
        int caller = access.callingUid.getInt(record);
        if (!(receiver instanceof ResolveInfo info) || caller != access.realCallingUid.getInt(record)
                || !ColdStartHook.isPushDelivery(intent, (String) access.caller.get(record), caller,
                        access.user.getInt(record), info)) {
            return;
        }
        Object process = access.app.get(chain.getArg(0));
        Object manager = access.manager.get(process);
        Object allowlist = access.allowlist.get(manager);
        int uid = info.activityInfo.applicationInfo.uid;
        Pair<?, ?> grant = (Pair<?, ?>) access.get.invoke(allowlist, uid);
        if (grant == null || !(grant.first instanceof Long expiry) || !access.item.isInstance(grant.second)) {
            return;
        }
        String name = info.activityInfo.packageName;
        long now = SystemClock.uptimeMillis();
        FreezePolicy.Window window = new FreezePolicy.Window(name, uid, caller, (String) access.tag.invoke(record),
                access.pid.getInt(process), access.sequence.getLong(process), now, expiry);
        if (!access.matchesPush(window, grant, now) || !access.live(window, process)) {
            return;
        }
        if (!ColdStartHook.isPushTarget((Context) access.context.get(manager), name, uid, caller)) {
            return;
        }
        deliveries.values().removeIf(entry -> entry.window().expiry() <= now || entry.process().get() == null);
        deliveries.put(uid, new Delivery(window, new WeakReference<>(process), allowlist));
    }

    private long protectedUntil(Delivery delivery) {
        FreezePolicy.Window window = delivery.window();
        try {
            if (window.expiry() > SystemClock.uptimeMillis() && access.live(window, delivery.process().get())) {
                Pair<?, ?> grant = (Pair<?, ?>) access.get.invoke(delivery.allowlist(), window.uid());
                long until = access.protectedUntil(window, grant, SystemClock.uptimeMillis());
                if (until > 0 && deliveries.get(window.uid()) == delivery) {
                    return until;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
        deliveries.remove(window.uid(), delivery);
        return 0;
    }

    void installDelayedFreeze() throws ReflectiveOperationException {
        Method handle = method(type(GREEZE + "power.ActionExecute"), "handleDelayedFreeze", int.class, String.class);
        module.deoptimize(handle);
        intercept(FcmPolicy.ID_DELAYED_FREEZE, handle, chain -> {
            Delivery delivery = deliveries.get((int) chain.getArg(0));
            long until = delivery == null ? 0 : protectedUntil(delivery);
            FreezePolicy.Delay scope = until > 0 ? new FreezePolicy.Delay(delivery.window(), until) : null;
            return ColdStartHook.proceedScoped(chain, delay, scope);
        });
    }

    void installFreezeTime() throws ReflectiveOperationException {
        Class<?> app = type(GREEZE + "AurogonAppInfo");
        Field uid = field(app, "mUid");
        Field name = field(app, "mPackageName");
        Method time = method(app, "getNextFreezeTime");
        intercept(FcmPolicy.ID_FREEZE_TIME, time, chain -> {
            Object result = chain.proceed();
            FreezePolicy.Delay scope = delay.get();
            if (scope != null && result instanceof Long original) {
                try {
                    Object target = chain.getThisObject();
                    int targetUid = uid.getInt(target);
                    Delivery delivery = deliveries.get(targetUid);
                    if (delivery != null && scope.belongsTo(delivery.window())) {
                        return scope.adjust(targetUid, (String) name.get(target), original);
                    }
                } catch (IllegalAccessException | RuntimeException | LinkageError ignored) {
                }
            }
            return result;
        });
    }

    void installFreezeCondition() throws ReflectiveOperationException {
        Class<?> app = type(GREEZE + "AurogonAppInfo");
        installFilter(FcmPolicy.ID_FREEZE_CONDITION, app, "checkCondition", app, int.class);
    }

    void installFreezeStatus() throws ReflectiveOperationException {
        Class<?> app = type(GREEZE + "AurogonAppInfo");
        installFilter(FcmPolicy.ID_FREEZE_STATUS, app, "checkAppStatusForFreeze", app);
    }

    private void installFilter(String id, Class<?> app, String name, Class<?>... args)
            throws ReflectiveOperationException {
        Field uid = field(app, "mUid");
        Field packageName = field(app, "mPackageName");
        Method check = method(type(GREEZE + "AurogonImmobulusMode"), name, args);
        intercept(id, check, chain -> {
            Object result = chain.proceed();
            if (Boolean.TRUE.equals(result) && !deliveries.isEmpty()) {
                try {
                    Object target = chain.getArg(0);
                    Delivery delivery = deliveries.get(uid.getInt(target));
                    if (delivery != null && delivery.window().packageName().equals(packageName.get(target))
                            && protectedUntil(delivery) > 0) {
                        return Boolean.FALSE;
                    }
                } catch (IllegalAccessException | RuntimeException | LinkageError ignored) {
                }
            }
            return result;
        });
    }
}
