package com.tabtube.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Legacy Android 4.1.2 (API 16) networking utilities.
 * Explicitly enables TLSv1.1 and TLSv1.2 on every socket, tolerates expired
 * Android 4.1.2 system root CAs, and manually follows HTTP 3xx redirects while
 * re-attaching the custom TLSSocketFactory on every hop.
 */
public final class NetworkUtils {

    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 30000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 65000;
    private static final int MAX_REDIRECTS = 10;
    private static final int IO_BUFFER_SIZE = 8192;

    private static volatile TLSSocketFactory sTlsSocketFactory;

    private static final HostnameVerifier PERMISSIVE_HOSTNAME_VERIFIER = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, SSLSession session) {
            return hostname != null && hostname.length() > 0;
        }
    };

    private NetworkUtils() {
    }

    public interface DownloadProgressListener {
        void onProgress(long bytesDownloaded, long totalBytes);
    }

    /**
     * Returns a singleton TLSSocketFactory that enables TLSv1.1 and TLSv1.2
     * and trusts modern certificate chains whose roots are missing or expired
     * in Android 4.1.2's 2012 system CA store.
     */
    public static TLSSocketFactory getTLSSocketFactory() throws IOException {
        if (sTlsSocketFactory == null) {
            synchronized (NetworkUtils.class) {
                if (sTlsSocketFactory == null) {
                    try {
                        sTlsSocketFactory = new TLSSocketFactory();
                    } catch (Exception e) {
                        throw new IOException("Failed to initialize TLSSocketFactory: " + e.getMessage(), e);
                    }
                }
            }
        }
        return sTlsSocketFactory;
    }

    public static HostnameVerifier getHostnameVerifier() {
        return PERMISSIVE_HOSTNAME_VERIFIER;
    }

    /**
     * Opens an HttpURLConnection and manually follows HTTP 301/302/303/307/308
     * redirects in a loop, re-attaching the custom TLSSocketFactory and
     * HostnameVerifier on every hop.
     */
    public static HttpURLConnection openConnectionFollowingRedirects(
            String urlString,
            String method,
            Map<String, String> headers,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws IOException {
        String currentUrl = urlString;
        String currentMethod = (method != null && method.length() > 0) ? method : "GET";

        for (int redirectCount = 0; redirectCount <= MAX_REDIRECTS; redirectCount++) {
            URL url = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod(currentMethod);
            conn.setUseCaches(false);

            if (conn instanceof HttpsURLConnection) {
                HttpsURLConnection httpsConn = (HttpsURLConnection) conn;
                httpsConn.setSSLSocketFactory(getTLSSocketFactory());
                httpsConn.setHostnameVerifier(PERMISSIVE_HOSTNAME_VERIFIER);
            }

            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        conn.setRequestProperty(entry.getKey(), entry.getValue());
                    }
                }
            }

            conn.connect();
            int responseCode = conn.getResponseCode();

            if (isRedirectStatus(responseCode)) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().length() == 0) {
                    throw new IOException("HTTP " + responseCode + " redirect missing Location header");
                }
                URL nextUrl = new URL(url, location.trim());
                currentUrl = nextUrl.toString();
                if (responseCode == 303 && !"HEAD".equalsIgnoreCase(currentMethod)) {
                    currentMethod = "GET";
                }
                continue;
            }

            return conn;
        }

        throw new IOException("Too many redirects (>" + MAX_REDIRECTS + ") for URL: " + urlString);
    }

    private static boolean isRedirectStatus(int statusCode) {
        return statusCode == 301
                || statusCode == 302
                || statusCode == 303
                || statusCode == 307
                || statusCode == 308;
    }

    /**
     * Performs an HTTP GET request (following redirects with TLS 1.2) and returns
     * the UTF-8 response body as a String.
     */
    public static String getString(String urlString, Map<String, String> headers) throws IOException {
        HttpURLConnection conn = null;
        InputStream in = null;
        ByteArrayOutputStream out = null;
        try {
            conn = openConnectionFollowingRedirects(
                    urlString,
                    "GET",
                    headers,
                    DEFAULT_CONNECT_TIMEOUT_MS,
                    DEFAULT_READ_TIMEOUT_MS
            );
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errorSnippet = readErrorSnippet(conn);
                if (errorSnippet.length() > 0) {
                    throw new IOException("HTTP " + code + ": " + errorSnippet);
                }
                throw new IOException("HTTP error " + code + " for " + urlString);
            }
            in = new BufferedInputStream(conn.getInputStream(), IO_BUFFER_SIZE);
            out = new ByteArrayOutputStream();
            byte[] buffer = new byte[IO_BUFFER_SIZE];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                out.write(buffer, 0, bytesRead);
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            closeQuietly(out);
            closeQuietly(in);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * Performs an HTTP POST with a UTF-8 JSON body over TLS 1.2 and returns the response body.
     */
    public static String postJson(
            String urlString,
            String jsonBody,
            Map<String, String> headers,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws IOException {
        HttpURLConnection conn = null;
        InputStream in = null;
        ByteArrayOutputStream out = null;
        java.io.OutputStream reqOut = null;
        try {
            URL url = new URL(urlString);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

            if (conn instanceof HttpsURLConnection) {
                HttpsURLConnection httpsConn = (HttpsURLConnection) conn;
                httpsConn.setSSLSocketFactory(getTLSSocketFactory());
                httpsConn.setHostnameVerifier(PERMISSIVE_HOSTNAME_VERIFIER);
            }

            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        conn.setRequestProperty(entry.getKey(), entry.getValue());
                    }
                }
            }

            byte[] payload = jsonBody.getBytes("UTF-8");
            conn.setFixedLengthStreamingMode(payload.length);
            reqOut = conn.getOutputStream();
            reqOut.write(payload);
            reqOut.flush();
            closeQuietly(reqOut);
            reqOut = null;

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String err = readErrorSnippet(conn);
                throw new IOException("HTTP " + code + (err.length() > 0 ? ": " + err : ""));
            }

            in = new BufferedInputStream(conn.getInputStream(), IO_BUFFER_SIZE);
            out = new ByteArrayOutputStream();
            byte[] buffer = new byte[IO_BUFFER_SIZE];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                out.write(buffer, 0, bytesRead);
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            closeQuietly(reqOut);
            closeQuietly(out);
            closeQuietly(in);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * Performs an HTTP GET request (following redirects with TLS 1.2) and returns
     * raw response bytes (used for thumbnail loading).
     */
    public static byte[] getBytes(String urlString, Map<String, String> headers) throws IOException {
        HttpURLConnection conn = null;
        InputStream in = null;
        ByteArrayOutputStream out = null;
        try {
            conn = openConnectionFollowingRedirects(
                    urlString,
                    "GET",
                    headers,
                    DEFAULT_CONNECT_TIMEOUT_MS,
                    DEFAULT_READ_TIMEOUT_MS
            );
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP error " + code + " for " + urlString);
            }
            in = new BufferedInputStream(conn.getInputStream(), IO_BUFFER_SIZE);
            out = new ByteArrayOutputStream();
            byte[] buffer = new byte[IO_BUFFER_SIZE];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                out.write(buffer, 0, bytesRead);
            }
            return out.toByteArray();
        } finally {
            closeQuietly(out);
            closeQuietly(in);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * Downloads a remote file (such as a GitHub Release APK) to disk using
     * manual TLS 1.2 redirect handling and streaming 8 KB chunks.
     */
    public static void downloadFile(
            String urlString,
            File destinationFile,
            Map<String, String> headers,
            DownloadProgressListener listener
    ) throws IOException {
        File parentDir = destinationFile.getParentFile();
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs();
        }

        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            conn = openConnectionFollowingRedirects(
                    urlString,
                    "GET",
                    headers,
                    DEFAULT_CONNECT_TIMEOUT_MS,
                    60000
            );
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("Download failed with HTTP " + code);
            }

            long totalBytes = parseContentLength(conn.getHeaderField("Content-Length"));
            in = new BufferedInputStream(conn.getInputStream(), IO_BUFFER_SIZE);
            out = new FileOutputStream(destinationFile);

            byte[] buffer = new byte[IO_BUFFER_SIZE];
            long downloaded = 0L;
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                out.write(buffer, 0, bytesRead);
                downloaded += bytesRead;
                if (listener != null) {
                    listener.onProgress(downloaded, totalBytes);
                }
            }
            out.flush();
        } finally {
            closeQuietly(out);
            closeQuietly(in);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static long parseContentLength(String headerValue) {
        if (headerValue == null) {
            return -1L;
        }
        try {
            return Long.parseLong(headerValue.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static String readErrorSnippet(HttpURLConnection conn) {
        InputStream err = null;
        try {
            err = conn.getErrorStream();
            if (err == null) {
                return "";
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[512];
            int total = 0;
            int n;
            while (total < 300 && (n = err.read(buf, 0, Math.min(buf.length, 300 - total))) != -1) {
                out.write(buf, 0, n);
                total += n;
            }
            return new String(out.toByteArray(), "UTF-8").trim();
        } catch (Exception ignored) {
            return "";
        } finally {
            closeQuietly(err);
        }
    }

    public static void closeQuietly(Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * Custom SSLSocketFactory that explicitly enables TLSv1.1 and TLSv1.2
     * on Android 4.1.2 (API 16) sockets where OpenSSL leaves them disabled by default.
     */
    public static final class TLSSocketFactory extends SSLSocketFactory {

        private final SSLSocketFactory delegate;

        public TLSSocketFactory() throws NoSuchAlgorithmException, KeyManagementException {
            TrustManager[] trustAllManagers = new TrustManager[]{
                    new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    }
            };
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustAllManagers, new SecureRandom());
            this.delegate = sslContext.getSocketFactory();
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            return enableTlsOnSocket(delegate.createSocket());
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return enableTlsOnSocket(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return enableTlsOnSocket(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return enableTlsOnSocket(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return enableTlsOnSocket(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return enableTlsOnSocket(delegate.createSocket(address, port, localAddress, localPort));
        }

        private Socket enableTlsOnSocket(Socket socket) {
            if (socket instanceof SSLSocket) {
                SSLSocket sslSocket = (SSLSocket) socket;
                String[] supported = sslSocket.getSupportedProtocols();
                List<String> enabled = new ArrayList<String>();
                if (supported != null) {
                    for (String protocol : supported) {
                        if ("TLSv1.2".equals(protocol) || "TLSv1.1".equals(protocol)) {
                            enabled.add(protocol);
                        }
                    }
                }
                if (!enabled.isEmpty()) {
                    sslSocket.setEnabledProtocols(enabled.toArray(new String[enabled.size()]));
                } else {
                    sslSocket.setEnabledProtocols(new String[]{"TLSv1.1", "TLSv1.2"});
                }
            }
            return socket;
        }
    }
}
