package cn.zzydd.app.fuck_campus_run;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Base64;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;

final class UpdateClient {
    private static final String REPO = "zzydd/Fuck-Campus-Run";
    private static final String GITCODE_REPO = "https://api.gitcode.com/api/v5/repos/" + REPO;
    private static final String GITCODE = GITCODE_REPO + "/releases";
    static final String RELEASES = "https://github.com/" + REPO + "/releases";
    private static final String POLICY_GITCODE = GITCODE_REPO + "/contents/update-policy.json?ref=main";
    private static final String POLICY_GITHUB = "https://raw.githubusercontent.com/" + REPO + "/main/update-policy.json";
    private static final int MAX_JSON_BYTES = 128 * 1024;
    private static final long MAX_APK_BYTES = 512L * 1024 * 1024;

    record Release(long code, String version, long size, String hash, String notes,
                   String gitcodeUrl, String githubUrl) {}

    interface Progress {
        void update(long bytes, long bytesPerSecond);
    }

    private volatile boolean cancelled;

    void cancel() { cancelled = true; }

    Release latest() {
        try {
            JSONObject latest = json(GITCODE + "/latest");
            String tag = latest.getString("tag_name");
            if (latest.optBoolean("prerelease") || !tag.matches("v[0-9]+\\.[0-9]+\\.[0-9]+"))
                throw new IOException();
            return parse(json(GITCODE + "/" + tag + "/attach_files/update.json/download"), tag);
        } catch (IOException | JSONException | RuntimeException ignored) {
            try {
                return parse(json(RELEASES + "/latest/download/update.json"), null);
            } catch (IOException | JSONException | RuntimeException unavailable) {
                return null;
            }
        }
    }

    static long forceThrough(Release latest, long cached) {
        if (cached < BuildConfig.VERSION_CODE && (latest == null || latest.code() <= BuildConfig.VERSION_CODE))
            return 0;
        for (String address : new String[]{POLICY_GITCODE, POLICY_GITHUB}) {
            try {
                JSONObject policy = json(address);
                if (POLICY_GITCODE.equals(address)) {
                    if (!"base64".equals(policy.getString("encoding"))) continue;
                    byte[] data = Base64.decode(policy.getString("content"), Base64.DEFAULT);
                    policy = new JSONObject(new String(data, StandardCharsets.UTF_8));
                }
                Object enabled = policy.get("forceUpdate");
                if (Boolean.FALSE.equals(enabled)) return 0;
                if (!Boolean.TRUE.equals(enabled)) continue;
                Object value = policy.get("throughVersionCode");
                if (!(value instanceof Integer || value instanceof Long)) continue;
                long cutoff = ((Number) value).longValue();
                if (cutoff <= 0) continue;
                if (cutoff < BuildConfig.VERSION_CODE) return 0;
                if (latest != null && latest.code() > cutoff) return cutoff;
            } catch (IOException | JSONException | RuntimeException ignored) {
            }
        }
        return cached;
    }

    private static Release parse(JSONObject data, String expectedTag) throws JSONException, IOException {
        String version = data.getString("versionName");
        String tag = "v" + version;
        long code = data.getLong("versionCode"), size = data.getLong("size");
        String hash = data.getString("sha256").toLowerCase(Locale.ROOT);
        if (!BuildConfig.APPLICATION_ID.equals(data.getString("packageName"))
                || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+") || expectedTag != null && !tag.equals(expectedTag)
                || code <= 0 || size <= 0 || size > MAX_APK_BYTES || !hash.matches("[0-9a-f]{64}"))
            throw new IOException();
        String primary = data.getString("apkUrl"), backup = data.getString("fallbackUrl");
        checkPath(primary, GITCODE + "/" + tag + "/attach_files/", ".apk/download");
        checkPath(backup, RELEASES + "/download/" + tag + "/", ".apk");
        JSONArray log = data.getJSONArray("updateLog");
        StringBuilder notes = new StringBuilder();
        for (int index = 0; index < log.length(); index++) {
            String line = log.getString(index).trim();
            if (line.isEmpty()) continue;
            if (notes.length() > 0) notes.append("\n");
            notes.append("•  ").append(line);
        }
        return new Release(code, version, size, hash, notes.toString(), primary, backup);
    }

    private static void checkPath(String url, String prefix, String suffix) throws IOException {
        if (url.length() <= prefix.length() + suffix.length() || !url.startsWith(prefix) || !url.endsWith(suffix)
                || !url.substring(prefix.length(), url.length() - suffix.length()).matches("[a-zA-Z0-9._+%~-]+"))
            throw new IOException();
    }

