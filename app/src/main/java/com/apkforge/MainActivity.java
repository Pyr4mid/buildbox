package com.apkforge;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends ArActivity {

    private MaterialCardView setupCard, buildCard;
    private TextInputEditText tokenInput;
    private MaterialButton saveTokenBtn, pickZipBtn, startBuildBtn, settingsBtn;
    private TextView zipName;
    private View emptyState;
    private RecyclerView list;
    private View busy;

    private Uri zipUri = null;
    private String zipLabel = "";
    private final List<Build> builds = new ArrayList<>();
    private Adapter adapter;
    private ActivityResultLauncher<Intent> pickZip;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        setupCard = findViewById(R.id.setupCard);
        buildCard = findViewById(R.id.buildCard);
        tokenInput = findViewById(R.id.tokenInput);
        saveTokenBtn = findViewById(R.id.saveTokenBtn);
        pickZipBtn = findViewById(R.id.pickZipBtn);
        startBuildBtn = findViewById(R.id.startBuildBtn);
        settingsBtn = findViewById(R.id.settingsBtn);
        zipName = findViewById(R.id.zipName);
        emptyState = findViewById(R.id.emptyState);
        list = findViewById(R.id.list);
        busy = findViewById(R.id.busy);

        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);

        pickZip = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
            if (r.getResultCode() == RESULT_OK && r.getData() != null && r.getData().getData() != null) {
                Uri u = r.getData().getData();
                long size = sizeOf(u);
                if (size > GitHub.MAX_UPLOAD) {
                    Toast.makeText(this, getString(R.string.too_big, (int) (GitHub.MAX_UPLOAD / (1024 * 1024))), Toast.LENGTH_LONG).show();
                    return;
                }
                if (!looksLikeZip(u)) {
                    Toast.makeText(this, R.string.not_zip, Toast.LENGTH_LONG).show();
                    return;
                }
                zipUri = u;
                zipLabel = displayName(u);
                zipName.setText(zipLabel + " • " + Fmt.size(size));
                pickZipBtn.setText(R.string.pick_zip);
            }
        });

        pickZipBtn.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/zip", "application/x-zip-compressed", "application/octet-stream"});
            pickZip.launch(i);
        });

        startBuildBtn.setOnClickListener(v -> startBuild());
        saveTokenBtn.setOnClickListener(v -> saveToken());
        settingsBtn.setOnClickListener(v -> {
            tokenInput.setText("");
            setupCard.setVisibility(View.VISIBLE);
            buildCard.setVisibility(View.GONE);
        });

        if (Store.token(this).isEmpty()) showSetup(true);
        else showSetup(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        reloadBuilds();
    }

    private void showSetup(boolean setup) {
        setupCard.setVisibility(setup ? View.VISIBLE : View.GONE);
        buildCard.setVisibility(setup ? View.GONE : View.VISIBLE);
        settingsBtn.setVisibility(setup ? View.GONE : View.VISIBLE);
    }

    private void reloadBuilds() {
        builds.clear();
        builds.addAll(Store.builds(this));
        adapter.notifyDataSetChanged();
        emptyState.setVisibility(builds.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void saveToken() {
        String t = tokenInput.getText() == null ? "" : tokenInput.getText().toString().trim();
        if (t.isEmpty()) {
            Toast.makeText(this, R.string.token_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        busy(true);
        new Thread(() -> {
            boolean ok = new GitHub(t).checkAccess();
            runOnUiThread(() -> {
                busy(false);
                if (ok) {
                    Store.setToken(this, t);
                    showSetup(false);
                    Toast.makeText(this, R.string.token_ok, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, R.string.token_bad, Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private void busy(boolean on) {
        busy.setVisibility(on ? View.VISIBLE : View.GONE);
        saveTokenBtn.setEnabled(!on);
        startBuildBtn.setEnabled(!on);
    }

    private void startBuild() {
        if (zipUri == null) {
            Toast.makeText(this, R.string.no_zip, Toast.LENGTH_SHORT).show();
            return;
        }
        final String buildId = "b" + (System.currentTimeMillis() / 1000);
        final String project = zipLabel.replaceAll("\\.zip$", "");
        busy(true);
        startBuildBtn.setText(getString(R.string.uploading, 0));
        final Uri uri = zipUri;

        new Thread(() -> {
            String error = null;
            final File cached = new File(getCacheDir(), "upload-" + buildId + ".zip");
            try {
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(cached)) {
                    if (in == null) throw new Exception("stream");
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                GitHub gh = new GitHub(Store.token(this));
                boolean up = gh.upload(buildId, cached, pct -> runOnUiThread(() ->
                        startBuildBtn.setText(getString(R.string.uploading, pct))));
                if (!up) throw new Exception("upload");
                runOnUiThread(() -> startBuildBtn.setText(R.string.dispatching));
                if (!gh.dispatch(buildId, "1.0")) throw new Exception("dispatch");
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            final String err = error;
            runOnUiThread(() -> {
                busy(false);
                startBuildBtn.setText(R.string.start_build);
                if (cached != null) cached.delete();
                if (err != null) {
                    Toast.makeText(this, R.string.upload_failed, Toast.LENGTH_LONG).show();
                    return;
                }
                Build b = new Build();
                b.id = buildId;
                b.project = project;
                b.state = "queued";
                b.startedAt = System.currentTimeMillis();
                Store.upsert(this, b);
                zipUri = null;
                zipName.setText("");
                reloadBuilds();
                Intent i = new Intent(this, BuildActivity.class);
                i.putExtra("id", buildId);
                startActivity(i);
            });
        }).start();
    }

    private boolean looksLikeZip(Uri u) {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) return false;
            byte[] b = new byte[4];
            int n = in.read(b);
            return n == 4 && b[0] == 'P' && b[1] == 'K';
        } catch (Exception e) {
            return false;
        }
    }

    private long sizeOf(Uri u) {
        try (android.database.Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (i >= 0 && !c.isNull(i)) return c.getLong(i);
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    private String displayName(Uri u) {
        try (android.database.Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String s = c.getString(i);
                    if (s != null) return s;
                }
            }
        } catch (Exception ignored) {
        }
        return "project.zip";
    }

    static int stateLabel(String state) {
        switch (state) {
            case "success": return R.string.state_success;
            case "failed": return R.string.state_failed;
            case "running": return R.string.state_running;
            default: return R.string.state_queued;
        }
    }

    static int stateColor(String state) {
        switch (state) {
            case "success": return 0xFF067647;
            case "failed": return 0xFFD92D20;
            case "running": return 0xFFC2410C;
            default: return 0xFF6B6259;
        }
    }

    class Adapter extends RecyclerView.Adapter<Adapter.VH> {

        class VH extends RecyclerView.ViewHolder {
            TextView name, meta, state;

            VH(MaterialCardView c) {
                super(c);
                name = c.findViewById(R.id.bName);
                meta = c.findViewById(R.id.bMeta);
                state = c.findViewById(R.id.bState);
            }
        }

        @Override
        public VH onCreateViewHolder(android.view.ViewGroup parent, int viewType) {
            MaterialCardView c = (MaterialCardView) getLayoutInflater().inflate(R.layout.item_build, parent, false);
            return new VH(c);
        }

        @Override
        public void onBindViewHolder(VH h, int position) {
            Build b = builds.get(position);
            h.name.setText(b.project.isEmpty() ? b.id : b.project);
            h.meta.setText(Fmt.date(b.startedAt));
            h.state.setText(stateLabel(b.state));
            h.state.setTextColor(stateColor(b.state));
            h.itemView.setOnClickListener(v -> {
                Intent i = new Intent(MainActivity.this, BuildActivity.class);
                i.putExtra("id", b.id);
                startActivity(i);
            });
        }

        @Override
        public int getItemCount() {
            return builds.size();
        }
    }
}
