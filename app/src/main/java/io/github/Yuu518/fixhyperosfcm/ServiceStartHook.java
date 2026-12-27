package io.github.Yuu518.fixhyperosfcm;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import io.github.Yuu518.fixhyperosfcm.ServiceStartPolicy.Request;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.Chain;

final class ServiceStartHook {
    private static final String AM = "com.android.server.am.";

    private final MainHook module;
    private final ClassLoader loader;
    private final ThreadLocal<Scope> current = new ThreadLocal<>();
    private Access access;

    private enum Stage {
        START, MODE, IDLE
    }

    private record Start(Request request, Object services, Object manager, Object queue, Object broadcast,
                         Object process, long sequence, Object caller, Intent intent, ComponentName component) {
    }

    private record Scope(Start start, Stage stage) {
    }

    private final class Access {
        final Class<?> thread = type("android.app.IApplicationThread");
        final Class<?> services = type(AM + "ActiveServices");
        final Class<?> manager = type(AM + "ActivityManagerService");
        final Class<?> broadcasts = type(AM + "BroadcastQueueImpl");
        final Class<?> queue = type(AM + "BroadcastProcessQueue");
        final Class<?> record = type(AM + "BroadcastRecord");
        final Class<?> process = type(AM + "ProcessRecord");
        final Field am = field(services, "mAm");
        final Field lock = field(manager, "mGlobalLock");
        final Field context = field(manager, "mContext");
        final Field pending = field(manager, "mPendingTempAllowlist");
        final Field broadcastQueue = field(manager, "mBroadcastQueue");
        final Field running = field(broadcasts, "mRunningColdStart");
        final Method valid = method(broadcasts, "isPendingColdStartValid");
        final Field active = field(queue, "mActive");
        final Field index = field(queue, "mActiveIndex");
        final Field cold = field(queue, "mActiveViaColdStart");
        final Field stopped = field(queue, "mActiveWasStopped");
        final Field first = field(queue, "mActiveFirstLaunch");
        final Field app = field(queue, "app");
        final Field delivery = field(record, "delivery");
        final Field receivers = field(record, "receivers");
        final Field intent = field(record, "intent");
        final Field caller = field(record, "callerPackage");
        final Field callingUid = field(record, "callingUid");
        final Field realUid = field(record, "realCallingUid");
        final Field user = field(record, "userId");
        final Field options = field(record, "options");
        final Method duration = options.getType().getMethod("getTemporaryAppAllowlistDuration");
        final Method reason = options.getType().getMethod("getTemporaryAppAllowlistReasonCode");
        final Method allowlistType = options.getType().getMethod("getTemporaryAppAllowlistType");
        final Method tag = method(record, "toShortString");
        final Method callerProcess = method(manager, "getRecordForAppLOSP", thread);
        final Field pid = field(process, "mPid");
        final Field sequence = field(process, "mStartSeq");
        final Field uid = process.getField("uid");
        final Field processName = process.getField("processName");
        final Field isolated = process.getField("isolated");
        final Field sandbox = process.getField("isSdkSandbox");
        final Method killed = process.getMethod("isKilledByAm");
        final Method service = method(services, "getServiceByNameLocked", ComponentName.class, int.class);
        final Field serviceInfo = field(service.getReturnType(), "serviceInfo");
        final Constructor<?> grant = type(AM + "ActivityManagerService$PendingTempAllowlist")
                .getDeclaredConstructor(int.class, long.class, int.class, String.class, int.class, int.class);

        Access() throws ReflectiveOperationException {
            grant.setAccessible(true);
        }
    }

