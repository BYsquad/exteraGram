package org.telegram.messenger;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONObject;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.telegram.messenger.LocaleController.getString;

public final class BygramUpdateDownload {
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LaunchActivity activity;
    private AlertDialog progress;
    private Job current;
    private boolean requestedPermission;

    public BygramUpdateDownload(LaunchActivity activity) {
        this.activity = activity;
    }

    public void start() {
        if (current != null || activity.isFinishing() || activity.isDestroyed()) return;
        progress = new AlertDialog.Builder(activity, AlertDialog.ALERT_TYPE_LOADING, null)
                .setTitle(getString(R.string.BygramUpdateAvailable))
                .setMessage(getString(R.string.BygramUpdateDownloading))
                .setNegativeButton(getString(R.string.Cancel), (d, which) -> cancel())
                .create();
        progress.setCanceledOnTouchOutside(false);
        progress.setOnCancelListener(d -> cancel());
        progress.show();
        current = new Job();
        worker.execute(current);
    }

    public void cancel() {
        Job job = current;
        if (job == null) return;
        current = null;
        job.cancelled = true;
        HttpURLConnection connection = job.connection;
        if (connection != null) {
            Utilities.globalQueue.postRunnable(connection::disconnect);
        }
        worker.execute(job::discard);
        dismissProgress();
    }

    private void dismissProgress() {
        if (progress != null) {
            progress.dismiss();
            progress = null;
        }
    }

    public void onResume() {
        Job job = current;
        if (job == null || !job.finished || !LaunchActivity.isResumed
                || activity.isFinishing() || activity.isDestroyed()) return;
        dismissProgress();
        int error = job.error;
        if (error == 0) {
            try {
                if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
                    if (!requestedPermission) {
                        requestedPermission = true;
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName())));
                        return;
                    }
                    error = R.string.BygramUpdatePermission;
                } else {
                    Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", job.apk);
                    activity.startActivity(new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                }
            } catch (RuntimeException e) {
                FileLog.e(e);
                error = R.string.BygramUpdateInstallerError;
            }
        }
        requestedPermission = false;
        current = null;
        if (error != 0) {
            worker.execute(job::discard);
            new AlertDialog.Builder(activity).setTitle(getString(R.string.BygramUpdateAvailable))
                    .setMessage(getString(error)).setPositiveButton(getString(R.string.OK), null).show();
        }
    }

    private final class Job implements Runnable {
        volatile boolean cancelled;
        volatile HttpURLConnection connection;
        File apk;
        boolean finished;
        int error;

        @Override
        public void run() {
            try {
                JSONObject metadata = BygramUpdates.fetchRelease();
                if (cancelled) return;
                long size = metadata.optLong("size_bytes", -1);
                String hash = metadata.optString("sha256");
                if (BygramUpdates.readRelease(metadata) <= BygramUpdates.RELEASE_NUMBER
                        || size <= 0 || size > Integer.MAX_VALUE || !hash.matches("[a-fA-F0-9]{64}")) {
                    throw new SecurityException("Invalid update metadata");
                }
                File directory = new File(activity.getCacheDir(), "bygram-updates");
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create update cache");
                File[] old = directory.listFiles();
                if (old != null) {
                    for (File file : old) file.delete();
                }
                apk = File.createTempFile("update-", ".apk", directory);
                download(BygramUpdates.SITE + metadata.getString("apk_name"), size);
                if (cancelled) return;
                AndroidUtilities.runOnUIThread(() -> {
                    if (current == this) {
                        progress.setProgress(100);
                        progress.setMessage(getString(R.string.BygramUpdateVerifying));
                    }
                });
                verify(size, hash);
            } catch (Exception e) {
                if (cancelled) return;
                FileLog.e(e);
                error = e instanceof SecurityException ? R.string.BygramUpdateInvalid : R.string.BygramUpdateNetworkError;
                discard();
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (current != this) return;
                finished = true;
                onResume();
            });
        }

        void download(String url, long size) throws IOException {
            HttpURLConnection http = (HttpURLConnection) new URL(url).openConnection();
            connection = http;
            try {
                if (cancelled) return;
                http.setConnectTimeout(10000);
                http.setReadTimeout(20000);
                http.setInstanceFollowRedirects(false);
                http.setUseCaches(false);
                http.setRequestProperty("Accept-Encoding", "identity");
                if (http.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("APK unavailable");
                long length = http.getContentLengthLong();
                if (length >= 0 && length != size) throw new SecurityException("Unexpected APK size");
                try (InputStream input = http.getInputStream(); FileOutputStream output = new FileOutputStream(apk)) {
                    byte[] buffer = new byte[65536];
                    long total = 0;
                    int previous = 0;
                    int count;
                    while (!cancelled && (count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > size) throw new SecurityException("APK too large");
                        output.write(buffer, 0, count);
                        int percent = (int) (total * 100 / size);
                        if (percent > previous) {
                            previous = percent;
                            AndroidUtilities.runOnUIThread(() -> {
                                if (current == this) progress.setProgress(percent);
                            });
                        }
                    }
                }
            } finally {
                connection = null;
                http.disconnect();
            }
        }

        @SuppressWarnings("deprecation")
        void verify(long size, String expected) throws Exception {
            if (apk.length() != size) throw new SecurityException("Incomplete APK");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (FileInputStream input = new FileInputStream(apk)) {
                byte[] buffer = new byte[65536];
                int count;
                while (!cancelled && (count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            }
            if (cancelled) return;
            if (!expected.equalsIgnoreCase(Utilities.bytesToHex(digest.digest()))) {
                throw new SecurityException("APK checksum mismatch");
            }
            PackageManager pm = activity.getPackageManager();
            PackageInfo update = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
            PackageInfo installed = pm.getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNATURES);
            if (update == null || !installed.packageName.equals(update.packageName)
                    || update.versionCode < installed.versionCode || update.signatures == null
                    || update.signatures.length == 0 || !Arrays.equals(installed.signatures, update.signatures)) {
                throw new SecurityException("Incompatible BYgram APK");
            }
        }

        void discard() {
            if (apk != null) apk.delete();
        }
    }
}
