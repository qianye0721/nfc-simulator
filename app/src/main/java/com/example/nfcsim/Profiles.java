package com.example.nfcsim;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 已保存的 NFC 列表：存取、排序、使用记录。 */
public class Profiles {

    public static class Profile {
        public String name, pkg, link;
        public boolean pinned;
        public int useCount;
        public long lastUsed;

        public Profile(String name, String pkg, String link) {
            this.name = name;
            this.pkg = pkg;
            this.link = link;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("nfc_sim", Context.MODE_PRIVATE);
    }

    public static List<Profile> load(Context context) {
        List<Profile> list = new ArrayList<>();
        String json = prefs(context).getString("profiles", "[]");
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                Profile p = new Profile(o.optString("name"),
                        o.optString("pkg"), o.optString("link"));
                p.pinned = o.optBoolean("pinned", false);
                p.useCount = o.optInt("useCount", 0);
                p.lastUsed = o.optLong("lastUsed", 0);
                list.add(p);
            }
        } catch (JSONException ignored) {
        }
        sort(list);
        return list;
    }

    public static void save(Context context, List<Profile> list) {
        sort(list);
        prefs(context).edit()
                .putString("profiles", toJson(list).toString()).apply();
    }

    public static JSONArray toJson(List<Profile> list) {
        JSONArray array = new JSONArray();
        try {
            for (Profile p : list) {
                JSONObject o = new JSONObject();
                o.put("name", p.name);
                o.put("pkg", p.pkg);
                o.put("link", p.link);
                o.put("pinned", p.pinned);
                o.put("useCount", p.useCount);
                o.put("lastUsed", p.lastUsed);
                array.put(o);
            }
        } catch (JSONException ignored) {
        }
        return array;
    }

    /** 置顶优先，其次使用次数多、最近用过的排前面。 */
    public static void sort(List<Profile> list) {
        Collections.sort(list, (a, b) -> {
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            if (a.useCount != b.useCount) {
                return Integer.compare(b.useCount, a.useCount);
            }
            return Long.compare(b.lastUsed, a.lastUsed);
        });
    }

    /** 记录一次使用（主界面和桌面快捷方式都会调用）。 */
    public static void recordUse(Context context, String pkg, String link) {
        List<Profile> list = load(context);
        for (Profile p : list) {
            if (p.pkg.equals(pkg) && p.link.equals(link)) {
                p.useCount++;
                p.lastUsed = System.currentTimeMillis();
                save(context, list);
                return;
            }
        }
    }
}
