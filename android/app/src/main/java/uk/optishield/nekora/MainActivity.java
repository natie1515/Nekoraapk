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
import java.util.Map;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayInputStream;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String HOME = "https://nekora.optishield.uk/";
    private static final String START = HOME + "#home";
    private static final int FILE = 10, MEDIA = 11, STORAGE = 12, NATIVE_AUDIO = 13, NOTIFICATIONS = 14;
    private WebView web;
    private NekoraUpdater updater;
    private ProgressBar progress;
    private ValueCallback<Uri[]> files;
    private PermissionRequest pendingMedia;
    private Runnable pendingDownload;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WebMessagePort voicePort;
    private MediaRecorder nativeRecorder;
    private File nativeFile;
    private String nativeId;
    private String pendingVoiceId;
    private long voiceStarted;
    private boolean foreground;
    private boolean voicePermissionGranted;
    private final Map<String, File> voiceFiles = new ConcurrentHashMap<>();
    private final Runnable voiceLimit = () -> finishNativeVoice(false);
    private final Runnable inboxCheck = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            InboxService.startFromActivity(MainActivity.this);
            mainHandler.postDelayed(this, 4000);
        }
    };
    private void checkNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("notificationAsked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationAsked", true).apply();
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, NOTIFICATIONS);
        } else InboxService.startFromActivity(this);
    }
    private String requestedStart(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())) {
            Uri uri = intent.getData();
            if (uri != null && "nekora.optishield.uk".equalsIgnoreCase(uri.getHost())
                    && uri.getUserInfo() == null
                    && (("https".equalsIgnoreCase(uri.getScheme()) && (uri.getPort() == -1 || uri.getPort() == 443))
                        || ("http".equalsIgnoreCase(uri.getScheme()) && (uri.getPort() == -1 || uri.getPort() == 80)))) {
                String path = uri.getPath();
                if (path != null && path.matches("/share/[rpusi]/[A-Za-z0-9_-]{1,100}/?")) {
                    return HOME.substring(0, HOME.length() - 1) + path;
                }
            }
        }
        String room = intent == null ? null : intent.getStringExtra(InboxService.EXTRA_ROOM);
        if (room != null && room.matches("[a-zA-Z0-9._-]{1,100}")) {
            intent.removeExtra(InboxService.EXTRA_ROOM);
            return HOME + "?notifyRoom=" + Uri.encode(room) + "#home";
        }
        return START;
    }
    private static final String VOICE_PATH = "/__nekora_native_voice/";


    private boolean trusted(Uri uri) {
        return uri != null && "https".equalsIgnoreCase(uri.getScheme())
            && "nekora.optishield.uk".equalsIgnoreCase(uri.getHost())
            && (uri.getPort() == -1 || uri.getPort() == 443) && uri.getUserInfo() == null;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        updater = new NekoraUpdater(this);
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
                if (!request.isForMainFrame()) return false;
                Uri uri = request.getUrl();
                if (isDownloadLink(uri)) {
                    if (request.hasGesture() && web.getUrl() != null && trusted(Uri.parse(web.getUrl())) && foreground) updater.start();
                    else Toast.makeText(MainActivity.this, "Pulsa Descargar para actualizar.", Toast.LENGTH_SHORT).show();
                    return true;
                }
                if (trusted(uri)) return false;
                openExternal(uri);
                return true;
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                disconnectVoice();
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (trusted(Uri.parse(url)) && voicePort == null) installVoiceBridge();
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (trusted(uri) && "GET".equals(request.getMethod()) && uri.getPath()!=null && uri.getPath().startsWith(VOICE_PATH)) {
                    String name = uri.getPath().substring(VOICE_PATH.length());
                    if (name.matches("[a-f0-9-]{36}\\.m4a")) {
                        File file = voiceFiles.get(name.substring(0, 36));
                        if (file != null) try {
                            return new WebResourceResponse("audio/mp4", null, 200, "OK",
                                Collections.singletonMap("Cache-Control", "no-store"), new FileInputStream(file));
                        } catch (Exception ignored) {}
                    }
                    return new WebResourceResponse("text/plain","UTF-8",404,"Not Found",
                        Collections.singletonMap("Cache-Control","no-store"),new ByteArrayInputStream(new byte[0]));
                }
                return super.shouldInterceptRequest(view, request);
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
        web.loadUrl(requestedStart(getIntent()));
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // Launcher: Novedades; aviso nativo: conversación seleccionada.
        web.loadUrl(requestedStart(intent));
    }
    private boolean isDownloadLink(Uri uri) {
        if (!trusted(uri) || uri.getPath() == null) return false;
        String path = uri.getPath().toLowerCase(java.util.Locale.ROOT).replaceAll("/+$", "");
        return path.matches("/(descargar|download|apk|download\\.html|nekora\\.apk|descargar/android|download/android|assets/downloads/nekora\\.apk)")
            || (path.isEmpty() && "1".equals(uri.getQueryParameter("descargar")));
    }
    private void openExternal(Uri uri) {
        if (uri == null || (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme()))) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
            Toast.makeText(this, "No hay una aplicación disponible para abrir el enlace.", Toast.LENGTH_SHORT).show();
        }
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
        if (code == NOTIFICATIONS) { if (granted) InboxService.startFromActivity(this); return; }
        if (code == MEDIA && pendingMedia != null) {
            PermissionRequest r = pendingMedia; pendingMedia = null;
            if (granted && trusted(r.getOrigin()) && web.getUrl() != null && trusted(Uri.parse(web.getUrl()))) r.grant(r.getResources()); else r.deny();
        }
        if (code == NATIVE_AUDIO && pendingVoiceId != null) {
            if (!granted) {
                String id = pendingVoiceId; pendingVoiceId = null; voicePermissionGranted = false;
                voiceError(id, "Permite el micrófono de Nekora en Ajustes de Android.");
            } else {
                voicePermissionGranted = true;
                if (foreground) startPendingNativeVoice();
            }
        }
        if (code == STORAGE && pendingDownload != null) {
            Runnable job = pendingDownload; pendingDownload = null;
            if (granted) job.run();
        }
    }
    // Canal Android -> página de primer nivel: no se añade JavascriptInterface a iframes.
    private void installVoiceBridge() {
        if (web == null || !trusted(Uri.parse(web.getUrl() == null ? "" : web.getUrl()))) return;
        try {
            WebMessagePort[] ports = web.createWebMessageChannel();
            voicePort = ports[0];
            final WebMessagePort current = voicePort;
            current.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                @Override public void onMessage(WebMessagePort port, WebMessage msg) {
                    if (port != voicePort || web == null || !trusted(Uri.parse(web.getUrl() == null ? "" : web.getUrl()))) return;
                    try {
                        JSONObject data = new JSONObject(msg.getData());
                        String type = data.optString("type"), id = data.optString("id");
                        if ("release".equals(type)) {
                            deleteVoiceFile(data.optString("token")); return;
                        }
                        if (!id.matches("[a-zA-Z0-9-]{1,80}")) return;
                        if ("start".equals(type)) requestNativeVoice(id);
                        else if ("cancel".equals(type)) {
                            if (id.equals(pendingVoiceId)) {
                                pendingVoiceId = null; voicePermissionGranted = false;
                                sendVoice("cancelled", id, null, 0, null);
                            } else if (id.equals(nativeId)) finishNativeVoice(true);
                        } else if ("stop".equals(type) && id.equals(nativeId)) finishNativeVoice(false);
                    } catch (Exception ignored) {}
                }
            }, mainHandler);
            web.postWebMessage(new WebMessage("nekora-native-voice-v1", new WebMessagePort[]{ports[1]}), Uri.parse(HOME));
        } catch (Exception ignored) {
            if (voicePort != null) try { voicePort.close(); } catch (Exception ignored2) {}
            voicePort = null;
        }
    }
    private void sendVoice(String type, String id, String token, long duration, String message) {
        if (voicePort == null || id == null) return;
        try {
            JSONObject data = new JSONObject();
            data.put("type", type); data.put("id", id);
            if (token != null) data.put("token", token);
            if (duration > 0) data.put("duration", duration);
            if (message != null) data.put("message", message);
            voicePort.postMessage(new WebMessage(data.toString()));
        } catch (Exception ignored) {}
    }
    private void voiceError(String id, String message) { sendVoice("error", id, null, 0, message); }
    private void requestNativeVoice(String id) {
        if (!foreground || nativeRecorder != null || pendingVoiceId != null || pendingMedia != null) {
            voiceError(id, "Finaliza la otra grabación o vuelve a abrir Nekora."); return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingVoiceId = id;
            voicePermissionGranted = false;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, NATIVE_AUDIO);
        } else startNativeVoice(id);
    }
    private void startPendingNativeVoice() {
        if (!foreground || !voicePermissionGranted || pendingVoiceId == null) return;
        String id = pendingVoiceId;
        pendingVoiceId = null; voicePermissionGranted = false;
        if (voicePort != null && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            startNativeVoice(id);
        else voiceError(id, "Permite el acceso al micrófono de Nekora.");
    }
    private void startNativeVoice(String id) {
        if (!foreground || voicePort == null || nativeRecorder != null) {
            voiceError(id, "El micrófono no está disponible ahora."); return;
        }
        // Primero voz con procesamiento del fabricante; si no es compatible,
        // micrófono normal AAC mono. Nunca graba en segundo plano.
        for (int source : new int[]{MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC}) {
            File file = null; MediaRecorder recorder = null;
            try {
                file = File.createTempFile("nekora-voice-", ".m4a", getCacheDir());
                recorder = android.os.Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
                recorder.setAudioSource(source);
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioChannels(1);
                recorder.setAudioEncodingBitRate(64000);
                recorder.setOutputFile(file.getAbsolutePath());
                recorder.prepare();
                recorder.start();
                nativeRecorder = recorder; nativeFile = file; nativeId = id;
                voiceStarted = SystemClock.elapsedRealtime();
                recorder.setOnErrorListener((mr, what, extra) -> {
                    if (mr == nativeRecorder) {
                        String errorId = nativeId;
                        voiceError(errorId, "Android interrumpió la grabación del micrófono.");
                        finishNativeVoice(true);
                    }
                });
                mainHandler.postDelayed(voiceLimit, 7200000L);
                sendVoice("started", id, null, 0, null);
                return;
            } catch (Exception failure) {
                if (recorder != null) try { recorder.release(); } catch (Exception ignored) {}
                if (file != null) file.delete();
            }
        }
        voiceError(id, "No se pudo abrir el micrófono. Activa Acceso al micrófono en Android y cierra otras apps que estén grabando.");
    }
    private void finishNativeVoice(boolean cancel) {
        MediaRecorder recorder = nativeRecorder;
        if (recorder == null) return;
        File file = nativeFile; String id = nativeId;
        long duration = Math.max(1, Math.round((SystemClock.elapsedRealtime()-voiceStarted)/1000.0));
        nativeRecorder = null; nativeFile = null; nativeId = null;
        mainHandler.removeCallbacks(voiceLimit);
        boolean ok = !cancel;
        try { recorder.stop(); } catch (Exception ex) { ok = false; }
        finally { try { recorder.release(); } catch (Exception ignored) {} }
        if (!ok || file == null || file.length()==0) {
            if (file != null) file.delete();
            if (cancel) sendVoice("cancelled", id, null, 0, null);
            else voiceError(id, "Grabación demasiado corta o interrumpida. Intenta de nuevo.");
            return;
        }
        String token = UUID.randomUUID().toString();
        voiceFiles.put(token, file);
        mainHandler.postDelayed(() -> deleteVoiceFile(token), 300000L);
        sendVoice("result", id, token, Math.min(duration,7200), null);
    }
    private void deleteVoiceFile(String token) {
        File file = voiceFiles.remove(token);
        if (file != null) file.delete();
    }
    private void disconnectVoice() {
        pendingVoiceId = null; voicePermissionGranted = false;
        finishNativeVoice(true);
        if (voicePort != null) try { voicePort.close(); } catch (Exception ignored) {}
        voicePort = null;
        for (String token : voiceFiles.keySet()) deleteVoiceFile(token);
    }
    @Override protected void onResume() {
        super.onResume(); foreground = true; InboxService.activityVisible = true;
        if (updater != null) updater.onResume();
        // Reabrir la aplicación reanuda los avisos pausados voluntariamente.
        InboxService.setOptedOut(this, false); checkNotifications();
        mainHandler.removeCallbacks(inboxCheck); mainHandler.post(inboxCheck); startPendingNativeVoice();
    }
    @Override protected void onPause() {
        InboxService.startFromActivity(this);
        foreground = false; InboxService.activityVisible = false;
        if (updater != null) updater.onPause(); mainHandler.removeCallbacks(inboxCheck);
        finishNativeVoice(true);
        super.onPause();
    }
    private void download(String url, String agent, String disposition, String mime) {
        Uri uri = Uri.parse(url);
        if (isDownloadLink(uri)) { if (foreground && web.getUrl() != null && trusted(Uri.parse(web.getUrl()))) updater.start(); return; }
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
        if (request == NekoraUpdater.INSTALL_PERMISSION) { updater.onPermissionResult(); return; }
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
        if (updater != null) updater.destroy();
        if (files != null) files.onReceiveValue(null);
        if (pendingMedia != null) pendingMedia.deny();
        mainHandler.removeCallbacks(inboxCheck);
        disconnectVoice();
        web.destroy(); super.onDestroy();
    }
}
