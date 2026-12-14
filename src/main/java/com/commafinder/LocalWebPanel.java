package com.commafinder;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.BadParcelableException;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcelable;
import android.os.Process;
import android.os.RemoteException;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Instantiated programmatically with a validated device address and an owning window. */
@SuppressLint("ViewConstructor")
final class LocalWebPanel extends LinearLayout {
    // Commands run on the panel's UI thread, whether local or in the web service.
    static final int RESUME = 1, PAUSE = 2, BACK = 3, FILE_RESULT = 4, HIDE_KEYBOARD = 5;
    // Requests that require the owning Activity.
    static final int CLOSE = 6, BROWSER = 7, PICK_FILE = 8, PERMISSION = 9, SETTINGS = 10, PAGE = 11;

    private final Messenger owner;
    private final LocalWebTarget target;
    private final ExecutorService probeExecutor = Executors.newSingleThreadExecutor();
    private Future<?> probeTask;
    private int probeGeneration;
    private WebView webView;
    private FrameLayout content;
    private ScrollView errorPanel;
    private TextView status;
    private TextView errorDetails;
    private Button settingsButton;
    private ProgressBar progress;
    private ValueCallback<Uri[]> fileCallback;
    private boolean filePickerPending;
    private String pageUrl;
    private String failureDetail;
    private LocalHttpProbe.Result probeResult;
    private boolean pageFailed;
    private boolean loadStarted;
    private boolean resumed;
    private boolean destroyed;
    private final Runnable loadTimeout = () -> {
        if (!destroyed && !pageFailed && webView != null) {
            webView.stopLoading();
            showLoadFailure(getContext().getString(R.string.local_web_timeout));
        }
    };

    LocalWebPanel(Context context, String ip, String restoredUrl, Messenger owner) {
        super(context);
        this.owner = owner;
        target = LocalWebTarget.fromIp(ip);
        pageUrl = target.isSameOrigin(restoredUrl) ? restoredUrl : target.rootUrl();
        buildUi();
    }

    private void notifyOwner(int action, Parcelable data) {
        if (destroyed) return;
        try {
            owner.send(Message.obtain(null, action, data));
        } catch (RemoteException ownerGone) {
            // The host is gone. The binding will be released by Android.
        }
    }

    void handleCommand(Message command) {
        if (destroyed) return;
        switch (command.what) {
            case RESUME -> resumePage();
            case PAUSE -> {
                resumed = false;
                if (webView != null) webView.onPause();
            }
            case BACK -> {
                if (webView != null && webView.canGoBack() && !pageFailed) webView.goBack();
                else notifyOwner(CLOSE, null);
            }
            case FILE_RESULT -> deliverFile(command.arg1, (Intent) command.obj);
            case HIDE_KEYBOARD -> getContext().getSystemService(InputMethodManager.class)
                    .hideSoftInputFromWindow(getWindowToken(), 0);
        }
    }

