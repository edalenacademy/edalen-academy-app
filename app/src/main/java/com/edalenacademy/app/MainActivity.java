package com.edalenacademy.app;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.fragment.app.FragmentActivity;

import java.security.KeyStore;
import java.util.ArrayList;

public class MainActivity extends FragmentActivity {

    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final int MEDIA_PERMISSION_REQUEST = 2001;

    private static final String APP_URL =
            "https://edalenacademy.edalenacademy.workers.dev";

    /*
     * Names of the SharedPreferences file and Keystore alias the old,
     * now-removed biometric login feature used to use. Kept only long
     * enough to wipe any leftover data from devices that had biometric
     * login enabled before it was removed -- see cleanupLegacyBiometricData().
     */
    private static final String LEGACY_BIOMETRIC_PREFS_NAME =
            "edalen_native_biometric";

    private static final String LEGACY_BIOMETRIC_KEY_ALIAS =
            "EdalenAcademyBiometricSessionKeyV4";

    private WebView webView;
    private FrameLayout rootView;
    /* Logo screen shown at once on launch, faded away when the page is ready (feels instant). */
    private View splashView;
    private ValueCallback<Uri[]> filePathCallback;

    /*
     * Pull-to-refresh uses a slim custom header (PullRefreshLayout below)
     * instead of the standard rolling circle. It only starts when you pull down
     * from the very top (now drawn by the page itself, same as the website). A thin progress bar shows
     * loading, and the round refresh button appears if a page fails to load.
     */
    private ProgressBar progressBar;
    private PullRefreshLayout pullLayout;
    /* Set by the page (see scroll tracker below): true when the touched area is scrolled down. */
    private volatile boolean pageCanScrollUp = false;
    /* Page (hash) the student was on when they pulled to refresh; put back after the reload. */
    private String restoreHash = null;
    private Button refreshButton;
    private PermissionRequest pendingPermissionRequest;
    private boolean isRefreshing = false;
    /* True while a pull-to-refresh is refreshing the page in place (no reload). */
    private boolean softRefreshPending = false;

    /* Fullscreen video support (the player's own fullscreen button). */
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private int savedSystemUiVisibility;

    /* Native full-screen video player (used by the lesson page's "Enlarge video" button). */
    private Dialog videoDialog;
    private WebView videoWebView;

    /* Notes saved from the page while storage permission was still needed (Android 9 and below). */
    private static final int STORAGE_PERMISSION_REQUEST = 2002;
    private byte[] pendingSaveBytes;
    private String pendingSaveName;
    private String pendingSaveMime;

    private final Handler handler =
            new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        cleanupLegacyBiometricData();

