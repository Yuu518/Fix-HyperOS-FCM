package io.github.Yuu518.fixhyperosfcm;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.UserHandle;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.Chain;

final class ColdStartHook {
    private static final String AM = "com.android.server.am.";
    private static final String STUB = "BroadcastQueueModernStubImpl";
    private static final PackageManager.ResolveInfoFlags RESOLVE = PackageManager.ResolveInfoFlags.of(0);
    private static final PackageManager.ApplicationInfoFlags APP = PackageManager.ApplicationInfoFlags.of(0);

    private final MainHook module;
    private final ClassLoader loader;
    private final ThreadLocal<Swipe> swipe = new ThreadLocal<>();
    private final ThreadLocal<Delivery> current = new ThreadLocal<>();

    private record Swipe(Object scene, FcmPolicy.SwipeTarget target) {
    }

    private record Delivery(Object stub, Intent intent, ResolveInfo receiver, int callerUid) {
        boolean matches(Chain chain) {
            boolean implicit = (boolean) chain.getArg(1);
            return stub == chain.getThisObject() && receiver == chain.getArg(0)
                    && intent == chain.getArg(2) && !implicit;
        }
    }

    ColdStartHook(MainHook module, ClassLoader loader) {
        this.module = module;
        this.loader = loader;
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(AM + name, false, loader);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private void intercept(String id, Method method, XposedInterface.Hooker hooker) {
        module.hook(method).setId(id).setPriority(XposedInterface.PRIORITY_LOWEST).intercept(hooker);
    }

    static <T> Object proceedScoped(Chain chain, ThreadLocal<T> scope, T value) throws Throwable {
        T previous = scope.get();
        if (previous == null && value == null) {
            return chain.proceed();
        }
        scope.set(value);
        try {
            return chain.proceed();
        } finally {
            if (previous == null) {
                scope.remove();
            } else {
                scope.set(previous);
            }
        }
    }

    void installSwipeScope() throws ReflectiveOperationException {
        Class<?> scene = type("ProcessSceneCleaner");
        Class<?> config = Class.forName("miui.process.ProcessConfig", false, loader);
        Method policy = config.getMethod("getPolicy");
        Method name = config.getMethod("getKillingPackage");
        Method user = config.getMethod("getUserId");
        Field context = field(scene, "mContext");
        Method handle = scene.getDeclaredMethod("handleSwipeKill", config);
        intercept(FcmPolicy.ID_SWIPE_SCOPE, handle, chain -> {
            Object cleaner = chain.getThisObject();
            Object request = chain.getArg(0);
            Swipe scope = null;
            try {
                if ((int) policy.invoke(request) == FcmPolicy.SWIPE_POLICY) {
                    scope = resolveSwipe(cleaner, (Context) context.get(cleaner),
                            (String) name.invoke(request), (int) user.invoke(request));
                }
            } catch (ReflectiveOperationException | PackageManager.NameNotFoundException
                     | RuntimeException | LinkageError ignored) {
            }
            return proceedScoped(chain, swipe, scope);
        });
    }

    private Swipe resolveSwipe(Object scene, Context context, String name, int userId)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        if (name == null || name.isEmpty() || userId < 0) {
            return null;
        }
        UserHandle user = (UserHandle) UserHandle.class.getDeclaredMethod("of", int.class).invoke(null, userId);
        PackageManager pm = packages(context, user);
        ApplicationInfo app = pm.getApplicationInfo(name, APP);
        if (!name.equals(app.packageName) || !user.equals(UserHandle.getUserHandleForUid(app.uid))
                || !name.equals(FcmPolicy.solePackage(pm.getPackagesForUid(app.uid))) || !eligible(pm, app, null)) {
            return null;
        }
        return new Swipe(scene, new FcmPolicy.SwipeTarget(name, app.uid, isolatedPids(app.uid)));
    }