    private void deliverFile(int resultCode, Intent data) {
        ValueCallback<Uri[]> callback = fileCallback;
        fileCallback = null;
        filePickerPending = false;
        if (callback == null) return;
        Uri[] selected;
        try {
            selected = checkedUploadUris(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
        } catch (SecurityException | BadParcelableException invalidPickerResult) {
            selected = null;
        }
        callback.onReceiveValue(selected);
    }

    private Uri[] checkedUploadUris(Uri[] selected) {
        if (selected == null) return null;
        for (Uri uri : selected) {
            if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                    || uri.getHost() == null || (getContext().getPackageName() + ".updates").equals(uri.getHost())
                    || getContext().checkUriPermission(uri, Process.myPid(), Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                return null;
            }
        }
        return selected;
    }

    private void buildUi() {
        setOrientation(LinearLayout.VERTICAL);
        setBackgroundColor(Color.rgb(11, 14, 13));
        LinearLayout toolbar = new LinearLayout(getContext());
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.addView(button(R.string.local_web_close, v -> notifyOwner(CLOSE, null)));
        TextView address = text(target.rootUrl(), 14);
        address.setSingleLine(true);
        address.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        toolbar.addView(address, new LinearLayout.LayoutParams(0, -2, 1));
        toolbar.addView(button(R.string.local_web_browser, v -> {
            Toast.makeText(getContext(), R.string.external_browser_notice, Toast.LENGTH_LONG).show();
            openExternal(pageUrl);
        }));
        addView(toolbar);
        status = text(getContext().getString(R.string.local_web_loading), 13);
        status.setPadding(dp(12), 0, dp(12), dp(6));
        addView(status);
        progress = new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
        content = new FrameLayout(getContext());
        addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        errorPanel = new ScrollView(getContext());
        errorPanel.setFillViewport(true);
        errorPanel.setBackgroundColor(Color.rgb(11, 14, 13));
        LinearLayout errorContent = new LinearLayout(getContext());
        errorContent.setOrientation(LinearLayout.VERTICAL);
        errorContent.setGravity(Gravity.CENTER);
        errorContent.setPadding(dp(20), dp(20), dp(20), dp(20));
        errorContent.addView(text(getContext().getString(R.string.local_web_failed), 22));
        errorDetails = text("", 14);
        errorDetails.setTextIsSelectable(true);
        errorDetails.setPadding(0, dp(16), 0, dp(16));
        errorContent.addView(errorDetails);
        errorContent.addView(button(R.string.local_web_retry, v -> retryConnection()));
        settingsButton = button(R.string.open_settings, v -> notifyOwner(SETTINGS, null));
        errorContent.addView(settingsButton);
        errorPanel.addView(errorContent);
        errorPanel.setVisibility(View.GONE);
        content.addView(errorPanel, new FrameLayout.LayoutParams(-1, -1));
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void createWebView() {
        try {
            webView = new WebView(getContext());
            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            webView.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    String url = request.getUrl().toString();
                    if (target.isSameOrigin(url)) return false;
                    if (request.isForMainFrame()) {
                        if (request.hasGesture() && LocalWebTarget.isExternalWebUrl(url)) openExternal(url);
                        else showFailure(getContext().getString(R.string.local_web_blocked_address));
                    }
                    return true;
                }

                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    // Dynamic LAN IPs require app cleartext support. Limit direct
                    // HTTP requests to the selected device, including subresources.
                    String scheme = request.getUrl().getScheme();
                    if (("http".equalsIgnoreCase(scheme) && !target.isSameOrigin(request.getUrl().toString()))
                            || "file".equalsIgnoreCase(scheme) || "content".equalsIgnoreCase(scheme)) {
                        return new WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
                                null, new ByteArrayInputStream(new byte[0]));
                    }
                    return null;
                }

                @Override
                public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                    // WebView can report a failing response before the corresponding page start.
                    // Only an explicit retry should clear an error already shown to the user.
                    if (destroyed || view != webView || pageFailed) return;
                    if (!target.isSameOrigin(url)) {
                        view.stopLoading();
                        showFailure(getContext().getString(R.string.local_web_blocked_address));
                        return;
                    }
                    rememberPage(url);
                    status.setText(R.string.local_web_loading);
                    progress.setVisibility(View.VISIBLE);
                    scheduleLoadTimeout();
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    if (view == webView && !destroyed && !pageFailed && target.isSameOrigin(url)) {
                        status.setText(R.string.local_web_connected);
                        progress.setVisibility(View.GONE);
                        content.removeCallbacks(loadTimeout);
                    }
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    pageError(view, request, error.getDescription() + " (" + error.getErrorCode() + ")");
                }

