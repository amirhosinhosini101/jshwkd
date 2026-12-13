package org.telegram.messenger;

import android.os.SystemClock;

import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ChatThemeBottomSheet;

import java.util.ArrayList;
import java.util.HashSet;

/**
 * Downloads the pattern (doodle) files of all server chat themes in the background,
 * so every theme already has its own background pattern when it is selected.
 */
public class ThemePatternPreloader implements NotificationCenter.NotificationCenterDelegate {

    private static ThemePatternPreloader instance;
    private static final HashSet<Long> requested = new HashSet<>();
    private static long lastListRequest;

    public static void register() {
        try {
            if (instance != null) {
                return;
            }
            instance = new ThemePatternPreloader();
            NotificationCenter.getGlobalInstance().addObserver(instance, NotificationCenter.emojiPreviewThemesChanged);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        preload();
    }

    public static void preload() {
        try {
            int account = UserConfig.selectedAccount;
            if (!UserConfig.getInstance(account).isClientActivated()) {
                return;
            }
            ArrayList<ChatThemeBottomSheet.ChatThemeItem> items = MediaDataController.getInstance(account).defaultEmojiThemes;
            if (items == null || items.isEmpty()) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastListRequest > 60000) {
                    lastListRequest = now;
                    Theme.loadRemoteThemes(account, true);
                }
                return;
            }
            for (int i = 0; i < items.size(); i++) {
                ChatThemeBottomSheet.ChatThemeItem item = items.get(i);
                if (item == null || item.chatTheme == null) {
                    continue;
                }
                for (int index = 0; index < 4; index++) {
                    TLRPC.TL_theme theme;
                    try {
                        theme = item.chatTheme.getTlTheme(index);
                    } catch (Throwable ignore) {
                        break;
                    }
                    if (theme == null || theme.settings == null) {
                        continue;
                    }
                    for (int s = 0; s < theme.settings.size(); s++) {
                        TLRPC.ThemeSettings settings = theme.settings.get(s);
                        if (settings == null || settings.wallpaper == null || settings.wallpaper.document == null) {
                            continue;
                        }
                        TLRPC.Document document = settings.wallpaper.document;
                        if (!requested.add(document.id)) {
                            continue;
                        }
                        FileLoader.getInstance(account).loadFile(document, settings.wallpaper, FileLoader.PRIORITY_LOW, 1);
                    }
                }
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }
}
