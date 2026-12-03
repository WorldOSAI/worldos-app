package cc.worldos.app;

import android.net.Uri;
import android.webkit.PermissionRequest;

import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeWebChromeClient;
import com.getcapacitor.Logger;

/**
 * Capacitor answers a page's camera/microphone request only after the Android permission dialog
 * returns. By then WebView may already have settled the request (the page navigated or cancelled
 * it), and a second grant()/deny() throws "Either grant() or deny() has been already called",
 * crashing the app from the activity-result callback (Play vitals: WV.db0.m IllegalStateException).
 * Answering a settled request is a no-op for the page, so swallow exactly that.
 */
final class SafePermissionChromeClient extends BridgeWebChromeClient {
    SafePermissionChromeClient(Bridge bridge) {
        super(bridge);
    }

    @Override
    public void onPermissionRequest(PermissionRequest request) {
        super.onPermissionRequest(new AnswerOnce(request));
    }

    private static final class AnswerOnce extends PermissionRequest {
        private final PermissionRequest request;

        AnswerOnce(PermissionRequest request) {
            this.request = request;
        }

        @Override
        public Uri getOrigin() {
            return request.getOrigin();
        }

        @Override
        public String[] getResources() {
            return request.getResources();
        }

        @Override
        public void grant(String[] resources) {
            try {
                request.grant(resources);
            } catch (IllegalStateException settled) {
                Logger.warn("Web permission request was already settled: " + settled.getMessage());
            }
        }

        @Override
        public void deny() {
            try {
                request.deny();
            } catch (IllegalStateException settled) {
                Logger.warn("Web permission request was already settled: " + settled.getMessage());
            }
        }
    }
}
