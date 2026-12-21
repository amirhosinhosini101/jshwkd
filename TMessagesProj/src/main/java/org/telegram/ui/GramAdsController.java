package org.telegram.ui;

import android.graphics.Color;
import android.os.SystemClock;
import android.util.SparseArray;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashSet;

/**
 * Loads pinned ads for the chat list from the Gitbin server (gramads.list)
 * and reports views / clicks (gramads.event) so a panel can show statistics.
 * Everything is styled by the server: colors, badge text, link.
 */
public class GramAdsController {

    public static class Ad {
        public long id;
        public int rev;
        public String signature = "";
        public String title = "";
        public String description = "";
        public String avatarUrl = "";
        public String badgeText = "";
        public String link = "";
        public int badgeColor = 0xFF22C55E;
        public int badgeTextColor = Color.WHITE;
        public int bgColor;     // 0 = theme default
        public int titleColor;  // 0 = theme default
        public int descColor;   // 0 = theme default
    }

    private interface Callback {
        void done(JSONObject json);
    }

    private static final SparseArray<GramAdsController> instances = new SparseArray<>();

    public static GramAdsController getInstance(int account) {
        GramAdsController c = instances.get(account);
        if (c == null) {
            c = new GramAdsController(account);
            instances.put(account, c);
        }
        return c;
    }

    private final int account;
    private ArrayList<Ad> ads = new ArrayList<>();
    private String adsSignature = "";
    private boolean loading;
    private long lastLoad;
    private long ttlMs = 5 * 60 * 1000L;
    private final HashSet<Long> viewed = new HashSet<>();

    private GramAdsController(int account) {
        this.account = account;
    }

    /** Current ads (may be empty while loading). Triggers a refresh when the cache is stale. */
    public ArrayList<Ad> getAds() {
        ensureLoaded();
        return ads;
    }

    private void ensureLoaded() {
        if (loading) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastLoad != 0 && now - lastLoad < ttlMs) {
            return;
        }
        loading = true;
        lastLoad = now;
        send("gramads.list", new JSONObject(), json -> {
            loading = false;
            if (json == null || !json.optBoolean("ok", false)) {
                // retry in a minute instead of hammering the server
                lastLoad = SystemClock.elapsedRealtime() - ttlMs + 60 * 1000L;
                return;
            }
            ttlMs = Math.max(60, json.optLong("ttl", 300)) * 1000L;
            lastLoad = SystemClock.elapsedRealtime();
            ArrayList<Ad> list = new ArrayList<>();
            StringBuilder sig = new StringBuilder();
            JSONArray arr = json.optJSONArray("ads");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    Ad ad = new Ad();
                    ad.id = o.optLong("id", 0);
                    if (ad.id <= 0) {
                        continue;
                    }
                    ad.rev = o.optInt("rev", 1);
                    ad.title = o.optString("title", "");
                    ad.description = o.optString("description", "");
                    ad.avatarUrl = o.optString("avatar", "");
                    ad.badgeText = o.optString("badge", "");
                    ad.link = o.optString("link", "");
                    ad.badgeColor = color(o.optString("badge_color", ""), 0xFF22C55E);
                    ad.badgeTextColor = color(o.optString("badge_text_color", ""), Color.WHITE);
                    ad.bgColor = color(o.optString("bg_color", ""), 0);
                    ad.titleColor = color(o.optString("title_color", ""), 0);
                    ad.descColor = color(o.optString("desc_color", ""), 0);
                    ad.signature = ad.id + "|" + ad.rev + "|" + ad.title + "|" + ad.description + "|" + ad.avatarUrl + "|" + ad.badgeText
                            + "|" + ad.badgeColor + "|" + ad.badgeTextColor + "|" + ad.bgColor + "|" + ad.titleColor + "|" + ad.descColor;
                    sig.append(ad.signature).append(';');
                    list.add(ad);
                }
            }
            boolean changed = !sig.toString().equals(adsSignature);
            adsSignature = sig.toString();
            ads = list;
            if (changed) {
                NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.dialogsNeedReload);
            }
        });
    }

    private static int color(String s, int def) {
        if (s == null || s.isEmpty()) {
            return def;
        }
        try {
            return Color.parseColor(s);
        } catch (Exception e) {
            return def;
        }
    }

    /** Counts one view per ad per session (the server also de-duplicates per user per day). */
    public void trackView(Ad ad) {
        if (ad == null || !viewed.add(ad.id)) {
            return;
        }
        final long id = ad.id;
        sendEvent(id, "view", json -> {
            if (json == null) {
                viewed.remove(id);
            }
        });
    }

    public void trackClick(Ad ad) {
        if (ad == null) {
            return;
        }
        sendEvent(ad.id, "click", null);
    }

    private void sendEvent(long adId, String type, Callback cb) {
        JSONObject p = new JSONObject();
        try {
            JSONArray events = new JSONArray();
            JSONObject e = new JSONObject();
            e.put("ad_id", adId);
            e.put("type", type);
            events.put(e);
            p.put("events", events);
        } catch (Exception ignore) {
        }
        send("gramads.event", p, cb);
    }

    private void send(String method, JSONObject params, Callback cb) {
        GramShopActivity.CustomRequest req = new GramShopActivity.CustomRequest();
        req.custom_method = method;
        req.params = new TLRPC.TL_dataJSON();
        req.params.data = params.toString();
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (error != null || !(response instanceof TLRPC.TL_dataJSON)) {
                if (cb != null) {
                    cb.done(null);
                }
                return;
            }
            JSONObject json = null;
            try {
                json = new JSONObject(((TLRPC.TL_dataJSON) response).data);
            } catch (Exception ignore) {
            }
            if (cb != null) {
                cb.done(json);
            }
        }));
    }
}
