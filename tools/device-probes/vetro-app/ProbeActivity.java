package com.wangzan101.vetroprobe;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public final class ProbeActivity extends Activity {
    private static final String TAG = "VetroProbe";
    private static final String SNAPSHOT = "1779b7baf2263ed9b05d78ae538c0480.snap";
    private static final String SNAPSHOT_HOST = "pub-06e88fdd7f374fffb06844d60083f2ae.r2.dev";
    private static final String SNAPSHOT_PATH = "/aosp/android-15.0.0_r36-BP1A.250505.005.D1-f08b79e/snapshots/" + SNAPSHOT;
    private static final long SNAPSHOT_SIZE = 733710751L;
    private WebView web;
    private File snapshot;
    private final Handler probes = new Handler(Looper.getMainLooper());
    private long hiddenAt;
    private int sampleCount;
    private final Runnable sampleHidden = new Runnable() {
        @Override public void run() {
            if (web == null || hiddenAt == 0) return;
            int sample = ++sampleCount;
            long seconds = (SystemClock.elapsedRealtime() - hiddenAt) / 1000L;
            Log.i(TAG, "Native hidden sample requested " + sample + " at " + seconds + "s");
            String action = sample == 2
                ? "if (document.hidden) document.getElementById('nav-recents')?.click();" : "";
            web.evaluateJavascript("(()=>{" + action
                + "return {visibility:document.visibilityState,frames:window.vetroState?.perf?.frames,"
                + "adb:window.vetroAndroid?.state()?.adb?.state,"
                + "stats:document.getElementById('stats')?.textContent?.slice(0,130)};})()",
                result -> Log.i(TAG, "Native hidden sample " + sample + ": " + result));
            if (sample < 22) probes.postDelayed(this, 30000);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        // This internal test APK is inspected via the authorized, loopback-forwarded Android debugger.
        WebView.setWebContentsDebuggingEnabled(true);
        File staging = getExternalFilesDir("vetro");
        snapshot = staging == null ? null : new File(staging, SNAPSHOT);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setSupportMultipleWindows(false);
        web.setBackgroundColor(Color.BLACK);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                return request.isForMainFrame() &&
                    !("https".equals(url.getScheme()) &&
                    "1vcian.me".equals(url.getHost()) &&
                    url.getPath() != null && url.getPath().startsWith("/Vetro/"));
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (!"GET".equals(request.getMethod()) || !"https".equals(url.getScheme())
                    || !SNAPSHOT_HOST.equals(url.getHost()) || !SNAPSHOT_PATH.equals(url.getPath())
                    || snapshot == null || snapshot.length() != SNAPSHOT_SIZE) {
                    return null;
                }
                return localSnapshot(request);
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) Log.w(TAG, "Page load error " + error.getErrorCode());
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                Log.e(TAG, "Renderer gone crash=" + detail.didCrash()
                    + " priority=" + detail.rendererPriorityAtExit());
                if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
                view.destroy();
                web = null;
                TextView status = new TextView(ProbeActivity.this);
                status.setText("Vetro renderer stopped. Close and reopen this test app to retry.");
                setContentView(status);
                return true;
            }
        });
        setContentView(web);
        if (getIntent().getBooleanExtra("probe-keepalive", false)) {
            web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            startForegroundService(new Intent(this, ProbeService.class));
        }
        String source = "linux".equals(getIntent().getStringExtra("probe-os"))
            ? "https://1vcian.me/Vetro/app/?os=linux" : "https://1vcian.me/Vetro/app/";
        web.loadUrl(source);
    }

    private WebResourceResponse localSnapshot(WebResourceRequest request) {
        String range = null;
        for (Map.Entry<String, String> header : request.getRequestHeaders().entrySet()) {
            if ("Range".equalsIgnoreCase(header.getKey())) range = header.getValue();
        }
        long offset = 0;
        if (range != null) {
            if (!range.matches("bytes=[0-9]{1,10}-")) return null;
            offset = Long.parseLong(range.substring(6, range.length() - 1));
            if (offset >= SNAPSHOT_SIZE) return null;
        }
        FileInputStream input = null;
        try {
            input = new FileInputStream(snapshot);
            // WebView applies the request range before reading the intercepted stream.
            HashMap<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "https://1vcian.me");
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Length", Long.toString(SNAPSHOT_SIZE - offset));
            if (range != null) headers.put("Content-Range",
                "bytes " + offset + "-" + (SNAPSHOT_SIZE - 1) + "/" + SNAPSHOT_SIZE);
            Log.i(TAG, "Supplying verified test snapshot at offset " + offset);
            return new WebResourceResponse("application/octet-stream", null,
                range == null ? 200 : 206, range == null ? "OK" : "Partial Content", headers, input);
        } catch (IOException e) {
            if (input != null) {
                try { input.close(); } catch (IOException ignored) { }
            }
            return null;
        }
    }

    @Override protected void onStart() {
        super.onStart();
        probes.removeCallbacks(sampleHidden);
        hiddenAt = 0;
        Log.i(TAG, "Activity visible");
    }

    @Override protected void onStop() {
        super.onStop();
        hiddenAt = SystemClock.elapsedRealtime();
        sampleCount = 0;
        probes.postDelayed(sampleHidden, 15000);
        Log.i(TAG, "Activity hidden");
    }

    @Override protected void onDestroy() {
        probes.removeCallbacks(sampleHidden);
        if (web != null) {
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
            web = null;
        }
        stopService(new Intent(this, ProbeService.class));
        super.onDestroy();
    }
}
