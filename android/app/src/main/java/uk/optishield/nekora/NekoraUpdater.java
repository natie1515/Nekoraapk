package uk.optishield.nekora;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.ClipData;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.widget.Toast;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;

/** Downloads only the official Nekora APK, checks its identity and opens Android's installer. */
public final class NekoraUpdater {
    static final int INSTALL_PERMISSION = 15;
    private static final String URL = "https://nekora.optishield.uk/descargar/android";
    private static final String MIME = "application/vnd.android.package-archive";
    private static final String CERT = "33496c109546ff33ff42948d56406005c081f7cf11add900cd92080f3d349412";
    private static final long MAX_BYTES = 100L * 1024 * 1024;
    private final Activity activity;
    private ProgressDialog dialog;
    private Thread worker;
    private AtomicBoolean stopped = new AtomicBoolean();
    private boolean ready, waitingPermission, visible;
    private volatile boolean destroyed;

    NekoraUpdater(Activity activity) { this.activity = activity; }

    static File apk(Context context) { return new File(new File(context.getCacheDir(), "nekora-update"), "Nekora.apk"); }
    static Uri uri(Context context) { return Uri.parse("content://" + context.getPackageName() + ".updates/Nekora.apk"); }

    void start() {
        if (destroyed || activity.isFinishing()) return;
        if (waitingPermission) return;
        if (ready) { install(); return; }
        if (worker != null) { toast("La descarga ya está en curso."); return; }
        stopped = new AtomicBoolean();
        AtomicBoolean cancel = stopped;
        dialog = new ProgressDialog(activity);
        dialog.setTitle("Actualizar Nekora");
        dialog.setMessage("Descargando actualización oficial…");
        dialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        dialog.setMax(100);
        dialog.setIndeterminate(true);
        dialog.setCancelable(true);
        dialog.setOnCancelListener(d -> cancel.set(true));
        dialog.show();
        worker = new Thread(() -> fetch(cancel), "NekoraUpdater");
        worker.start();
    }

    private void fetch(AtomicBoolean cancel) {
        File target = apk(activity), temp = new File(target.getParentFile(), "Nekora.partial.apk");
        HttpsURLConnection http = null;
        String error = null;
        try {
            File dir = target.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No hay espacio para descargar.");
            if (target.exists() && !target.delete()) throw new IOException("No se pudo limpiar una descarga anterior.");
            http = (HttpsURLConnection) new URL(URL).openConnection();
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(15000); http.setReadTimeout(25000);
            http.setRequestProperty("Accept", MIME);
            http.setRequestProperty("Cache-Control", "no-cache");
            if (http.getResponseCode() != 200) throw new IOException("La actualización no está disponible todavía.");
            String type = http.getContentType();
            if (type == null || !type.toLowerCase(Locale.ROOT).startsWith(MIME)) throw new IOException("El servidor no entregó una APK oficial.");
            long length = http.getContentLengthLong();
            if (length > MAX_BYTES || length == 0) throw new IOException("Tamaño de actualización no válido.");
            long total = 0; int shown = -1;
            try (InputStream in = http.getInputStream(); OutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[32768]; int n;
                while ((n = in.read(buffer)) != -1) {
                    if (cancel.get() || destroyed) throw new InterruptedIOException();
                    total += n; if (total > MAX_BYTES) throw new IOException("La actualización supera el tamaño permitido.");
                    out.write(buffer, 0, n);
                    if (length > 0) {
                        int pct = (int)Math.min(100, total * 100 / length);
                        if (pct != shown) { shown = pct; progress(pct); }
                    }
                }
            }
            if (cancel.get() || destroyed) throw new InterruptedIOException();
            if (total <= 0 || (length >= 0 && total != length)) throw new IOException("Descarga incompleta.");
            verify(temp);
            if (cancel.get() || destroyed) throw new InterruptedIOException();
            if (!temp.renameTo(target)) throw new IOException("No se pudo guardar la actualización.");
        } catch (Exception e) {
            error = e instanceof InterruptedIOException && cancel.get() ? "Descarga cancelada." :
                e instanceof IOException && e.getMessage() != null ? e.getMessage() : "No se pudo comprobar la actualización.";
        } finally { if (http != null) http.disconnect(); temp.delete(); }
        final String problem = error;
        activity.runOnUiThread(() -> {
            worker = null;
            if (dialog != null) { dialog.dismiss(); dialog = null; }
            if (destroyed || activity.isFinishing()) return;
            if (problem != null) { toast(problem); return; }
            ready = true;
            if (visible) install();
        });
    }