    private List<?> isolatedPids(int uid) {
        try {
            Class<?> services = Class.forName("com.android.server.LocalServices", false, loader);
            Class<?> manager = Class.forName("android.app.ActivityManagerInternal", false, loader);
            Object am = services.getMethod("getService", Class.class).invoke(null, manager);
            Object pids = manager.getMethod("getIsolatedProcesses", int.class).invoke(am, uid);
            if (pids instanceof List<?> list) {
                return List.copyOf(list);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
        return List.of();
    }

    void installSwipeClean() throws ReflectiveOperationException {
        Class<?> process = type("ProcessRecord");
        Field info = field(process, "info");
        Field uid = process.getField("uid");
        uid.setAccessible(true);
        Field isolated = process.getField("isolated");
        isolated.setAccessible(true);
        Field sandbox = process.getField("isSdkSandbox");
        sandbox.setAccessible(true);
        Method pid = process.getDeclaredMethod("getPid");
        pid.setAccessible(true);
        Method kill = type("ProcessCleanerBase").getDeclaredMethod("killOnce", process, int.class,
                String.class, boolean.class, type("ProcessManagerService"), String.class,
                Handler.class, Context.class);
        intercept(FcmPolicy.ID_SWIPE_CLEAN, kill, chain -> {
            Swipe active = swipe.get();
            if (active == null || active.scene() != chain.getThisObject() || !FcmPolicy.isSwipeClean(
                    (int) chain.getArg(1), (String) chain.getArg(2),
                    (boolean) chain.getArg(3), (String) chain.getArg(5))) {
                return chain.proceed();
            }
            Object processRecord = chain.getArg(0);
            boolean protect;
            try {
                ApplicationInfo app = (ApplicationInfo) info.get(processRecord);
                boolean isIsolated = isolated.getBoolean(processRecord);
                protect = app != null && !sandbox.getBoolean(processRecord) && active.target().matches(
                        app.packageName, app.uid, uid.getInt(processRecord), isIsolated,
                        isIsolated ? (int) pid.invoke(processRecord) : 0);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                protect = false;
            }
            if (!protect) {
                return chain.proceed();
            }
            Object[] args = chain.getArgs().toArray();
            args[3] = false;
            return chain.proceed(args);
        });
    }

    void installPreStart() throws ReflectiveOperationException {
        Class<?> feedback = type("PreStartFeedbackImpl");
        Field context = field(feedback, "mContext");
        Field appOps = field(feedback, "mAppOps");
        Method autoStart = feedback.getDeclaredMethod("isAutoStart", String.class, int.class);
        autoStart.setAccessible(true);
        Method allowed = feedback.getDeclaredMethod("isAllowedPreStartProcess", String.class, int.class);
        intercept(FcmPolicy.ID_PRE_START, allowed, chain -> {
            Object result = chain.proceed();
            if (!Boolean.TRUE.equals(result)) {
                return result;
            }
            try {
                Object service = chain.getThisObject();
                int uid = (int) chain.getArg(1);
                if (uid < 0 || appOps.get(service) == null) {
                    return result;
                }
                PackageManager pm = packages((Context) context.get(service), UserHandle.getUserHandleForUid(uid));
                String name = FcmPolicy.solePackage(pm.getPackagesForUid(uid));
                if (name == null) {
                    return result;
                }
                ApplicationInfo app = pm.getApplicationInfo(name, APP);
                if (app.uid != uid || !name.equals(app.packageName) || !FcmPolicy.isAvailable(app.enabled, app.flags)) {
                    return result;
                }
                boolean enabled = (boolean) autoStart.invoke(service, name, uid);
                if (FcmPolicy.skipPreStart((String) chain.getArg(0), app.processName, enabled)
                        && eligible(pm, app, null)) {
                    return Boolean.FALSE;
                }
            } catch (ReflectiveOperationException | PackageManager.NameNotFoundException
                     | RuntimeException | LinkageError ignored) {
            }
            return result;
        });
    }

    void installColdBroadcast() throws ReflectiveOperationException {
        Class<?> record = type("BroadcastRecord");
        Field intent = field(record, "intent");
        Field caller = field(record, "callerPackage");
        Field uid = field(record, "callingUid");
        Field user = field(record, "userId");
        Method check = type(STUB).getDeclaredMethod("checkApplicationAutoStart",
                type("BroadcastQueue"), record, ResolveInfo.class);
        intercept(FcmPolicy.ID_COLD_BROADCAST, check, chain -> {
            Object broadcast = chain.getArg(1);
            Delivery delivery = null;
            try {
                Intent push = (Intent) intent.get(broadcast);
                if (push != null && FcmPolicy.isPushAction(push.getAction())) {
                    delivery = delivery(chain, push, (String) caller.get(broadcast),
                            uid.getInt(broadcast), user.getInt(broadcast));
                }
            } catch (IllegalAccessException | RuntimeException | LinkageError ignored) {
            }
            return proceedScoped(chain, current, delivery);
        });
    }

    private static Delivery delivery(Chain chain, Intent intent, String caller, int uid, int user) {
        ResolveInfo receiver = (ResolveInfo) chain.getArg(2);
        return isPushDelivery(intent, caller, uid, user, receiver)
                ? new Delivery(chain.getThisObject(), intent, receiver, uid) : null;
    }

    static boolean isPushDelivery(Intent intent, String caller, int uid, int user, ResolveInfo receiver) {
        ActivityInfo activity = receiver == null ? null : receiver.activityInfo;
        return activity != null && activity.applicationInfo != null && activity.name != null
                && intent.getComponent() == null && intent.getSelector() == null
                && (intent.getFlags() & Intent.FLAG_INCLUDE_STOPPED_PACKAGES) == 0
                && FcmPolicy.isPushReceiver(activity.enabled, activity.exported, activity.permission)
                && FcmPolicy.isTargetedPush(caller, intent.getPackage(), activity.packageName,
                        user, uid, activity.applicationInfo.uid);
    }

    void installAutoStart() throws ReflectiveOperationException {
        Class<?> stub = type(STUB);
        Field context = field(stub, "mContext");
        Method dispatch = stub.getDeclaredMethod("shouldStopBroadcastDispatch",
                ResolveInfo.class, boolean.class, Intent.class);
        intercept(FcmPolicy.ID_AUTO_START, dispatch, chain -> {
            Object result = chain.proceed();
            Delivery delivery = current.get();
            if (!Boolean.FALSE.equals(result) || delivery == null || !delivery.matches(chain)) {
                return result;
            }
            try {
                ApplicationInfo app = delivery.receiver().activityInfo.applicationInfo;
                Context system = (Context) context.get(chain.getThisObject());
                if (eligible(packages(system, UserHandle.getUserHandleForUid(app.uid)), app, delivery)) {
                    return Boolean.TRUE;
                }
            } catch (ReflectiveOperationException | PackageManager.NameNotFoundException
                     | RuntimeException | LinkageError ignored) {
            }
            return result;
        });
    }

    private static PackageManager packages(Context context, UserHandle user) throws ReflectiveOperationException {
        if (!user.equals(android.os.Process.myUserHandle())) {
            Method asUser = Context.class.getDeclaredMethod("createContextAsUser", UserHandle.class, int.class);
            context = (Context) asUser.invoke(context, user, 0);
        }
        return context.getPackageManager();
    }

    private static boolean eligible(PackageManager pm, ApplicationInfo app, Delivery delivery)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        if (app == null || app.packageName == null || app.uid < 0
                || !FcmPolicy.isAvailable(app.enabled, app.flags)) {
            return false;
        }
        String name = app.packageName;
        String receiver = null;
        if (delivery != null) {
            receiver = delivery.receiver().activityInfo.name;
            if (receiver == null || !name.equals(delivery.intent().getPackage())
                    || !FcmPolicy.isPushAction(delivery.intent().getAction())
                    || !isGmsSender(pm, delivery.callerUid())) {
                return false;
            }
        }
        if (!granted(pm, name, Manifest.permission.POST_NOTIFICATIONS)
                || !hasReceiver(pm, app, receiver) || !hasService(pm, app)) {
            return false;
        }
        ApplicationInfo fresh = delivery == null ? app : pm.getApplicationInfo(name, APP);
        return fresh.uid == app.uid && FcmPolicy.isAvailable(fresh.enabled, fresh.flags)
                && Boolean.FALSE.equals(ApplicationInfo.class.getDeclaredMethod("isNotLaunched").invoke(fresh));
    }

    static boolean isPushTarget(Context context, String name, int uid, int caller)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        PackageManager pm = packages(context, UserHandle.getUserHandleForUid(uid));
        ApplicationInfo app = pm.getApplicationInfo(name, APP);
        return app.uid == uid && name.equals(app.packageName) && FcmPolicy.isAvailable(app.enabled, app.flags)
                && name.equals(FcmPolicy.solePackage(pm.getPackagesForUid(uid))) && isGmsSender(pm, caller);
    }

