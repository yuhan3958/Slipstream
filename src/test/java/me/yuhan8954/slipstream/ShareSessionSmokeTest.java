package me.yuhan8954.slipstream;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.Arrays;
import java.util.concurrent.Executors;

public final class ShareSessionSmokeTest {
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("slipstream-test");
        Path file = directory.resolve("한글 file.bin");
        byte[] expected = new byte[150_123];
        new java.util.Random(42).nextBytes(expected);
        Files.write(file, expected);
        Path empty = Files.createFile(directory.resolve("empty.txt"));

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            try (ShareSession share = new ShareSession(file);
                 ShareSession emptyShare = new ShareSession(empty)) {
                server.createContext("/share/", share::handle);
                server.start();
                String origin = "http://127.0.0.1:" + server.getAddress().getPort() + "/?token=old";
                URI link = share.localUrl(origin);
                var client = HttpClient.newHttpClient();

                require(link.getQuery() == null, "Upload token must not be shared");
                var response = request(client, link, "GET");
                require(response.statusCode() == 200, "GET status");
                require(Arrays.equals(expected, response.body()), "File content");
                require(response.headers().firstValue("Content-Disposition").orElse("")
                        .contains("filename*=UTF-8''%ED%95%9C%EA%B8%80%20file.bin"), "Unicode filename");
                var head = request(client, link, "HEAD");
                require(head.statusCode() == 200 && head.body().length == 0, "HEAD");
                require(head.headers().firstValueAsLong("Content-Length").orElse(-1) == expected.length,
                        "HEAD length");
                require(request(client, link.resolve("/share/invalid"), "GET").statusCode() == 404, "Invalid token");
                require(request(client, link.resolve(link.getPath() + "/extra"), "GET").statusCode() == 404, "Exact path");
                require(request(client, link, "POST").statusCode() == 405, "Read only");

                share.close();
                require(request(client, link, "GET").statusCode() == 404, "Revocation");

                server.removeContext("/share/");
                server.createContext("/share/", emptyShare::handle);
                var zero = request(client, emptyShare.localUrl(origin), "GET");
                require(zero.statusCode() == 200 && zero.body().length == 0, "Empty file");
                try {
                    new ShareSession(directory).close();
                    throw new AssertionError("Directory was accepted");
                } catch (java.io.IOException expectedException) {
                    // Correct.
                }
            } finally {
                server.stop(0);
            }
        } finally {
            Files.deleteIfExists(empty);
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
        System.out.println("ShareSession smoke tests passed.");
    }

    private static HttpResponse<byte[]> request(HttpClient client, URI uri, String method)
            throws Exception {
        return client.send(HttpRequest.newBuilder(uri)
                .timeout(java.time.Duration.ofSeconds(10))
                .method(method, HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void require(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
