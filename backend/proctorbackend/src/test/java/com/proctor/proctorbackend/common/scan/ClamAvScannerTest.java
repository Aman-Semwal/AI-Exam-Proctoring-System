package com.proctor.proctorbackend.common.scan;

import com.proctor.proctorbackend.common.exception.BadRequestException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Talks to a fake clamd that speaks the real INSTREAM protocol. */
class ClamAvScannerTest {

    private ServerSocket server;

    @AfterEach
    void close() throws IOException {
        if (server != null) server.close();
    }

    /** Starts a one-shot clamd that reads one INSTREAM request and answers {@code reply}. */
    private CompletableFuture<byte[]> fakeClamd(String reply) throws IOException {
        server = new ServerSocket(0);
        return CompletableFuture.supplyAsync(() -> {
            try (Socket s = server.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                byte[] cmd = new byte[10];
                in.readFully(cmd);
                if (!Arrays.equals(cmd, "zINSTREAM\0".getBytes(StandardCharsets.US_ASCII))) {
                    throw new IllegalStateException("bad command: " + new String(cmd, StandardCharsets.US_ASCII));
                }
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                int len;
                while ((len = in.readInt()) > 0) {
                    byte[] chunk = new byte[len];
                    in.readFully(chunk);
                    body.write(chunk);
                }
                if (reply != null) {
                    OutputStream out = s.getOutputStream();
                    out.write((reply + "\0").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                } else {
                    Thread.sleep(3000); // never answer
                }
                return body.toByteArray();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private ClamAvScanner scanner(boolean enabled, int port) {
        return new ClamAvScanner(enabled, "localhost", port, 500);
    }

    @Test
    void cleanFile_passes_andStreamsEveryByte() throws Exception {
        CompletableFuture<byte[]> received = fakeClamd("stream: OK");
        byte[] file = new byte[200_000]; // spans several chunks
        new Random(7).nextBytes(file);

        assertThatCode(() -> scanner(true, server.getLocalPort()).scan(file)).doesNotThrowAnyException();
        assertThat(received.get(5, TimeUnit.SECONDS)).isEqualTo(file);
    }

    @Test
    void infectedFile_isBlocked() throws Exception {
        fakeClamd("stream: Eicar-Test-Signature FOUND");

        assertThatThrownBy(() -> scanner(true, server.getLocalPort()).scan(new byte[]{1, 2, 3}))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("This file looks unsafe and was blocked.");
    }

    @Test
    void clamdError_failsClosed() throws Exception {
        fakeClamd("INSTREAM size limit exceeded. ERROR");

        assertThatThrownBy(() -> scanner(true, server.getLocalPort()).scan(new byte[]{1}))
                .isInstanceOf(FileScanUnavailableException.class);
    }

    @Test
    void clamdDown_failsClosed() throws Exception {
        ServerSocket probe = new ServerSocket(0);
        int freePort = probe.getLocalPort();
        probe.close();

        assertThatThrownBy(() -> scanner(true, freePort).scan(new byte[]{1}))
                .isInstanceOf(FileScanUnavailableException.class);
    }

    @Test
    void clamdSilent_timesOut_failsClosed() throws Exception {
        fakeClamd(null);

        assertThatThrownBy(() -> scanner(true, server.getLocalPort()).scan(new byte[]{1}))
                .isInstanceOf(FileScanUnavailableException.class);
    }

    @Test
    void disabled_skipsScanning() throws Exception {
        ServerSocket probe = new ServerSocket(0);
        int freePort = probe.getLocalPort();
        probe.close();

        assertThatCode(() -> scanner(false, freePort).scan(new byte[]{1})).doesNotThrowAnyException();
    }
}
