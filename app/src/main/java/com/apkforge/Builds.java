package com.apkforge;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** كل الشاشات عربي RTL مهما كانت لغة التليفون. */
class ArActivity extends AppCompatActivity {
    @Override
    protected void attachBaseContext(Context base) {
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        Locale ar = new Locale("ar", "EG");
        cfg.setLocale(ar);
        cfg.setLayoutDirection(ar);
        super.attachBaseContext(base.createConfigurationContext(cfg));
    }

    @Override
    public void onContentChanged() {
        super.onContentChanged();
        getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
    }
}

/** عملية بناء واحدة. */
class Build {
    String id = "";
    String project = "";
    String state = "queued";
    long startedAt = 0;
    String apkUrl = "";
    String runUrl = "";

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("project", project);
        o.put("state", state);
        o.put("startedAt", startedAt);
        o.put("apkUrl", apkUrl);
        o.put("runUrl", runUrl);
        return o;
    }

    static Build from(JSONObject o) {
        Build b = new Build();
        b.id = o.optString("id");
        b.project = o.optString("project");
        b.state = o.optString("state", "queued");
        b.startedAt = o.optLong("startedAt");
        b.apkUrl = o.optString("apkUrl");
        b.runUrl = o.optString("runUrl");
        return b;
    }
}

/** التوكن وسجل البناء في تخزين التطبيق الخاص. */
class Store {
    private static final String PREFS = "apkforge";

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String token(Context c) {
        return prefs(c).getString("token", "");
    }

    static void setToken(Context c, String token) {
        prefs(c).edit().putString("token", token).apply();
    }

    static void clearToken(Context c) {
        prefs(c).edit().remove("token").apply();
    }

    static List<Build> builds(Context c) {
        List<Build> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs(c).getString("builds", "[]"));
            for (int i = 0; i < arr.length(); i++) out.add(Build.from(arr.getJSONObject(i)));
        } catch (Exception ignored) {
        }
        return out;
    }

    static void saveBuilds(Context c, List<Build> list) {
        JSONArray arr = new JSONArray();
        for (Build b : list) {
            try {
                arr.put(b.toJson());
            } catch (JSONException ignored) {
            }
        }
        prefs(c).edit().putString("builds", arr.toString()).apply();
    }

    static void upsert(Context c, Build b) {
        List<Build> list = builds(c);
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(b.id)) {
                list.set(i, b);
                found = true;
                break;
            }
        }
        if (!found) list.add(0, b);
        saveBuilds(c, list);
    }

    static Build find(Context c, String id) {
        for (Build b : builds(c)) if (b.id.equals(id)) return b;
        return null;
    }
}

class Fmt {
    static String size(long bytes) {
        if (bytes < 1024) return bytes + " بايت";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f ك.ب", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f م.ب", mb);
        return String.format(Locale.US, "%.2f ج.ب", mb / 1024.0);
    }

    static String date(long ms) {
        if (ms <= 0) return "-";
        return new SimpleDateFormat("d MMMM yyyy", new Locale("ar", "EG")).format(new Date(ms));
    }

    static String clock(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
