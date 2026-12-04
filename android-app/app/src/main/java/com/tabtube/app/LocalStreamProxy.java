package com.tabtube.app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ultra-lightweight localhost HTTP-to-HTTPS TLS 1.2 bridge for Android 4.1.2's native VideoView.
 * Android 4.1.2's C++ Stagefright MediaPlayer does not use Java's HttpsURLConnection or TLS 1.2
 * when opening https:// URLs directly. By bridging VideoView over 127.0.0.1 to our backend's
 * /stream endpoint via NetworkUtils, VideoView gets full TLS 1.2 support and HTTP Range seeking.
 */
public final class LocalStreamProxy {

    public interface ErrorListener {
        void onProxyError(String message);
    }

    private final String remoteStreamUrl;
    private final Map<String, String> extraHeaders;
    private final ErrorListener errorListener;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private ServerSocket serverSocket;
    private volatile boolean running;

    public LocalStreamProxy(String remoteStreamUrl, Map<String, String> extraHeaders, ErrorListener errorListener) {
        this.remoteStreamUrl = remoteStreamUrl;
        this.extraHeaders = extraHeaders;
        this.errorListener = errorListener;
    }

    public String start() throws IOException {
        serverSocket = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        running = true;
        final int port = serverSocket.getLocalPort();

        executor.execute(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket client = serverSocket.accept();
                        executor.execute(new Runnable() {
                            @Override
                            public void run() {
                                handleClient(client);
                            }
                        });
                    } catch (IOException e) {
                        if (!running) {
                            break;
                        }
                    }
                }
            }
        });

        return "http://127.0.0.1:" + port + "/video.mp4";
    }

    public void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        executor.shutdownNow();
    }

    private void handleClient(Socket client) {
        BufferedReader reader = null;
        OutputStream clientOut = null;
        HttpURLConnection upstream = null;
        InputStream upstreamIn = null;
        boolean headersWritten = false;
        try {
            client.setSoTimeout(60000);
            reader = new BufferedReader(new InputStreamReader(client.getInputStream(), "UTF-8"));
            clientOut = client.getOutputStream();

            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.trim().length() == 0) {
                return;
            }

            String[] parts = requestLine.split(" ");
            String method = (parts.length > 0 && "HEAD".equalsIgnoreCase(parts[0])) ? "HEAD" : "GET";

            Map<String, String> forwardHeaders = new HashMap<String, String>();
            forwardHeaders.put("User-Agent", "TabTube-Android/" + BuildConfig.VERSION_NAME);
            if (extraHeaders != null) {
                forwardHeaders.putAll(extraHeaders);
            }

            String headerLine;
            while ((headerLine = reader.readLine()) != null && headerLine.length() > 0) {
                int colon = headerLine.indexOf(':');
                if (colon > 0) {
                    String key = headerLine.substring(0, colon).trim();
                    String val = headerLine.substring(colon + 1).trim();
                    if ("Range".equalsIgnoreCase(key)) {
                        forwardHeaders.put("Range", val);
                    }
                }
            }

            upstream = NetworkUtils.openConnectionFollowingRedirects(
                    remoteStreamUrl,
                    method,
                    forwardHeaders,
                    NetworkUtils.DEFAULT_CONNECT_TIMEOUT_MS,
                    60000
            );

            int statusCode = upstream.getResponseCode();
            String statusMessage = upstream.getResponseMessage();
            if (statusMessage == null) {
                statusMessage = (statusCode == 206) ? "Partial Content" : "OK";
            }

            if (statusCode >= 400 && errorListener != null) {
                errorListener.onProxyError("Server stream returned HTTP " + statusCode);
            }

            StringBuilder responseHeader = new StringBuilder();
            responseHeader.append("HTTP/1.1 ").append(statusCode).append(' ').append(statusMessage).append("\r\n");

            String contentType = upstream.getHeaderField("Content-Type");
            responseHeader.append("Content-Type: ")
                    .append(contentType != null ? contentType : "video/mp4")
                    .append("\r\n");

            String acceptRanges = upstream.getHeaderField("Accept-Ranges");
            responseHeader.append("Accept-Ranges: ")
                    .append(acceptRanges != null ? acceptRanges : "bytes")
                    .append("\r\n");

            String contentLength = upstream.getHeaderField("Content-Length");
            if (contentLength != null) {
                responseHeader.append("Content-Length: ").append(contentLength).append("\r\n");
            }

            String contentRange = upstream.getHeaderField("Content-Range");
            if (contentRange != null) {
                responseHeader.append("Content-Range: ").append(contentRange).append("\r\n");
            }

            responseHeader.append("Connection: close\r\n\r\n");
            clientOut.write(responseHeader.toString().getBytes("UTF-8"));
            clientOut.flush();
            headersWritten = true;

            if (!"HEAD".equals(method) && statusCode >= 200 && statusCode < 400) {
                upstreamIn = upstream.getInputStream();
                byte[] buffer = new byte[16384];
                int bytesRead;
                while (running && (bytesRead = upstreamIn.read(buffer)) != -1) {
                    clientOut.write(buffer, 0, bytesRead);
                }
                clientOut.flush();
            }
        } catch (IOException e) {
            if (!headersWritten && clientOut != null) {
                try {
                    String errResp = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                    clientOut.write(errResp.getBytes("UTF-8"));
                    clientOut.flush();
                } catch (IOException ignored) {
                }
                if (running && errorListener != null) {
                    errorListener.onProxyError("Stream bridge failed: " + e.getMessage());
                }
            }
        } finally {
            NetworkUtils.closeQuietly(upstreamIn);
            if (upstream != null) {
                upstream.disconnect();
            }
            NetworkUtils.closeQuietly(clientOut);
            NetworkUtils.closeQuietly(reader);
            try {
                client.close();
            } catch (IOException ignored) {
            }
        }
    }
}