    private void progress(int p) {
        activity.runOnUiThread(() -> { if (dialog != null && dialog.isShowing()) { dialog.setIndeterminate(false); dialog.setProgress(p); } });
    }

    private Set<String> signers(PackageInfo p) throws Exception {
        Signature[] signatures;
        if (Build.VERSION.SDK_INT >= 28) signatures = p.signingInfo == null ? null : p.signingInfo.getApkContentsSigners();
        else signatures = p.signatures;
        Set<String> result = new HashSet<>();
        if (signatures != null) for (Signature signature : signatures) {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray());
            StringBuilder hex = new StringBuilder(64);
            for (byte v : digest) hex.append(String.format(Locale.ROOT, "%02x", v & 255));
            result.add(hex.toString());
        }
        return result;
    }
    private long version(PackageInfo p) { return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode; }
    private void verify(File file) throws Exception {
        PackageManager pm = activity.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo incoming = pm.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        PackageInfo current = pm.getPackageInfo(activity.getPackageName(), flags);
        if (incoming == null || !activity.getPackageName().equals(incoming.packageName))
            throw new IOException("El archivo no es una actualización de Nekora.");
        Set<String> a = signers(incoming), b = signers(current);
        if (a.size() != 1 || !a.contains(CERT) || !a.equals(b))
            throw new IOException("La firma no coincide con Nekora. No se instalará.");
        if (version(incoming) <= version(current))
            throw new IOException("Ya tienes esta versión o una más reciente.");
    }

    void onResume() { visible = true; if (ready && !waitingPermission) install(); }
    void onPause() { visible = false; }
    void onPermissionResult() {
        waitingPermission = false;
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            ready = false; toast("Debes permitir instalar aplicaciones desde Nekora para actualizar."); return;
        }
        if (ready) install();
    }
    private void install() {
        if (!ready || destroyed || waitingPermission || activity.isFinishing()) return;
        try {
            if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
                waitingPermission = true;
                activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())), INSTALL_PERMISSION);
                return;
            }
            // The verified APK is private; grant only temporary read access to the system installer.
            Uri source = uri(activity);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(source, MIME);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri("Nekora.apk", source));
            ready = false;
            activity.startActivity(intent);
        } catch (Exception e) {
            waitingPermission = false; ready = false; toast("Android no pudo abrir el instalador.");
        }
    }
    private void toast(String text) { Toast.makeText(activity, text, Toast.LENGTH_LONG).show(); }
    void destroy() { destroyed = true; stopped.set(true); if (dialog != null) { dialog.dismiss(); dialog = null; } }

    /** Read-only provider for exactly one verified file, accessible only by URI grant. */
    public static final class UpdateProvider extends ContentProvider {
        private File checked(Uri uri) throws FileNotFoundException {
            Context c = getContext();
            if (c == null || !NekoraUpdater.uri(c).equals(uri)) throw new FileNotFoundException("Archivo no disponible");
            File f = apk(c);
            if (!f.isFile()) throw new FileNotFoundException("Archivo no disponible");
            return f;
        }
        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri uri) { return MIME; }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            if (!"r".equals(mode)) throw new FileNotFoundException("Solo lectura");
            return ParcelFileDescriptor.open(checked(uri), ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
            try {
                File f = checked(uri);
                String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
                MatrixCursor result = new MatrixCursor(columns);
                Object[] row = new Object[columns.length];
                for (int i=0; i<columns.length; i++) {
                    if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = f.getName();
                    else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = f.length();
                }
                result.addRow(row); return result;
            } catch (FileNotFoundException e) { return null; }
        }
        @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    }
}
