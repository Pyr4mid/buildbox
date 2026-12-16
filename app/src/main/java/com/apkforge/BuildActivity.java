package com.apkforge;

import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.button.MaterialButton;

import org.json.JSONObject;

import java.io.OutputStream;

public class BuildActivity extends ArActivity {

    private static final long TIMEOUT_MS = 25 * 60 * 1000L;

    private String buildId;
    private Build build;
    private TextView stateText, elapsedText, logText, projectText;
    private View bar, logBox;
    private MaterialButton downloadBtn, copyBtn, openBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private JSONObject apkAsset = null;
    private String runUrl = "";
    private boolean stopped = false;
    private boolean finished = false;
    private long startedAt;
    private AlertDialog busyDialog;

    private ActivityResultLauncher<Intent> saveApk;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_build);

        stateText = findViewById(R.id.stateText);
        elapsedText = findViewById(R.id.elapsedText);
        logText = findViewById(R.id.logText);
        projectText = findViewById(R.id.projectText);
        bar = findViewById(R.id.bar);
        logBox = findViewById(R.id.logBox);
        downloadBtn = findViewById(R.id.downloadBtn);
        copyBtn = findViewById(R.id.copyBtn);
        openBtn = findViewById(R.id.openBtn);

        buildId = getIntent().getStringExtra("id");
        build = buildId == null ? null : Store.find(this, buildId);
        if (build == null) {
            Toast.makeText(this, R.string.build_failed, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        startedAt = build.startedAt == 0 ? System.currentTimeMillis() : build.startedAt;
        projectText.setText(build.project.isEmpty() ? buildId : build.project);
        if (!build.apkUrl.isEmpty()) runUrl = build.runUrl;

        findViewById(R.id.backBtn).setOnClickListener(v -> finish());
        copyBtn.setOnClickListener(v -> copyRunLink());
        openBtn.setOnClickListener(v -> openRun());
        downloadBtn.setOnClickListener(v -> startSave());

        saveApk = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK && r.getData() != null && r.getData().getData() != null) {
                saveInto(r.getData().getData());
            }
        });

        if ("success".equals(build.state) || "failed".equals(build.state)) {
            applyState(build.state, "");
        } else {
            applyState("queued", "");
            handler.postDelayed(poll, 1500);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopped = true;
        handler.removeCallbacksAndMessages(null);
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (stopped || finished) return;
            if (System.currentTimeMillis() - startedAt > TIMEOUT_MS) {
                finished = true;
                stateText.setText(R.string.timeout_msg);
                stateText.setTextColor(0xFFD92D20);
                bar.setVisibility(View.GONE);
                openBtn.setVisibility(View.VISIBLE);
                return;
            }
            new Thread(() -> {
                String state = null;
                String log = "";
                JSONObject apk = null;
                String url = "";
                try {
                    GitHub gh = new GitHub(Store.token(BuildActivity.this));
                    JSONObject run = gh.findRun(buildId);
                    if (run == null) {
                        state = "queued";
                    } else {
                        url = run.optString("html_url", "");
                        String status = run.optString("status", "");
                        if ("completed".equals(status)) {
                            JSONObject rel = gh.release("build-" + buildId);
                            JSONObject a = GitHub.asset(rel, "app-" + buildId + ".apk");
                            if (a != null) {
                                apk = a;
                                state = "success";
                            } else {
                                JSONObject logAsset = GitHub.asset(rel, "build-log.txt");
                                if (logAsset != null) {
                                    try {
                                        log = gh.text(logAsset);
                                    } catch (Exception ignored) {
                                    }
                                }
                                state = logAsset != null || rel != null ? "failed" : "running";
                            }
                        } else if ("in_progress".equals(status)) {
                            state = "running";
                        } else {
                            state = "queued";
                        }
                    }
                } catch (Exception e) {
                    state = null;
                }
                final String s = state;
                final String l = log;
                final JSONObject a = apk;
                final String u = url;
                runOnUiThread(() -> {
                    if (stopped) return;
                    if (s == null) {
                        elapsedText.setText(R.string.network_error);
                    } else {
                        if (u != null && !u.isEmpty()) runUrl = u;
                        applyState(s, l);
                        if (!"success".equals(s) && !"failed".equals(s)) {
                            handler.postDelayed(poll, 5000);
                        }
                    }
                });
            }).start();
        }
    };

    private void applyState(String state, String log) {
        elapsedText.setText(getString(R.string.elapsed) + " " + Fmt.clock(System.currentTimeMillis() - startedAt));
        if ("success".equals(state)) {
            finished = true;
            bar.setVisibility(View.GONE);
            stateText.setText(R.string.state_success);
            stateText.setTextColor(0xFF067647);
            downloadBtn.setVisibility(View.VISIBLE);
            openBtn.setVisibility(View.VISIBLE);
            if (build != null) {
                build.state = "success";
                Store.upsert(this, build);
            }
            if (apkAsset == null) loadApkAsset();
        } else if ("failed".equals(state)) {
            finished = true;
            bar.setVisibility(View.GONE);
            stateText.setText(R.string.build_failed);
            stateText.setTextColor(0xFFD92D20);
            openBtn.setVisibility(View.VISIBLE);
            logBox.setVisibility(View.VISIBLE);
            logText.setText(log == null || log.isEmpty() ? getString(R.string.build_failed) : log);
            if (build != null) {
                build.state = "failed";
                Store.upsert(this, build);
            }
        } else if ("running".equals(state)) {
            bar.setVisibility(View.VISIBLE);
            stateText.setText(R.string.state_running);
            stateText.setTextColor(0xFFC2410C);
            if (build != null && !"running".equals(build.state)) {
                build.state = "running";
                Store.upsert(this, build);
            }
        } else {
            bar.setVisibility(View.VISIBLE);
            stateText.setText(R.string.state_queued);
            stateText.setTextColor(0xFF6B6259);
        }
    }

    private void loadApkAsset() {
        new Thread(() -> {
            try {
                GitHub gh = new GitHub(Store.token(this));
                JSONObject rel = gh.release("build-" + buildId);
                JSONObject a = GitHub.asset(rel, "app-" + buildId + ".apk");
                runOnUiThread(() -> apkAsset = a);
            } catch (Exception ignored) {
            }
        }).start();
    }

    private void copyRunLink() {
        String link = runUrl.isEmpty()
                ? "https://github.com/" + GitHub.OWNER + "/" + GitHub.REPO + "/actions"
                : runUrl;
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("build", link));
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
    }

    private void openRun() {
        String link = runUrl.isEmpty()
                ? "https://github.com/" + GitHub.OWNER + "/" + GitHub.REPO + "/actions"
                : runUrl;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
        } catch (Exception ignored) {
        }
    }

    private void startSave() {
        String name = (build.project.isEmpty() ? "app" : build.project) + "-" + buildId + ".apk";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/vnd.android.package-archive");
        i.putExtra(Intent.EXTRA_TITLE, name);
        try {
            saveApk.launch(i);
        } catch (Exception e) {
            Toast.makeText(this, R.string.save_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void saveInto(Uri target) {
        if (apkAsset == null) {
            loadApkAsset();
            Toast.makeText(this, R.string.retry, Toast.LENGTH_SHORT).show();
            return;
        }
        busyDialog = new AlertDialog.Builder(this).setMessage(R.string.saving).setCancelable(false).create();
        busyDialog.show();
        final JSONObject asset = apkAsset;
        new Thread(() -> {
            String error = null;
            try (OutputStream out = getContentResolver().openOutputStream(target)) {
                if (out == null) throw new Exception("stream");
                new GitHub(Store.token(this)).downloadTo(asset, out);
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            final String err = error;
            runOnUiThread(() -> {
                if (busyDialog != null) busyDialog.dismiss();
                Toast.makeText(this, err == null ? R.string.saved : R.string.save_failed, Toast.LENGTH_LONG).show();
            });
        }).start();
    }
}