                @Override
                public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                                WebResourceResponse response) {
                    pageError(view, request, "HTTP " + response.getStatusCode() + " " + response.getReasonPhrase());
                }

                private void pageError(WebView view, WebResourceRequest request, String detail) {
                    if (destroyed || view != webView || pageFailed || !request.isForMainFrame()) return;
                    String url = request.getUrl().toString();
                    if (target.isSameOrigin(url)) rememberPage(url);
                    showLoadFailure(detail);
                }

                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    if (destroyed || view != webView) return true;
                    if (fileCallback != null) {
                        fileCallback.onReceiveValue(null);
                        fileCallback = null;
                    }
                    content.removeView(view);
                    view.destroy();
                    webView = null;
                    loadStarted = false;
                    showFailure(getContext().getString(R.string.local_web_unavailable));
                    return true;
                }
            });
            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public void onProgressChanged(WebView view, int value) {
                    if (!pageFailed) progress.setProgress(value);
                }

                @Override
                public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                                 FileChooserParams params) {
                    // A picker result still belongs to its original WebView, even if its renderer died.
                    if (filePickerPending) {
                        callback.onReceiveValue(null);
                        return true;
                    }
                    filePickerPending = true;
                    fileCallback = callback;
                    try {
                        notifyOwner(PICK_FILE, params.createIntent());
                    } catch (RuntimeException noPicker) {
                        filePickerPending = false;
                        fileCallback = null;
                        callback.onReceiveValue(null);
                    }
                    return true;
                }
            });
            webView.setDownloadListener((url, userAgent, disposition, mimeType, length) -> {
                if (target.isSameOrigin(url)) {
                    Toast.makeText(getContext(), R.string.local_web_download_browser, Toast.LENGTH_LONG).show();
                    openExternal(url);
                }
            });
            content.addView(webView, 0, new FrameLayout.LayoutParams(-1, -1));
        } catch (RuntimeException unavailable) {
            if (webView != null) webView.destroy();
            webView = null;
            showFailure(getContext().getString(R.string.local_web_unavailable));
        }
    }

    private void rememberPage(String url) {
        if (url.equals(pageUrl)) return;
        pageUrl = url;
        notifyOwner(PAGE, Uri.parse(url));
    }

    private void retryConnection() {
        loadStarted = false;
        if (!LocalNetworkPermission.isGranted(getContext())) {
            notifyOwner(PERMISSION, null);
        } else {
            loadPage();
        }
    }

    private void loadPage() {
        if (!resumed || destroyed) return;
        if (!LocalNetworkPermission.isGranted(getContext())) {
            showFailure(getContext().getString(R.string.local_network_permission_message));
            return;
        }
        if (webView == null) createWebView();
        if (webView == null) return;
        loadStarted = true;
        pageFailed = false;
        errorPanel.setVisibility(View.GONE);
        status.setText(R.string.local_web_loading);
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        resetHttpProbe();
        scheduleLoadTimeout();
        webView.loadUrl(pageUrl);
    }

    private void scheduleLoadTimeout() {
        content.removeCallbacks(loadTimeout);
        content.postDelayed(loadTimeout, 15_000);
    }

    private void resetHttpProbe() {
        probeGeneration++;
        if (probeTask != null) probeTask.cancel(true);
        probeTask = null;
        probeResult = null;
    }

    private void showLoadFailure(String detail) {
        if (destroyed) return;
        if (probeTask == null && LocalNetworkPermission.isGranted(getContext())) startHttpProbe();
        showFailure(detail);
    }

    private void startHttpProbe() {
        int generation = probeGeneration;
        String url = target.rootUrl();
        probeTask = probeExecutor.submit(() -> {
            LocalHttpProbe.Result result = LocalHttpProbe.check(url);
            post(() -> {
                if (destroyed || generation != probeGeneration) return;
                probeResult = result;
                if (pageFailed) updateErrorDetails();
            });
        });
    }

    private void showFailure(String detail) {
        pageFailed = true;
        failureDetail = detail;
        if (status == null) return;
        content.removeCallbacks(loadTimeout);
        status.setText(R.string.local_web_failed);
        progress.setVisibility(View.GONE);
        errorPanel.setVisibility(View.VISIBLE);
        settingsButton.setVisibility(LocalNetworkPermission.isGranted(getContext()) ? View.GONE : View.VISIBLE);
        updateErrorDetails();
    }

    private void updateErrorDetails() {
        String http = probeResult == null
                ? getContext().getString(probeTask == null ? R.string.local_web_http_not_run : R.string.local_web_http_pending)
                : probeResult.detail();
        errorDetails.setText(getContext().getString(R.string.local_web_error_details, pageUrl, failureDetail,
                http, getContext().getString(R.string.local_web_error_help)));
    }

    private void openExternal(String url) {
        notifyOwner(BROWSER, Uri.parse(url));
    }

    private void resumePage() {
        resumed = true;
        if (!LocalNetworkPermission.isGranted(getContext())) {
            if (webView != null) webView.stopLoading();
            loadStarted = false;
            showFailure(getContext().getString(R.string.local_network_permission_message));
        } else {
            if (webView != null) webView.onResume();
            if (!loadStarted) loadPage();
        }
    }

    void destroy() {
        if (destroyed) return;
        destroyed = true;
        resetHttpProbe();
        probeExecutor.shutdownNow();
        if (content != null) content.removeCallbacks(loadTimeout);
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        if (webView != null) {
            content.removeView(webView);
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.rgb(242, 246, 244));
        return view;
    }

    private Button button(int label, View.OnClickListener action) {
        Button button = new Button(getContext());
        button.setText(label);
        button.setTextSize(12);
        button.setOnClickListener(action);
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
