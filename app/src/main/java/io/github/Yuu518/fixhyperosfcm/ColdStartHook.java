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

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.Chain;

final class ColdStartHook {
    private static final String AM = "com.android.server.am.";
    private static final String STUB = "BroadcastQueueModernStubImpl";
    private static final PackageManager.ResolveInfoFlags RESOLVE = PackageManager.ResolveInfoFlags.of(0);
    private static final PackageManager.ApplicationInfoFlags APP = PackageManager.ApplicationInfoFlags.of(0);

    private final MainHook module;
    private final ClassLoader loader;
    private final ThreadLocal<Delivery> current = new ThreadLocal<>();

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

    void installSwipeClean() throws ReflectiveOperationException {
        Class<?> process = type("ProcessRecord");
        Class<?> scene = type("ProcessSceneCleaner");
        Field info = field(process, "info");
        Field uid = process.getField("uid");
        uid.setAccessible(true);
        Method kill = type("ProcessCleanerBase").getDeclaredMethod("killOnce", process, int.class,
                String.class, boolean.class, type("ProcessManagerService"), String.class,
                Handler.class, Context.class);
        intercept(FcmPolicy.ID_SWIPE_CLEAN, kill, chain -> {
            if (!scene.isInstance(chain.getThisObject()) || !FcmPolicy.isSwipeClean(
                    (int) chain.getArg(1), (String) chain.getArg(2),
                    (boolean) chain.getArg(3), (String) chain.getArg(5))) {
                return chain.proceed();
            }
            Object processRecord = chain.getArg(0);
            boolean protect;
            try {
                ApplicationInfo app = (ApplicationInfo) info.get(processRecord);
                protect = app != null && app.uid == uid.getInt(processRecord)
                        && eligible((Context) chain.getArg(7), app, null);
            } catch (ReflectiveOperationException | PackageManager.NameNotFoundException
                     | RuntimeException | LinkageError ignored) {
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
            Delivery previous = current.get();
            if (previous == null && delivery == null) {
                return chain.proceed();
            }
            current.set(delivery);
            try {
                return chain.proceed();
            } finally {
                if (previous == null) {
                    current.remove();
                } else {
                    current.set(previous);
                }
            }
        });
    }

    private static Delivery delivery(Chain chain, Intent intent, String caller, int uid, int user) {
        ResolveInfo receiver = (ResolveInfo) chain.getArg(2);
        ActivityInfo activity = receiver == null ? null : receiver.activityInfo;
        if (activity == null || activity.applicationInfo == null || activity.name == null
                || intent.getComponent() != null || intent.getSelector() != null
                || (intent.getFlags() & Intent.FLAG_INCLUDE_STOPPED_PACKAGES) != 0
                || !FcmPolicy.isPushReceiver(activity.enabled, activity.exported, activity.permission)
                || !FcmPolicy.isTargetedPush(caller, intent.getPackage(), activity.packageName,
                        user, uid, activity.applicationInfo.uid)) {
            return null;
        }
        return new Delivery(chain.getThisObject(), intent, receiver, uid);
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
                if (eligible((Context) context.get(chain.getThisObject()), app, delivery)) {
                    return Boolean.TRUE;
                }
            } catch (ReflectiveOperationException | PackageManager.NameNotFoundException
                     | RuntimeException | LinkageError ignored) {
            }
            return result;
        });
    }

    private static boolean eligible(Context context, ApplicationInfo app, Delivery delivery)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        if (app == null || app.packageName == null || app.uid < 0) {
            return false;
        }
        UserHandle user = UserHandle.getUserHandleForUid(app.uid);
        if (!user.equals(android.os.Process.myUserHandle())) {
            Method asUser = Context.class.getDeclaredMethod("createContextAsUser", UserHandle.class, int.class);
            context = (Context) asUser.invoke(context, user, 0);
        }
        PackageManager pm = context.getPackageManager();
        String name = app.packageName;
        String receiver = null;
        if (delivery != null) {
            receiver = delivery.receiver().activityInfo.name;
            if (receiver == null || !name.equals(delivery.intent().getPackage())
                    || !FcmPolicy.isPushAction(delivery.intent().getAction())
                    || pm.getPackageUid(FcmPolicy.GMS_PACKAGE, 0) != delivery.callerUid()
                    || !granted(pm, FcmPolicy.GMS_PACKAGE, FcmPolicy.SEND_PERMISSION)) {
                return false;
            }
        }
        if (!granted(pm, name, Manifest.permission.POST_NOTIFICATIONS)
                || !hasReceiver(pm, app, receiver) || !hasService(pm, app)) {
            return false;
        }
        ApplicationInfo fresh = pm.getApplicationInfo(name, APP);
        return fresh.uid == app.uid && FcmPolicy.isAvailable(fresh.enabled, fresh.flags)
                && Boolean.FALSE.equals(ApplicationInfo.class.getDeclaredMethod("isNotLaunched").invoke(fresh));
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
