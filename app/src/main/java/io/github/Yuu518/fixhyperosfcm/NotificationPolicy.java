package io.github.Yuu518.fixhyperosfcm;

final class NotificationPolicy {
    private static final int IMPORTANCE_LOW = 2;
    private static final int AWAKE = 2;
    private static final int SCREEN_ON = 2;

    record Identity(String group, String shortcut, boolean summary) {
    }

    record Source(Identity identity, String channel, boolean keyguard) {
    }

    record Retained(Source source, String channel) {
        Retained confirm(Identity current, String currentChannel, Identity next, String nextChannel) {
            return source.channel().equals(currentChannel) && source.identity().equals(current)
                    && channel.equals(nextChannel) && source.identity().equals(next) ? this : null;
        }
    }

    private NotificationPolicy() {
    }

    static boolean quiet(int importance, int channelImportance, boolean hasSound, boolean vibrates,
            boolean userConfigured, boolean allowed, boolean ambient) {
        return importance == IMPORTANCE_LOW && channelImportance == IMPORTANCE_LOW && !hasSound && !vibrates
                && !userConfigured && allowed && !ambient;
    }

    static Retained pending(Source source, String channel) {
        if (source == null || source.channel() == null || channel == null || source.channel().equals(channel)) {
            return null;
        }
        return new Retained(source, channel);
    }

    static Retained retain(Source source, Retained previous, Identity identity, String channel) {
        if (source == null || !source.identity().equals(identity)
                || previous != null && !previous.channel().equals(channel)) {
            return null;
        }
        return pending(source, channel);
    }

    static boolean ready(boolean alerted, boolean seen, boolean hasSummary, boolean summaryAlerted) {
        return alerted && !seen && (!hasSummary || summaryAlerted);
    }

    static boolean statusBar(boolean ambient, boolean lowPriority, boolean dismissed,
            boolean replied, boolean pulsing, String promotedKey) {
        return !ambient && !lowPriority && !dismissed && !replied && pulsing && promotedKey == null;
    }

    static boolean awake(int wakefulness, int screen, boolean dozing, boolean pulsing,
            float dozeAmount) {
        return wakefulness == AWAKE && screen == SCREEN_ON && !dozing && !pulsing && dozeAmount == 0f;
    }

    static boolean keyguardAllowed(boolean channelAllowed, Boolean appSetting,
            Boolean sourceSetting, Boolean channelSetting) {
        if (Boolean.FALSE.equals(appSetting) || Boolean.FALSE.equals(sourceSetting)
                || Boolean.FALSE.equals(channelSetting)) {
            return false;
        }
        return channelAllowed || (Boolean.TRUE.equals(sourceSetting) && channelSetting == null);
    }
}
