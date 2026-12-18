package com.dsh.mobile;

import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import java.io.InputStream;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/**
 * DSHgo-compatible workbench discovery, constrained to online MagicDNS names
 * and HTTPS/443 only. The platform trust manager and hostname verifier remain
 * enabled; redirects and raw tailnet-IP TLS fallbacks are rejected.
 */
public final class Discovery {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private Discovery() {}

    public interface Callback {
        void onFound(String url);
        void onFailed(String reason);
    }

    public static void find(final Tunnel tunnel, final Callback callback) {
        EXECUTOR.execute(() -> {
            int checked = 0;
            try {
                JSONObject snapshot = new JSONObject(tunnel.call("GET", "status", null, 8000));
                List<TailnetPeer> peers = TailnetPeerParser.INSTANCE.parseStatus(snapshot.toString());
                for (TailnetPeer peer : peers) {
                    if (checked >= 64) break;
                    checked++;
                    if (isDshWorkbench(peer.getEndpoint())) {
                        final String found = peer.getEndpoint();
                        MAIN.post(() -> callback.onFound(found));
                        return;
                    }
                }
                final String message = "已检查 " + checked + " 台在线 MagicDNS 设备，未发现有效工作台";
                MAIN.post(() -> callback.onFailed(message));
            } catch (Exception e) {
                final String message = e.getMessage() == null ? "LocalAPI 状态读取失败" : e.getMessage();
                MAIN.post(() -> callback.onFailed(message));
            }
        });
    }

    private static boolean isDshWorkbench(String endpoint) {
        HttpsURLConnection connection = null;
        try {
            URL url = new URL(endpoint);
            if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getPort() != -1 ||
                url.getHost() == null || !url.getHost().endsWith(".ts.net")) return false;
            connection = (HttpsURLConnection) url.openConnection();
            connection.setConnectTimeout(3500);
            connection.setReadTimeout(3500);
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Cache-Control", "no-store");
            int code = connection.getResponseCode();
            String cookie = connection.getHeaderField("Set-Cookie");
            if (cookie != null && cookie.contains("dsh-auth-")) return true;
            InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (input == null) return false;
            byte[] buffer = new byte[2048];
            int count = input.read(buffer);
            input.close();
            if (count <= 0) return false;
            String body = new String(buffer, 0, count, java.nio.charset.StandardCharsets.UTF_8)
                .toLowerCase(java.util.Locale.ROOT);
            return body.contains("dsh web authentication required") ||
                body.contains("dsh-auth") || body.contains("deepseek harness");
        } catch (Exception ignored) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
