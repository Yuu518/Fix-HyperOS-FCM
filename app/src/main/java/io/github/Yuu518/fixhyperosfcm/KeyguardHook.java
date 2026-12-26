package io.github.Yuu518.fixhyperosfcm;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.service.notification.StatusBarNotification;
import android.util.ArraySet;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface.Chain;

final class KeyguardHook {
    private static final int FINALIZE_FILTERING = 8;
    private final SystemUiHook ui;
    private final Class<?> filter;
    private final Class<?> status;
    private final Class<?> lifecycle;
    private final Field coordinator;
    private final Field controller;
    private final Field wake;
    private final Field screen;
    private final Field wakefulness;
    private final Field screenState;
    private final Field dozing;
    private final Field pulsing;
    private final Field amount;
    private final Field row;
    private final Field alerted;
    private final Field seen;
    private final Field channelAllowed;
    private final Field extra;
    private final Method enableKeyguard;
    private final Method invalidate;
    private final Method groupSummary;
    private final Method getEntry;
    private final Field visibility;
    private final Method locked;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadLocal<Object> displaying = new ThreadLocal<>();

    private Object currentFilter;
    private Object currentStatus;
    private Object wakeLifecycle;
    private Object screenLifecycle;
    private boolean awake;
    private boolean refreshPending;

    KeyguardHook(SystemUiHook ui) throws ReflectiveOperationException {
        this.ui = ui;
        filter = ui.type(SystemUiHook.COLLECTION + "coordinator.KeyguardCoordinator$notifFilter$1");
        coordinator = filter.getField("this$0");
        controller = coordinator.getType().getField("statusBarStateController");
        visibility = coordinator.getType().getField("keyguardNotificationVisibilityProvider");
        locked = visibility.getType().getMethod("isLockedOrLocking");
        status = ui.type(SystemUiHook.PACKAGE + ".statusbar.StatusBarStateControllerImpl");
        lifecycle = ui.type(SystemUiHook.PACKAGE + ".keyguard.KeyguardLifecyclesDispatcher$KeyguardLifecycleHandler");
        wake = lifecycle.getField("mWakefulnessLifecycle");
        screen = lifecycle.getField("mScreenLifecycle");
        wakefulness = wake.getType().getField("mWakefulness");
        screenState = screen.getType().getField("mScreenState");
        dozing = status.getField("mIsDozing");
        pulsing = status.getField("mPulsing");
        amount = status.getField("mDozeAmount");
        row = ui.entry.getField("row");
        alerted = ui.expanded.getField("buzzBeeped");
        seen = ui.expanded.getField("mHasShownAfterUnlock");
        channelAllowed = ui.expanded.getField("mCanShowOnKeyguard");
        extra = Notification.class.getDeclaredField("extraNotification");
        extra.setAccessible(true);
        enableKeyguard = extra.getType().getDeclaredMethod("isEnableKeyguard");
        enableKeyguard.setAccessible(true);
        invalidate = filter.getMethod("invalidateList", String.class);
        groupSummary = ui.type(SystemUiHook.NOTIFICATION + "utils.GroupMemberManagerLegacy")
                .getDeclaredMethod("getGroupSummary", ui.entry);
        getEntry = row.getType().getMethod("getEntry");
    }

    void install() throws ReflectiveOperationException {
        Class<?> calculator = ui.type(SystemUiHook.NOTIFICATION + "stack.NotificationStackSizeCalculator");
        Class<?> view = ui.type(SystemUiHook.NOTIFICATION + "row.ExpandableView");
        Class<?> policy = ui.type(SystemUiHook.NOTIFICATION + "policy.NotificationFilterController");
        ui.intercept("lockscreen", filter.getDeclaredMethod("shouldFilterOut", ui.entry, long.class), chain -> {
            if (currentFilter != chain.getThisObject()) {
                currentFilter = chain.getThisObject();
                currentStatus = controller.get(coordinator.get(currentFilter));
                awake = isAwake();
            }
            return display(chain, chain.getArg(0));
        });
        ui.intercept("layout", calculator.getDeclaredMethod("isShowable", view, boolean.class), chain -> {
            Object child = chain.getArg(0);
            if (!awake || !(boolean) chain.getArg(1) || !row.getType().isInstance(child)) {
                return chain.proceed();
            }
            return display(chain, getEntry.invoke(child));
        });
        ui.intercept("displayPolicy", policy.getDeclaredMethod("forceShowOnKeyguard", ui.entry), chain -> {
            Object result = chain.proceed();
            Object item = displaying.get();
            return item != null && item == chain.getArg(0) ? Boolean.TRUE : result;
        });
        installSummary();
        ui.intercept("screen", lifecycle.getDeclaredMethod("handleMessage", Message.class), chain -> {
            Object result = chain.proceed();
            wakeLifecycle = wake.get(chain.getThisObject());
            screenLifecycle = screen.get(chain.getThisObject());
            updateScreen();
            return result;
        });
        ui.intercept("dozing", status.getDeclaredMethod("setIsDozing", boolean.class), this::statusChanged);
        ui.intercept("pulse", status.getDeclaredMethod("setPulsing", boolean.class), this::statusChanged);
        ui.intercept("dozeAmount", status.getDeclaredMethod("setDozeAmountInternal", float.class), this::statusChanged);
    }