    ServiceStartHook(MainHook module, ClassLoader loader) {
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

    private static Method method(Class<?> type, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private void intercept(String id, Method method, XposedInterface.Hooker hooker) {
        module.hook(method).setId(id).setPriority(XposedInterface.PRIORITY_LOWEST).intercept(hooker);
    }

    void installStart() throws ReflectiveOperationException {
        access = new Access();
        Method start = method(access.services, "startServiceLocked", access.thread, Intent.class, String.class,
                int.class, int.class, boolean.class, String.class, String.class, int.class,
                type("android.app.BackgroundStartPrivileges"), boolean.class, int.class, String.class, String.class);
        intercept(FcmPolicy.ID_SERVICE_START, start, chain -> {
            Scope scope = null;
            try {
                Start request = start(chain);
                if (request != null) {
                    scope = new Scope(request, Stage.START);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            }
            return ColdStartHook.proceedScoped(chain, current, scope);
        });
    }

    private Start start(Chain chain) throws ReflectiveOperationException {
        if (chain.getArg(0) == null || (boolean) chain.getArg(5) || (boolean) chain.getArg(10)
                || !(chain.getArg(1) instanceof Intent intent) || intent.getSelector() != null) {
            return null;
        }
        ComponentName component = intent.getComponent();
        if (component == null || !component.getPackageName().equals(chain.getArg(6))
                || (intent.getPackage() != null && !component.getPackageName().equals(intent.getPackage()))) {
            return null;
        }
        Object services = chain.getThisObject();
        Object manager = access.am.get(services);
        if (!Thread.holdsLock(access.lock.get(manager))) {
            return null;
        }
        Object queue = access.running.get(access.broadcastQueue.get(manager));
        if (queue == null) {
            return null;
        }
        Object process = access.app.get(queue);
        int pid = (int) chain.getArg(3);
        int uid = (int) chain.getArg(4);
        int user = (int) chain.getArg(8);
        if (process == null || pid <= 0 || user < 0 || access.pid.getInt(process) != pid
                || access.uid.getInt(process) != uid || access.isolated.getBoolean(process)
                || access.sandbox.getBoolean(process) || access.sequence.getLong(process) <= 0) {
            return null;
        }
        Request request = new Request(component.getPackageName(), component.getClassName(), uid, pid, user);
        return new Start(request, services, manager, queue, access.active.get(queue), process,
                access.sequence.getLong(process), chain.getArg(0), intent, component);
    }

    void installMode() throws ReflectiveOperationException {
        Method mode = method(access.manager, "getAppStartModeLOSP", int.class, String.class, int.class,
                int.class, boolean.class, boolean.class, boolean.class, String.class);
        intercept(FcmPolicy.ID_SERVICE_MODE, mode, chain -> {
            Scope scope = current.get();
            if (scope == null) {
                return chain.proceed();
            }
            Start start = scope.start();
            boolean match = scope.stage() == Stage.START && start.manager() == chain.getThisObject()
                    && start.request().matches((int) chain.getArg(0), (String) chain.getArg(1),
                            (int) chain.getArg(2), (int) chain.getArg(3), (boolean) chain.getArg(4),
                            (boolean) chain.getArg(5), (boolean) chain.getArg(6), (String) chain.getArg(7));
            return advance(chain, match ? new Scope(start, Stage.MODE) : null);
        });
    }

    void installIdle() throws ReflectiveOperationException {
        Method idle = method(access.manager, "isOnDeviceIdleAllowlistLOSP", int.class, boolean.class);
        module.deoptimize(method(access.manager, "appServicesRestrictedInBackgroundLOSP",
                int.class, String.class, int.class));
        intercept(FcmPolicy.ID_SERVICE_IDLE, idle, chain -> {
            Scope scope = current.get();
            if (scope == null) {
                return chain.proceed();
            }
            Start start = scope.start();
            boolean match = scope.stage() == Stage.MODE && start.manager() == chain.getThisObject()
                    && start.request().uid() == (int) chain.getArg(0) && !(boolean) chain.getArg(1);
            return advance(chain, match ? new Scope(start, Stage.IDLE) : null);
        });
    }

    private Object advance(Chain chain, Scope next) throws Throwable {
        if (next != null) {
            current.remove();
        }
        return ColdStartHook.proceedScoped(chain, current, next);
    }

    void installPending() throws ReflectiveOperationException {
        Method get = method(access.pending.getType(), "get", int.class);
        module.deoptimize(method(access.manager, "isOnDeviceIdleAllowlistLOSP", int.class, boolean.class));
        intercept(FcmPolicy.ID_SERVICE_PENDING, get, chain -> {
            Scope scope = current.get();
            if (scope == null || scope.stage() != Stage.IDLE) {
                return chain.proceed();
            }
            current.remove();
            Object result = chain.proceed();
            if (result != null) {
                return result;
            }
            try {
                Start start = scope.start();
                if (start.request().uid() == (int) chain.getArg(0)
                        && access.pending.get(start.manager()) == chain.getThisObject()) {
                    return pending(start);
                }
            } catch (ReflectiveOperationException | PackageManager.NameNotFoundException
                     | RuntimeException | LinkageError ignored) {
            }
            return result;
        });
    }

    private Object pending(Start start) throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        Request request = start.request();
        Object record = start.broadcast();
        Object queue = start.queue();
        if (record == null || !valid(start) || access.user.getInt(record) != request.userId()) {
            return null;
        }
        Intent push = (Intent) access.intent.get(record);
        if (push == null || !FcmPolicy.isPushAction(push.getAction())
                || !request.packageName().equals(push.getPackage())) {
            return null;
        }
        int index = access.index.getInt(queue);
        int[] delivery = (int[]) access.delivery.get(record);
        Object options = access.options.get(record);
        if (options == null || index < 0 || index >= delivery.length) {
            return null;
        }
        long duration = (long) access.duration.invoke(options);
        int reason = (int) access.reason.invoke(options);
        int type = (int) access.allowlistType.invoke(options);
        if (!ServiceStartPolicy.pending(access.cold.getBoolean(queue), access.stopped.getBoolean(queue),
                access.first.getBoolean(queue), delivery[index], duration, reason, type)) {
            return null;
        }
        int caller = access.callingUid.getInt(record);
        Object receiver = ((List<?>) access.receivers.get(record)).get(index);
        if (!(receiver instanceof ResolveInfo info) || caller != access.realUid.getInt(record)
                || !ColdStartHook.isPushDelivery(push, (String) access.caller.get(record), caller,
                        request.userId(), info) || info.activityInfo.applicationInfo.uid != request.uid()
                || !matchesService(start, info.activityInfo.processName)) {
            return null;
        }
        Context context = (Context) access.context.get(start.manager());
        if (!ColdStartHook.isPushTarget(context, request.packageName(), request.uid(), caller)
                || !valid(start) || access.index.getInt(queue) != index
                || delivery[index] != ServiceStartPolicy.DELIVERY_PENDING) {
            return null;
        }
        return access.grant.newInstance(request.uid(), duration, reason, access.tag.invoke(record), type, caller);
    }

    private boolean valid(Start start) throws ReflectiveOperationException {
        Object manager = start.manager();
        Object broadcasts = access.broadcastQueue.get(manager);
        Object process = start.process();
        return Thread.holdsLock(access.lock.get(manager)) && access.running.get(broadcasts) == start.queue()
                && access.active.get(start.queue()) == start.broadcast() && access.app.get(start.queue()) == process
                && access.pid.getInt(process) == start.request().pid()
                && access.sequence.getLong(process) == start.sequence()
                && !(boolean) access.killed.invoke(process) && (boolean) access.valid.invoke(broadcasts)
                && access.callerProcess.invoke(manager, start.caller()) == process;
    }

    private boolean matchesService(Start start, String receiverProcess) throws ReflectiveOperationException {
        if (!start.component().equals(start.intent().getComponent())
                || !access.processName.get(start.process()).equals(receiverProcess)) {
            return false;
        }
        Object record = access.service.invoke(start.services(), start.component(), start.request().userId());
        ServiceInfo info = record == null ? null : (ServiceInfo) access.serviceInfo.get(record);
        return info != null && info.applicationInfo != null && start.request().accepts(info.packageName, info.name,
                receiverProcess, info.processName, info.applicationInfo.uid, info.enabled, info.exported, info.flags);
    }
}
