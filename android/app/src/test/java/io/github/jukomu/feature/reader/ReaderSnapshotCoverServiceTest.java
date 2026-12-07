package io.github.jukomu.feature.reader;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ReaderSnapshotCoverServiceTest {
    @Rule
    public final TemporaryFolder cache = new TemporaryFolder();

    @Test
    public void readsImageBytesWithoutCorsHeaders() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService(cache.getRoot())) {
            CompletableFuture<ReaderSnapshotCoverService.Cover> result = service.read(
                "image", "http://localhost:" + server.getLocalPort() + "/cover", 2000);
            try (Socket socket = server.accept()) {
                readHeaders(socket);
                socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n"
                    + "Content-Length: 5\r\nConnection: close\r\n\r\ncover").getBytes(StandardCharsets.US_ASCII));
            }
            ReaderSnapshotCoverService.Cover cover = result.get(2, TimeUnit.SECONDS);
            assertEquals("image/jpeg", cover.mimeType());
            assertArrayEquals("cover".getBytes(StandardCharsets.US_ASCII), cover.bytes());
            // 完成后的取消不影响后续请求。
            service.cancel("image");
        }
    }

    @Test
    public void rejectsJsonEvenWhenHttpStatusIsSuccessful() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService(cache.getRoot())) {
            CompletableFuture<ReaderSnapshotCoverService.Cover> result = service.read(
                "json", "http://localhost:" + server.getLocalPort() + "/cover", 2000);
            try (Socket socket = server.accept()) {
                readHeaders(socket);
                socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                    + "Content-Length: 2\r\nConnection: close\r\n\r\n{}").getBytes(StandardCharsets.US_ASCII));
            }
            ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            assertEquals("封面地址未返回图片", error.getCause().getMessage());
        }
    }

    @Test
    public void rejectsInvalidUrlsBeforeStartingNetworkRequests() {
        try (ReaderSnapshotCoverService service = new ReaderSnapshotCoverService(cache.getRoot())) {
            for (String url : new String[] { "file:///cover.jpg", "http://user:password@localhost/cover", "https://" }) {
                assertThrows(IllegalArgumentException.class, () -> service.read("invalid", url, 3000));
            }
        }
    }

    @Test
    public void rejectsInvalidHeadersWithoutWaitingForTheResponseBody() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService(cache.getRoot())) {
            for (String headers : new String[] {
                "200 OK\r\nContent-Type: application/json", "404 Not Found\r\nContent-Type: image/jpeg"
            }) {
                CompletableFuture<ReaderSnapshotCoverService.Cover> result = service.read(
                    "invalid-body", "http://localhost:" + server.getLocalPort() + "/cover", 3000);
                try (Socket socket = server.accept()) {
                    readHeaders(socket);
                    socket.getOutputStream().write(("HTTP/1.1 " + headers
                        + "\r\nContent-Length: 100\r\n\r\nx").getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                    ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(1, TimeUnit.SECONDS));
                    assertEquals(headers.startsWith("200") ? "封面地址未返回图片" : "读取封面失败：HTTP 404",
                        error.getCause().getMessage());
                }
            }
        }
    }

    @Test
    public void cancellationClosesTheActiveConnection() throws Exception {
        assertDisconnects(3000, service -> service.cancel("pending"), true);
    }

    @Test
    public void cancellingAnOlderRequestDoesNotCancelTheNextCover() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService(cache.getRoot())) {
            String url = "http://localhost:" + server.getLocalPort() + "/cover";
            CompletableFuture<ReaderSnapshotCoverService.Cover> previous = service.read("previous", url, 3000);
            try (Socket oldSocket = server.accept()) {
                readHeaders(oldSocket);
                CompletableFuture<ReaderSnapshotCoverService.Cover> next = service.read("next", url, 3000);
                try (Socket newSocket = server.accept()) {
                    readHeaders(newSocket);
                    service.cancel("previous");
                    newSocket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n"
                        + "Content-Length: 5\r\nConnection: close\r\n\r\ncover").getBytes(StandardCharsets.US_ASCII));
                }
                assertThrows(CancellationException.class, () -> previous.get(2, TimeUnit.SECONDS));
                assertArrayEquals("cover".getBytes(StandardCharsets.US_ASCII), next.get(2, TimeUnit.SECONDS).bytes());
            }
        }
    }

    @Test
    public void timeoutClosesAResponseWithAnUnfinishedBody() throws Exception {
        assertDisconnects(1000, service -> {}, false);
    }

    @Test
    public void closeCancelsOutstandingNetworkTransfers() throws Exception {
        assertDisconnects(3000, ReaderSnapshotCoverService::close, true);
    }

    private void assertDisconnects(int timeoutMs, Consumer<ReaderSnapshotCoverService> stop, boolean cancelled) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService(cache.getRoot())) {
            CountDownLatch headersSent = new CountDownLatch(1);
            Future<Integer> disconnected = executor.submit(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    readHeaders(socket);
                    socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n"
                        + "Content-Length: 100\r\n\r\nx").getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                    headersSent.countDown();
                    return socket.getInputStream().read();
                }
            });
            CompletableFuture<ReaderSnapshotCoverService.Cover> result = service.read(
                "pending", "http://localhost:" + server.getLocalPort() + "/cover", timeoutMs);
            assertTrue(headersSent.await(2, TimeUnit.SECONDS));
            stop.accept(service);
            if (cancelled) {
                assertThrows(CancellationException.class, () -> result.get(2, TimeUnit.SECONDS));
            } else {
                assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            }
            assertEquals(-1, disconnected.get(2, TimeUnit.SECONDS).intValue());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void reusesFreshCoverWithDifferentRequestIdAndTimeout() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService(cache.getRoot())) {
            String url = "http://localhost:" + server.getLocalPort() + "/cached";
            var first = service.read("component", url, 10000);
            try (Socket socket = server.accept()) {
                readHeaders(socket);
                socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n"
                    + "Cache-Control: max-age=3600\r\nContent-Length: 1\r\nConnection: close\r\n\r\nx")
                    .getBytes(StandardCharsets.US_ASCII));
            }
            byte[] expected = first.get(2, TimeUnit.SECONDS).bytes();
            // 没有第二次 accept；需要重新下载时，这次读取会超时。
            assertArrayEquals(expected, service.read("snapshot", url, 3000).get(2, TimeUnit.SECONDS).bytes());
        }
    }

    private static void readHeaders(Socket socket) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(
            socket.getInputStream(), StandardCharsets.US_ASCII));
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            // 读完请求头后，测试服务端即可发送响应。
        }
    }
}