    private void installSummary() throws ReflectiveOperationException {
        Class<?> builder = ui.type(SystemUiHook.COLLECTION + "ShadeListBuilder");
        Class<?> group = ui.type(SystemUiHook.COLLECTION + "GroupEntry");
        Class<?> pipelineEntry = ui.type(SystemUiHook.COLLECTION + "PipelineEntry");
        Field pipeline = builder.getField("mPipelineState");
        Field stage = pipeline.getType().getField("mState");
        Field children = group.getField("mChildren");
        Field summary = group.getField("mSummary");
        Method prune = builder.getDeclaredMethod("pruneGroupEntry", group, int.class,
                pipelineEntry, List.class, ArraySet.class, Set.class, List.class);
        ui.intercept("summary", prune, chain -> {
            Object parent = chain.getArg(0);
            if (!awake || !ui.hasRetained() || stage.getInt(pipeline.get(chain.getThisObject())) != FINALIZE_FILTERING
                    || !((List<?>) children.get(parent)).isEmpty() || !isAwake()) {
                return chain.proceed();
            }
            Object item = summary.get(parent);
            Object groupKey = ui.key.get(parent);
            ArraySet<?> excluded = (ArraySet<?>) chain.getArg(4);
            if (item == null || !excluded.contains(groupKey) || !eligible(item)
                    || !Boolean.TRUE.equals(locked.invoke(visibility.get(coordinator.get(currentFilter))))) {
                return chain.proceed();
            }
            ArraySet<?> copy = new ArraySet<>(excluded);
            copy.remove(groupKey);
            Object[] args = chain.getArgs().toArray();
            args[4] = copy;
            return chain.proceed(args);
        });
    }

    private Object statusChanged(Chain chain) throws Throwable {
        Object result = chain.proceed();
        if (currentStatus == chain.getThisObject()) {
            updateScreen();
        }
        return result;
    }

    private boolean isAwake() throws IllegalAccessException {
        return wakeLifecycle != null && screenLifecycle != null && status.isInstance(currentStatus)
                && NotificationPolicy.awake(wakefulness.getInt(wakeLifecycle), screenState.getInt(screenLifecycle),
                        dozing.getBoolean(currentStatus), pulsing.getBoolean(currentStatus), amount.getFloat(currentStatus));
    }

    private void updateScreen() throws IllegalAccessException {
        boolean next = isAwake();
        if (awake == next) {
            return;
        }
        awake = next;
        if (!refreshPending && currentFilter != null && ui.hasRetained()) {
            refreshPending = true;
            main.post(() -> {
                refreshPending = false;
                try {
                    invalidate.invoke(currentFilter, "Screen state changed");
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
            });
        }
    }

    private Object display(Chain chain, Object item) throws Throwable {
        if (!awake || !ui.hasRetained() || item == null || !isAwake() || !eligible(item)) {
            return chain.proceed();
        }
        Object previous = displaying.get();
        displaying.set(item);
        try {
            return chain.proceed();
        } finally {
            if (previous == null) {
                displaying.remove();
            } else {
                displaying.set(previous);
            }
        }
    }

    private boolean eligible(Object item) throws ReflectiveOperationException {
        NotificationPolicy.Retained state = ui.visible(item);
        if (state == null || !(row.get(item) instanceof View view)) {
            return false;
        }
        StatusBarNotification value = (StatusBarNotification) ui.sbn.get(item);
        Object summary = groupSummary.invoke(null, item);
        if (!NotificationPolicy.ready(alerted.getBoolean(value), seen.getBoolean(value),
                summary != null, summary != null && alerted.getBoolean(ui.sbn.get(summary)))) {
            return false;
        }
        Notification notification = value.getNotification();
        boolean allowed = channelAllowed.getBoolean(value);
        if (allowed) {
            if (!Boolean.TRUE.equals(ui.canShow.invoke(value))) {
                return false;
            }
        } else if (!appAllows(notification)) {
            return false;
        }
        Context context = view.getContext().getApplicationContext();
        if (!context.isDeviceProtectedStorage()) {
            context = context.createDeviceProtectedStorageContext();
        }
        SharedPreferences prefs = context.getSharedPreferences("app_notification", Context.MODE_PRIVATE);
        String pkg = value.getPackageName();
        return NotificationPolicy.keyguardAllowed(allowed, setting(prefs, pkg, null),
                setting(prefs, pkg, state.source().channel()), setting(prefs, pkg, state.channel()));
    }

    private boolean appAllows(Notification notification) throws ReflectiveOperationException {
        if (notification.extras.containsKey("miui.enableKeyguard")) {
            return notification.extras.getBoolean("miui.enableKeyguard");
        }
        Object options = extra.get(notification);
        return options != null && Boolean.TRUE.equals(enableKeyguard.invoke(options));
    }

    private static Boolean setting(SharedPreferences prefs, String pkg, String channel) {
        String key = channel == null || channel.equals("miscellaneous")
                ? pkg + "_keyguard" : pkg + "_" + channel + "_keyguard";
        return prefs.contains(key) ? prefs.getBoolean(key, false) : null;
    }
}