        /* Android 16 no longer calls onBackPressed(), so the back button/gesture is handled here. */
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (customView != null) {
                    exitCustomView();
                } else if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        Window window = getWindow();
        window.setStatusBarColor(Color.rgb(246, 243, 236));
        window.setNavigationBarColor(Color.rgb(246, 243, 236));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(true);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            window.getDecorView().setSystemUiVisibility(flags);
        }

        /* Neater: no white flash at launch, and the phone's top/bottom bars follow the app's theme. */
        window.setBackgroundDrawable(new ColorDrawable(Color.rgb(5, 11, 24)));
        applySystemBars(true);

        /* Smoother: ask the phone to run this screen at its highest refresh rate (90/120 Hz phones). */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Display display = getWindowManager().getDefaultDisplay();
                float best = 60f;
                for (Display.Mode mode : display.getSupportedModes()) {
                    best = Math.max(best, mode.getRefreshRate());
                }
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.preferredRefreshRate = best;
                window.setAttributes(lp);
            } catch (Exception ignored) {
            }
        }

        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(Color.rgb(5, 11, 24));
        webView = new WebView(this);

        FrameLayout.LayoutParams webParams =
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                );

        pullLayout = new PullRefreshLayout(this);
        pullLayout.addView(webView, webParams);
        root.addView(pullLayout, webParams);
        setContentView(root);

        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top = 0;
            int bottom = 0;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                /* System bars AND the on-screen keyboard, so inputs are never hidden behind it. */
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.ime()
                );
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }

            view.setPadding(0, top, 0, bottom);
            return insets;
        });

        /* No forced offscreen layer: it made fast scrolling drop parts of the page. */
        webView.setLayerType(View.LAYER_TYPE_NONE, null);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setLoadWithOverviewMode(false);
        settings.setUseWideViewPort(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);

        /* Only the build made for Google Play adds this marker, so the website can hide online payment
           there (Google requires Play Billing for in-app subscription payments). */
        if (BuildConfig.PLAY_BUILD) {
            settings.setUserAgentString(settings.getUserAgentString() + " EdalenPlay/1");
        }

        /* Sharper and neater: keep the layout exactly as designed (phone font-size changes
           don't squeeze or stretch it) and hide the scroll bars. */
        settings.setTextZoom(100);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);

        /* Lets the page hand a generated file (notes PDF/Word) to the app to save. */
        webView.addJavascriptInterface(new DownloadBridge(), "EdalenApp");

        /* Normal downloads (class recordings, attachments, etc.). */
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                handleDownload(url, userAgent, contentDisposition, mimeType));

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setBackgroundColor(Color.rgb(5, 11, 24));

        webView.setWebViewClient(new WebViewClient() {
            /* Serves a book the app has already downloaded (see startNativeFetch) to the page,
               from the page's own address, so reading and downloading big books never fails. */
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView view,
                    WebResourceRequest request
            ) {
                try {
                    Uri u = request.getUrl();
                    String path = (u == null) ? null : u.getPath();
                    String appHost = Uri.parse(APP_URL).getHost();
                    if (path != null && path.startsWith("/__edfetch/")
                            && u.getHost() != null && u.getHost().equalsIgnoreCase(appHost)) {
                        String id = safeFetchId(path.substring("/__edfetch/".length()));
                        java.io.File f = new java.io.File(fetchDir(), id);
                        java.util.Map<String, String> h = new java.util.HashMap<>();
                        h.put("Cache-Control", "no-store");
                        if (!id.isEmpty() && f.isFile()) {
                            h.put("Content-Length", String.valueOf(f.length()));
                            return new android.webkit.WebResourceResponse(
                                    "application/pdf", null, 200, "OK", h,
                                    new java.io.FileInputStream(f));
                        }
                        return new android.webkit.WebResourceResponse(
                                "text/plain", "utf-8", 404, "Not found", h,
                                new java.io.ByteArrayInputStream(new byte[0]));
                    }
                } catch (Exception ignored) {
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(
                    WebView view,
                    WebResourceRequest request
            ) {
                Uri uri = request.getUrl();
                if (uri == null) return false;

                String host = uri.getHost();
                String scheme = uri.getScheme();

                /* mailto:, tel:, sms:, market:, whatsapp: and similar links open in the right app. */
                if (scheme != null
                        && !"http".equalsIgnoreCase(scheme)
                        && !"https".equalsIgnoreCase(scheme)
                        && !"about".equalsIgnoreCase(scheme)
                        && !"blob".equalsIgnoreCase(scheme)
                        && !"data".equalsIgnoreCase(scheme)
                        && !"javascript".equalsIgnoreCase(scheme)) {
                    openExternal(uri);
                    return true;
                }

                /* WhatsApp links must leave WebView. */
                if (host != null && (
                        "wa.link".equalsIgnoreCase(host)
                                || "wa.me".equalsIgnoreCase(host)
                                || "api.whatsapp.com".equalsIgnoreCase(host)
                )) {
                    openExternal(uri);
                    return true;
                }

                /* Jitsi meetings. */
                if ("meet.jit.si".equalsIgnoreCase(host)) {
                    Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                    intent.setPackage("org.jitsi.meet");
                    try {
                        startActivity(intent);
                    } catch (Exception e) {
                        intent.setPackage(null);
                        try {
                            startActivity(intent);
                        } catch (Exception ignored) {
                        }
                    }
                    return true;
                }

                return false;
            }

            @Override
            public void onPageStarted(
                    WebView view,
                    String url,
                    android.graphics.Bitmap favicon
            ) {
                super.onPageStarted(view, url, favicon);
                isRefreshing = true;
                pageCanScrollUp = false;
                if (progressBar != null) {
                    progressBar.setProgress(0);
                    progressBar.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                isRefreshing = false;
                if (pullLayout != null) {
                    pullLayout.finishRefresh();
                }
                if (progressBar != null) {
                    progressBar.setVisibility(View.GONE);
                }
                installThemeSync();
                applyPendingRestore();
                handler.postDelayed(MainActivity.this::hideSplash, 300);

                /*
                 * The retry button is hidden on a successful load and shown on a
                 * failed one (see onReceivedError below).
                 */
                if (refreshButton != null) {
                    refreshButton.setVisibility(View.GONE);
                }

                disableBiometricWebUi();
            }

            /* If the phone kills the page's renderer (low memory), recover instead of closing the app. */
            @Override
            @android.annotation.TargetApi(Build.VERSION_CODES.O)
            public boolean onRenderProcessGone(
                    WebView view,
                    android.webkit.RenderProcessGoneDetail detail
            ) {
                if (view != webView) return false;
                handler.post(() -> {
                    Toast.makeText(MainActivity.this,
                            "Refreshing the app\u2026", Toast.LENGTH_SHORT).show();
                    recreate();
                });
                return true;
            }

            @Override
            public void onReceivedError(
                    WebView view,
                    int errorCode,
                    String description,
                    String failingUrl
            ) {
                super.onReceivedError(view, errorCode, description, failingUrl);
                hideSplash();
                isRefreshing = false;
                if (pullLayout != null) {
                    pullLayout.finishRefresh();
                }
                if (progressBar != null) {
                    progressBar.setVisibility(View.GONE);
                }
                if (refreshButton != null) {
                    refreshButton.setVisibility(View.VISIBLE);
                }
            }
        });

        /*
         * Pull down from the very top of the page to refresh. The page tells us
         * (through the EdalenApp bridge) whether the area being touched is
         * scrolled down, so scrolling inside lists never triggers a refresh.
         */
        pullLayout.setOnPullRefreshListener(this::reloadKeepingPage);

        webView.setWebChromeClient(new WebChromeClient() {
            /* Drives the thin loading bar at the top. */
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progressBar != null) {
                    progressBar.setProgress(newProgress);
                    progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                }
            }

            /* Makes the video player's fullscreen button work. */
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;

                View decor = getWindow().getDecorView();
                savedSystemUiVisibility = decor.getSystemUiVisibility();

                view.setBackgroundColor(Color.BLACK);
                ((FrameLayout) decor).addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                ));
                webView.setVisibility(View.GONE);

                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                );
            }

            @Override
            public void onHideCustomView() {
                exitCustomView();
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> {
                    String[] resources = request.getResources();
                    boolean needsCamera = false;
                    boolean needsAudio = false;

                    for (String resource : resources) {
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                            needsCamera = true;
                        }
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                            needsAudio = true;
                        }
                    }

                    boolean cameraAllowed = !needsCamera ||
                            checkSelfPermission(Manifest.permission.CAMERA)
                                    == PackageManager.PERMISSION_GRANTED;

                    boolean microphoneAllowed = !needsAudio ||
                            checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                                    == PackageManager.PERMISSION_GRANTED;

                    if (cameraAllowed && microphoneAllowed) {
                        request.grant(resources);
                    } else {
                        pendingPermissionRequest = request;
                        requestMediaPermissions(needsCamera, needsAudio);
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(
                    WebView view,
                    ValueCallback<Uri[]> callback,
                    FileChooserParams params
            ) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }

                filePathCallback = callback;

                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    ArrayList<String> types = new ArrayList<>();
                    String[] accept = params.getAcceptTypes();
                    if (accept != null) {
                        for (String a : accept) {
                            if (a == null) continue;
                            for (String part : a.split(",")) {
                                String t = part.trim();
                                if (t.contains("/")) types.add(t);
                            }
                        }
                    }
                    if (!types.isEmpty()) {
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
                    }
                } catch (Exception ignored) {
                }
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,
                        params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);

                try {
                    startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                } catch (Exception e) {
                    filePathCallback = null;
                    callback.onReceiveValue(null);
                    return false;
                }

                return true;
            }
        });

        /* Thin loading bar along the top edge (replaces the old spinner layer). */
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(false);
        progressBar.setProgressTintList(ColorStateList.valueOf(Color.rgb(245, 180, 0)));
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(3),
                Gravity.TOP
        ));

        refreshButton = new Button(this);
        refreshButton.setText("\u21BB");
        refreshButton.setTextSize(23);
        refreshButton.setTextColor(Color.rgb(11, 37, 69));
        refreshButton.setGravity(Gravity.CENTER);
        refreshButton.setPadding(0, 0, 0, 0);
        refreshButton.setMinWidth(0);
        refreshButton.setMinHeight(0);
        refreshButton.setAllCaps(false);
        refreshButton.setContentDescription("Refresh page");

        GradientDrawable refreshBackground = new GradientDrawable();
        refreshBackground.setShape(GradientDrawable.OVAL);
        refreshBackground.setColor(Color.rgb(245, 180, 0));
        refreshButton.setBackground(refreshBackground);
        refreshButton.setOnClickListener(view -> refreshPageSafely());

        FrameLayout.LayoutParams refreshParams =
                new FrameLayout.LayoutParams(
                        dpToPx(46),
                        dpToPx(46),
                        Gravity.END | Gravity.BOTTOM
                );

        refreshParams.setMargins(
                dpToPx(12),
                dpToPx(12),
                dpToPx(16),
                dpToPx(112)
        );

        root.addView(refreshButton, refreshParams);
        refreshButton.setVisibility(View.GONE);

        buildSplash(root);
        applyCacheMode();

        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl(APP_URL);
        }
    }

    /* Logo on the app's dark colour: appears in the first frame, so the app seems to open instantly. */
    private void buildSplash(FrameLayout root) {
        FrameLayout splash = new FrameLayout(this);
        splash.setBackgroundColor(Color.rgb(5, 11, 24));
        splash.setClickable(true);

        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.edalen_academy_launcher_icon);
        logo.setAdjustViewBounds(true);
        splash.addView(logo, new FrameLayout.LayoutParams(
                dpToPx(120), dpToPx(120), Gravity.CENTER));

        root.addView(splash, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        splashView = splash;

        /* Safety: never keep the logo screen up for more than 8 seconds. */
        handler.postDelayed(this::hideSplash, 8000);
    }

    private void hideSplash() {
        final View v = splashView;
        if (v == null) return;
        splashView = null;
        v.animate().alpha(0f).setDuration(250).withEndAction(() -> {
            if (v.getParent() instanceof ViewGroup) {
                ((ViewGroup) v.getParent()).removeView(v);
            }
        }).start();
    }

    private boolean isOnline() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    /* Online: normal. Offline: open the saved copy of the page instead of an error. */
    private void applyCacheMode() {
        if (webView == null) return;
        webView.getSettings().setCacheMode(isOnline()
                ? WebSettings.LOAD_DEFAULT
                : WebSettings.LOAD_CACHE_ELSE_NETWORK);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyCacheMode();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        try {
            if (webView != null) webView.saveState(outState);
        } catch (Exception ignored) {
        }
    }

    private GradientDrawable pill() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.argb(200, 0, 0, 0));
        g.setCornerRadius(dpToPx(24));
        return g;
    }

    private Button overlayButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setPadding(dpToPx(14), 0, dpToPx(14), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackground(pill());
        return b;
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void showVideoOverlay(String url) {
        if (url == null || !url.startsWith("https://")) return;
        if (videoDialog != null) {
            videoDialog.dismiss();
        }

        final Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        final FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);

        final FrameLayout stage = new FrameLayout(this);
        final WebView wv = new WebView(this);
        stage.addView(wv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        frame.addView(stage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        wv.setBackgroundColor(Color.BLACK);

        final View[] custom = new View[1];
        final WebChromeClient.CustomViewCallback[] customCb =
                new WebChromeClient.CustomViewCallback[1];

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                /* Keep the player on the video: block links that try to leave it. */
                return request.isForMainFrame();
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (custom[0] != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                custom[0] = view;
                customCb[0] = callback;
                stage.setVisibility(View.GONE);
                frame.addView(view, 1, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }

            @Override
            public void onHideCustomView() {
                if (custom[0] == null) return;
                frame.removeView(custom[0]);
                custom[0] = null;
                if (customCb[0] != null) {
                    try {
                        customCb[0].onCustomViewHidden();
                    } catch (Exception ignored) {
                    }
                    customCb[0] = null;
                }
                stage.setVisibility(View.VISIBLE);
            }
        });

        /* Close and Rotate buttons (rotate turns the video sideways without changing the phone's orientation). */
        Button close = overlayButton("\u2715 Close");
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dpToPx(40), Gravity.TOP | Gravity.START);
        cp.setMargins(dpToPx(12), dpToPx(12), 0, 0);
        frame.addView(close, cp);
        close.setOnClickListener(v -> d.dismiss());

        Button rotate = overlayButton("\u27F3 Rotate");
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dpToPx(40), Gravity.BOTTOM | Gravity.START);
        rp.setMargins(dpToPx(12), 0, 0, dpToPx(12));
        frame.addView(rotate, rp);
        final boolean[] sideways = {false};
        rotate.setOnClickListener(v -> {
            int w = frame.getWidth();
            int h = frame.getHeight();
            sideways[0] = !sideways[0];
            if (sideways[0]) {
                stage.setLayoutParams(new FrameLayout.LayoutParams(h, w));
                stage.setPivotX(0f);
                stage.setPivotY(0f);
                stage.setRotation(90f);
                stage.setTranslationX(w);
            } else {
                stage.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                stage.setRotation(0f);
                stage.setTranslationX(0f);
            }
            stage.requestLayout();
        });

        d.setContentView(frame);
        d.setOnKeyListener((dialog, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                if (custom[0] != null) {
                    wv.getWebChromeClient().onHideCustomView();
                } else {
                    d.dismiss();
                }
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_BACK;
        });
        d.setOnDismissListener(dialog -> {
            try {
                wv.loadUrl("about:blank");
                wv.destroy();
            } catch (Exception ignored) {
            }
            if (videoDialog == d) {
                videoDialog = null;
                videoWebView = null;
            }
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.__vlRestore&&window.__vlRestore();", null);
            }
        });

        videoDialog = d;
        videoWebView = wv;

        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        d.show();
        d.getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        String safe = url.replace("'", "%27").replace("\"", "%22")
                .replace("<", "%3C").replace(">", "%3E");
        String html = "<!DOCTYPE html><html><head>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}"
                + "iframe{position:absolute;left:0;top:0;width:100%;height:100%;border:0}</style>"
                + "</head><body><iframe src='" + safe + "' "
                + "allow='autoplay; encrypted-media; picture-in-picture; fullscreen' "
                + "allowfullscreen></iframe></body></html>";
        /* The site address is used as the page origin so the video provider accepts the embed. */
        wv.loadDataWithBaseURL(APP_URL, html, "text/html", "utf-8", null);
    }

    /* Leaves fullscreen video and restores the normal screen. */
    private void exitCustomView() {
        if (customView == null) return;

        View decor = getWindow().getDecorView();
        ((FrameLayout) decor).removeView(customView);
        customView = null;

        if (customViewCallback != null) {
            try {
                customViewCallback.onCustomViewHidden();
            } catch (Exception ignored) {
            }
            customViewCallback = null;
        }

        if (webView != null) {
            webView.setVisibility(View.VISIBLE);
        }
        decor.setSystemUiVisibility(savedSystemUiVisibility);
    }

    /* Receives files generated by the page (notes as PDF / Word). */
    private class DownloadBridge {
        /* Called by the lesson page: plays the video in a full-screen player owned by the app. */
        @JavascriptInterface
        public void openVideo(String url) {
            runOnUiThread(() -> showVideoOverlay(url));
        }

        /* Called by the theme watcher: keeps the phone's top/bottom bars matching the app. */
        @JavascriptInterface
        public void setDarkBars(boolean dark) {
            runOnUiThread(() -> applySystemBars(dark));
        }

        /* Books: the app downloads the file itself (no browser limits), then the page reads or saves it. */
        @JavascriptInterface
        public void fetchFile(String id, String requestsJson) {
            startNativeFetch(id, requestsJson);
        }

        @JavascriptInterface
        public void saveFetched(String id, String fileName, String mimeType) {
            saveFetchedFile(id, fileName, mimeType);
        }

        @JavascriptInterface
        public void dropFetched(String id) {
            try {
                new java.io.File(fetchDir(), safeFetchId(id)).delete();
            } catch (Exception ignored) {
            }
        }

        /* Called by the page when its in-place refresh has finished: slide the strip away. */
        @JavascriptInterface
        public void softRefreshDone() {
            runOnUiThread(() -> finishSoftRefresh());
        }

        /* Called by the scroll tracker: is the touched area scrolled away from the top? */
        @JavascriptInterface
        public void setCanScrollUp(boolean canScrollUp) {
            pageCanScrollUp = canScrollUp;
        }

        @JavascriptInterface
        public void saveFile(String base64, String fileName, String mimeType) {
            try {
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                if (bytes.length == 0 || bytes.length > 15 * 1024 * 1024) {
                    toastOnUi("Could not save the file.");
                    return;
                }
                String safeName = sanitizeFileName(fileName);
                String safeMime = (mimeType == null || mimeType.isEmpty())
                        ? "application/octet-stream" : mimeType;
                saveBytesToDownloads(bytes, safeName, safeMime);
            } catch (Exception e) {
                toastOnUi("Could not save the file.");
            }
        }
    }

    /* ---------- Big file downloads done by the app itself (books) ---------- */
    private java.io.File fetchDir() {
        java.io.File d = new java.io.File(getCacheDir(), "edfetch");
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    private static String safeFetchId(String id) {
        return id == null ? "" : id.replaceAll("[^A-Za-z0-9_-]", "");
    }

    /*
     * Downloads a file from the first working address in requestsJson (a list of
     * {m: method, u: link, h: headers, b: body}) into the app's cache, then tells the page.
     * The app is not limited by the browser rules that block the page from reading
     * files stored on other servers, and it handles files of any normal book size.
     */
    private void startNativeFetch(final String rawId, final String requestsJson) {
        final String id = safeFetchId(rawId);
        new Thread(() -> {
            String err = "network";
            long size = -1;
            try {
                java.io.File dir = fetchDir();
                long cutoff = System.currentTimeMillis() - 60L * 60L * 1000L;
                java.io.File[] old = dir.listFiles();
                if (old != null) {
                    for (java.io.File o : old) {
                        if (o.lastModified() < cutoff) {
                            //noinspection ResultOfMethodCallIgnored
                            o.delete();
                        }
                    }
                }
                if (id.isEmpty()) throw new Exception("bad id");
                org.json.JSONArray reqs = new org.json.JSONArray(requestsJson);
                java.io.File out = new java.io.File(dir, id);
                for (int i = 0; i < reqs.length() && size < 0; i++) {
                    java.net.HttpURLConnection c = null;
                    try {
                        org.json.JSONObject r = reqs.getJSONObject(i);
                        String url = r.optString("u", "");
                        if (!url.startsWith("https://") && !url.startsWith("http://")) continue;
                        c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                        c.setConnectTimeout(20000);
                        c.setReadTimeout(60000);
                        c.setInstanceFollowRedirects(true);
                        String method = r.optString("m", "GET");
                        c.setRequestMethod(method);
                        org.json.JSONObject h = r.optJSONObject("h");
                        if (h != null) {
                            java.util.Iterator<String> it = h.keys();
                            while (it.hasNext()) {
                                String k = it.next();
                                c.setRequestProperty(k, h.optString(k));
                            }
                        }
                        String body = r.optString("b", "");
                        if ("POST".equals(method) && !body.isEmpty()) {
                            c.setDoOutput(true);
                            try (java.io.OutputStream os = c.getOutputStream()) {
                                os.write(body.getBytes("UTF-8"));
                            }
                        }
                        int code = c.getResponseCode();
                        if (code < 200 || code > 299) {
                            err = "status " + code;
                            continue;
                        }
                        long total = 0;
                        try (java.io.InputStream in = c.getInputStream();
                             java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                fo.write(buf, 0, n);
                                total += n;
                                if (total > 300L * 1024L * 1024L) throw new Exception("too big");
                            }
                        }
                        if (total > 0) {
                            size = total;
                        } else {
                            //noinspection ResultOfMethodCallIgnored
                            out.delete();
                            err = "empty";
                        }
                    } catch (Exception e) {
                        err = "network";
                        //noinspection ResultOfMethodCallIgnored
                        out.delete();
                    } finally {
                        if (c != null) c.disconnect();
                    }
                }
            } catch (Exception e) {
                err = "network";
            }
            final boolean ok = size > 0;
            final long fsize = size;
            final String fmsg = ok ? "" : err.replace("'", "");
            runOnUiThread(() -> {
                if (webView != null) {
                    webView.evaluateJavascript(
                            "window.__edFetchDone&&window.__edFetchDone('" + id + "',"
                                    + ok + "," + fsize + ",'" + fmsg + "')", null);
                }
            });
        }).start();
    }

    /* Saves a downloaded book into the Downloads folder without loading it into memory. */
    private void saveFetchedFile(String rawId, String fileName, String mimeType) {
        final String id = safeFetchId(rawId);
        final String name = sanitizeFileName(fileName);
        final String mime = (mimeType == null || mimeType.isEmpty()) ? "application/pdf" : mimeType;
        new Thread(() -> {
            java.io.File f = new java.io.File(fetchDir(), id);
            try {
                if (id.isEmpty() || !f.isFile()) throw new Exception("missing");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.MIME_TYPE, mime);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new Exception("insert failed");
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(uri);
                         java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                        if (out == null) throw new Exception("no stream");
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    toastOnUi("Saved to your Downloads folder: " + name);
                } else {
                    byte[] bytes = new byte[(int) f.length()];
                    try (java.io.DataInputStream in =
                                 new java.io.DataInputStream(new java.io.FileInputStream(f))) {
                        in.readFully(bytes);
                    }
                    saveBytesToDownloads(bytes, name, mime);
                }
            } catch (Exception e) {
                toastOnUi("Could not save the file.");
            } finally {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }).start();
    }

    private String sanitizeFileName(String name) {
        String n = (name == null) ? "" : name.replaceAll("[\\/:*?\"<>|\r\n]+", " ").trim();
        if (n.isEmpty()) n = "Edalen notes.pdf";
        if (n.length() > 100) n = n.substring(n.length() - 100);
        return n;
    }

    private void toastOnUi(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private void saveBytesToDownloads(byte[] bytes, String fileName, String mimeType) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new Exception("insert failed");
                try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new Exception("no stream");
                    out.write(bytes);
                }
            } else {
                if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
                    pendingSaveBytes = bytes;
                    pendingSaveName = fileName;
                    pendingSaveMime = mimeType;
                    runOnUiThread(() -> requestPermissions(
                            new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                            STORAGE_PERMISSION_REQUEST));
                    return;
                }
                java.io.File dir = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS);
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                try (java.io.FileOutputStream out =
                             new java.io.FileOutputStream(new java.io.File(dir, fileName))) {
                    out.write(bytes);
                }
            }
            toastOnUi("Saved to your Downloads folder: " + fileName);
        } catch (Exception e) {
            toastOnUi("Could not save the file.");
        }
    }

    private void handleDownload(
            String url,
            String userAgent,
            String contentDisposition,
            String mimeType
    ) {
        try {
            if (url == null) return;

            if (url.startsWith("data:")) {
                int comma = url.indexOf(',');
                if (comma > 0 && url.substring(0, comma).contains(";base64")) {
                    byte[] bytes = Base64.decode(url.substring(comma + 1), Base64.DEFAULT);
                    String name = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    saveBytesToDownloads(bytes, sanitizeFileName(name),
                            mimeType == null ? "application/octet-stream" : mimeType);
                }
                return;
            }

            if (url.startsWith("blob:")) {
                /* The page saves these through the EdalenApp bridge instead. */
                toastOnUi("Could not download this file. Please try again.");
                return;
            }

            String name = URLUtil.guessFileName(url, contentDisposition, mimeType);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            if (mimeType != null && !mimeType.isEmpty()) request.setMimeType(mimeType);
            if (userAgent != null) request.addRequestHeader("User-Agent", userAgent);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) request.addRequestHeader("Cookie", cookies);
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);

            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(request);
            Toast.makeText(this, "Downloading " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            /* If the in-app download fails, let the phone's browser/app handle it. */
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {
                Toast.makeText(this, "Download failed.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void openExternal(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception e) {
            Toast.makeText(
                    this,
                    "No app is available to open this link.",
                    Toast.LENGTH_SHORT
            ).show();
        }
    }

    /*
     * Pull-to-refresh: refreshes the data in place using the app's own quick refresh,
     * so the student stays on the same page (no "Getting things ready" screen and no
     * full reload). Only if the app is not ready to do that (for example the login page
     * or a page that failed to load) does it fall back to a full reload.
     */
    private void reloadKeepingPage() {
        if (webView == null) return;
        isRefreshing = true;
        softRefreshPending = true;

        String script =
                "(function(){try{"
                        + "if(typeof fastRefreshApp!=='function'||typeof AppState==='undefined'"
                        + "||!AppState.user||!AppState.session)return 'no';"
                        + "var y=window.pageYOffset||0,c=document.querySelector('.main > .content'),cy=c?c.scrollTop:0;"
                        + "var back=function(){try{window.scrollTo(0,y);"
                        + "var c2=document.querySelector('.main > .content');if(c2)c2.scrollTop=cy;}catch(e){}};"
                        + "var fin=function(){back();setTimeout(back,150);try{EdalenApp.softRefreshDone();}catch(e){}};"
                        + "Promise.resolve(fastRefreshApp()).then(fin,fin);"
                        + "return 'ok';"
                        + "}catch(e){return 'no';}})()";

        webView.evaluateJavascript(script, value -> {
            if (value != null && value.contains("ok")) return;
            softRefreshPending = false;
            hardReloadKeepingPage();
        });

        /* Safety net: never leave the strip hanging if the page does not answer. */
        handler.postDelayed(() -> {
            if (softRefreshPending) finishSoftRefresh();
        }, 12000);
    }

    private void finishSoftRefresh() {
        if (!softRefreshPending) return;
        softRefreshPending = false;
        isRefreshing = false;
        if (pullLayout != null) {
            pullLayout.finishRefresh();
        }
    }

    /*
     * Refreshes the page the student is on (not the dashboard): remembers the current
     * page address, reloads, and once the app has finished starting up puts the
     * student back on that same page.
     */
    private void hardReloadKeepingPage() {
        if (webView == null) return;
        isRefreshing = true;
        final boolean[] reloaded = {false};

        webView.evaluateJavascript(
                "(function(){try{return location.hash||''}catch(e){return ''}})()",
                value -> {
                    restoreHash = cleanHash(value);
                    if (!reloaded[0] && webView != null) {
                        reloaded[0] = true;
                        webView.reload();
                    }
                });

        /* If the page is too busy to answer, reload anyway. */
        handler.postDelayed(() -> {
            if (!reloaded[0] && webView != null) {
                reloaded[0] = true;
                webView.reload();
            }
        }, 1200);
    }

    private String cleanHash(String raw) {
        if (raw == null) return null;
        String h = raw.trim();
        if (h.length() >= 2 && h.startsWith("\"") && h.endsWith("\"")) {
            h = h.substring(1, h.length() - 1);
        }
        h = h.replace("\\/", "/");
        if (!h.matches("^#/[A-Za-z0-9_\\-./?=&%:~]*$")) return null;
        if (h.equals("#/") || h.equals("#/dashboard")) return null;
        return h;
    }

    private void applyPendingRestore() {
        if (restoreHash == null || webView == null) return;
        String target = restoreHash;
        restoreHash = null;

        String script =
                "(function(t){var n=0,g=0,iv=setInterval(function(){n++;try{"
                        + "var ok=(typeof AppState!=='undefined')&&AppState.user&&!AppState.authLoading;"
                        + "if(ok){g++;if(location.hash!==t)location.hash=t;if(g>=5)clearInterval(iv);}"
                        + "else if(n>50)clearInterval(iv);"
                        + "}catch(e){if(n>50)clearInterval(iv);}},300);})('" + target + "');";
        webView.evaluateJavascript(script, null);
    }

    /* Watches the app's theme and tells the phone to colour its top/bottom bars to match. */
    private void installThemeSync() {
        if (webView == null) return;
        String script =
                "(function(){if(window.__edBars)return;window.__edBars=1;"
                        + "var r=document.documentElement;"
                        + "function s(){try{EdalenApp.setDarkBars(r.getAttribute('data-edalen-theme')!=='light');}catch(e){}}"
                        + "s();"
                        + "try{new MutationObserver(s).observe(r,{attributes:true,attributeFilter:['data-edalen-theme']});}catch(e){}"
                        + "})();";
        webView.evaluateJavascript(script, null);
    }

    private void applySystemBars(boolean dark) {
        if (customView != null) return;
        Window w = getWindow();
        int bar = dark ? Color.rgb(18, 27, 41) : Color.rgb(246, 243, 236);
        int nav = dark ? Color.rgb(10, 16, 28) : Color.rgb(246, 243, 236);
        w.setStatusBarColor(bar);
        w.setNavigationBarColor(nav);
        /* Android 15+ ignores the two colours above and shows what is behind the page instead. */
        if (rootView != null) rootView.setBackgroundColor(bar);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            if (dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (dark) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private void refreshPageSafely() {
        if (webView == null || isRefreshing) return;

        isRefreshing = true;
        if (pullLayout != null) {
            pullLayout.showRefreshing();
        }
        hardReloadKeepingPage();
    }

    /*
     * Slim pull-to-refresh: the page slides down to reveal a dark strip with a
     * small label and a thin gold line that fills as you pull. Release past the
     * threshold to refresh; the line then slides until the page has loaded.
     */
    private class PullRefreshLayout extends FrameLayout {

        /* false: the page's own pull-to-refresh is used. The strip below is still used by the retry button. */
        private final boolean NATIVE_PULL_ENABLED = false;

        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private final int headerH = dpToPx(48);
        private final int threshold = dpToPx(80);
        private final int holdAt = dpToPx(48);
        private final int maxPull = dpToPx(130);

        private final FrameLayout header;
        private final TextView label;
        private final LineView line;

        private float downY;
        private float pull;
        private boolean dragging;
        private boolean refreshing;
        private ValueAnimator anim;
        private Runnable listener;

        private final Runnable safetyStop = this::finishRefresh;

        PullRefreshLayout(Context context) {
            super(context);

            header = new FrameLayout(context);
            header.setBackgroundColor(Color.rgb(13, 20, 38));

            label = new TextView(context);
            label.setTextColor(Color.rgb(226, 232, 244));
            label.setTextSize(11);
            label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            label.setLetterSpacing(0.14f);
            label.setGravity(Gravity.CENTER);
            label.setText("PULL TO REFRESH");
            header.addView(label, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            line = new LineView(context);
            header.addView(line, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(2), Gravity.BOTTOM));

            addView(header, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, headerH));
            header.setTranslationY(-headerH);
        }

        void setOnPullRefreshListener(Runnable r) {
            listener = r;
        }

        private View content() {
            return getChildAt(1);
        }

        private boolean contentCanScrollUp() {
            return pageCanScrollUp || (webView != null && webView.getScrollY() > 0);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            /* The page now draws its own pull-to-refresh (gold line + small label at the top,
               the same as the website), and it already stays off while the menu is open.
               The app therefore never grabs the swipe, so the whole screen is not dragged down. */
            if (!NATIVE_PULL_ENABLED) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = ev.getY();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (refreshing || dragging) break;
                    float dy = ev.getY() - downY;
                    if (dy > slop && !contentCanScrollUp()) {
                        dragging = true;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_UP:
                    dragging = false;
                    break;
                default:
                    break;
            }
            return dragging;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!dragging) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    float dy = ev.getY() - downY - slop;
                    setPull(Math.min(maxPull, Math.max(0f, dy * 0.55f)));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean fire = ev.getActionMasked() == MotionEvent.ACTION_UP
                            && pull >= threshold;
                    dragging = false;
                    if (fire) {
                        showRefreshing();
                        if (listener != null) listener.run();
                    } else {
                        animateTo(0f);
                    }
                    return true;
                }
                default:
                    return true;
            }
        }

        private void setPull(float value) {
            pull = value;
            View c = content();
            if (c != null) c.setTranslationY(value);
            header.setTranslationY(value - headerH);
            if (!refreshing) {
                line.setProgress(Math.min(1f, value / threshold));
                label.setText(value >= threshold ? "RELEASE TO REFRESH" : "PULL TO REFRESH");
            }
        }

        private void animateTo(float target) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(pull, target);
            anim.setDuration(220);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> setPull((float) a.getAnimatedValue()));
            anim.start();
        }

        /* Shows the "Refreshing" strip (used by pulling and by the retry button). */
        void showRefreshing() {
            refreshing = true;
            label.setText("REFRESHING");
            line.setIndeterminate(true);
            animateTo(holdAt);
            removeCallbacks(safetyStop);
            postDelayed(safetyStop, 15000);
        }

        /* Slides the strip away once the page has loaded (or failed). */
        void finishRefresh() {
            removeCallbacks(safetyStop);
            if (!refreshing) return;
            refreshing = false;
            line.setIndeterminate(false);
            line.setProgress(0f);
            label.setText("PULL TO REFRESH");
            animateTo(0f);
        }
    }

    /* Thin line: fills from the centre while pulling, slides while refreshing. */
    private static class LineView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress = 0f;
        private float phase = 0f;
        private boolean indeterminate = false;
        private ValueAnimator animator;

        LineView(Context context) {
            super(context);
        }

        void setProgress(float value) {
            progress = value;
            invalidate();
        }

        void setIndeterminate(boolean value) {
            if (value == indeterminate) return;
            indeterminate = value;
            if (value) {
                animator = ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(1100);
                animator.setRepeatCount(ValueAnimator.INFINITE);
                animator.setInterpolator(new LinearInterpolator());
                animator.addUpdateListener(a -> {
                    phase = (float) a.getAnimatedValue();
                    invalidate();
                });
                animator.start();
            } else if (animator != null) {
                animator.cancel();
                animator = null;
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            paint.setColor(Color.argb(45, 255, 255, 255));
            canvas.drawRect(0, 0, w, h, paint);
            paint.setColor(Color.rgb(212, 175, 55));
            if (indeterminate) {
                float seg = w * 0.35f;
                float x = -seg + (w + seg) * phase;
                canvas.drawRect(Math.max(0f, x), 0, Math.min(w, x + seg), h, paint);
            } else {
                float fw = w * progress;
                canvas.drawRect((w - fw) / 2f, 0, (w + fw) / 2f, h, paint);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            super.onDetachedFromWindow();
        }
    }

    /*
     * Biometric login has been removed from the app. This defines every hook
     * the page used to call into the native biometric bridge as an inert
     * no-op: no biometric card is shown in Settings, the "Enable fingerprint
     * login" flow does nothing, and the biometric lock screen can never be
     * triggered.
     *
     * SPEED FIX: this used to force a full render() of the whole app after
     * EVERY page load. Now the page is only redrawn when biometric was
     * actually switched on in it (so a stale biometric card is removed);
     * otherwise nothing is redrawn.
     */
    private void disableBiometricWebUi() {
        if (webView == null) return;

        String script =
                "(function(){"
                        + "var had=false;"
                        + "try{had=(typeof window.biometricSupported==='function')&&!!window.biometricSupported();}catch(e){}"
                        + "window.biometricSupported=function(){return false;};"
                        + "window.biometricSettingsCardHtml=function(){return '';};"
                        + "window.enableBiometricLogin=function(){"
                        + "if(typeof toast==='function')toast('Biometric login is not available in this app.');"
                        + "};"
                        + "window.disableBiometricLogin=function(){};"
                        + "window.attemptBiometricUnlock=function(){};"
                        + "window.attemptBiometricLoginAtAuth=function(){};"
                        + "window.biometricLoginInfo=function(){return null;};"
                        + "window.nativeBiometricSuccess=function(){};"
                        + "window.nativeBiometricError=function(){};"
                        + "if(window.AppState)AppState.biometricLockPending=false;"
                        + "if(had&&typeof render==='function')setTimeout(function(){try{render();}catch(e){}},50);"
                        + "})();";

        webView.evaluateJavascript(script, null);
    }

    /*
     * One-time cleanup for devices that had the old biometric login feature
     * enabled before it was removed: wipes the SharedPreferences file it
     * used to store an encrypted session, and deletes its Android Keystore
     * key. Safe to call on every launch -- both are no-ops once the data
     * is gone.
     */
    private void cleanupLegacyBiometricData() {
        try {
            getSharedPreferences(LEGACY_BIOMETRIC_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
        } catch (Exception ignored) {
        }

        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (keyStore.containsAlias(LEGACY_BIOMETRIC_KEY_ALIAS)) {
                keyStore.deleteEntry(LEGACY_BIOMETRIC_KEY_ALIAS);
            }
        } catch (Exception ignored) {
        }
    }

    private void requestMediaPermissions(boolean needCamera, boolean needAudio) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;

        ArrayList<String> permissions = new ArrayList<>();

        if (needCamera && checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.CAMERA);
        }

        if (needAudio && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.RECORD_AUDIO);
        }

        if (!permissions.isEmpty()) {
            requestPermissions(
                    permissions.toArray(new String[0]),
                    MEDIA_PERMISSION_REQUEST
            );
        }
    }

    @Override
    protected void onActivityResult(
            int requestCode,
            int resultCode,
            Intent data
    ) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == FILE_CHOOSER_REQUEST) {
            if (filePathCallback == null) return;

            Uri[] results = null;
            if (resultCode == RESULT_OK) {
                results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            }

            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == STORAGE_PERMISSION_REQUEST) {
            byte[] bytes = pendingSaveBytes;
            String name = pendingSaveName;
            String mime = pendingSaveMime;
            pendingSaveBytes = null;
            pendingSaveName = null;
            pendingSaveMime = null;

            if (bytes != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                saveBytesToDownloads(bytes, name, mime);
            } else {
                Toast.makeText(this, "Storage permission is needed to save the file.",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }

        if (requestCode != MEDIA_PERMISSION_REQUEST
                || pendingPermissionRequest == null) {
            return;
        }

        boolean cameraAllowed = checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        boolean microphoneAllowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;

        String[] resources = pendingPermissionRequest.getResources();
        boolean allowed = true;

        for (String resource : resources) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)
                    && !cameraAllowed) {
                allowed = false;
            }
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)
                    && !microphoneAllowed) {
                allowed = false;
            }
        }

        if (allowed) {
            pendingPermissionRequest.grant(resources);
        } else {
            pendingPermissionRequest.deny();
        }

        pendingPermissionRequest = null;
    }

    private int dpToPx(int dp) {
        float density = getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    @Override
    protected void onPause() {
        /* Save the login cookies right away so students stay signed in. */
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        exitCustomView();
        if (videoDialog != null) {
            try {
                videoDialog.dismiss();
            } catch (Exception ignored) {
            }
            videoDialog = null;
        }

        if (webView != null) {
            webView.destroy();
            webView = null;
        }

        super.onDestroy();
    }
}
