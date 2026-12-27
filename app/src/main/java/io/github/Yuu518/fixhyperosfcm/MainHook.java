package io.github.Yuu518.fixhyperosfcm;

import android.app.Application;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.error.HookFailedError;

public final class MainHook extends XposedModule {
    private static final String TAG = "HyperOSFCM";
    private static final String GREEZE_SERVICE = "com.miui.server.greeze.GreezeManagerService";
    private static final String IMMOBULUS_MODE = "com.miui.server.greeze.AurogonImmobulusMode";
    private static final String DOMESTIC_POLICY = "com.miui.server.greeze.DomesticPolicyManager";
    private static final String LIST_APPS_MANAGER = "com.miui.server.greeze.power.ListAppsManager";

    private interface Installer {
        void install() throws ReflectiveOperationException;
    }

    private volatile ClassLoader processLoader;

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        processLoader = param.getClassLoader();
        install(processLoader);
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (param.isFirstPackage() && SystemUiHook.PACKAGE.equals(param.getPackageName())
                && SystemUiHook.PACKAGE.equals(Application.getProcessName())) {
            processLoader = param.getClassLoader();
            installSystemUi(processLoader);
        }
    }

    private Set<String> installSystemUi(ClassLoader loader) {
        try {
            return new SystemUiHook(this, loader).install();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | HookFailedError error) {
            log(Log.ERROR, TAG, "Unable to install SystemUI hooks", error);
            return Set.of();
        }
    }

    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        ClassLoader loader = processLoader;
        if (loader == null) {
            return false;
        }
        param.setSavedInstanceState(loader);
        return true;
    }

    @Override
    public void onHotReloaded(HotReloadedParam param) {
        List<HookHandle> oldHandles = param.getOldHookHandles();
        Set<String> installed = Set.of();
        try {
            ClassLoader loader = resolveLoader(param.getSavedInstanceState(), oldHandles);
            if (loader == null) {
                log(Log.ERROR, TAG, "Hot reload has no class loader; reboot to restore hooks");
            } else {
                processLoader = loader;
                installed = SystemUiHook.PACKAGE.equals(Application.getProcessName())
                        ? installSystemUi(loader) : install(loader);
            }
        } finally {
            int removed = removeStale(oldHandles, installed);
            log(Log.INFO, TAG, "Hot reload complete; removed " + removed + " stale hooks");
        }
    }

    private static ClassLoader resolveLoader(Object savedState, List<HookHandle> oldHandles) {
        if (savedState instanceof ClassLoader loader) {
            return loader;
        }
        for (HookHandle handle : oldHandles) {
            ClassLoader loader = handle.getExecutable().getDeclaringClass().getClassLoader();
            if (loader != null) {
                return loader;
            }
        }
        return null;
    }

    private int removeStale(List<HookHandle> oldHandles, Set<String> installed) {
        List<String> oldIds = new ArrayList<>();
        for (HookHandle handle : oldHandles) {
            oldIds.add(handle.getId());
        }
        Set<String> stale = FcmPolicy.staleIds(oldIds, installed);
        int removed = 0;
        for (HookHandle handle : oldHandles) {
            String id = handle.getId();
            if (id != null && !stale.contains(id)) {
                continue;
            }
            try {
                handle.unhook();
                removed++;
            } catch (RuntimeException | HookFailedError error) {
                log(Log.ERROR, TAG, "Unable to remove stale hook " + id, error);
            }
        }
        return removed;
    }

    private Set<String> install(ClassLoader loader) {
        Set<String> installed = new LinkedHashSet<>();
        attempt(installed, FcmPolicy.ID_ALLOW_BROADCAST, () -> installAllowBroadcast(loader));
        attempt(installed, FcmPolicy.ID_GMS_LIMIT, () -> installGmsLimit(loader));
        attempt(installed, FcmPolicy.ID_QUICK_FREEZE, () -> installQuickFreeze(loader));
        attempt(installed, FcmPolicy.ID_GMS_NET_STATUS, () -> installGmsNetStatus(loader));
        attempt(installed, FcmPolicy.ID_DEFER_BROADCAST, () -> installDeferBroadcast(loader));
        attempt(installed, FcmPolicy.ID_POWER_WHITE_LIST, () -> installPowerWhiteList(loader));
        ColdStartHook coldStart = new ColdStartHook(this, loader);
        attempt(installed, FcmPolicy.ID_SWIPE_SCOPE, coldStart::installSwipeScope);
        attempt(installed, FcmPolicy.ID_SWIPE_CLEAN, coldStart::installSwipeClean);
        attempt(installed, FcmPolicy.ID_PRE_START, coldStart::installPreStart);
        attempt(installed, FcmPolicy.ID_COLD_BROADCAST, coldStart::installColdBroadcast);
        attempt(installed, FcmPolicy.ID_AUTO_START, coldStart::installAutoStart);
        ServiceStartHook service = new ServiceStartHook(this, loader);
        attempt(installed, FcmPolicy.ID_SERVICE_START, service::installStart);
        if (installed.contains(FcmPolicy.ID_SERVICE_START)) {
            attempt(installed, FcmPolicy.ID_SERVICE_MODE, service::installMode);
            attempt(installed, FcmPolicy.ID_SERVICE_PENDING, service::installPending);
            attempt(installed, FcmPolicy.ID_SERVICE_IDLE, service::installIdle);
        }
        FreezeHook freeze = new FreezeHook(this, loader);
        attempt(installed, FcmPolicy.ID_REMOVE_UID, freeze::installRemoveUid);
        attempt(installed, FcmPolicy.ID_REMOVE_APP_ID, freeze::installRemoveAppId);
        boolean trackRemovals = installed.contains(FcmPolicy.ID_REMOVE_UID)
                && installed.contains(FcmPolicy.ID_REMOVE_APP_ID);
        attempt(installed, FcmPolicy.ID_PUSH_DISPATCH, () -> freeze.installDispatch(trackRemovals));
        if (installed.contains(FcmPolicy.ID_PUSH_DISPATCH)) {
            attempt(installed, FcmPolicy.ID_FREEZE_TIME, freeze::installFreezeTime);
            if (installed.contains(FcmPolicy.ID_FREEZE_TIME)) {
                attempt(installed, FcmPolicy.ID_DELAYED_FREEZE, freeze::installDelayedFreeze);
            }
            attempt(installed, FcmPolicy.ID_FREEZE_CONDITION, freeze::installFreezeCondition);
            attempt(installed, FcmPolicy.ID_FREEZE_STATUS, freeze::installFreezeStatus);
        }
        log(Log.INFO, TAG, "Installed " + installed.size() + "/" + FcmPolicy.HOOK_IDS.size()
                + " hooks " + installed);
        return installed;
    }

    private void attempt(Set<String> installed, String id, Installer installer) {
        try {
            installer.install();
            installed.add(id);
        } catch (ReflectiveOperationException | RuntimeException | HookFailedError error) {
            log(Log.ERROR, TAG, "Unable to install hook " + id, error);
        }
    }

    private void installAllowBroadcast(ClassLoader loader) throws ReflectiveOperationException {
        Method method = find(loader, GREEZE_SERVICE, "isAllowBroadcast",
                int.class, String.class, int.class, String.class, String.class);
        hook(method).setId(FcmPolicy.ID_ALLOW_BROADCAST).intercept(chain ->
                FcmPolicy.allowsFrozenDelivery((String) chain.getArg(4)) ? Boolean.TRUE : chain.proceed());
    }

    private void installGmsLimit(ClassLoader loader) throws ReflectiveOperationException {
        Method method = find(loader, GREEZE_SERVICE, "triggerGMSLimitAction");
        hook(method).setId(FcmPolicy.ID_GMS_LIMIT).intercept(chain -> null);
    }

    private void installQuickFreeze(ClassLoader loader) throws ReflectiveOperationException {
        Method method = find(loader, IMMOBULUS_MODE, "triggerQuickFreeze", int.class, int.class);
        Field packageManager = findPackageManager(method.getDeclaringClass());
        Method packageName = find(loader, IMMOBULUS_MODE, "getPackageNameFromUid", int.class);
        GmsAppIdCache cache = new GmsAppIdCache();
        hook(method).setId(FcmPolicy.ID_QUICK_FREEZE).intercept(chain -> {
            int uid = (int) chain.getArg(0);
            boolean gms = cache.matches(uid, SystemClock.elapsedRealtime(),
                    () -> resolveGmsUid(chain.getThisObject(), uid, packageManager, packageName));
            return gms ? null : chain.proceed();
        });
    }

    private static Field findPackageManager(Class<?> mode) {
        try {
            Field field = mode.getDeclaredField("mPm");
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException | SecurityException ignored) {
            return null;
        }
    }

    private static int resolveGmsUid(Object mode, int uid, Field packageManager, Method packageName)
            throws ReflectiveOperationException {
        try {
            if (packageManager != null && packageManager.get(mode) instanceof PackageManager pm) {
                return pm.getPackageUid(FcmPolicy.GMS_PACKAGE, 0);
            }
        } catch (PackageManager.NameNotFoundException | SecurityException | IllegalAccessException ignored) {
        }
        String name = (String) packageName.invoke(mode, uid);
        return FcmPolicy.isGmsPackage(name) ? uid : -1;
    }

    private void installGmsNetStatus(ClassLoader loader) throws ReflectiveOperationException {
        Method method = find(loader, GREEZE_SERVICE, "updateGmsNetStatus", boolean.class);
        hook(method).setId(FcmPolicy.ID_GMS_NET_STATUS).intercept(chain ->
                chain.proceed(new Object[]{Boolean.FALSE}));
    }

    private void installDeferBroadcast(ClassLoader loader) throws ReflectiveOperationException {
        Method method = find(loader, DOMESTIC_POLICY, "deferBroadcast", String.class);
        hook(method).setId(FcmPolicy.ID_DEFER_BROADCAST).intercept(chain ->
                FcmPolicy.isGcmConnectionAction((String) chain.getArg(0)) ? Boolean.FALSE : chain.proceed());
    }

    private void installPowerWhiteList(ClassLoader loader) throws ReflectiveOperationException {
        Method method = find(loader, LIST_APPS_MANAGER, "isInCloudWhiteList", String.class);
        hook(method).setId(FcmPolicy.ID_POWER_WHITE_LIST).intercept(chain ->
                FcmPolicy.isGmsPackage((String) chain.getArg(0)) ? Boolean.TRUE : chain.proceed());
    }

    private static Method find(ClassLoader loader, String className, String name, Class<?>... parameters)
            throws ReflectiveOperationException {
        Method method = Class.forName(className, false, loader).getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }
}
