package uk.optishield.nekora;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.*;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private static final String HOME = "https://nekora.optishield.uk/";
    private static final String START = HOME + "#home";
    private static final int FILE = 10, MEDIA = 11, STORAGE = 12;
    private WebView web;
    private ProgressBar progress;
    private ValueCallback<Uri[]> files;
    private PermissionRequest pendingMedia;
    private Runnable pendingDownload;

    private boolean trusted(Uri uri) {
        return uri != null && "https".equalsIgnoreCase(uri.getScheme())
            && "nekora.optishield.uk".equalsIgnoreCase(uri.getHost())
            && (uri.getPort() == -1 || uri.getPort() == 443) && uri.getUserInfo() == null;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        root.addView(progress, new FrameLayout.LayoutParams(-1, (int)(3 * getResources().getDisplayMetrics().density)));
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(root);
        root.requestApplyInsets();
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(true);
        CookieManager.getInstance().setAcceptCookie(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                if (!request.isForMainFrame() || trusted(request.getUrl())) return false;
                openExternal(request.getUrl());
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int value) {
                progress.setProgress(value);
                progress.setVisibility(value < 100 ? View.VISIBLE : View.GONE);
            }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (files != null) files.onReceiveValue(null);
                files = callback;
                try { startActivityForResult(params.createIntent(), FILE); }
                catch (Exception e) { files.onReceiveValue(null); files = null; }
                return true;
            }
            @Override public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> requestMedia(request));
            }
            @Override public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingMedia == request) pendingMedia = null;
            }
        });
        web.setDownloadListener((url, agent, disposition, mime, length) -> download(url, agent, disposition, mime));
        web.loadUrl(START);
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // Launcher: siempre empieza en Novedades de Nekora.
        web.loadUrl(START);
    }
    private void openExternal(Uri uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) return;
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); } catch (Exception ignored) {}
    }
    private void requestMedia(PermissionRequest request) {
        if (!trusted(request.getOrigin()) || !trusted(Uri.parse(web.getUrl() == null ? "" : web.getUrl())) || pendingMedia != null) { request.deny(); return; }
        ArrayList<String> permissions = new ArrayList<>();
        for (String resource : request.getResources()) {
            String p;
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) p = Manifest.permission.RECORD_AUDIO;
            else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) p = Manifest.permission.CAMERA;
            else { request.deny(); return; }
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED && !permissions.contains(p)) permissions.add(p);
        }
        if (permissions.isEmpty()) { request.grant(request.getResources()); return; }
        pendingMedia = request;
        requestPermissions(permissions.toArray(new String[0]), MEDIA);
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        boolean granted = results.length > 0;
        for (int result : results) granted &= result == PackageManager.PERMISSION_GRANTED;
        if (code == MEDIA && pendingMedia != null) {
            PermissionRequest r = pendingMedia; pendingMedia = null;
            if (granted && trusted(r.getOrigin()) && trusted(Uri.parse(web.getUrl()))) r.grant(r.getResources()); else r.deny();
        }
        if (code == STORAGE && pendingDownload != null) {
            Runnable job = pendingDownload; pendingDownload = null;
            if (granted) job.run();
        }
    }
    private void download(String url, String agent, String disposition, String mime) {
        Uri uri = Uri.parse(url);
        if (!trusted(uri)) { openExternal(uri); return; }
        Runnable job = () -> {
            try {
                String name = URLUtil.guessFileName(url, disposition, mime);
                DownloadManager.Request req = new DownloadManager.Request(uri);
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null) req.addRequestHeader("Cookie", cookie);
                if (agent != null) req.addRequestHeader("User-Agent", agent);
                req.setTitle(name).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                ((DownloadManager)getSystemService(DOWNLOAD_SERVICE)).enqueue(req);
            } catch (Exception e) { Toast.makeText(this, "No se pudo descargar el archivo", Toast.LENGTH_SHORT).show(); }
        };
        if (android.os.Build.VERSION.SDK_INT <= 28 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingDownload = job; requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, STORAGE);
        } else job.run();
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == FILE && files != null) {
            ValueCallback<Uri[]> cb = files; files = null;
            cb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
        }
    }
    @Override public void onBackPressed() {
        // Atrás cierra los paneles o vuelve a la pantalla anterior. Inicio no cierra la APK.
        String url = web.getUrl();
        if (url == null || !trusted(Uri.parse(url))) {
            web.loadUrl(START);
            return;
        }
        web.evaluateJavascript("typeof window.nekoraBack==='function' ? window.nekoraBack() : false", result -> {
            if (!"true".equals(result)) {
                String current = web.getUrl();
                if (current != null && current.contains("#chats/")) {
                    web.evaluateJavascript("if(typeof go==='function')go('chats');else location.hash='chats';", null);
                } else if (current == null || !current.endsWith("#home")) {
                    web.loadUrl(START);
                }
            }
        });
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        web.saveState(state); super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
        if (files != null) files.onReceiveValue(null);
        if (pendingMedia != null) pendingMedia.deny();
        web.destroy(); super.onDestroy();
    }
}