    private static JSONObject json(String address) throws IOException, JSONException {
        HttpURLConnection connection = connect(address, false);
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            long deadline = SystemClock.elapsedRealtime() + 6000;
            for (int count; (count = input.read(buffer)) != -1; ) {
                if (output.size() + count > MAX_JSON_BYTES || SystemClock.elapsedRealtime() > deadline)
                    throw new IOException();
                output.write(buffer, 0, count);
            }
            return new JSONObject(output.toString(StandardCharsets.UTF_8.name()));
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection connect(String address, boolean apk) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop < 6; hop++) {
            String host = url.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                    || (url.getPort() != -1 && url.getPort() != 443)
                    || !(host.equals("github.com") || host.endsWith(".githubusercontent.com")
                    || host.equals("gitcode.com") || host.endsWith(".gitcode.com")
                    || host.equals("atomgit.com") || host.endsWith(".atomgit.com")
                    || host.endsWith(".myhuaweicloud.com"))) throw new IOException();
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(apk ? 8000 : 3500);
            connection.setReadTimeout(apk ? 12000 : 4500);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "CampusRun-Updater");
            connection.setRequestProperty("Accept-Encoding", "identity");
            try {
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_OK) return connection;
                String redirect = connection.getHeaderField("Location");
                if (redirect == null || (status != 301 && status != 302 && status != 303 && status != 307 && status != 308))
                    throw new IOException();
                url = new URL(url, redirect);
            } catch (IOException | RuntimeException failure) {
                connection.disconnect();
                throw failure;
            }
            connection.disconnect();
        }
        throw new IOException();
    }

    Uri download(Context context, Release release, Progress progress) {
        File part = new File(context.getCacheDir(), "campus-update.part.apk");
        File directory = new File(context.getCacheDir(), "verified-updates");
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) return null;
            for (String address : new String[]{ release.gitcodeUrl(), release.githubUrl() }) {
                if (cancelled) return null;
                try {
                    transfer(address, part, release, progress);
                } catch (IOException | RuntimeException failure) {
                    continue;
                }
                if (cancelled || !matches(context, part, release)) return null;
                File verified = new File(directory, release.hash() + ".apk");
                if (!part.renameTo(verified)) return null;
                File[] files = directory.listFiles();
                if (files != null) for (File old : files) if (!old.equals(verified)) old.delete();
                return FileProvider.getUriForFile(context, context.getPackageName() + ".updates", verified);
            }
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException | RuntimeException ignored) {
            return null;
        } finally {
            part.delete();
        }
        return null;
    }

    private void transfer(String address, File part, Release release, Progress progress)
            throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        progress.update(0, 0);
        HttpURLConnection connection = connect(address, true);
        try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(part)) {
            long length = connection.getContentLengthLong();
            if (length >= 0 && length != release.size()) throw new IOException();
            long total = 0, lastBytes = 0, lastTime = SystemClock.elapsedRealtime();
            byte[] buffer = new byte[64 * 1024];
            for (int count; !cancelled && (count = input.read(buffer)) != -1; ) {
                total += count;
                if (total > release.size()) throw new IOException();
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
                long now = SystemClock.elapsedRealtime();
                if (now - lastTime >= 250 || total == release.size()) {
                    progress.update(total, (total - lastBytes) * 1000 / Math.max(1, now - lastTime));
                    lastTime = now;
                    lastBytes = total;
                }
            }
            String hash = String.format(Locale.ROOT, "%064x", new BigInteger(1, digest.digest()));
            if (total != release.size() || !release.hash().equals(hash)) throw new IOException();
        } finally {
            connection.disconnect();
        }
    }

    private static boolean matches(Context context, File file, Release release) throws PackageManager.NameNotFoundException {
        PackageManager manager = context.getPackageManager();
        var flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo current = manager.getPackageInfo(context.getPackageName(), flags);
        PackageInfo next = manager.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        if (next == null || !current.packageName.equals(next.packageName) || next.signingInfo == null
                || current.signingInfo == null || next.getLongVersionCode() != release.code()
                || release.code() <= current.getLongVersionCode() || !release.version().equals(next.versionName))
            return false;
        var signers = current.signingInfo.getApkContentsSigners();
        return signers != null && signers.length > 0 && Arrays.equals(signers, next.signingInfo.getApkContentsSigners());
    }
}
