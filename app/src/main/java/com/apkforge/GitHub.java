package com.apkforge;

import android.util.Base64OutputStream;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** كل التعامل مع GitHub API في مكان واحد. */
class GitHub {

    static final String OWNER = "Pyr4mid";
    static final String REPO = "apkforge-builds";
    static final String WORKFLOW = "build-project.yml";
    static final long MAX_UPLOAD = 60L * 1024 * 1024;

    interface Progress {
        void onProgress(int percent);
    }

    private final String token;

    GitHub(String token) {
        this.token = token;
    }

    private HttpURLConnection open(String path, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com" + path).openConnection();
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", "APKForge");
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        return c;
    }

    private static String read(HttpURLConnection c) throws IOException {
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    /** التوكن شغال وعنده وصول للمستودع؟ */
    boolean checkAccess() {
        try {
            HttpURLConnection c = open("/repos/" + OWNER + "/" + REPO, "GET");
            int code = c.getResponseCode();
            read(c);
            return code == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /** رفع ملف المشروع كـcommit في uploads/<id>/project.zip */
    boolean upload(String buildId, File zip, Progress progress) throws IOException {
        String path = "/repos/" + OWNER + "/" + REPO + "/contents/uploads/" + buildId + "/project.zip";
        HttpURLConnection c = open(path, "PUT");
        c.setDoOutput(true);
        c.setChunkedStreamingMode(0);
        c.setRequestProperty("Content-Type", "application/json");

        OutputStream raw = new BufferedOutputStream(c.getOutputStream(), 64 * 1024);
        raw.write(("{\"message\":\"upload " + buildId + "\",\"branch\":\"main\",\"content\":\"")
                .getBytes(StandardCharsets.UTF_8));
        Base64OutputStream b64 = new Base64OutputStream(raw, android.util.Base64.NO_WRAP);

        long total = Math.max(1, zip.length());
        long done = 0;
        int lastPct = -10;
        try (InputStream in = new BufferedInputStream(new FileInputStream(zip))) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                b64.write(buf, 0, n);
                done += n;
                int pct = (int) (done * 100 / total);
                if (pct >= lastPct + 5) {
                    lastPct = pct;
                    if (progress != null) progress.onProgress(pct);
                }
            }
        }
        b64.flush();
        raw.write("\"}".getBytes(StandardCharsets.UTF_8));
        raw.flush();
        raw.close();

        int code = c.getResponseCode();
        read(c);
        return code == 200 || code == 201;
    }

    boolean dispatch(String buildId, String versionName) throws IOException {
        String path = "/repos/" + OWNER + "/" + REPO + "/actions/workflows/" + WORKFLOW + "/dispatches";
        HttpURLConnection c = open(path, "POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        String body = "{\"ref\":\"main\",\"inputs\":{\"build_id\":\"" + buildId
                + "\",\"version_name\":\"" + versionName + "\"}}";
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int code = c.getResponseCode();
        read(c);
        return code == 204;
    }

    /** أحدث run اتعمل لبناء معيّن. */
    JSONObject findRun(String buildId) throws Exception {
        HttpURLConnection c = open("/repos/" + OWNER + "/" + REPO
                + "/actions/runs?event=workflow_dispatch&per_page=30", "GET");
        String body = read(c);
        JSONArray arr = new JSONObject(body).optJSONArray("workflow_runs");
        String want = "build-" + buildId;
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject r = arr.getJSONObject(i);
            if (want.equals(r.optString("name")) || want.equals(r.optString("display_title"))) return r;
        }
        return null;
    }

    JSONObject release(String tag) throws Exception {
        HttpURLConnection c = open("/repos/" + OWNER + "/" + REPO + "/releases/tags/" + tag, "GET");
        if (c.getResponseCode() != 200) {
            read(c);
            return null;
        }
        return new JSONObject(read(c));
    }

    static JSONObject asset(JSONObject release, String name) {
        if (release == null) return null;
        JSONArray assets = release.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a != null && name.equals(a.optString("name"))) return a;
        }
        return null;
    }

    private HttpURLConnection assetConnection(JSONObject asset) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(asset.optString("url")).openConnection();
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/octet-stream");
        c.setRequestProperty("User-Agent", "APKForge");
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        return c;
    }

    void download(JSONObject asset, File out) throws IOException {
        HttpURLConnection c = assetConnection(asset);
        try (InputStream in = c.getInputStream();
             OutputStream o = new BufferedOutputStream(new FileOutputStream(out))) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        }
    }

    void downloadTo(JSONObject asset, OutputStream out) throws IOException {
        HttpURLConnection c = assetConnection(asset);
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
    }

    String text(JSONObject asset) throws IOException {
        HttpURLConnection c = assetConnection(asset);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bo.size() < 300000) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
