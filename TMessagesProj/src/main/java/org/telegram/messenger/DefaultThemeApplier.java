package org.telegram.messenger;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ChatThemeBottomSheet;

import java.util.ArrayList;

/**
 * Applies the diamond (💎) color theme once, the first time the server theme list is loaded,
 * but only if the user is still on the untouched default theme.
 */
public class DefaultThemeApplier implements NotificationCenter.NotificationCenterDelegate {

    private static final String PREFS = "app_defaults";
    private static final String KEY_DONE = "diamond_theme_done";
    private static final String DIAMOND = "\uD83D\uDC8E";
    private static DefaultThemeApplier instance;

    public static void register() {
        try {
            if (instance != null || isDone()) {
                return;
            }
            instance = new DefaultThemeApplier();
            NotificationCenter.getGlobalInstance().addObserver(instance, NotificationCenter.emojiPreviewThemesChanged);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static boolean isDone() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false);
    }

    private static void markDone() {
        ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, true).apply();
        if (instance != null) {
            NotificationCenter.getGlobalInstance().removeObserver(instance, NotificationCenter.emojiPreviewThemesChanged);
            instance = null;
        }
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id != NotificationCenter.emojiPreviewThemesChanged) {
            return;
        }
        try {
            ArrayList<ChatThemeBottomSheet.ChatThemeItem> items = MediaDataController.getInstance(UserConfig.selectedAccount).defaultEmojiThemes;
            if (items == null || items.isEmpty()) {
                return;
            }
            // the user already picked another theme: never override it
            Theme.ThemeInfo active = Theme.getActiveTheme();
            if (active == null || !"Blue".equals(active.getKey()) || active.currentAccentId != Theme.DEFALT_THEME_ACCENT_ID) {
                markDone();
                return;
            }
            int themeIndex = !Theme.isCurrentThemeDay() ? 2 : 0;
            for (int i = 0; i < items.size(); i++) {
                ChatThemeBottomSheet.ChatThemeItem item = items.get(i);
                if (item == null || item.chatTheme == null || !DIAMOND.equals(item.chatTheme.getEmoticonOrSlug())) {
                    continue;
                }
                Theme.ThemeInfo info = item.chatTheme.getThemeInfo(themeIndex);
                int accentId = -1;
                if (info == null) {
                    TLRPC.TL_theme theme = item.chatTheme.getTlTheme(themeIndex);
                    if (theme == null) {
                        return;
                    }
                    int settingsIndex = item.chatTheme.getSettingsIndex(themeIndex);
                    String key = Theme.getBaseThemeKey(theme.settings.get(settingsIndex));
                    info = Theme.getTheme(key);
                    if (info != null) {
                        Theme.ThemeAccent accent = info.accentsByThemeId.get(theme.id);
                        if (accent == null) {
                            accent = info.createNewAccent(theme, UserConfig.selectedAccount);
                        }
                        accentId = accent.id;
                        info.setCurrentAccentId(accentId);
                    }
                }
                if (info == null) {
                    return;
                }
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needSetDayNightTheme, info, false, null, accentId);
                SharedPreferences.Editor editor = ApplicationLoader.applicationContext.getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit();
                editor.putString(info.isDark() ? "lastDarkTheme" : "lastDayTheme", info.getKey());
                editor.commit();
                markDone();
                return;
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }
}