    private static boolean isGmsSender(PackageManager pm, int uid) throws PackageManager.NameNotFoundException {
        return pm.getPackageUid(FcmPolicy.GMS_PACKAGE, 0) == uid
                && granted(pm, FcmPolicy.GMS_PACKAGE, FcmPolicy.SEND_PERMISSION);
    }

    private static boolean granted(PackageManager pm, String name, String permission) {
        return pm.checkPermission(permission, name) == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean hasReceiver(PackageManager pm, ApplicationInfo app, String receiver) {
        Intent push = new Intent(FcmPolicy.PUSH_ACTION).setPackage(app.packageName);
        for (ResolveInfo match : pm.queryBroadcastReceivers(push, RESOLVE)) {
            ActivityInfo info = match.activityInfo;
            if (info != null && info.applicationInfo != null && app.packageName.equals(info.packageName)
                    && app.uid == info.applicationInfo.uid
                    && (receiver == null || receiver.equals(info.name))
                    && FcmPolicy.isPushReceiver(info.enabled, info.exported, info.permission)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasService(PackageManager pm, ApplicationInfo app) {
        Intent event = new Intent(FcmPolicy.MESSAGING_EVENT).setPackage(app.packageName);
        for (ResolveInfo match : pm.queryIntentServices(event, RESOLVE)) {
            ServiceInfo info = match.serviceInfo;
            if (info != null && info.enabled && info.applicationInfo != null
                    && app.packageName.equals(info.packageName) && app.uid == info.applicationInfo.uid) {
                return true;
            }
        }
        return false;
    }
}
