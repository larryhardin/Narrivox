package app.nightstand.player;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.activity.OnBackPressedCallback;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    static volatile boolean externalUi = false;

    private boolean askedNotifications = false;
    private boolean storyOpen = false;
    private boolean activityResumed = false;
    private FolderImport folderImport;
    private LibraryLocation libraryLocation;

    public static class PlaybackBridge {
        private final MainActivity activity;

        PlaybackBridge(MainActivity activity) {
            this.activity = activity;
        }

        @JavascriptInterface
        public void setPlaying(boolean on) {
            activity.runOnUiThread(() -> activity.onPlayingChanged(on));
        }

        @JavascriptInterface
        public void updatePlayback(
            String title,
            String artist,
            String chapter,
            boolean playing,
            int positionMs,
            int durationMs,
            String cover
        ) {
            activity.runOnUiThread(
                () -> activity.onPlaybackUpdated(title, artist, chapter, playing, positionMs, durationMs, cover)
            );
        }

        @JavascriptInterface
        public String appVersion() {
            try {
                return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
            } catch (Exception ignored) {
                return "";
            }
        }

        @JavascriptInterface
        public void backgroundApp() {
            activity.runOnUiThread(() -> activity.moveTaskToBack(true));
        }

        @JavascriptInterface
        public void exitApp() {
            activity.runOnUiThread(() -> activity.moveTaskToBack(true));
        }

        @JavascriptInterface
        public void pickBookFolder() {
            activity.runOnUiThread(() -> {
                externalUi = true;
                activity.folderImport.launch();
            });
        }

        @JavascriptInterface
        public int folderAudioCount() {
            return activity.folderImport.count();
        }

        @JavascriptInterface
        public String folderName() {
            return activity.folderImport.folderName();
        }

        @JavascriptInterface
        public String folderAudioName(int index) {
            return activity.folderImport.name(index);
        }

        @JavascriptInterface
        public String folderAudioSize(int index) {
            return activity.folderImport.size(index);
        }

        @JavascriptInterface
        public String folderAudioChunk(int index, int offset, int length) {
            return activity.folderImport.chunk(index, offset, length);
        }

        @JavascriptInterface
        public void releaseFolderImport() {
            activity.folderImport.release();
        }
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        folderImport = new FolderImport(this, () -> getBridge() == null ? null : getBridge().getWebView());
        libraryLocation = new LibraryLocation(this, () -> getBridge() == null ? null : getBridge().getWebView());
        PlaybackService.setSink(action -> deliverControl(action));
        PlaybackService.setWakeHook(this::keepStoryAwake);
        if (getBridge() != null && getBridge().getWebView() != null) {
            lockPageScale();
            getBridge().getWebView().addJavascriptInterface(new PlaybackBridge(this), "NightstandNative");
            getBridge().getWebView().addJavascriptInterface(new AppVault(this), "NarrivoxVault");
            getBridge().getWebView().addJavascriptInterface(libraryLocation, "NarrivoxLibrary");
        }
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView webView = getBridge() == null ? null : getBridge().getWebView();
                if (webView == null) {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    return;
                }
                webView.evaluateJavascript(
                    "(function(){if(window.__narrivoxBack){window.__narrivoxBack();return true;}return false;})()",
                    value -> {
                        if (!"true".equals(value)) {
                            runOnUiThread(() -> finish());
                        }
                    }
                );
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FolderImport.REQUEST) {
            externalUi = false;
            folderImport.onResult(resultCode, data);
            return;
        }
        if (requestCode == LibraryLocation.REQUEST) {
            externalUi = false;
            libraryLocation.onResult(resultCode, data);
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void lockPageScale() {
        WebView webView = getBridge() == null ? null : getBridge().getWebView();
        if (webView == null) return;
        WebSettings settings = webView.getSettings();
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        webView.setHorizontalScrollBarEnabled(false);
    }

    @Override
    public void onResume() {
        super.onResume();
        activityResumed = true;
        lockPageScale();
    }

    @Override
    public void onPause() {
        activityResumed = false;
        super.onPause();
        keepStoryAwake();
    }

    @Override
    public void onStop() {
        super.onStop();
        keepStoryAwake();
        WebView webView = getBridge() == null ? null : getBridge().getWebView();
        if (webView == null) return;
        webView.postDelayed(this::keepStoryAwake, 300);
        webView.postDelayed(this::keepStoryAwake, 1200);
    }

    private void keepStoryAwake() {
        if (!storyOpen || externalUi) return;
        wakeWebView();
    }

    private void wakeWebView() {
        if (externalUi) return;
        WebView webView = getBridge() == null ? null : getBridge().getWebView();
        if (webView == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        }
        webView.onResume();
        webView.resumeTimers();
        if (!activityResumed) webView.dispatchWindowVisibilityChanged(View.VISIBLE);
    }

    private void deliverControl(String action) {
        if (!"play".equals(action) && !"pause".equals(action) && !"back".equals(action) && !"forward".equals(action)) {
            return;
        }
        WebView webView = getBridge() == null ? null : getBridge().getWebView();
        if (webView == null) return;
        webView.post(() -> runControl(webView, action, 0));
    }

    private void runControl(WebView webView, String action, int attempt) {
        wakeWebView();
        String js = "(function(){if(window.__narrivoxLock){window.__narrivoxLock('"
            + action
            + "');return 'ok';}return 'miss';})()";
        webView.evaluateJavascript(js, value -> {
            if (value != null && !value.contains("miss")) return;
            if (attempt >= 4) return;
            webView.postDelayed(() -> runControl(webView, action, attempt + 1), 350L * (attempt + 1));
        });
    }

    @Override
    public void onDestroy() {
        StoryWebView.keepPageAlive = false;
        PlaybackService.setSink(null);
        PlaybackService.setWakeHook(null);
        stopService(new Intent(this, PlaybackService.class));
        super.onDestroy();
    }

    void onPlaybackUpdated(
        String title,
        String artist,
        String chapter,
        boolean playing,
        int positionMs,
        int durationMs,
        String cover
    ) {
        boolean active = title != null && !title.isEmpty();
        storyOpen = active;
        StoryWebView.keepPageAlive = active;
        if (!active) {
            stopService(new Intent(this, PlaybackService.class));
            return;
        }
        keepStoryAwake();
        if (playing) askNotifications();
        Intent service = new Intent(this, PlaybackService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(service);
        else startService(service);
        PlaybackService.publish(title, artist, chapter, playing, positionMs, durationMs, cover);
    }

    void onPlayingChanged(boolean on) {
        if (on) askNotifications();
    }

    private void askNotifications() {
        if (askedNotifications || Build.VERSION.SDK_INT < 33) return;
        askedNotifications = true;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this,
                new String[] { Manifest.permission.POST_NOTIFICATIONS },
                41
            );
        }
    }
}
