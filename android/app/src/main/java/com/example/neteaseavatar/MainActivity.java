package com.example.neteaseavatar;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaScannerConnection;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;

import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {
    private static final String TAG = "NetEaseAvatar";
    private static final String APP_VERSION = "1.4.0";
    private static final String HOME = "https://music.163.com/";
    private static final String UI_URL = "file:///android_asset/ui.html";
    private static final String RISK_KEY = "bd5d2f973ef74cd2a61325a412ae54d9";
    private static final String PRODUCT_NUMBER = "YD00000558929251";
    private static final String WATCHMAN_SCRIPT = "https://acstatic-dun.126.net/tool.min.js";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final int REQUEST_LOGIN = 1001;
    private static final int REQUEST_PICK_GIF = 1002;
    private static final int REQUEST_PICK_VIDEO = 1003;
    private static final int REQUEST_SAVE_GIF_PERMISSION = 1004;
    private static final String ALBUM_NAME = "NetEaseAvatar";
    private static final int MAX_LOG_LINES = 200;

    private WebView appWebView;
    private WebView worker;
    private FrameLayout root;
    private volatile boolean workerReady = false;
    private volatile boolean checkAfterLogin = false;

    private final Object stateLock = new Object();
    private JSONObject account;
    private boolean accountChecked = false;
    private String startupError = "";
    private JSONObject login = new JSONObject();
    private JSONObject operation = new JSONObject();
    private PreparedAvatar prepared;
    private boolean converting = false;
    private String pendingPickCallback;
    private int pendingPickSize = 240;
    private int pendingPickQuality = 75;

    private Uri videoSourceUri;
    private int videoClipStartMs;
    private int videoClipEndMs;
    private byte[] videoGifBytes;
    private CropSpec currentCrop = CropSpec.CENTER;
    private String pendingVideoCallback;
    private int pendingVideoSize = 240;
    private int pendingVideoQuality = 75;
    private String pendingSaveGifCallback;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService convertExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService uploadExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger requestSequence = new AtomicInteger();
    private final Map<String, CompletableFuture<String>> pending = new ConcurrentHashMap<>();

    private final Object logLock = new Object();
    private final ArrayDeque<String> logLines = new ArrayDeque<>();

    public class AppBridge {
        @JavascriptInterface
        public String getState() {
            return buildStateJson();
        }

        @JavascriptInterface
        public void chooseFile(String id, int size, int quality) {
            try {
                MainActivity.this.onChooseFile(id, size, quality, false);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void browseFile(String id, int size, int quality) {
            try {
                MainActivity.this.onChooseFile(id, size, quality, true);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void chooseVideo(String id, int size, int quality) {
            try {
                MainActivity.this.onChooseVideo(id, size, quality);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void saveGif(String id) {
            try {
                MainActivity.this.onSaveGif(id);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void recrop(String id, int size, int quality) {
            try {
                MainActivity.this.onRecrop(id, size, quality);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void reconvert(String id, int size, int quality) {
            try {
                MainActivity.this.onReconvert(id, size, quality);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void startLogin(String id) {
            try {
                MainActivity.this.onStartLogin(id);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void logout(String id) {
            try {
                MainActivity.this.onLogout(id);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void startUpload(String id) {
            try {
                MainActivity.this.onStartUpload(id);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void retryWorker(String id) {
            try {
                MainActivity.this.onRetryWorker(id);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void openLogs(String id) {
            try {
                MainActivity.this.onOpenLogs(id);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }

        @JavascriptInterface
        public void getPreview(String id) {
            try {
                MainActivity.this.onGetPreview(id);
            } catch (Throwable t) {
                MainActivity.this.resolveCallback(id, errorJson(friendlyError(t)));
            }
        }
    }

    public class WorkerBridge {
        @JavascriptInterface
        public void post(String id, String data) {
            CompletableFuture<String> future = pending.remove(id);
            if (future != null) {
                future.complete(data == null ? "" : data);
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean debuggable = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        WebView.setWebContentsDebuggingEnabled(debuggable);
        initState();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(244, 245, 247));
        setContentView(root);

        setupAppWebView();
        setupWorker();
        log("Android 版 " + APP_VERSION + " 启动");
    }

    private void initState() {
        synchronized (stateLock) {
            account = null;
            accountChecked = false;
            startupError = "";
            login = newLoginState("idle", "");
            operation = newOperationState("idle", "", 0, null, "");
            prepared = null;
            converting = false;
            pendingPickCallback = null;
            pendingVideoCallback = null;
            pendingSaveGifCallback = null;
            videoSourceUri = null;
            videoClipStartMs = 0;
            videoClipEndMs = 0;
            videoGifBytes = null;
            currentCrop = CropSpec.CENTER;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static JSONObject newLoginState(String state, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state == null ? "idle" : state);
            o.put("message", message == null ? "" : message);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static JSONObject newOperationState(String state, String message, int progress,
                                                JSONObject result, String error) {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state == null ? "idle" : state);
            o.put("message", message == null ? "" : message);
            o.put("progress", progress);
            o.put("result", result == null ? JSONObject.NULL : result);
            o.put("error", error == null ? "" : error);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static JSONObject okJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static JSONObject errorJson(String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", message == null ? "操作失败" : message);
        } catch (Exception ignored) {
        }
        return o;
    }

    private void resolveCallback(String id, JSONObject result) {
        if (id == null) return;
        final String json = result == null ? "{}" : result.toString();
        final String js = "window.__naResolve && window.__naResolve("
                + JSONObject.quote(id) + ", JSON.parse(" + JSONObject.quote(json) + "));";
        mainHandler.post(() -> {
            WebView view = appWebView;
            if (view != null) {
                view.evaluateJavascript(js, null);
            }
        });
    }

    private String buildStateJson() {
        try {
            JSONObject state = new JSONObject();
            state.put("version", APP_VERSION);
            synchronized (stateLock) {
                state.put("account", account != null ? account : JSONObject.NULL);
                state.put("account_checked", accountChecked);
                state.put("startup_error", startupError == null ? "" : startupError);
                state.put("worker_ready", workerReady);
                state.put("login", new JSONObject(login.toString()));
                state.put("file", prepared != null ? fileInfo(prepared) : JSONObject.NULL);
                state.put("operation", new JSONObject(operation.toString()));
            }
            return state.toString();
        } catch (Exception e) {
            log("读取状态失败: " + e);
            return "{}";
        }
    }

    private JSONObject fileInfo(PreparedAvatar avatar) {
        JSONObject info = new JSONObject();
        try {
            info.put("source_path", avatar.sourcePath);
            info.put("source_name", avatar.sourceName);
            info.put("source_format", avatar.sourceFormat);
            info.put("source_width", avatar.sourceWidth);
            info.put("source_height", avatar.sourceHeight);
            info.put("source_frames", avatar.sourceFrames);
            info.put("source_duration_ms", avatar.sourceDurationMs);
            info.put("source_bytes", Math.max(0L, avatar.sourceBytes));
            info.put("target_size", avatar.targetSize);
            info.put("out_width", avatar.outWidth);
            info.put("out_height", avatar.outHeight);
            info.put("out_frames", avatar.outFrames);
            info.put("out_duration_ms", avatar.outDurationMs);
            info.put("out_bytes", avatar.outBytes);
            info.put("quality", avatar.quality);
            info.put("max_frames", avatar.maxFrames);
            info.put("sampled", avatar.sampled);
            info.put("cropped", avatar.cropped);
            info.put("adjusted", avatar.adjusted);
            synchronized (stateLock) {
                info.put("can_save_gif", videoGifBytes != null
                        && "视频".equals(avatar.sourceFormat));
            }
        } catch (Exception e) {
            log("生成文件信息失败: " + e);
        }
        return info;
    }

    private String previewDataUrl(PreparedAvatar avatar) {
        return "data:image/webp;base64,"
                + Base64.encodeToString(avatar.data, Base64.NO_WRAP);
    }

    private void setupAppWebView() {
        appWebView = new WebView(this);
        WebSettings settings = appWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setNeedInitialFocus(false);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(appWebView, true);

        appWebView.addJavascriptInterface(new AppBridge(), "NAApp");
        appWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsConfirm(WebView view, String url, String message,
                                       JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("确定", (dialog, which) -> result.confirm())
                        .setNegativeButton("取消", (dialog, which) -> result.cancel())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                if (consoleMessage != null &&
                        consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    log("网页错误: " + consoleMessage.message());
                }
                return true;
            }
        });
        appWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request == null ? null : request.getUrl();
                if (uri == null) return true;
                if ("file".equals(uri.getScheme())) return false;
                openExternal(uri);
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                Uri uri = Uri.parse(url);
                if ("file".equals(uri.getScheme())) return false;
                openExternal(uri);
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    log("界面加载失败: " + (error == null ? "" : error.getDescription()));
                }
            }
        });

        root.addView(appWebView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        appWebView.loadUrl(UI_URL);
    }

    private void openExternal(Uri uri) {
        if (uri == null) return;
        String scheme = uri.getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception e) {
            log("无法打开外部链接: " + e);
        }
    }

    private void setupWorker() {
        destroyWorker();
        worker = new WebView(this);
        worker.setAlpha(0.01f);
        worker.setBackgroundColor(Color.TRANSPARENT);
        worker.setFocusable(false);
        worker.setFocusableInTouchMode(false);
        worker.setClickable(false);

        WebSettings settings = worker.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setUserAgentString(DESKTOP_UA);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setNeedInitialFocus(false);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(worker, true);

        worker.addJavascriptInterface(new WorkerBridge(), "NAWorker");
        worker.setWebChromeClient(new WebChromeClient());
        worker.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (url != null && url.startsWith("https://music.163.com")) {
                    workerReady = false;
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (url != null && url.startsWith("https://music.163.com")) {
                    boolean wasReady = workerReady;
                    workerReady = true;
                    if (!wasReady) {
                        boolean fromLogin = checkAfterLogin;
                        checkAfterLogin = false;
                        log("网易云组件已加载");
                        checkAccountAsync(true, fromLogin);
                    }
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    workerReady = false;
                    synchronized (stateLock) {
                        accountChecked = true;
                        startupError = "无法连接网易云音乐页面。请检查网络后重试。";
                    }
                    log("网易云页面加载失败: " + (error == null ? "" : error.getDescription()));
                }
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(2), dp(2));
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        root.addView(worker, lp);
        worker.loadUrl(HOME);
    }

    private void destroyWorker() {
        workerReady = false;
        WebView view = worker;
        worker = null;
        if (view != null) {
            try {
                if (root != null) root.removeView(view);
            } catch (Exception ignored) {
            }
            view.destroy();
        }
    }

    private void checkAccountAsync(boolean showChecking, boolean fromLogin) {
        if (showChecking) {
            synchronized (stateLock) {
                accountChecked = false;
                startupError = "";
            }
        }
        networkExecutor.execute(() -> {
            try {
                JSONObject acc = fetchAccount();
                synchronized (stateLock) {
                    account = acc;
                    accountChecked = true;
                    startupError = "";
                    if (acc != null) {
                        login = newLoginState("success", "已登录");
                    } else if (fromLogin) {
                        login = newLoginState("idle", "未检测到登录状态，可再次打开登录页。");
                    } else {
                        login = newLoginState("idle", "");
                    }
                }
                log(acc != null ? "账号检查完成：已登录" : "账号检查完成：未登录");
            } catch (Throwable t) {
                String message = friendlyError(t);
                synchronized (stateLock) {
                    accountChecked = true;
                    startupError = message;
                    workerReady = false;
                    login = newLoginState("error", message);
                }
                log("账号检查失败: " + message);
            }
        });
    }

    private JSONObject fetchAccount() throws Exception {
        JSONObject j = workerJson("/api/nuser/account/get", "GET", null);
        if (j.optInt("code") != 200) return null;
        JSONObject profile = j.optJSONObject("profile");
        if (profile == null) profile = j.optJSONObject("account");
        if (profile == null) return null;
        long userId = profile.optLong("userId", 0L);
        if (userId == 0L) return null;
        JSONObject acc = new JSONObject();
        acc.put("userId", userId);
        acc.put("nickname", profile.optString("nickname"));
        acc.put("avatarUrl", profile.optString("avatarUrl"));
        acc.put("avatarImgId", profile.optLong("avatarImgId", 0L));
        return acc;
    }

    private String buildFetchJs(String id, String path, String method,
                                String body, String contentType) {
        StringBuilder options = new StringBuilder();
        options.append("{method:").append(JSONObject.quote(method))
                .append(",credentials:'include',cache:'no-store'");
        if (body != null) {
            options.append(",headers:{'Content-Type':")
                    .append(JSONObject.quote(contentType))
                    .append("},body:").append(JSONObject.quote(body));
        }
        options.append("}");
        return "(function(){var id=" + JSONObject.quote(id)
                + ";fetch(" + JSONObject.quote(path) + "," + options + ")"
                + ".then(function(r){return r.text().then(function(t){"
                + "NAWorker.post(id,JSON.stringify({status:r.status,text:t}));});})"
                + ".catch(function(e){NAWorker.post(id,JSON.stringify({error:String(e)}));});})();";
    }

    private static String encodeForm(Map<String, String> form) throws IOException {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8.name()));
            body.append('=');
            body.append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8.name()));
        }
        return body.toString();
    }

    private JSONObject workerJson(String path, String method, Map<String, String> form)
            throws IOException {
        String body = form == null ? null : encodeForm(form);
        String contentType = form == null ? null : "application/x-www-form-urlencoded";
        IOException last = null;

        for (int attempt = 0; attempt < 2; attempt++) {
            if (!workerReady) {
                throw new IOException("网易云页面还没有加载完成，请稍后重试。");
            }
            String id = "r" + requestSequence.incrementAndGet();
            CompletableFuture<String> future = new CompletableFuture<>();
            pending.put(id, future);
            String js = buildFetchJs(id, path, method, body, contentType);
            mainHandler.post(() -> {
                WebView view = worker;
                if (view != null) view.evaluateJavascript(js, null);
            });

            String raw;
            try {
                raw = future.get(35, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                pending.remove(id);
                Thread.currentThread().interrupt();
                throw new IOException("操作已中断。");
            } catch (Exception e) {
                pending.remove(id);
                last = new IOException("网易云接口超时，请检查网络后重试。");
                sleepQuietly(300);
                continue;
            }
            pending.remove(id);

            try {
                JSONObject envelope = new JSONObject(raw);
                if (envelope.has("error")) {
                    last = new IOException("网易云接口没有响应：" + envelope.optString("error"));
                } else {
                    return new JSONObject(envelope.optString("text"));
                }
            } catch (Exception e) {
                last = new IOException("网易云返回了无法解析的数据。");
            }
            sleepQuietly(300);
        }
        throw last != null ? last : new IOException("网易云接口没有响应。");
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void clearWebSessionData() {
        try {
            WebStorage.getInstance().deleteAllData();
        } catch (Throwable t) {
            log("清除网页存储失败: " + friendlyError(t));
        }
        try {
            CookieManager cookieManager = CookieManager.getInstance();
            cookieManager.removeAllCookies(null);
            cookieManager.flush();
        } catch (Throwable t) {
            log("清除 Cookie 失败: " + friendlyError(t));
        }
    }

    private void onChooseFile(String id, int size, int quality, boolean browseFiles) {
        if (id == null) return;
        synchronized (stateLock) {
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候再选择新文件。"));
                return;
            }
            if (converting || pendingPickCallback != null || pendingVideoCallback != null) {
                resolveCallback(id, errorJson("正在处理上一步操作，请稍候。"));
                return;
            }
            converting = true;
            pendingPickCallback = id;
            pendingPickSize = size;
            pendingPickQuality = quality;
        }

        runOnUiThread(() -> {
            try {
                if (browseFiles) {
                    startActivityForResult(buildFileBrowserIntent(), REQUEST_PICK_GIF);
                } else {
                    try {
                        Intent gallery = new Intent(Intent.ACTION_PICK,
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
                        gallery.setType("image/*");
                        gallery.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivityForResult(gallery, REQUEST_PICK_GIF);
                    } catch (Exception galleryError) {
                        log("无法打开相册选择器，改用文件选择: " + galleryError);
                        startActivityForResult(buildFileBrowserIntent(), REQUEST_PICK_GIF);
                    }
                }
            } catch (Exception e) {
                String callbackId;
                synchronized (stateLock) {
                    converting = false;
                    callbackId = pendingPickCallback;
                    pendingPickCallback = null;
                }
                resolveCallback(callbackId, errorJson("无法打开图片选择器：" + e.getMessage()));
            }
        });
    }

    private Intent buildFileBrowserIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    private void onChooseVideo(String id, int size, int quality) {
        if (id == null) return;
        synchronized (stateLock) {
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候再选择短视频。"));
                return;
            }
            if (converting || pendingPickCallback != null || pendingVideoCallback != null) {
                resolveCallback(id, errorJson("正在处理上一步操作，请稍候。"));
                return;
            }
            converting = true;
            pendingVideoCallback = id;
            pendingVideoSize = size;
            pendingVideoQuality = quality;
        }
        runOnUiThread(() -> {
            try {
                Intent gallery = new Intent(Intent.ACTION_PICK,
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
                gallery.setType("video/*");
                gallery.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(gallery, REQUEST_PICK_VIDEO);
            } catch (Exception galleryError) {
                log("无法打开视频相册，改用文件选择: " + galleryError);
                try {
                    startActivityForResult(buildVideoBrowserIntent(), REQUEST_PICK_VIDEO);
                } catch (Exception e) {
                    failPendingVideo("无法打开视频选择器：" + e.getMessage());
                }
            }
        });
    }

    private Intent buildVideoBrowserIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    private void failPendingVideo(String message) {
        String callbackId;
        synchronized (stateLock) {
            callbackId = pendingVideoCallback;
            pendingVideoCallback = null;
            converting = false;
        }
        if (callbackId != null) resolveCallback(callbackId, errorJson(message));
        log("短视频处理失败: " + message);
    }

    private void cancelPendingVideo() {
        String callbackId;
        synchronized (stateLock) {
            callbackId = pendingVideoCallback;
            pendingVideoCallback = null;
            converting = false;
        }
        resolveCallback(callbackId, cancelledJson());
    }

    private void showVideoTrimDialog(Uri uri, VideoConverter.Info info) {
        if (isFinishing()) {
            failPendingVideo("界面已关闭");
            return;
        }
        int durationUnits = (int) Math.floor(info.durationMs / 100.0);
        if (durationUnits < VideoConverter.MIN_CLIP_MS / VideoConverter.GIF_DELAY_MS) {
            failPendingVideo("视频太短，至少需要 1 秒");
            return;
        }

        final int startMax = Math.max(0, durationUnits - 10);
        final int initialLength = Math.max(10,
                Math.min(30, Math.min(50, durationUnits)));
        final int maxLength = Math.min(50, durationUnits);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, pad, pad, pad);

        ImageView preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setBackgroundColor(Color.rgb(24, 24, 28));
        box.addView(preview, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));

        TextView infoText = new TextView(this);
        infoText.setText(String.format(Locale.US,
                "视频时长 %.1f 秒；可自选 1–5 秒片段。下一步选择 1:1 裁剪区域，确认后再生成 GIF 和头像。",
                info.durationMs / 1000.0));
        infoText.setTextSize(13);
        infoText.setTextColor(Color.DKGRAY);
        infoText.setPadding(0, dp(10), 0, 0);
        box.addView(infoText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView startLabel = new TextView(this);
        startLabel.setTextSize(14);
        startLabel.setText("开始：0.0 秒");
        startLabel.setPadding(0, dp(8), 0, 0);
        box.addView(startLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        SeekBar startSeek = new SeekBar(this);
        startSeek.setMax(startMax);
        startSeek.setProgress(0);
        box.addView(startSeek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView lengthLabel = new TextView(this);
        lengthLabel.setTextSize(14);
        lengthLabel.setText(String.format(Locale.US, "片段：%.1f 秒",
                initialLength / 10.0));
        lengthLabel.setPadding(0, dp(8), 0, 0);
        box.addView(lengthLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        SeekBar lengthSeek = new SeekBar(this);
        lengthSeek.setMax(Math.max(0, maxLength - 10));
        lengthSeek.setProgress(initialLength - 10);
        box.addView(lengthSeek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(this);
        hint.setText("GIF 为 320×320、10 帧/秒；头像最多 27 帧。生成后仍可再次调整裁剪。");
        hint.setTextSize(12);
        hint.setTextColor(Color.GRAY);
        hint.setPadding(0, dp(10), 0, 0);
        box.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("选择视频片段（1–5 秒）")
                .setView(box)
                .setNegativeButton("取消", (d, w) -> cancelPendingVideo())
                .setPositiveButton("下一步：裁剪", null)
                .create();
        dialog.setOnCancelListener(d -> cancelPendingVideo());

        final int[] previewGeneration = {0};
        Runnable refreshLabels = () -> {
            int startUnits = startSeek.getProgress();
            int lengthUnits = 10 + lengthSeek.getProgress();
            startLabel.setText(String.format(Locale.US, "开始：%.1f 秒", startUnits / 10.0));
            lengthLabel.setText(String.format(Locale.US, "片段：%.1f 秒", lengthUnits / 10.0));
        };

        startSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int lengthUnits = 10 + lengthSeek.getProgress();
                int maxLen = Math.max(10, Math.min(50, durationUnits - progress));
                if (lengthUnits > maxLen) lengthUnits = maxLen;
                if (lengthUnits < 10) lengthUnits = 10;
                int newMax = Math.max(0, maxLen - 10);
                if (lengthSeek.getMax() != newMax) lengthSeek.setMax(newMax);
                int newProgress = lengthUnits - 10;
                if (lengthSeek.getProgress() != newProgress) lengthSeek.setProgress(newProgress);
                refreshLabels.run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                int generation = ++previewGeneration[0];
                loadVideoPreview(uri, info, preview, seekBar.getProgress() * 100L,
                        dialog, generation, previewGeneration);
            }
        });
        lengthSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                refreshLabels.run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        dialog.show();
        refreshLabels.run();
        loadVideoPreview(uri, info, preview, 0, dialog,
                ++previewGeneration[0], previewGeneration);

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int startUnits = startSeek.getProgress();
            int lengthUnits = 10 + lengthSeek.getProgress();
            int startMs = startUnits * VideoConverter.GIF_DELAY_MS;
            int endMs = startUnits * VideoConverter.GIF_DELAY_MS
                    + lengthUnits * VideoConverter.GIF_DELAY_MS;
            String callbackId;
            int size;
            int quality;
            synchronized (stateLock) {
                callbackId = pendingVideoCallback;
                size = pendingVideoSize;
                quality = pendingVideoQuality;
            }
            if (callbackId == null) {
                synchronized (stateLock) {
                    converting = false;
                }
                dialog.dismiss();
                return;
            }
            dialog.dismiss();
            Toast.makeText(MainActivity.this,
                    "正在准备裁剪预览…", Toast.LENGTH_SHORT).show();
            log("已选择短视频片段: " + startMs + "-" + endMs + "ms，下一步选择裁剪");
            prepareVideoCrop(uri, startMs, endMs, size, quality, callbackId);
        });
    }

    private void prepareVideoCrop(Uri uri, int startMs, int endMs,
                                  int size, int quality, String callbackId) {
        convertExecutor.execute(() -> {
            Bitmap preview = null;
            try {
                VideoConverter.Info info = VideoConverter.readInfo(this, uri);
                preview = VideoConverter.previewFrame(this, uri, info, startMs, 1024);
                if (preview == null) throw new IOException("无法读取裁剪预览");
                final Bitmap cropPreview = preview;
                mainHandler.post(() -> {
                    if (isFinishing()) {
                        if (!cropPreview.isRecycled()) cropPreview.recycle();
                        synchronized (stateLock) {
                            converting = false;
                            if (callbackId.equals(pendingVideoCallback)) {
                                pendingVideoCallback = null;
                            }
                        }
                        resolveCallback(callbackId, errorJson("界面已关闭"));
                        return;
                    }
                    showCropDialog(cropPreview, CropSpec.CENTER, "选择裁剪区域（1:1）",
                            crop -> {
                                synchronized (stateLock) {
                                    if (!callbackId.equals(pendingVideoCallback)) return;
                                    pendingVideoCallback = null;
                                }
                                Toast.makeText(MainActivity.this,
                                        "正在生成 GIF 和头像预览…", Toast.LENGTH_SHORT).show();
                                convertVideoAndResolve(uri, startMs, endMs, size, quality,
                                        callbackId, crop);
                            },
                            () -> {
                                synchronized (stateLock) {
                                    if (!callbackId.equals(pendingVideoCallback)) return;
                                }
                                cancelPendingVideo();
                            });
                });
            } catch (Throwable t) {
                if (preview != null && !preview.isRecycled()) preview.recycle();
                String message = friendlyError(t);
                synchronized (stateLock) {
                    converting = false;
                    if (callbackId.equals(pendingVideoCallback)) {
                        pendingVideoCallback = null;
                    }
                }
                resolveCallback(callbackId, errorJson("读取裁剪预览失败：" + message));
                log("读取裁剪预览失败: " + message);
            }
        });
    }

    private void loadVideoPreview(Uri uri, VideoConverter.Info info, ImageView preview,
                                  long timeMs, AlertDialog dialog, int generation,
                                  int[] previewGeneration) {
        convertExecutor.execute(() -> {
            try {
                Bitmap bitmap = VideoConverter.previewFrame(MainActivity.this, uri,
                        info, timeMs, 640);
                mainHandler.post(() -> {
                    if (previewGeneration[0] != generation) {
                        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                        return;
                    }
                    if (dialog.isShowing()) {
                        preview.setImageBitmap(bitmap);
                    } else if (bitmap != null && !bitmap.isRecycled()) {
                        bitmap.recycle();
                    }
                });
            } catch (Throwable ignored) {
            }
        });
    }

    private void convertVideoAndResolve(Uri uri, int startMs, int endMs,
                                        int size, int quality, String callbackId) {
        convertVideoAndResolve(uri, startMs, endMs, size, quality, callbackId,
                CropSpec.CENTER);
    }

    private void convertVideoAndResolve(Uri uri, int startMs, int endMs,
                                        int size, int quality, String callbackId,
                                        CropSpec crop) {
        final CropSpec actualCrop = crop == null ? CropSpec.CENTER : crop;
        convertExecutor.execute(() -> {
            try {
                VideoConverter.Result result = VideoConverter.convert(
                        MainActivity.this, getContentResolver(), uri,
                        startMs, endMs, size, quality, actualCrop);
                PreparedAvatar avatar = result.avatar;
                synchronized (stateLock) {
                    prepared = avatar;
                    operation = newOperationState("idle", "", 0, null, "");
                    converting = false;
                    videoSourceUri = uri;
                    videoClipStartMs = result.clipStartMs;
                    videoClipEndMs = result.clipEndMs;
                    videoGifBytes = result.gifData;
                    currentCrop = actualCrop.normalized(
                            avatar.sourceWidth, avatar.sourceHeight);
                }
                JSONObject response = new JSONObject();
                response.put("ok", true);
                response.put("info", fileInfo(avatar));
                response.put("preview", previewDataUrl(avatar));
                resolveCallback(callbackId, response);
                log("短视频转换完成：GIF " + result.gifFrames + " 帧，"
                        + (result.gifData == null ? 0 : result.gifData.length)
                        + " 字节；头像 " + avatar.outFrames + " 帧，"
                        + avatar.outBytes + " 字节");
            } catch (Throwable t) {
                String message = friendlyError(t);
                synchronized (stateLock) {
                    converting = false;
                }
                resolveCallback(callbackId, errorJson(message));
                log("短视频转换失败: " + message);
            }
        });
    }

    private void reconvertVideoAndResolve(Uri uri, int startMs, int endMs,
                                          int size, int quality, String callbackId,
                                          CropSpec crop) {
        final CropSpec actualCrop = crop == null ? CropSpec.CENTER : crop;
        convertExecutor.execute(() -> {
            try {
                PreparedAvatar avatar = VideoConverter.prepareAvatar(
                        MainActivity.this, getContentResolver(), uri,
                        startMs, endMs, size, quality, actualCrop);
                synchronized (stateLock) {
                    prepared = avatar;
                    operation = newOperationState("idle", "", 0, null, "");
                    converting = false;
                    currentCrop = actualCrop.normalized(
                            avatar.sourceWidth, avatar.sourceHeight);
                }
                JSONObject response = new JSONObject();
                response.put("ok", true);
                response.put("info", fileInfo(avatar));
                response.put("preview", previewDataUrl(avatar));
                resolveCallback(callbackId, response);
                log("视频头像重新生成完成：" + avatar.outFrames + " 帧，"
                        + avatar.outBytes + " 字节");
            } catch (Throwable t) {
                String message = friendlyError(t);
                synchronized (stateLock) {
                    converting = false;
                }
                resolveCallback(callbackId, errorJson(message));
                log("视频头像重新生成失败: " + message);
            }
        });
    }

    private void onReconvert(String id, int size, int quality) {
        if (id == null) return;
        Uri sourceUri = null;
        boolean video = false;
        int videoStart = 0;
        int videoEnd = 0;
        CropSpec crop;
        synchronized (stateLock) {
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候。"));
                return;
            }
            if (converting || pendingPickCallback != null || pendingVideoCallback != null) {
                resolveCallback(id, errorJson("正在处理上一步操作，请稍候。"));
                return;
            }
            if (prepared == null) {
                resolveCallback(id, errorJson("请先选择一张动图或短视频。"));
                return;
            }
            if ("视频".equals(prepared.sourceFormat)) {
                if (videoSourceUri == null || videoClipEndMs <= videoClipStartMs) {
                    resolveCallback(id, errorJson("视频信息已失效，请重新选择短视频。"));
                    return;
                }
                video = true;
                sourceUri = videoSourceUri;
                videoStart = videoClipStartMs;
                videoEnd = videoClipEndMs;
            } else {
                sourceUri = Uri.parse(prepared.sourcePath);
            }
            converting = true;
            crop = currentCrop == null ? CropSpec.CENTER : currentCrop;
        }
        if (video) {
            reconvertVideoAndResolve(sourceUri, videoStart, videoEnd, size, quality, id, crop);
        } else {
            convertAndResolve(sourceUri, size, quality, id, crop);
        }
    }

    private interface CropResultCallback {
        void onCrop(CropSpec crop);
    }

    private void onRecrop(String id, int size, int quality) {
        if (id == null) return;
        Uri sourceUri = null;
        boolean video = false;
        int videoStart = 0;
        int videoEnd = 0;
        final CropSpec initialCrop;
        synchronized (stateLock) {
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候。"));
                return;
            }
            if (converting || pendingPickCallback != null || pendingVideoCallback != null) {
                resolveCallback(id, errorJson("正在处理上一步操作，请稍候。"));
                return;
            }
            if (prepared == null) {
                resolveCallback(id, errorJson("请先选择一张动图或短视频。"));
                return;
            }
            if ("视频".equals(prepared.sourceFormat)) {
                if (videoSourceUri == null || videoClipEndMs <= videoClipStartMs) {
                    resolveCallback(id, errorJson("视频信息已失效，请重新选择短视频。"));
                    return;
                }
                video = true;
                sourceUri = videoSourceUri;
                videoStart = videoClipStartMs;
                videoEnd = videoClipEndMs;
            } else {
                sourceUri = Uri.parse(prepared.sourcePath);
            }
            converting = true;
            initialCrop = currentCrop == null ? CropSpec.CENTER : currentCrop;
        }

        final boolean useVideo = video;
        final Uri src = sourceUri;
        final int vStart = videoStart;
        final int vEnd = videoEnd;
        convertExecutor.execute(() -> {
            Bitmap preview = null;
            try {
                if (useVideo) {
                    VideoConverter.Info info = VideoConverter.readInfo(this, src);
                    preview = VideoConverter.previewFrame(
                            this, src, info, vStart, 1024);
                } else {
                    preview = GifConverter.previewFrame(
                            getContentResolver(), src, 1024);
                }
                if (preview == null) throw new IOException("无法读取裁剪预览");
                final Bitmap cropPreview = preview;
                mainHandler.post(() -> {
                    if (isFinishing()) {
                        if (!cropPreview.isRecycled()) cropPreview.recycle();
                        synchronized (stateLock) {
                            converting = false;
                        }
                        resolveCallback(id, errorJson("界面已关闭"));
                        return;
                    }
                    showCropDialog(cropPreview, initialCrop,
                            crop -> {
                                if (useVideo) {
                                    convertVideoAndResolve(src, vStart, vEnd,
                                            size, quality, id, crop);
                                } else {
                                    convertAndResolve(src, size, quality, id, crop);
                                }
                            },
                            () -> {
                                synchronized (stateLock) {
                                    converting = false;
                                }
                                resolveCallback(id, cancelledJson());
                            });
                });
            } catch (Throwable t) {
                if (preview != null && !preview.isRecycled()) preview.recycle();
                String message = friendlyError(t);
                synchronized (stateLock) {
                    converting = false;
                }
                resolveCallback(id, errorJson("读取裁剪预览失败：" + message));
                log("读取裁剪预览失败: " + message);
            }
        });
    }

    private void showCropDialog(final Bitmap preview, CropSpec initialCrop,
                                final CropResultCallback onCrop,
                                final Runnable onCancel) {
        showCropDialog(preview, initialCrop, "调整裁剪（1:1）", onCrop, onCancel);
    }

    private void showCropDialog(final Bitmap preview, CropSpec initialCrop, String title,
                                final CropResultCallback onCrop,
                                final Runnable onCancel) {
        if (isFinishing()) {
            if (preview != null && !preview.isRecycled()) preview.recycle();
            if (onCancel != null) onCancel.run();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, pad);

        CropView cropView = new CropView(this);
        cropView.setImage(preview, initialCrop);
        box.addView(cropView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));

        TextView hint = new TextView(this);
        hint.setText("拖动画面选择裁剪位置，双指缩放；也可用下方按钮缩放。裁剪框固定为 1:1。");
        hint.setTextSize(12);
        hint.setTextColor(Color.DKGRAY);
        hint.setPadding(0, dp(10), 0, 0);
        box.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        Button zoomOut = new Button(this);
        zoomOut.setText("缩小");
        Button reset = new Button(this);
        reset.setText("重置");
        Button zoomIn = new Button(this);
        zoomIn.setText("放大");
        LinearLayout.LayoutParams controlParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        controls.addView(zoomOut, controlParams);
        controls.addView(reset, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        controls.addView(zoomIn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        zoomOut.setOnClickListener(v -> cropView.zoomBy(0.8f));
        reset.setOnClickListener(v -> cropView.resetCrop());
        zoomIn.setOnClickListener(v -> cropView.zoomBy(1.25f));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setNegativeButton("取消", (d, w) -> {
                    if (onCancel != null) onCancel.run();
                })
                .setPositiveButton("使用这个区域", null)
                .create();
        dialog.setOnCancelListener(d -> {
            if (onCancel != null) onCancel.run();
        });
        dialog.setOnDismissListener(d -> {
            if (preview != null && !preview.isRecycled()) preview.recycle();
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            CropSpec crop = cropView.getCropSpec();
            dialog.dismiss();
            if (onCrop != null) onCrop.onCrop(crop);
        });
    }

    private void convertAndResolve(Uri uri, int size, int quality, String callbackId) {
        convertAndResolve(uri, size, quality, callbackId, CropSpec.CENTER);
    }

    private void convertAndResolve(Uri uri, int size, int quality, String callbackId,
                                   CropSpec crop) {
        final CropSpec actualCrop = crop == null ? CropSpec.CENTER : crop;
        convertExecutor.execute(() -> {
            try {
                PreparedAvatar avatar = GifConverter.prepare(
                        getContentResolver(), uri, size, quality, actualCrop);
                synchronized (stateLock) {
                    prepared = avatar;
                    operation = newOperationState("idle", "", 0, null, "");
                    converting = false;
                    videoSourceUri = null;
                    videoClipStartMs = 0;
                    videoClipEndMs = 0;
                    videoGifBytes = null;
                    currentCrop = actualCrop.normalized(
                            avatar.sourceWidth, avatar.sourceHeight);
                }
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("info", fileInfo(avatar));
                result.put("preview", previewDataUrl(avatar));
                resolveCallback(callbackId, result);
                log("动图转换完成：" + avatar.sourceFormat + "，"
                        + avatar.outFrames + " 帧，" + avatar.outBytes + " 字节");
            } catch (Throwable t) {
                String message = friendlyError(t);
                synchronized (stateLock) {
                    converting = false;
                }
                resolveCallback(callbackId, errorJson(message));
                log("动图转换失败: " + message);
            }
        });
    }

    private boolean isOperationWorking() {
        return "working".equals(operation.optString("state"));
    }

    private void onStartLogin(String id) {
        if (id == null) return;
        synchronized (stateLock) {
            if (account != null) {
                resolveCallback(id, errorJson("当前已经登录。"));
                return;
            }
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候。"));
                return;
            }
            if (!accountChecked) {
                resolveCallback(id, errorJson("正在检查账号，请稍候。"));
                return;
            }
            if (!startupError.isEmpty()) {
                resolveCallback(id, errorJson(startupError));
                return;
            }
            login = newLoginState("waiting", "请在打开的网易云官方页面完成登录。");
        }
        resolveCallback(id, okJson());
        log("打开网易云登录页，释放后台页面并清理旧网页会话");
        runOnUiThread(() -> {
            destroyWorker();
            clearWebSessionData();
            try {
                startActivityForResult(new Intent(this, LoginActivity.class), REQUEST_LOGIN);
            } catch (Exception e) {
                String message = "无法打开登录页：" + e.getMessage();
                synchronized (stateLock) {
                    login = newLoginState("error", message);
                }
                log(message);
                setupWorker();
            }
        });
    }

    private void onLogout(String id) {
        if (id == null) return;
        synchronized (stateLock) {
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候。"));
                return;
            }
        }
        networkExecutor.execute(() -> {
            try {
                if (workerReady) {
                    workerJson("/api/logout", "POST", null);
                }
            } catch (Throwable t) {
                log("退出接口调用失败: " + friendlyError(t));
            }
            try {
                CookieManager cookieManager = CookieManager.getInstance();
                cookieManager.removeAllCookies(null);
                cookieManager.flush();
            } catch (Throwable t) {
                log("清除 Cookie 失败: " + friendlyError(t));
            }
            synchronized (stateLock) {
                account = null;
                accountChecked = true;
                startupError = "";
                login = newLoginState("idle", "");
                operation = newOperationState("idle", "", 0, null, "");
            }
            log("已退出登录");
            resolveCallback(id, okJson());
        });
    }

    private void onStartUpload(String id) {
        if (id == null) return;
        PreparedAvatar avatar;
        synchronized (stateLock) {
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候。"));
                return;
            }
            if (prepared == null) {
                resolveCallback(id, errorJson("请先选择一张动图。"));
                return;
            }
            if (account == null) {
                resolveCallback(id, errorJson("请先登录网易云音乐。"));
                return;
            }
            if (!workerReady) {
                resolveCallback(id, errorJson("网易云组件还未就绪，请稍后重试。"));
                return;
            }
            avatar = prepared;
            operation = newOperationState("working", "准备上传…", 5, null, "");
        }
        resolveCallback(id, okJson());
        log("开始更换头像");
        uploadExecutor.execute(() -> runUpload(avatar));
    }

    private void onRetryWorker(String id) {
        if (id == null) return;
        synchronized (stateLock) {
            if (isOperationWorking()) {
                resolveCallback(id, errorJson("正在更换头像，请稍候。"));
                return;
            }
            accountChecked = false;
            startupError = "";
            workerReady = false;
        }
        resolveCallback(id, okJson());
        checkAfterLogin = false;
        log("重试连接网易云");
        runOnUiThread(this::setupWorker);
    }

    private void onOpenLogs(String id) {
        final String text;
        synchronized (logLock) {
            if (logLines.isEmpty()) {
                text = "暂无日志";
            } else {
                StringBuilder sb = new StringBuilder();
                for (String line : logLines) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
                text = sb.toString();
            }
        }
        resolveCallback(id, okJson());
        runOnUiThread(() -> new AlertDialog.Builder(this)
                .setTitle("最近日志")
                .setMessage(text)
                .setPositiveButton("关闭", null)
                .show());
    }

    private void onGetPreview(String id) {
        if (id == null) return;
        PreparedAvatar avatar;
        synchronized (stateLock) {
            avatar = prepared;
        }
        if (avatar == null) {
            resolveCallback(id, errorJson("还没有选择动图。"));
            return;
        }
        JSONObject result = new JSONObject();
        try {
            result.put("ok", true);
            result.put("preview", previewDataUrl(avatar));
        } catch (Exception e) {
            result = errorJson("生成预览失败：" + e);
        }
        resolveCallback(id, result);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_LOGIN) {
            try {
                CookieManager.getInstance().flush();
            } catch (Exception ignored) {
            }
            synchronized (stateLock) {
                accountChecked = false;
                startupError = "";
                login = newLoginState("waiting", "正在检查登录状态…");
            }
            checkAfterLogin = true;
            log("已从登录页返回，正在重新加载网易云组件");
            runOnUiThread(this::setupWorker);
        } else if (requestCode == REQUEST_PICK_GIF) {
            String callbackId;
            int size;
            int quality;
            synchronized (stateLock) {
                callbackId = pendingPickCallback;
                pendingPickCallback = null;
                size = pendingPickSize;
                quality = pendingPickQuality;
            }
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                synchronized (stateLock) {
                    converting = false;
                }
                resolveCallback(callbackId, cancelledJson());
                return;
            }
            final Uri uri = data.getData();
            if (callbackId == null) {
                synchronized (stateLock) {
                    converting = false;
                }
                log("收到动图，但没有等待中的界面回调");
                return;
            }
            log("开始转换动图");
            convertAndResolve(uri, size, quality, callbackId);
        } else if (requestCode == REQUEST_PICK_VIDEO) {
            String callbackId;
            synchronized (stateLock) {
                callbackId = pendingVideoCallback;
            }
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                cancelPendingVideo();
                return;
            }
            if (callbackId == null) {
                synchronized (stateLock) {
                    converting = false;
                }
                log("收到视频，但没有等待中的界面回调");
                return;
            }
            final Uri uri = data.getData();
            log("已选择视频，读取视频信息");
            convertExecutor.execute(() -> {
                try {
                    VideoConverter.Info info = VideoConverter.readInfo(this, uri);
                    mainHandler.post(() -> showVideoTrimDialog(uri, info));
                } catch (Throwable t) {
                    mainHandler.post(() -> failPendingVideo(
                            "读取视频信息失败：" + friendlyError(t)));
                }
            });
        }
    }

    private JSONObject cancelledJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("cancelled", true);
        } catch (Exception ignored) {
        }
        return o;
    }

    private void onSaveGif(String id) {
        if (id == null) return;
        synchronized (stateLock) {
            if (videoGifBytes == null || prepared == null
                    || !"视频".equals(prepared.sourceFormat)) {
                resolveCallback(id, errorJson("当前没有可保存的短视频 GIF。"));
                return;
            }
            if (pendingSaveGifCallback != null) {
                resolveCallback(id, errorJson("正在保存上一个 GIF，请稍候。"));
                return;
            }
            pendingSaveGifCallback = id;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            // The bridge method is called from a WebView JavaBridge thread.
            // requestPermissions() belongs on the UI thread.
            runOnUiThread(() -> {
                try {
                    requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                            REQUEST_SAVE_GIF_PERMISSION);
                } catch (Throwable t) {
                    String callbackId;
                    synchronized (stateLock) {
                        callbackId = pendingSaveGifCallback;
                        pendingSaveGifCallback = null;
                    }
                    resolveCallback(callbackId, errorJson("无法申请存储权限：" + friendlyError(t)));
                }
            });
            return;
        }
        saveGifAsync();
    }

    private void saveGifAsync() {
        final String callbackId;
        final byte[] bytes;
        synchronized (stateLock) {
            callbackId = pendingSaveGifCallback;
            pendingSaveGifCallback = null;
            bytes = videoGifBytes;
        }
        if (callbackId == null) return;
        if (bytes == null) {
            resolveCallback(callbackId, errorJson("GIF 数据不存在，请重新选择短视频。"));
            return;
        }
        networkExecutor.execute(() -> {
            try {
                String filename = saveGifToGallery(bytes);
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("name", filename);
                result.put("album", Environment.DIRECTORY_PICTURES + "/" + ALBUM_NAME);
                resolveCallback(callbackId, result);
                log("GIF 已保存到相册: " + filename);
            } catch (Throwable t) {
                String message = friendlyError(t);
                resolveCallback(callbackId, errorJson("保存 GIF 失败：" + message));
                log("保存 GIF 失败: " + message);
            }
        });
    }

    private String saveGifToGallery(byte[] bytes) throws IOException {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                .format(new Date());
        String filename = "WYAvatar_" + stamp + ".gif";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
            values.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/" + ALBUM_NAME);
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri item = getContentResolver().insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (item == null) throw new IOException("无法在相册中创建文件");
            try {
                try (OutputStream out = getContentResolver().openOutputStream(item)) {
                    if (out == null) throw new IOException("无法写入相册文件");
                    out.write(bytes);
                }
            } catch (IOException e) {
                try {
                    getContentResolver().delete(item, null, null);
                } catch (Exception ignored) {
                }
                throw e;
            } catch (Exception e) {
                try {
                    getContentResolver().delete(item, null, null);
                } catch (Exception ignored) {
                }
                throw new IOException("写入相册失败：" + e.getMessage(), e);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            getContentResolver().update(item, done, null, null);
        } else {
            File dir = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    ALBUM_NAME);
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建相册目录");
            File file = new File(dir, filename);
            try (OutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
            }
            MediaScannerConnection.scanFile(this,
                    new String[]{file.getAbsolutePath()},
                    new String[]{"image/gif"}, null);
        }
        return filename;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_SAVE_GIF_PERMISSION) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                saveGifAsync();
            } else {
                String callbackId;
                synchronized (stateLock) {
                    callbackId = pendingSaveGifCallback;
                    pendingSaveGifCallback = null;
                }
                resolveCallback(callbackId, errorJson("需要存储权限才能保存 GIF 到相册"));
            }
        }
    }

    private void setOperation(String state, String message, int progress,
                              JSONObject result, String error) {
        synchronized (stateLock) {
            operation = newOperationState(state, message, progress, result, error);
        }
    }

    private void runUpload(PreparedAvatar avatar) {
        try {
            setOperation("working", "正在申请上传凭证…", 15, null, "");
            JSONObject alloc = allocUploadToken();
            String token = alloc.optString("token");
            String objectKey = alloc.optString("objectKey");
            String docId = alloc.optString("docId");
            log("上传凭证已获取，docId=" + docId);

            setOperation("working", "正在上传动图…", 35, null, "");
            try {
                uploadBytesToNos(token, objectKey, avatar.data);
            } catch (Throwable firstError) {
                log("上传失败，重新申请凭证重试: " + friendlyError(firstError));
                setOperation("working", "上传失败，正在重新申请并重试…", 42, null, "");
                alloc = allocUploadToken();
                token = alloc.optString("token");
                objectKey = alloc.optString("objectKey");
                docId = alloc.optString("docId");
                uploadBytesToNos(token, objectKey, avatar.data);
            }

            setOperation("working", "正在设置头像…", 74, null, "");
            String url = setAvatar(docId);
            log("头像已设置，docId=" + docId);

            setOperation("working", "正在回读字节，校验动画帧…", 88, null, "");
            JSONObject verify = verifyAvatarUrl(url, avatar.outFrames);
            if (!verify.optBoolean("ok", false)) {
                sleepQuietly(1200);
                verify = verifyAvatarUrl(url, avatar.outFrames);
            }
            if (!verify.optBoolean("ok", false)) {
                throw new IOException("头像已提交，但回读校验未通过："
                        + failedVariants(verify));
            }

            sleepQuietly(500);
            JSONObject freshAccount = null;
            try {
                freshAccount = fetchAccount();
            } catch (Throwable t) {
                log("上传后重新读取账号失败: " + friendlyError(t));
            }
            JSONObject accountForResult;
            synchronized (stateLock) {
                if (freshAccount != null) {
                    account = freshAccount;
                    accountChecked = true;
                    accountForResult = freshAccount;
                } else if (account != null) {
                    JSONObject cached = new JSONObject(account.toString());
                    cached.put("avatarUrl", url);
                    if (isDigits(docId)) {
                        cached.put("avatarImgId", Long.parseLong(docId));
                    }
                    account = cached;
                    accountForResult = cached;
                } else {
                    accountForResult = new JSONObject();
                }
            }

            JSONObject result = new JSONObject();
            result.put("avatar_url", url);
            result.put("nickname", accountForResult.optString("nickname"));
            result.put("frames", avatar.outFrames);
            result.put("out_bytes", avatar.outBytes);
            result.put("out_width", avatar.outWidth);
            result.put("out_height", avatar.outHeight);
            result.put("variants", verify.optJSONArray("variants") != null
                    ? verify.optJSONArray("variants") : new JSONArray());
            result.put("account_updated", accountForResult.length() > 0);
            setOperation("success", "头像已成功更换", 100, result, "");
            log("头像更换成功，帧数=" + avatar.outFrames);
        } catch (Throwable t) {
            String message = friendlyError(t);
            setOperation("error", "更换失败", 0, null, message);
            log("更换头像失败: " + message);
        }
    }

    private JSONObject allocUploadToken() throws IOException {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("filename", "a.jpg");
        form.put("ext", "jpg");
        form.put("type", "image");
        form.put("bucket", "yyimgs");
        form.put("local", "false");
        form.put("nos_product", "0");
        form.put("return_body", "{\"code\":200,\"size\":\"$(ObjectSize)\"}");
        JSONObject j = workerJson("/api/nos/token/alloc", "POST", form);
        int code = j.optInt("code");
        if (code != 200) {
            throw new IOException(apiMessage(j, "获取上传凭证失败。"));
        }
        JSONObject result = j.optJSONObject("result");
        if (result == null ||
                result.optString("token").isEmpty() ||
                result.optString("objectKey").isEmpty() ||
                result.optString("docId").isEmpty()) {
            throw new IOException("上传凭证缺少必要字段，请重试。");
        }
        return result;
    }

    private String getCheckToken() throws IOException {
        if (!workerReady) {
            throw new IOException("网易云页面还没有加载完成，请稍后重试。");
        }
        String id = "t" + requestSequence.incrementAndGet();
        CompletableFuture<String> future = new CompletableFuture<>();
        pending.put(id, future);
        String js = buildCheckTokenJs(id);
        mainHandler.post(() -> {
            WebView view = worker;
            if (view != null) view.evaluateJavascript(js, null);
        });
        try {
            String raw = future.get(46, TimeUnit.SECONDS);
            if (raw == null || raw.isEmpty()) {
                throw new IOException("获取安全令牌失败，请重试。");
            }
            if (raw.startsWith("ERR:")) {
                throw new IOException("获取安全令牌失败：" + raw.substring(4));
            }
            if (raw.length() <= 50) {
                throw new IOException("获取安全令牌失败，请重试。");
            }
            log("安全令牌长度=" + raw.length());
            return raw;
        } catch (TimeoutException e) {
            throw new IOException("获取安全令牌超时，请稍后重试。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("操作已中断。");
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("获取安全令牌失败：" + friendlyError(e));
        } finally {
            pending.remove(id);
        }
    }

    private String buildCheckTokenJs(String id) {
        return "(function(){var id=" + JSONObject.quote(id)
                + ";var K=" + JSONObject.quote(RISK_KEY)
                + ";var P=" + JSONObject.quote(PRODUCT_NUMBER)
                + ";var S=" + JSONObject.quote(WATCHMAN_SCRIPT)
                + ";function post(t){NAWorker.post(id,t==null?'ERR:empty':String(t));}"
                + "if(window.WM&&window.WM.getToken){try{window.WM.getToken(K,post);}"
                + "catch(e){post('ERR:'+e);}return;}"
                + "var existing=document.querySelector(\"script[src*=tool.min.js]\");"
                + "if(!existing){var s=document.createElement('script');s.src=S;"
                + "s.onload=function(){try{initWatchman({productNumber:P,onload:function(inst){"
                + "window.WM=inst;}});}catch(e){post('ERR:'+e);}};"
                + "s.onerror=function(){post('ERR:script');};"
                + "(document.head||document.documentElement).appendChild(s);}"
                + "var started=Date.now();var iv=setInterval(function(){"
                + "if(window.WM&&window.WM.getToken){clearInterval(iv);try{window.WM.getToken(K,post);}"
                + "catch(e){post('ERR:'+e);}}else if(Date.now()-started>38000){"
                + "clearInterval(iv);post('ERR:timeout');}},400);})();";
    }

    private String buildProfileSetAvatarJs(String id, String docId) {
        return "(function(){"
                + "var id=" + JSONObject.quote(id) + ";"
                + "var imgid=" + JSONObject.quote(docId) + ";"
                + "var key=" + JSONObject.quote(RISK_KEY) + ";"
                + "var posted=false;"
                + "function post(t){if(posted)return;posted=true;"
                + "NAWorker.post(id,t==null?'ERR:empty':String(t));}"
                + "function err(e){post('ERR:'+(e&&e.message?e.message:String(e)));}"
                + "function send(W){"
                + "try{"
                + "var wm=(W&&W.WM)||window.WM;"
                + "if(!wm||!wm.getToken){err('no_wm');return;}"
                + "wm.getToken(key,function(t){"
                + "try{"
                + "if(!t){err('empty_token');return;}"
                + "var body=new URLSearchParams({imgid:imgid,checkToken:String(t)}).toString();"
                + "var f=(W&&W.fetch)?W.fetch.bind(W):window.fetch.bind(window);"
                + "f('/api/user/avatar/upload/v1',{method:'POST',credentials:'include',"
                + "cache:'no-store',headers:{'Content-Type':'application/x-www-form-urlencoded'},"
                + "body:body}).then(function(r){return r.text();})"
                + ".then(function(txt){post(txt);})"
                + ".catch(function(e){err(e);});"
                + "}catch(e){err(e);}"
                + "});"
                + "}catch(e){err(e);}"
                + "}"
                + "setTimeout(function(){err('timeout');},45000);"
                + "var fr=document.getElementById('naProfileFrame');"
                + "if(!fr){"
                + "fr=document.createElement('iframe');"
                + "fr.id='naProfileFrame';"
                + "fr.style.cssText='position:fixed;left:-9999px;top:0;width:800px;height:600px;border:0;';"
                + "fr.src='https://music.163.com/user/update';"
                + "(document.body||document.documentElement).appendChild(fr);"
                + "}"
                + "var started=Date.now();"
                + "var iv=setInterval(function(){"
                + "try{"
                + "var W=fr.contentWindow;"
                + "if(W&&W.location&&W.location.pathname.indexOf('/user/update')>=0"
                + "&&W.WM&&W.WM.getToken){clearInterval(iv);send(W);}"
                + "else if(Date.now()-started>12000){clearInterval(iv);send(window);}"
                + "}catch(e){if(Date.now()-started>12000){clearInterval(iv);send(window);}}"
                + "},300);"
                + "})();";
    }

    private String setAvatar(String docId) throws IOException {
        if (!workerReady) {
            throw new IOException("网易云页面还没有加载完成，请稍后重试。");
        }
        String id = "a" + requestSequence.incrementAndGet();
        CompletableFuture<String> future = new CompletableFuture<>();
        pending.put(id, future);
        String js = buildProfileSetAvatarJs(id, docId);
        mainHandler.post(() -> {
            WebView view = worker;
            if (view != null) view.evaluateJavascript(js, null);
        });
        String raw;
        try {
            raw = future.get(65, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("操作已中断。");
        } catch (TimeoutException e) {
            throw new IOException("设置头像请求超时，请稍后重试。");
        } catch (Exception e) {
            throw new IOException("设置头像请求失败：" + friendlyError(e));
        } finally {
            pending.remove(id);
        }
        if (raw == null || raw.isEmpty()) {
            throw new IOException("设置头像请求失败，请稍后重试。");
        }
        if (raw.startsWith("ERR:")) {
            String detail = raw.substring(4);
            log("设置头像请求失败: " + detail);
            if ("no_wm".equals(detail)) {
                throw new IOException("网易云页面还没有准备好安全校验，请稍后重试。");
            }
            if ("empty_token".equals(detail)) {
                throw new IOException("获取安全令牌失败，请稍后重试。");
            }
            if ("timeout".equals(detail)) {
                throw new IOException("设置头像请求超时，请稍后重试。");
            }
            throw new IOException("设置头像请求失败，请稍后重试。");
        }
        JSONObject j;
        try {
            j = new JSONObject(raw);
        } catch (Exception e) {
            throw new IOException("网易云返回了无法解析的数据。");
        }
        int code = j.optInt("code");
        if (code != 200) {
            throw new IOException(apiMessage(j, "设置头像失败。"));
        }
        String url = j.optString("url");
        if (url == null || url.isEmpty()) {
            throw new IOException("头像上传成功但服务器没有返回头像地址。");
        }
        if (url.startsWith("//")) {
            url = "https:" + url;
        }
        return url;
    }

    private void uploadBytesToNos(String token, String objectKey, byte[] data)
            throws IOException {
        LinkedHashSet<String> hosts = candidateNosHosts();
        IOException last = null;
        for (String host : hosts) {
            if (host.endsWith("/")) {
                host = host.substring(0, host.length() - 1);
            }
            HttpURLConnection connection = null;
            try {
                URL url = new URL(host + "/yyimgs/" + objectKey
                        + "?offset=0&complete=true&version=1.0");
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(120000);
                connection.setUseCaches(false);
                connection.setRequestProperty("x-nos-token", token);
                connection.setRequestProperty("Content-Type", "image/webp");
                connection.setRequestProperty("User-Agent", "Mozilla/5.0");
                connection.setFixedLengthStreamingMode(data.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(data);
                }
                int status = connection.getResponseCode();
                String body = readConnectionBody(connection, status);
                if (status != 200) {
                    throw new IOException("NOS HTTP " + status + ": " + truncate(body, 300));
                }
                checkNosCallback(body);
                log("NOS 上传完成");
                return;
            } catch (IOException e) {
                last = e;
                log("NOS 上传节点失败: " + friendlyError(e));
            } catch (Throwable t) {
                last = new IOException(friendlyError(t), t);
                log("NOS 上传失败: " + friendlyError(t));
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        throw last != null ? last : new IOException("图片上传失败。");
    }

    private LinkedHashSet<String> candidateNosHosts() {
        LinkedHashSet<String> hosts = new LinkedHashSet<>();
        try {
            byte[] data = fetchBytes("https://wanproxy.127.net/lbs?version=1.0&bucketname=yyimgs",
                    8000, 15000);
            JSONObject j = new JSONObject(new String(data, StandardCharsets.UTF_8));
            JSONArray upload = j.optJSONArray("upload");
            if (upload != null) {
                for (int i = 0; i < upload.length(); i++) {
                    String host = upload.optString(i);
                    if (host == null || host.isEmpty()) continue;
                    if (!host.startsWith("http")) host = "https://" + host;
                    hosts.add(host);
                }
            }
        } catch (Throwable t) {
            log("NOS LBS 查询失败，使用备用节点");
        }
        hosts.add("https://nosup-hz1.127.net");
        return hosts;
    }

    private void checkNosCallback(String body) throws IOException {
        try {
            JSONObject j = new JSONObject(body);
            String callback = j.optString("callbackRetMsg");
            if (callback.isEmpty()) return;
            String decodedText = new String(Base64.decode(callback, Base64.DEFAULT),
                    StandardCharsets.UTF_8);
            JSONObject decoded = new JSONObject(decodedText);
            if (decoded.optInt("code", 200) != 200) {
                throw new IOException("NOS 回调校验失败：code=" + decoded.optInt("code"));
            }
        } catch (IOException e) {
            throw e;
        } catch (Throwable ignored) {
            // Some NOS nodes return a different body. HTTP 200 is enough here;
            // the avatar CDN check will verify the actual object.
        }
    }

    private JSONObject verifyAvatarUrl(String baseUrl, int expectedFrames) {
        String[][] variants = new String[][]{
                {"原图", ""},
                {"180×180", "?param=180y180"},
                {"140×140", "?param=140y140"},
                {"60×60", "?param=60y60"}
        };
        JSONArray results = new JSONArray();
        boolean allOk = true;
        for (String[] variant : variants) {
            String label = variant[0];
            String suffix = variant[1];
            JSONObject item = new JSONObject();
            try {
                byte[] data = fetchBytes(baseUrl + suffix, 15000, 30000);
                int frames = WebpInspector.countAnimationFrames(data);
                boolean isWebp = WebpInspector.isWebp(data);
                boolean animated = WebpInspector.isAnimatedWebp(data);
                boolean ok = animated && frames == expectedFrames;
                item.put("label", label);
                item.put("ok", ok);
                item.put("frames", frames);
                item.put("bytes", data.length);
                item.put("animated", animated);
                item.put("is_webp", isWebp);
                if (!ok) allOk = false;
            } catch (Throwable t) {
                allOk = false;
                try {
                    item.put("label", label);
                    item.put("ok", false);
                    item.put("frames", 0);
                    item.put("animated", false);
                    item.put("is_webp", false);
                    item.put("error", friendlyError(t));
                } catch (Exception ignored) {
                }
            }
            results.put(item);
        }
        JSONObject result = new JSONObject();
        try {
            result.put("ok", allOk);
            result.put("frames", expectedFrames);
            result.put("variants", results);
        } catch (Exception ignored) {
        }
        return result;
    }

    private String failedVariants(JSONObject verify) {
        StringBuilder sb = new StringBuilder();
        JSONArray variants = verify == null ? null : verify.optJSONArray("variants");
        if (variants != null) {
            for (int i = 0; i < variants.length(); i++) {
                JSONObject item = variants.optJSONObject(i);
                if (item == null || item.optBoolean("ok", false)) continue;
                if (sb.length() > 0) sb.append('、');
                sb.append(item.optString("label")).append("（")
                        .append(item.optInt("frames", 0)).append(" 帧）");
            }
        }
        return sb.length() > 0 ? sb.toString() : "未检测到动画";
    }

    private byte[] fetchBytes(String urlString, int connectTimeout, int readTimeout)
            throws IOException {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(urlString);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(readTimeout);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Pragma", "no-cache");
            int status = connection.getResponseCode();
            if (status != 200) {
                String body = readConnectionBody(connection, status);
                throw new IOException("HTTP " + status + ": " + truncate(body, 200));
            }
            try (InputStream input = connection.getInputStream()) {
                return readAll(input);
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private byte[] fetchBytes(String urlString) throws IOException {
        return fetchBytes(urlString, 15000, 30000);
    }

    private static String readConnectionBody(HttpURLConnection connection, int status)
            throws IOException {
        InputStream input = status >= 400 ? connection.getErrorStream()
                : connection.getInputStream();
        if (input == null) return "";
        try (InputStream in = input) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
            if (output.size() > 30 * 1024 * 1024) {
                throw new IOException("服务器返回的数据过大。");
            }
        }
        return output.toByteArray();
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String apiMessage(JSONObject json, String fallback) {
        int code = json.optInt("code", 0);
        String message = json.optString("message", "");
        if (code == 8821) {
            return message.isEmpty()
                    ? "网易云安全风控拦截了这次操作，请稍后重试。" : message;
        }
        if (code == 301 || code == 302 || code == 304) {
            return "登录状态可能已失效，请重新登录。";
        }
        if (!message.isEmpty()) return message;
        return fallback;
    }

    private static boolean isDigits(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static String friendlyError(Throwable throwable) {
        if (throwable == null) return "操作失败";
        String message = throwable.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = throwable.getClass().getSimpleName();
        }
        if (throwable instanceof SocketTimeoutException ||
                message.contains("timeout") || message.contains("超时")) {
            return "请求超时，请检查网络后重试。";
        }
        if (throwable instanceof UnknownHostException ||
                throwable instanceof ConnectException) {
            return "无法连接服务器，请检查网络。";
        }
        return message;
    }

    private void log(String message) {
        if (message == null) return;
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date())
                + " " + message;
        Log.i(TAG, message);
        synchronized (logLock) {
            while (logLines.size() >= MAX_LOG_LINES) {
                logLines.removeFirst();
            }
            logLines.addLast(line);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        networkExecutor.shutdownNow();
        convertExecutor.shutdownNow();
        uploadExecutor.shutdownNow();
        pending.clear();
        if (appWebView != null) {
            root.removeView(appWebView);
            appWebView.destroy();
            appWebView = null;
        }
        if (worker != null) {
            root.removeView(worker);
            worker.destroy();
            worker = null;
        }
    }
}
