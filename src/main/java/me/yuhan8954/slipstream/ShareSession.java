package me.yuhan8954.slipstream;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** A short-lived capability granting read access to one explicitly selected file. */
final class ShareSession implements AutoCloseable {
    static final Duration LIFETIME = Duration.ofMinutes(15);
    private static final ScheduledExecutorService EXPIRY = Executors.newSingleThreadScheduledExecutor(
            task -> Thread.ofPlatform().daemon().name("share-expiry").unstarted(task));
    private static final Pattern TUNNEL_URL =
            Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com\\b");

    private final String path;
    private final String filename;
    private final FileChannel file;
    private final long length;
    private final ScheduledFuture<?> expiry;
    private final Semaphore downloads = new Semaphore(4);
    private volatile boolean closed;
    private HttpServer tunnelOrigin;
    private ExecutorService tunnelExecutor;
    private Process tunnel;

    ShareSession(Path selected) throws IOException {
        if (!Files.isRegularFile(selected, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Select a regular file, not a directory or symbolic link.");
        }
        filename = selected.getFileName().toString();
        byte[] token = new byte[32];
        new SecureRandom().nextBytes(token);
        path = "/share/" + HexFormat.of().formatHex(token);
        file = FileChannel.open(selected, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        try {
            length = file.size();
        } catch (IOException exception) {
            file.close();
            throw exception;
        }
        expiry = EXPIRY.schedule(this::close, LIFETIME.toSeconds(), TimeUnit.SECONDS);
    }

    String filename() {
        return filename;
    }

    URI localUrl(String existingAddress) {
        return URI.create(existingAddress).resolve(path);
    }

    boolean isClosed() {
        return closed;
    }

    /**
     * Starts a dedicated loopback-only HTTP origin and a Cloudflare Quick Tunnel.
     * Never points the tunnel at the main HTTPS/upload server.
     * Call off the Swing event dispatch thread.
     */
    URI startInternet() throws IOException, InterruptedException, TimeoutException {
        CompletableFuture<String> ready = new CompletableFuture<>();
        Process process;
        try {
            synchronized (this) {
                if (closed || tunnelOrigin != null) {
                    throw new IOException("Share is closed or already started.");
                }
                tunnelOrigin = HttpServer.create(
                        new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
                tunnelExecutor = Executors.newVirtualThreadPerTaskExecutor();
                tunnelOrigin.setExecutor(tunnelExecutor);
                tunnelOrigin.createContext("/", this::handle);
                tunnelOrigin.start();
                String origin = "http://127.0.0.1:" + tunnelOrigin.getAddress().getPort();
                String executable = System.getenv("SLIPSTREAM_CLOUDFLARED");
                if (executable == null || executable.isBlank()) executable = "cloudflared";
                process = new ProcessBuilder(executable, "tunnel", "--url", origin)
                        .redirectErrorStream(true).start();
                tunnel = process;
                process.getOutputStream().close();
                Thread.startVirtualThread(() -> readTunnelOutput(process, ready));
            }
            String base = ready.get(45, TimeUnit.SECONDS);
            if (closed || !process.isAlive()) throw new IOException("Tunnel stopped.");
            process.onExit().thenRun(this::close);
            return URI.create(base).resolve(path);
        } catch (ExecutionException e) {
            close();
            throw new IOException("Could not start cloudflared: " + e.getCause().getMessage(), e);
        } catch (IOException | InterruptedException | TimeoutException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private static void readTunnelOutput(Process process, CompletableFuture<String> ready) {
        try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                var matcher = TUNNEL_URL.matcher(line);
                if (matcher.find()) ready.complete(matcher.group());
            }
            ready.completeExceptionally(new IOException("cloudflared exited before publishing a URL."));
        } catch (IOException e) {
            ready.completeExceptionally(e);
        }
    }

    void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (closed || !path.equals(exchange.getRequestURI().getRawPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            String method = exchange.getRequestMethod();
            if (!method.equals("GET") && !method.equals("HEAD")) {
                exchange.getResponseHeaders().set("Allow", "GET, HEAD");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            if (!downloads.tryAcquire()) {
                exchange.sendResponseHeaders(429, -1);
                return;
            }
            try {
                var headers = exchange.getResponseHeaders();
                headers.set("Content-Type", "application/octet-stream");
                headers.set("Content-Disposition", attachment(filename));
                headers.set("Cache-Control", "private, no-store");
                headers.set("Referrer-Policy", "no-referrer");
                headers.set("X-Content-Type-Options", "nosniff");
                headers.set("Accept-Ranges", "none");
                headers.set("Content-Length", Long.toString(length));
                if (method.equals("HEAD") || length == 0) {
                    exchange.sendResponseHeaders(200, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, length);
                try (OutputStream out = exchange.getResponseBody()) {
                    ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
                    long position = 0;
                    while (position < length) {
                        buffer.clear();
                        buffer.limit((int) Math.min(buffer.capacity(), length - position));
                        int count = file.read(buffer, position);
                        if (count < 0) throw new EOFException("Shared file changed during transfer.");
                        if (count == 0) continue;
                        out.write(buffer.array(), 0, count);
                        position += count;
                    }
                }
            } finally {
                downloads.release();
            }
        }
    }

    private static String attachment(String name) {
        String ascii = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (ascii.isBlank() || ascii.equals(".") || ascii.equals("..")) ascii = "download";
        String utf8 = URLEncoder.encode(name, StandardCharsets.UTF_8)
                .replace("+", "%20").replace("*", "%2A");
        return "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''" + utf8;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        expiry.cancel(false);
        if (tunnel != null) tunnel.destroyForcibly();
        if (tunnelOrigin != null) tunnelOrigin.stop(0);
        if (tunnelExecutor != null) tunnelExecutor.shutdownNow();
        try {
            file.close();
        } catch (IOException ignored) {
            // Already revoked; nothing else can access this channel.
        }
    }
}
