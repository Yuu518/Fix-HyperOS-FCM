package io.github.Yuu518.fixhyperosfcm;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.service.notification.NotificationListenerService.Ranking;
import android.service.notification.StatusBarNotification;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.Hooker;

final class SystemUiHook {
    static final String PACKAGE = "com.android.systemui";
    static final String NOTIFICATION = PACKAGE + ".statusbar.notification.";
    static final String COLLECTION = NOTIFICATION + "collection.";
    private static final int USER_LOCKED_VIBRATION = 1 << 4;

    private final MainHook module;
    private final ClassLoader loader;
    private final Set<String> installed = new LinkedHashSet<>();
    private final Map<String, NotificationPolicy.Retained> pending = new HashMap<>();
    private final Map<String, NotificationPolicy.Retained> retained = new ConcurrentHashMap<>();
    private volatile boolean enabled;

    final Class<?> entry;
    final Class<?> expanded;
    final Field sbn;
    private final Field ranking;
    final Field key;
    final Method canShow;
    private final Field notifications;
    private final Field cancellation;
    private final Field dismissal;
    private final Field folded;
    private final Field focus;
    private final Field media;
    private final Method silent;
    private final Method lockedFields;

    SystemUiHook(MainHook module, ClassLoader loader) throws ReflectiveOperationException {
        this.module = module;
        this.loader = loader;
        entry = type(COLLECTION + "NotificationEntry");
        expanded = type(NOTIFICATION + "ExpandedNotification");
        sbn = entry.getField("mSbn");
        ranking = entry.getField("mRanking");
        key = entry.getField("key");
        canShow = expanded.getDeclaredMethod("canShowOnKeyguard");
        notifications = type(COLLECTION + "NotifCollection").getField("mNotificationSet");
        cancellation = entry.getField("mCancellationReason");
        dismissal = entry.getField("mDismissState");
        folded = expanded.getField("mIsFold");
        focus = expanded.getField("mIsFocusNotification");
        media = expanded.getField("isMediaNotification");
        silent = Notification.class.getDeclaredMethod("isSilent");
        lockedFields = NotificationChannel.class.getDeclaredMethod("getUserLockedFields");
    }

    Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    void intercept(String id, Method method, Hooker hooker) {
        String name = "systemui." + id;
        module.hook(method).setId(name).intercept(chain ->
                enabled ? hooker.intercept(chain) : chain.proceed());
        installed.add(name);
    }

    Set<String> install() throws ReflectiveOperationException {
        Class<?> collection = notifications.getDeclaringClass();
        intercept("post", collection.getDeclaredMethod("postNotification",
                Ranking.class, StatusBarNotification.class), this::post);
        intercept("remove", collection.getDeclaredMethod("tryRemoveNotification", entry), chain -> {
            clear((String) key.get(chain.getArg(0)));
            return chain.proceed();
        });
        intercept("ranking", entry.getDeclaredMethod("setRanking", Ranking.class), this::updateRanking);
        installIcons();
        new KeyguardHook(this).install();
        enabled = true;
        return installed;
    }

    private void clear(String id) {
        pending.remove(id);
        retained.remove(id);
    }

    private Object updateRanking(Chain chain) throws Throwable {
        Ranking next = (Ranking) chain.getArg(0);
        boolean low = next.getImportance() == NotificationManager.IMPORTANCE_LOW;
        if (!low && pending.isEmpty() && retained.isEmpty()) {
            return chain.proceed();
        }
        Object item = chain.getThisObject();
        String id = (String) key.get(item);
        NotificationPolicy.Retained state = retained.get(id);
        if (state == null) {
            state = pending.get(id);
        }
        if (state != null) {
            if (!quiet(next, state.channel())) {
                clear(id);
            }
        } else if (low && next.getChannel() != null) {
            captureSource(item, id, next);
        }
        return chain.proceed();
    }

    private void captureSource(Object item, String id, Ranking next) throws ReflectiveOperationException {
        Ranking current = (Ranking) ranking.get(item);
        if (current == null || current.getImportance() < NotificationManager.IMPORTANCE_DEFAULT || !active(item)) {
            return;
        }
        StatusBarNotification old = (StatusBarNotification) sbn.get(item);
        String channel = next.getChannel().getId();
        NotificationPolicy.Retained change = NotificationPolicy.pending(source(old, current, null), channel);
        if (change != null && quiet(next, channel)) {
            pending.put(id, change);
        }
    }

    private Object post(Chain chain) throws Throwable {
        StatusBarNotification next = (StatusBarNotification) chain.getArg(1);
        String id = next.getKey();
        NotificationPolicy.Retained change = pending.remove(id);
        NotificationPolicy.Retained previous = retained.remove(id);
        Notification notification = next.getNotification();
        Ranking nextRanking = (Ranking) chain.getArg(0);
        if ((notification.flags & Notification.FLAG_ONLY_ALERT_ONCE) == 0
                || !quiet(nextRanking, notification.getChannelId()) || (boolean) silent.invoke(notification)) {
            return chain.proceed();
        }
        Map<?, ?> entries = (Map<?, ?>) notifications.get(chain.getThisObject());
        Object current = entries.get(id);
        NotificationPolicy.Retained state = null;
        if (current != null && active(current)) {
            StatusBarNotification old = (StatusBarNotification) sbn.get(current);
            if (change != null) {
                Notification original = old.getNotification();
                state = change.confirm(identity(original), original.getChannelId(),
                        identity(notification), notification.getChannelId());
            } else {
                NotificationPolicy.Source source = source(old, (Ranking) ranking.get(current), previous);
                state = NotificationPolicy.retain(source, previous, identity(notification), notification.getChannelId());
            }
        }
        Object result = chain.proceed();
        if (state != null && entries.get(id) == current && active(current)) {
            StatusBarNotification posted = (StatusBarNotification) sbn.get(current);
            if (posted.getNotification() == notification && ordinary(posted)) {
                retained.put(id, state);
            }
        }
        return result;
    }

