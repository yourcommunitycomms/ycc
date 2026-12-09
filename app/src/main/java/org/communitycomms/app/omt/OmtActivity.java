// SPDX-License-Identifier: Apache-2.0
package org.communitycomms.app.omt;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.communitycomms.app.R;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * OpenMANET node tools, as in the YCC OpenMANET Tools app: My node (connect to the right node, DHCP gateway option,
 * custom gateway, upstream DNS servers) and My mesh (the mesh's nodes, online / offline, and Change the mesh).
 * Start with extra "tab" 0 (My node) or 1 (My mesh).
 */
public final class OmtActivity extends Activity {
    static final int REQ_LOCATION = 12;
    public static final String EXTRA_TAB = "tab";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private NodeTab nodeTab;
    private MeshTab meshTab;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        App.init(this);
        setTitle("OpenMANET nodes");
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs = new LinearLayout(this);
        final Button[] tb = {button(tabs, "My node"), button(tabs, "My mesh")};
        outer.addView(tabs);
        FrameLayout content = new FrameLayout(this);
        outer.addView(content, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        nodeTab = new NodeTab(this);
        meshTab = new MeshTab(this);
        nodeTab.readIfConnected();
        final View[] pages = {nodeTab.view, meshTab.view};
        for (View pg : pages) content.addView(pg);
        for (int k = 0; k < 2; k++) {
            final int idx = k;
            tb[k].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showTab(tb, pages, idx);
                }
            });
        }
        int start = getIntent().getIntExtra(EXTRA_TAB, App.prefs(this).getInt("tab", 0));
        showTab(tb, pages, start);
        setContentView(outer);
        if (Build.VERSION.SDK_INT >= 11 && getActionBar() != null) {
            getActionBar().setDisplayHomeAsUpEnabled(true);
            getActionBar().setIcon(R.drawable.ic_launcher);
        }
    }

    private Button button(LinearLayout row, String s) {
        Button x = new Button(this);
        x.setText(s);
        x.setAllCaps(false);
        row.addView(x, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return x;
    }

    private void showTab(Button[] tb, View[] pages, int idx) {
        if (idx < 0 || idx > 1) idx = 0;
        for (int k = 0; k < 2; k++) {
            pages[k].setVisibility(k == idx ? View.VISIBLE : View.GONE);
            tb[k].setTypeface(null, k == idx ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            tb[k].setAlpha(k == idx ? 1f : 0.6f);
            tb[k].setTextColor(k == idx ? 0xfff0c75e : 0xffcfe3d4);
        }
        App.prefs(this).edit().putInt("tab", idx).apply();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (nodeTab != null) nodeTab.tick(); // local status only, no network traffic
            ui.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (nodeTab != null) nodeTab.lookOnce(); // page load: look for the node once (no timer)
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 3000);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_LOCATION && res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED && nodeTab != null)
            nodeTab.locationGranted();
    }

    NodeTab nodeTab() {
        return nodeTab;
    }

    @Override
    public boolean onCreateOptionsMenu(Menu m) {
        m.add(0, 1, 0, "Share log");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem it) {
        if (it.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (it.getItemId() == 1) {
            shareLog();
            return true;
        }
        return super.onOptionsItemSelected(it);
    }

    private void shareLog() {
        try {
            List<String> lines = DebugLog.all();
            File out = new File(getExternalCacheDir() != null ? getExternalCacheDir() : getCacheDir(), "ycc-omt-log.txt");
            FileOutputStream o = new FileOutputStream(out);
            for (String l : lines) o.write((l + "\n").getBytes("UTF-8"));
            o.close();
            StringBuilder text = new StringBuilder();
            for (int k = Math.max(0, lines.size() - 400); k < lines.size(); k++) text.append(lines.get(k)).append('\n');
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "YCC OpenMANET nodes log");
            i.putExtra(Intent.EXTRA_TEXT, text.toString());
            if (Build.VERSION.SDK_INT < 24) i.putExtra(Intent.EXTRA_STREAM, Uri.fromFile(out));
            startActivity(Intent.createChooser(i, "Share log"));
        } catch (Exception ex) {
            DebugLog.i("share failed: " + ex);
        }
    }
}
