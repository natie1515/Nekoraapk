package uk.optishield.nekora;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.webkit.CookieManager;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Native, user-visible connection for minimized Nekora. No third-party push keys. */
public final class InboxService extends Service {
    static final String HOME = "https://nekora.optishield.uk/";
    static final String EXTRA_ROOM = "nekora.notification.room";
    static final String ACTION_STOP = "uk.optishield.nekora.STOP_INBOX";
    static final String ACTION_CONNECT = "uk.optishield.nekora.CONNECT_INBOX";
    private static final String SERVICE_CHANNEL = "nekora_connection";
    private static final String MESSAGE_CHANNEL = "nekora_messages_v1";
    private static final int SERVICE_ID = 101;
    static volatile boolean activityVisible;
    static volatile boolean running;
    static volatile String activeSession;
    private volatile int generation;
    private volatile Thread worker;
    private volatile HttpURLConnection streamConnection, requestConnection;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> seen = new HashMap<>();
    private final Set<String> displayed = new HashSet<>();
    private final Set<String> acknowledged = new LinkedHashSet<>();
    private String account;
    private boolean initialized;

    static String sessionCookie() {
        try {
            String all = CookieManager.getInstance().getCookie(HOME);
            if (all != null) for (String item : all.split(";")) {
                String v = item.trim();
                if (v.matches("nekora_session=[a-fA-F0-9]{64}")) return v;
            }
        } catch (Exception ignored) {}
        return null;
    }
    static boolean enabled(Context c) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        return c.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }
    static boolean optedOut(Context c) { return c.getSharedPreferences("nekora_inbox", MODE_PRIVATE).getBoolean("paused", false); }
    static void setOptedOut(Context c, boolean value) { c.getSharedPreferences("nekora_inbox", MODE_PRIVATE).edit().putBoolean("paused", value).apply(); }
    static void startFromActivity(Activity a) {
        if (optedOut(a) || !enabled(a)) return;
        String cookie = sessionCookie();
        if (cookie == null) { if (running) a.stopService(new Intent(a, InboxService.class)); return; }
        if (running && cookie.equals(activeSession)) return;
        Intent intent = new Intent(a, InboxService.class).setAction(ACTION_CONNECT);
        try { if (Build.VERSION.SDK_INT >= 26) a.startForegroundService(intent); else a.startService(intent); }
        catch (RuntimeException ignored) {}
    }
    @Override public void onCreate() {
        super.onCreate();
        createChannels();
    }
    private void createChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel status = new NotificationChannel(SERVICE_CHANNEL, "Conexión de Nekora", NotificationManager.IMPORTANCE_LOW);
        status.setDescription("Mantiene los avisos activos con Nekora minimizada."); status.setShowBadge(false);
        nm.createNotificationChannel(status);
        NotificationChannel messages = new NotificationChannel(MESSAGE_CHANNEL, "Mensajes de Nekora", NotificationManager.IMPORTANCE_HIGH);
        messages.setDescription("Mensajes recibidos en chats privados y grupos."); messages.enableVibration(true);
        messages.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE); messages.setShowBadge(true);
        nm.createNotificationChannel(messages);
    }
    private Notification.Builder builder(String channel) {
        return Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, channel) : new Notification.Builder(this);
    }
    private PendingIntent openRoom(String room) {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (room != null) { i.putExtra(EXTRA_ROOM, room); i.setData(UriFor.room(room)); }
        return PendingIntent.getActivity(this, room == null ? 0 : room.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
    private static class UriFor {
        static android.net.Uri room(String room) { return new android.net.Uri.Builder().scheme("nekora").authority("notification").appendPath(room).build(); }
    }
    private Notification statusNotification() {
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, InboxService.class).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = builder(SERVICE_CHANNEL).setSmallIcon(R.drawable.ic_nekora_notification)
            .setContentTitle("Nekora Social").setContentText("Avisos de mensajes activos").setContentIntent(openRoom(null))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setPriority(Notification.PRIORITY_LOW)
            .addAction(new Notification.Action.Builder(R.drawable.ic_nekora_notification, "Pausar", stop).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) { setOptedOut(this, true); stopSelf(); return START_NOT_STICKY; }
        // Foreground service is started explicitly while the Activity is visible.
        if (Build.VERSION.SDK_INT >= 34) startForeground(SERVICE_ID, statusNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(SERVICE_ID, statusNotification());
        String cookie = sessionCookie();
        if (cookie == null || optedOut(this) || !enabled(this)) { stopSelf(); return START_NOT_STICKY; }
        if (running && cookie.equals(activeSession) && worker != null && worker.isAlive()) return START_STICKY;
        stopWorker(); clearMessages(); seen.clear(); synchronized (acknowledged) { acknowledged.clear(); } account = null; initialized = false;
        running = true; activeSession = cookie;
        final int g = ++generation;
        worker = new Thread(() -> runConnection(g, cookie), "NekoraInbox");
        worker.setDaemon(true); worker.start();
        return START_STICKY;
    }
    private boolean valid(int g) { return running && generation == g && !Thread.currentThread().isInterrupted(); }
    private HttpURLConnection connection(String path, String cookie, int timeout, String accept) throws IOException {
        URL u = new URL(HOME.substring(0, HOME.length()-1) + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setInstanceFollowRedirects(false); c.setUseCaches(false); c.setConnectTimeout(10000); c.setReadTimeout(timeout);
        c.setRequestProperty("Cookie", cookie); c.setRequestProperty("Accept", accept);
        c.setRequestProperty("X-Nekora-Receipts", "1");
        c.setRequestProperty("Cache-Control", "no-cache"); return c;
    }
    private static final class Unauthorized extends IOException {}
    private void ensureOk(HttpURLConnection c) throws IOException {
        int status = c.getResponseCode();
        if (status == 401 || status == 403) throw new Unauthorized();
        if (status != 200) throw new IOException("HTTP " + status);
    }
    private JSONObject getSnapshot(String cookie) throws Exception {
        HttpURLConnection c = connection("/api/android/notifications", cookie, 12000, "application/json");
        requestConnection = c;
        try {
            ensureOk(c);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) != -1) { if (bytes.size() + n > 2_000_000) throw new IOException("Respuesta demasiado grande"); bytes.write(buf, 0, n); }
            }
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        } finally { if (requestConnection == c) requestConnection = null; c.disconnect(); }
    }
    private void refresh(int g, String cookie) throws Exception {
        JSONObject data = getSnapshot(cookie);
        if (valid(g)) {
            main.post(() -> { if (running && generation == g) applySnapshot(data); });
            acknowledge(g, cookie, data);
        }
    }
    // Confirm delivery only after the full authenticated inbox response was parsed.
    // Reading the inbox does not mark messages as read.
    private void acknowledge(int g, String cookie, JSONObject data) throws Exception {
        JSONArray rooms = data.optJSONArray("rooms");
        if (rooms == null || !valid(g)) return;
        JSONArray ids = new JSONArray();
        for (int i = 0; i < rooms.length() && ids.length() < 100; i++) {
            JSONObject room = rooms.optJSONObject(i);
            JSONObject last = room == null ? null : room.optJSONObject("last");
            if (last == null || room.optInt("unread") <= 0) continue;
            String mid = last.optString("id", "");
            if (!mid.isEmpty()) { synchronized (acknowledged) { if (!acknowledged.contains(mid)) ids.put(mid); } }
        }
        if (ids.length() == 0) return;
        HttpURLConnection c = connection("/api/receipts", cookie, 12000, "application/json");
        requestConnection = c;
        try {
            byte[] body = new JSONObject().put("ids", ids).toString().getBytes(StandardCharsets.UTF_8);
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) { out.write(body); }
            if (c.getResponseCode() == 404) return; // Older server: keep receiving notifications while it is updated.
            ensureOk(c);
            try (InputStream in = c.getInputStream()) { byte[] buf = new byte[256]; while (in.read(buf) != -1) {} }
            if (valid(g)) synchronized (acknowledged) {
                for (int i=0; i<ids.length(); i++) acknowledged.add(ids.optString(i));
                while (acknowledged.size()>2000) acknowledged.remove(acknowledged.iterator().next());
            }
        } finally { if (requestConnection == c) requestConnection = null; c.disconnect(); }
    }
    private void runConnection(int g, String cookie) {
        long retry = 2000;
        while (valid(g)) {
            try {
                refresh(g, cookie);
                if (!valid(g)) return;
                HttpURLConnection c = connection("/api/chat/inbox-live", cookie, 35000, "text/event-stream");
                streamConnection = c;
                try {
                    ensureOk(c); retry = 2000;
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                        String line, event = "";
                        while (valid(g) && (line = reader.readLine()) != null) {
                            if (line.startsWith("event:")) event = line.substring(6).trim();
                            else if (line.isEmpty()) {
                                if ("changed".equals(event) || "ready".equals(event)) refresh(g, cookie);
                                event = "";
                            }
                        }
                    }
                } finally { if (streamConnection == c) streamConnection = null; c.disconnect(); }
            } catch (Unauthorized e) {
                main.post(() -> { if (generation == g) stopSelf(); }); return;
            } catch (Exception ignored) {}
            if (!valid(g)) return;
            try { Thread.sleep(retry); } catch (InterruptedException e) { return; }
            retry = Math.min(30000, retry * 2);
        }
    }
    private void applySnapshot(JSONObject data) {
        String uid = data.optString("uid", "");
        JSONArray rooms = data.optJSONArray("rooms");
        if (uid.isEmpty() || rooms == null) return;
        if (!uid.equals(account)) { clearMessages(); seen.clear(); account = uid; initialized = false; }
        Set<String> unread = new HashSet<>();
        for (int n = 0; n < rooms.length(); n++) {
            JSONObject room = rooms.optJSONObject(n); if (room == null) continue;
            String rid = room.optString("id", "");
            if (!rid.matches("[A-Za-z0-9._-]{1,100}") || room.optInt("unread") <= 0) continue;
            JSONObject last = room.optJSONObject("last"); if (last == null) continue;
            String mid = last.optString("id", ""); if (mid.isEmpty()) continue;
            unread.add(rid);
            String old = seen.put(rid, mid);
            boolean changed = !mid.equals(old);
            if (!activityVisible && changed && enabled(this) && !data.optBoolean("silent", false)) {
                // Show unread notifications even after the background service reconnects.
                showMessage(rid, room, last);
            }
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        for (String rid : new HashSet<>(displayed)) if (!unread.contains(rid) || activityVisible) { nm.cancel("room:" + rid, 1); displayed.remove(rid); }
        seen.keySet().retainAll(unread);
        initialized = true;
    }
    private void showMessage(String rid, JSONObject room, JSONObject last) {
        int count = room.optInt("unread", 1);
        String title = room.optString("title", "Nekora"), preview = last.optString("preview", "Nuevo mensaje");
        Notification publicView = builder(MESSAGE_CHANNEL).setSmallIcon(R.drawable.ic_nekora_notification)
            .setContentTitle("Nekora Social").setContentText("Tienes mensajes nuevos").build();
        Notification.Builder b = builder(MESSAGE_CHANNEL).setSmallIcon(R.drawable.ic_nekora_notification)
            .setContentTitle(title).setContentText(preview).setStyle(new Notification.BigTextStyle().bigText(preview))
            .setContentIntent(openRoom(rid)).setAutoCancel(true).setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicView).setNumber(count)
            .setWhen(last.optLong("time", System.currentTimeMillis())).setShowWhen(true)
            .setPriority(Notification.PRIORITY_HIGH);
        if (Build.VERSION.SDK_INT < 26) b.setDefaults(Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE);
        try { getSystemService(NotificationManager.class).notify("room:" + rid, 1, b.build()); displayed.add(rid); } catch (SecurityException ignored) {}
    }
    private void clearMessages() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        for (String rid : displayed) nm.cancel("room:" + rid, 1);
        displayed.clear();
    }
    private void stopWorker() {
        generation++; running = false; activeSession = null;
        Thread old = worker; worker = null; if (old != null) old.interrupt();
        HttpURLConnection c = streamConnection; if (c != null) c.disconnect();
        c = requestConnection; if (c != null) c.disconnect();
    }
    @Override public void onDestroy() {
        stopWorker(); clearMessages();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