    private NotificationPolicy.Source source(StatusBarNotification old, Ranking rank,
            NotificationPolicy.Retained previous) throws ReflectiveOperationException {
        Notification notification = old.getNotification();
        String channel = notification.getChannelId();
        if (previous != null && previous.channel().equals(channel)
                && previous.source().identity().equals(identity(notification))) {
            return previous.source();
        }
        if (channel == null || rank == null || rank.getChannel() == null
                || !channel.equals(rank.getChannel().getId())
                || rank.getImportance() < NotificationManager.IMPORTANCE_DEFAULT
                || !rank.matchesInterruptionFilter() || rank.isAmbient() || (boolean) silent.invoke(notification)
                || (rank.getSuppressedVisualEffects() & NotificationManager.Policy.SUPPRESSED_EFFECT_STATUS_BAR) != 0
                || !ordinary(old)) {
            return null;
        }
        boolean allowed = notification.visibility != Notification.VISIBILITY_SECRET
                && rank.getLockscreenVisibilityOverride() != Notification.VISIBILITY_SECRET
                && rank.getChannel().getLockscreenVisibility() != Notification.VISIBILITY_SECRET
                && Boolean.TRUE.equals(canShow.invoke(old));
        return new NotificationPolicy.Source(identity(notification), channel, allowed);
    }

    private static NotificationPolicy.Identity identity(Notification notification) {
        return new NotificationPolicy.Identity(notification.getGroup(), notification.getShortcutId(),
                (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0);
    }

    private boolean quiet(Ranking rank, String id) throws ReflectiveOperationException {
        NotificationChannel channel = rank.getChannel();
        if (id == null || channel == null || !id.equals(channel.getId())) {
            return false;
        }
        boolean configured = channel.hasUserSetImportance() || channel.hasUserSetSound()
                || ((int) lockedFields.invoke(channel) & USER_LOCKED_VIBRATION) != 0;
        return NotificationPolicy.quiet(rank.getImportance(), channel.getImportance(),
                channel.getSound() != null, channel.shouldVibrate(), configured,
                rank.matchesInterruptionFilter(), rank.isAmbient());
    }

    private boolean ordinary(StatusBarNotification value) throws IllegalAccessException {
        return value.isClearable() && !folded.getBoolean(value)
                && !focus.getBoolean(value) && !media.getBoolean(value);
    }

    private boolean active(Object item) throws IllegalAccessException {
        return cancellation.getInt(item) == -1
                && dismissal.get(item) instanceof Enum<?> state && state.name().equals("NOT_DISMISSED");
    }

    boolean hasRetained() {
        return !retained.isEmpty();
    }

    NotificationPolicy.Retained visible(Object item) throws ReflectiveOperationException {
        if (retained.isEmpty()) {
            return null;
        }
        NotificationPolicy.Retained state = retained.get(key.get(item));
        if (state == null || !state.source().keyguard() || !active(item)) {
            return null;
        }
        StatusBarNotification value = (StatusBarNotification) sbn.get(item);
        Notification notification = value.getNotification();
        Ranking rank = (Ranking) ranking.get(item);
        if (!state.channel().equals(notification.getChannelId()) || !ordinary(value)
                || (notification.flags & Notification.FLAG_ONLY_ALERT_ONCE) == 0
                || !state.source().identity().equals(identity(notification))
                || !quiet(rank, state.channel()) || notification.visibility == Notification.VISIBILITY_SECRET
                || rank.getLockscreenVisibilityOverride() == Notification.VISIBILITY_SECRET
                || rank.getChannel().getLockscreenVisibility() == Notification.VISIBILITY_SECRET
                || (rank.getSuppressedVisualEffects() & NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST) != 0) {
            return null;
        }
        return state;
    }

    private void installIcons() throws ReflectiveOperationException {
        Class<?> filter = type(NOTIFICATION + "icon.domain.interactor.NotificationIconsInteractor"
                + "$filteredNotifSet$1$$ExternalSyntheticLambda1");
        Class<?> model = type(NOTIFICATION + "shared.ActiveNotificationModel");
        Field iconKey = model.getField("key");
        Field silent = model.getField("isSilent");
        Field ambient = filter.getField("f$1");
        Field lowPriority = filter.getField("f$2");
        Field dismissed = filter.getField("f$3");
        Field replied = filter.getField("f$4");
        Field pulsing = filter.getField("f$5");
        Field promoted = filter.getField("f$6");
        intercept("statusIcon", filter.getDeclaredMethod("invoke", Object.class), chain -> {
            Object icon = chain.getArg(0);
            Object predicate = chain.getThisObject();
            if (retained.isEmpty() || !model.isInstance(icon) || !silent.getBoolean(icon)
                    || !retained.containsKey(iconKey.get(icon))
                    || !NotificationPolicy.statusBar(ambient.getBoolean(predicate), lowPriority.getBoolean(predicate),
                            dismissed.getBoolean(predicate), replied.getBoolean(predicate),
                            pulsing.getBoolean(predicate), (String) promoted.get(predicate))) {
                return chain.proceed();
            }
            lowPriority.setBoolean(predicate, true);
            try {
                return chain.proceed();
            } finally {
                lowPriority.setBoolean(predicate, false);
            }
        });
    }
}
