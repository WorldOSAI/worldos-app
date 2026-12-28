package cc.worldos.app;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;

import androidx.annotation.RequiresApi;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.CapConfig;
import com.getcapacitor.Logger;
import com.getcapacitor.WebViewListener;

public class MainActivity extends BridgeActivity {
    /** Fail-safe: the skeleton never outlives this, whatever the network does. */
    private static final long LAUNCH_SKELETON_TIMEOUT_MS = 8_000;
    private static final long LAUNCH_SKELETON_FADE_MS = 150;
    /** A second renderer loss this soon after a recovery is a loop: close instead of crashing. */
    private static final long RENDERER_RECOVERY_WINDOW_MS = 15_000;
    private static final String STATE_RENDERER_GONE_URL = "worldos.rendererGoneUrl";
    /** Static so it survives the recreate() it guards. */
    private static long lastRendererRecoveryAt = -RENDERER_RECOVERY_WINDOW_MS;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable launchSkeletonTimeout = () -> hideLaunchSkeleton(LAUNCH_SKELETON_FADE_MS);
    private View launchSkeleton;
    private ObjectAnimator launchSkeletonPulse;
    private StartupNavigationClient startupNavigationClient;
    private String rendererGoneUrl;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(AppReviewContextPlugin.class);
        registerPlugin(DeviceIdentityPlugin.class);
        registerPlugin(PushEnvironmentPlugin.class);
        registerPlugin(MediaSavePlugin.class);
        boolean coldLaunch = savedInstanceState == null;
        if (coldLaunch) disableLaunchSplashHold();
        super.onCreate(savedInstanceState);
        if (getBridge() == null) return;
        startupNavigationClient = new StartupNavigationClient(getBridge());
        getBridge().setWebViewClient(startupNavigationClient);
        getBridge().getWebView().setWebChromeClient(new SafePermissionChromeClient(getBridge()));
        getBridge().addWebViewListener(new WebViewListener() {
            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // Only delivered on API 26+, where RenderProcessGoneDetail exists.
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && recoverFromRendererGone(view, detail);
            }
        });

        // Android 15+ enforces edge-to-edge for apps targeting API 35 or later.
        // Apply the insets to the WebView's container, not the WebView: the
        // container receives them first, before they can be passed to the page.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            View webViewContainer = (View) getBridge().getWebView().getParent();
            ViewCompat.setOnApplyWindowInsetsListener(webViewContainer, (view, windowInsets) -> {
                Insets systemBars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
                );
                Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());
                boolean keyboardVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime());
                view.setPadding(
                    systemBars.left,
                    systemBars.top,
                    systemBars.right,
                    keyboardVisible ? ime.bottom : systemBars.bottom
                );

                // Avoid applying the same safe-area inset again inside WebView.
                return new WindowInsetsCompat.Builder(windowInsets)
                    .setInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout(),
                        Insets.of(0, 0, 0, 0)
                    )
                    .build();
            });
            ViewCompat.requestApplyInsets(webViewContainer);
        }

        String restoreUrl = coldLaunch ? null : savedInstanceState.getString(STATE_RENDERER_GONE_URL);
        if (restoreUrl != null && new StartupRetryPolicy(getBridge().getServerUrl(), 0).isServiceUrl(restoreUrl)) {
            // Reopen the page the lost renderer was showing (deep link, play session, …).
            getBridge().getWebView().loadUrl(restoreUrl);
        } else {
            restoreUrl = null;
        }

        if (coldLaunch || restoreUrl != null) showLaunchSkeleton();
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (rendererGoneUrl != null) outState.putString(STATE_RENDERER_GONE_URL, rendererGoneUrl);
    }

    /**
     * WebView's renderer process died (OOM kill while backgrounded, or a GPU/driver crash). Unless
     * every WebView reports it handled, WebView aborts the whole app — the top crash in Play vitals
     * ("Render process's crash wasn't handled by all associated webviews", SIGTRAP in
     * libwebviewchromium). The dead WebView can never be reused: remove and destroy it, then rebuild
     * the activity, which reopens the same page. Verified on an API 36 emulator via CDP Page.crash.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private boolean recoverFromRendererGone(WebView view, RenderProcessGoneDetail detail) {
        if (getBridge() == null || view != getBridge().getWebView()) return false;
        String url = view.getUrl();
        // Every WebView in the app shares one renderer, so a WebView that is not destroyed gets
        // bound to the next renderer and is told again when that one dies. Destroy it now.
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        view.destroy();
        // A previous instance already being torn down: cleaning up its WebView is all there is.
        if (isFinishing() || isDestroyed() || rendererGoneUrl != null) return true;
        Logger.warn("WebView renderer gone (crashed=" + detail.didCrash()
            + ", priority=" + detail.rendererPriorityAtExit() + ")");

        long now = SystemClock.elapsedRealtime();
        boolean looping = now - lastRendererRecoveryAt < RENDERER_RECOVERY_WINDOW_MS;
        lastRendererRecoveryAt = now;
        if (looping) {
            Logger.warn("WebView renderer lost again right after a recovery; closing the activity");
            finish();
            return true;
        }
        Logger.warn("Rebuilding the WebView after renderer loss");
        rendererGoneUrl = url == null ? "" : url;
        mainHandler.post(() -> {
            if (!isFinishing() && !isDestroyed()) recreate();
        });
        return true;
    }

    @Override
    public void onDestroy() {
        if (startupNavigationClient != null) startupNavigationClient.destroy();
        mainHandler.removeCallbacks(launchSkeletonTimeout);
        if (launchSkeletonPulse != null) launchSkeletonPulse.cancel();
        super.onDestroy();
    }

    /**
     * The splash plugin's launch screen holds the activity's FIRST FRAME (setKeepOnScreenCondition)
     * until the remote page hides it — up to launchShowDuration (6s). Play counts that whole wait
     * as cold start, and a tap during it has no focused window to go to (ANR). Android only: the
     * shared capacitor.config.ts keeps 6s for iOS, so the override is made here, on this launch's
     * config, before the bridge reads it. The native skeleton below takes the splash's place.
     */
    private void disableLaunchSplashHold() {
        try {
            CapConfig launchConfig = CapConfig.loadDefault(this);
            launchConfig.getPluginConfiguration("SplashScreen").getConfigJSON().put("launchShowDuration", 0);
            config = launchConfig;
        } catch (Exception e) {
            Logger.warn("Launch splash override failed; keeping the configured splash: " + e.getMessage());
        }
    }

    /** Native skeleton over the WebView, drawn on the first frame; removed once the page paints. */
    private void showLaunchSkeleton() {
        if (getBridge() == null) return;
        WebView webView = getBridge().getWebView();
        if (webView == null || !(webView.getParent() instanceof ViewGroup)) return;
        ViewGroup container = (ViewGroup) webView.getParent();
        launchSkeleton = getLayoutInflater().inflate(R.layout.launch_skeleton, container, false);
        container.addView(launchSkeleton);

        launchSkeletonPulse = ObjectAnimator.ofFloat(launchSkeleton.findViewById(R.id.launch_skeleton_content), View.ALPHA, 1f, 0.55f);
        launchSkeletonPulse.setDuration(900);
        launchSkeletonPulse.setRepeatMode(ValueAnimator.REVERSE);
        launchSkeletonPulse.setRepeatCount(ValueAnimator.INFINITE);
        launchSkeletonPulse.start();

        // WebViewClient callbacks run on the main thread; hideLaunchSkeleton is idempotent.
        getBridge().addWebViewListener(new WebViewListener() {
            @Override
            public void onPageCommitVisible(WebView view, String url) {
                hideLaunchSkeleton(LAUNCH_SKELETON_FADE_MS);
            }

            @Override
            public void onReceivedError(WebView view) {
                // the bridge loads offline.html next — let it show
                hideLaunchSkeleton(0);
            }
        });
        mainHandler.postDelayed(launchSkeletonTimeout, LAUNCH_SKELETON_TIMEOUT_MS);
    }

    private void hideLaunchSkeleton(long fadeMs) {
        View skeleton = launchSkeleton;
        if (skeleton == null) return;
        launchSkeleton = null;
        mainHandler.removeCallbacks(launchSkeletonTimeout);
        if (launchSkeletonPulse != null) {
            launchSkeletonPulse.cancel();
            launchSkeletonPulse = null;
        }
        Runnable remove = () -> {
            if (skeleton.getParent() instanceof ViewGroup) ((ViewGroup) skeleton.getParent()).removeView(skeleton);
        };
        if (fadeMs <= 0) {
            remove.run();
        } else {
            skeleton.animate().alpha(0f).setDuration(fadeMs).withEndAction(remove).start();
        }
    }
}
