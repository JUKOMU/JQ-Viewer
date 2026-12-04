package io.github.jukomu.feature.reader;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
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
    @Test
    public void readsImageBytesWithoutCorsHeaders() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService()) {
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
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService()) {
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
    public void cancellationClosesTheActiveConnection() throws Exception {
        assertDisconnects(5000, service -> service.cancel("pending"));
    }

    @Test
    public void cancellingAnOlderRequestDoesNotCancelTheNextCover() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService()) {
            String url = "http://localhost:" + server.getLocalPort() + "/cover";
            CompletableFuture<ReaderSnapshotCoverService.Cover> previous = service.read("previous", url, 5000);
            try (Socket oldSocket = server.accept()) {
                readHeaders(oldSocket);
                CompletableFuture<ReaderSnapshotCoverService.Cover> next = service.read("next", url, 5000);
                try (Socket newSocket = server.accept()) {
                    readHeaders(newSocket);
                    service.cancel("previous");
                    newSocket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n"
                        + "Content-Length: 5\r\nConnection: close\r\n\r\ncover").getBytes(StandardCharsets.US_ASCII));
                }
                assertThrows(ExecutionException.class, () -> previous.get(2, TimeUnit.SECONDS));
                assertArrayEquals("cover".getBytes(StandardCharsets.US_ASCII), next.get(2, TimeUnit.SECONDS).bytes());
            }
        }
    }

    @Test
    public void timeoutClosesAResponseWithAnUnfinishedBody() throws Exception {
        assertDisconnects(1000, service -> {});
    }

    @Test
    public void closeCancelsOutstandingNetworkTransfers() throws Exception {
        assertDisconnects(5000, ReaderSnapshotCoverService::close);
    }

    private void assertDisconnects(int timeoutMs, Consumer<ReaderSnapshotCoverService> stop) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             ReaderSnapshotCoverService service = new ReaderSnapshotCoverService()) {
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
            assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            assertEquals(-1, disconnected.get(2, TimeUnit.SECONDS).intValue());
        } finally {
            executor.shutdownNow();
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
