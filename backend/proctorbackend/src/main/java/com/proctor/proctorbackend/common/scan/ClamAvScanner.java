package com.proctor.proctorbackend.common.scan;

import com.proctor.proctorbackend.common.exception.BadRequestException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Scans uploaded documents with a ClamAV daemon (clamd) over its INSTREAM protocol.
 * When enabled, it fails closed: no verdict means the upload is refused.
 */
@Component
@Slf4j
public class ClamAvScanner {

    static final String BLOCKED = "This file looks unsafe and was blocked.";
    private static final int CHUNK = 64 * 1024;
    private static final int MAX_REPLY = 1024;

    private final boolean enabled;
    private final String host;
    private final int port;
    private final int timeoutMillis;

    public ClamAvScanner(@Value("${security.clamav.enabled:false}") boolean enabled,
                         @Value("${security.clamav.host:localhost}") String host,
                         @Value("${security.clamav.port:3310}") int port,
                         @Value("${security.clamav.timeout-millis:30000}") int timeoutMillis) {
        this.enabled = enabled;
        this.host = host;
        this.port = port;
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * @throws BadRequestException            when ClamAV finds something in the file
     * @throws FileScanUnavailableException   when ClamAV can't be reached or gives no clear answer
     */
    public void scan(byte[] bytes) {
        if (!enabled) return;
        String reply;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            for (int off = 0; off < bytes.length; off += CHUNK) {
                int len = Math.min(CHUNK, bytes.length - off);
                out.writeInt(len);
                out.write(bytes, off, len);
            }
            out.writeInt(0);
            out.flush();
            reply = readReply(socket.getInputStream());
        } catch (IOException e) {
            log.warn("ClamAV scan failed: {}", e.getClass().getSimpleName());
            throw new FileScanUnavailableException("ClamAV unreachable", e);
        }

        if (reply.endsWith("OK")) return;
        if (reply.endsWith("FOUND")) {
            log.warn("ClamAV blocked an upload: {}", reply);
            throw new BadRequestException(BLOCKED);
        }
        log.warn("ClamAV gave no verdict: {}", reply);
        throw new FileScanUnavailableException("ClamAV error: " + reply, null);
    }

    /** Reads clamd's NUL-terminated reply, e.g. {@code stream: OK}. */
    private static String readReply(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) > 0 && buf.size() < MAX_REPLY) buf.write(b);
        return buf.toString(StandardCharsets.US_ASCII).trim();
    }
}
