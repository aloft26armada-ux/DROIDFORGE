package com.termux.app.apkbuilder;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxInstaller;

import org.json.JSONObject;

import java.io.File;

/**
 * Native Android Host Activity for the Hybrid Android APK Builder Studio.
 *
 * Launches the loopback ApkBuilderLocalServer (127.0.0.1), renders the responsive
 * Mobile-First 10-screen Developer Studio UI, and bridges native Android intents
 * (APK installation via FileProvider, file picker for ZIP/Keystore uploads, and Termux shell).
 */
public final class ApkBuilderActivity extends AppCompatActivity {

    public static final String EXTRA_OPEN_VIEW = "open_view";
    private static final int REQ_FILE_CHOOSER = 49201;
    private static final int REQ_POST_NOTIFICATIONS = 49202;

    private WebView mWebView;
    private ValueCallback<Uri[]> mFilePathCallback;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_apk_builder);
        enforceBlackStatusBar();

        mWebView = findViewById(R.id.apk_builder_webview);
        WebSettings ws = mWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setDatabaseEnabled(true);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);

        mWebView.addJavascriptInterface(new NativeAndroidBridge(), "AndroidApkBuilder");

        mWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()))) {
                    return false;
                }
                if (uri != null) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {
                    }
                }
                return true;
            }
        });

        mWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView webView,
                                             ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (mFilePathCallback != null) {
                    mFilePathCallback.onReceiveValue(null);
                }
                mFilePathCallback = filePathCallback;
                try {
                    Intent intent = fileChooserParams.createIntent();
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    mFilePathCallback = null;
                    Toast.makeText(ApkBuilderActivity.this, "File picker unavailable", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }
        });

        mWebView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                Toast.makeText(this, "Download started: " + url, Toast.LENGTH_SHORT).show();
            }
        });

        requestNotificationPermissionIfNeeded();

        // Since Hybrid APK Builder is the main launcher activity, ensure the embedded Termux
        // bootstrap ($PREFIX) is extracted on first install before starting the build studio.
        TermuxInstaller.setupBootstrapIfNeeded(this, this::startStudioServerAndLoad);
    }

    private void startStudioServerAndLoad() {
        if (isFinishing() || isDestroyed() || mWebView == null) return;
        try {
            String baseUrl = ApkBuilderLocalServer.getInstance(this).getBaseUrl() + "/";
            String openView = getIntent() != null ? getIntent().getStringExtra(EXTRA_OPEN_VIEW) : null;
            if (openView != null && openView.matches("^[a-z]+$")) {
                baseUrl += "#" + openView;
            }
            mWebView.loadUrl(baseUrl);
        } catch (Exception e) {
            Toast.makeText(this, "Failed to start Hybrid APK Builder server: " + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(
                        this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String openView = intent != null ? intent.getStringExtra(EXTRA_OPEN_VIEW) : null;
        if (mWebView != null && openView != null && openView.matches("^[a-z]+$")) {
            mWebView.evaluateJavascript(
                "if(window.UI&&window.UI.switchView){window.UI.switchView('" + openView + "');}"
                + "if(window.syncActiveBackgroundBuild){window.syncActiveBackgroundBuild(false);}",
                null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        enforceBlackStatusBar();
        if (mWebView != null) {
            mWebView.evaluateJavascript(
                "if(window.syncActiveBackgroundBuild){window.syncActiveBackgroundBuild(false);}"
                + "if(window.refreshBackgroundProtectionUi){window.refreshBackgroundProtectionUi();}",
                null);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            enforceBlackStatusBar();
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        enforceBlackStatusBar();
    }

    @SuppressWarnings("deprecation")
    private void enforceBlackStatusBar() {
        try {
            Window window = getWindow();
            if (window == null) return;
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(Color.BLACK);
            window.setNavigationBarColor(Color.BLACK);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setStatusBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    controller.setSystemBarsAppearance(
                        0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    );
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                View decor = window.getDecorView();
                if (decor != null) {
                    int flags = decor.getSystemUiVisibility();
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                    decor.setSystemUiVisibility(flags);
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ApkBuildForegroundService.ensureRunningIfActiveBuilds(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        ApkBuildForegroundService.ensureRunningIfActiveBuilds(this);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER && mFilePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            mFilePathCallback.onReceiveValue(results);
            mFilePathCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (mWebView != null && mWebView.canGoBack()) {
            mWebView.goBack();
        } else if (ApkBuildOrchestrator.getInstance(this).hasActiveBuilds()) {
            ApkBuildForegroundService.ensureRunningIfActiveBuilds(this);
            moveTaskToBack(true);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (mWebView != null) {
            mWebView.removeJavascriptInterface("AndroidApkBuilder");
            mWebView.destroy();
            mWebView = null;
        }
        super.onDestroy();
    }

    public final class NativeAndroidBridge {

        @JavascriptInterface
        public void installArtifact(@NonNull String artifactId) {
            runOnUiThread(() -> {
                try {
                    JSONObject art = ApkBuilderDatabaseHelper.getInstance(ApkBuilderActivity.this)
                        .getArtifact(artifactId, ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID);
                    if (art == null) {
                        Toast.makeText(ApkBuilderActivity.this, "Artifact not found", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    File apkFile = new File(art.optString("storage_location"));
                    if (!apkFile.isFile()) {
                        Toast.makeText(ApkBuilderActivity.this, "APK file missing on disk", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String authority = getPackageName() + ".apkbuilder.fileprovider";
                    Uri contentUri = FileProvider.getUriForFile(ApkBuilderActivity.this, authority, apkFile);
                    Intent installIntent = new Intent(Intent.ACTION_VIEW);
                    installIntent.setDataAndType(contentUri, "application/vnd.android.package-archive");
                    installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(installIntent);
                } catch (Exception e) {
                    Toast.makeText(ApkBuilderActivity.this, "Install failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void openTermuxTerminal() {
            runOnUiThread(() -> {
                Intent i = new Intent(ApkBuilderActivity.this, TermuxActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                startActivity(i);
            });
        }

        @JavascriptInterface
        public boolean copyToClipboard(@NonNull String text) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) return false;
                cm.setPrimaryClip(ClipData.newPlainText("Hybrid APK Builder", text));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void enforceBlackStatusBarFromUi() {
            runOnUiThread(ApkBuilderActivity.this::enforceBlackStatusBar);
        }

        @JavascriptInterface
        public void showToast(@NonNull String message) {
            runOnUiThread(() -> Toast.makeText(ApkBuilderActivity.this, message, Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public boolean isBatteryOptimizationIgnored() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        @SuppressLint("BatteryLife")
        public void requestIgnoreBatteryOptimizations() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                    Toast.makeText(ApkBuilderActivity.this, "Background builds are already unrestricted on this Android version", Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Exception ignored) {
                        Toast.makeText(ApkBuilderActivity.this, "Open Android Settings > Battery > Unrestricted for Termux", Toast.LENGTH_LONG).show();
                    }
                }
            });
        }

        @JavascriptInterface
        @NonNull
        public String getBackgroundBuildStatus() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("battery_unrestricted", isBatteryOptimizationIgnored());
                obj.put("notifications_enabled", NotificationManagerCompat.from(ApkBuilderActivity.this).areNotificationsEnabled());
                obj.put("service_running", ApkBuildForegroundService.isRunning());
                obj.put("wake_lock_held", ApkBuildForegroundService.isWakeLockHeld());
                obj.put("active_builds_count", ApkBuildOrchestrator.getInstance(ApkBuilderActivity.this).getActiveBuildSnapshots().size());
            } catch (Exception ignored) {
            }
            return obj.toString();
        }

        @JavascriptInterface
        @NonNull
        public String getDeviceInfo() {
            return Build.MANUFACTURER + " " + Build.MODEL + " (Android " + Build.VERSION.RELEASE + ", API " + Build.VERSION.SDK_INT + ")";
        }
    }
}
