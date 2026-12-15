package org.telegram.messenger;

import android.os.SystemClock;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Separate queues keep related writes ordered without making them wait for images or polling. */
final class BygramNetwork {
    static final DispatchQueue2 ACCOUNT = new DispatchQueue2("bygramAccount");
    static final DispatchQueue2 ACTIVITY = new DispatchQueue2("bygramActivity");
    static final DispatchQueue2 BACKGROUND = new DispatchQueue2("bygramBackground");
    static final DispatchQueue2 VIEWS = new DispatchQueue2("bygramViews");
    static final DispatchQueue2 PROFILE = new DispatchQueue2("bygramProfile");
    static final DispatchQueue2 IMAGES = new DispatchQueue2("bygramImages");

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build();
    private static final OkHttpClient NO_REDIRECTS = CLIENT.newBuilder()
            .followRedirects(false).followSslRedirects(false).build();

    private static volatile long nextBackgroundAttempt;
    private static int failures;

    private static synchronized void unavailable() {
        long now = SystemClock.elapsedRealtime();
        if (now < nextBackgroundAttempt) return;
        failures = Math.min(7, failures + 1);
        nextBackgroundAttempt = now + (1000L << failures) + java.util.concurrent.ThreadLocalRandom.current().nextInt(1000);
        FileLog.w("BYgram API DNS unavailable, retry level=" + failures);
    }

    private static synchronized void reachable() {
        failures = 0;
        nextBackgroundAttempt = 0;
    }

    interface Task<T> {
        T run(long remainingMs) throws Exception;
    }

    record JsonResponse(int status, JSONObject body) {}

    static <T> void enqueue(DispatchQueue2 queue, long timeoutMs, Task<T> task, Utilities.Callback<T> callback) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        AtomicBoolean completed = new AtomicBoolean();
        Runnable timeout = () -> {
            if (completed.compareAndSet(false, true)) callback.run(null);
        };
        AndroidUtilities.runOnUIThread(timeout, timeoutMs);
        if (!queue.postRunnable(() -> {
            long remainingMs = deadline - SystemClock.elapsedRealtime();
            if (remainingMs <= 0 || completed.get()) return;
            T value = null;
            try {
                value = task.run(remainingMs);
            } catch (Exception error) {
                FileLog.e(error);
            }
            T result = value;
            AndroidUtilities.runOnUIThread(() -> {
                if (!completed.compareAndSet(false, true)) return;
                AndroidUtilities.cancelRunOnUIThread(timeout);
                callback.run(SystemClock.elapsedRealtime() < deadline ? result : null);
            });
        })) {
            AndroidUtilities.cancelRunOnUIThread(timeout);
            AndroidUtilities.runOnUIThread(timeout);
        }
    }

    static JsonResponse post(String url, JSONObject data, String credential, boolean followRedirects,
                             int responseLimit, long remainingMs) throws Exception {
        Request.Builder request = new Request.Builder().url(url).post(RequestBody.create(data.toString(), JSON));
        if (!credential.isEmpty()) request.header("Authorization", "Bearer " + credential);
        var call = (followRedirects ? CLIENT : NO_REDIRECTS).newCall(request.build());
        call.timeout().timeout(remainingMs, TimeUnit.MILLISECONDS);
        String action = data.optString("action");
        boolean background = switch (action) {
            case "activities", "activity_get", "profile_views_poll", "profile_views_summary", "statistics_set",
                    "flame_list", "chat_year_review", "badges", "update" -> true;
            default -> false;
        };
        if (background && SystemClock.elapsedRealtime() < nextBackgroundAttempt) return null;
        try (Response response = call.execute()) {
            reachable();
            InputStream input = response.body().byteStream();
            byte[] buffer = new byte[8192];
            java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (body.size() + count > responseLimit) throw new IOException("BYgram response exceeds limit");
                body.write(buffer, 0, count);
            }
            JSONObject parsed = null;
            if (body.size() != 0) {
                try {
                    parsed = new JSONObject(body.toString(java.nio.charset.StandardCharsets.UTF_8.name()));
                } catch (org.json.JSONException invalid) {
                    FileLog.w("BYgram invalid JSON http=" + response.code());
                }
            } else {
                FileLog.w("BYgram empty response http=" + response.code());
            }
            return new JsonResponse(response.code(), parsed);
        } catch (java.net.UnknownHostException unavailable) {
            unavailable();
            return null;
        } catch (java.io.InterruptedIOException timeout) {
            FileLog.w("BYgram API timeout");
            return null;
        }
    }

    static <T> T get(String url, long remainingMs, Reader<T> reader) throws Exception {
        var call = CLIENT.newCall(new Request.Builder().url(url).build());
        call.timeout().timeout(remainingMs, TimeUnit.MILLISECONDS);
        try (Response response = call.execute()) {
            if (!response.isSuccessful()) throw new IOException("BYgram HTTP " + response.code());
            return reader.read(response.body().byteStream());
        }
    }

    interface Reader<T> {
        T read(InputStream input) throws Exception;
    }
}
