package malkkeum.api.core;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** JSON responses in serde form (sorted keys, compact), with axum's exact {@code content-type: application/json}. */
public final class Http {
    private Http() {}

    public static ResponseEntity<byte[]> json(int status, Object body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(SerdeJson.bytes(body));
    }

    public static void write(HttpServletResponse res, int status, Object body) throws IOException {
        byte[] bytes = SerdeJson.bytes(body);
        res.setStatus(status);
        res.setContentType("application/json");
        res.setContentLength(bytes.length);
        res.getOutputStream().write(bytes);
    }
}
