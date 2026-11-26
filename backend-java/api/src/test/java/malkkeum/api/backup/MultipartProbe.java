package malkkeum.api.backup;

import java.nio.file.Path;
import java.util.Optional;
import malkkeum.api.integrations.S3Config;

/**
 * One multipart upload of a local file to a fake S3 ({@code args[0]} its base URL, {@code args[1]} the file), every part
 * forced by a zero single-PUT limit. S3MultipartTest runs it in a separate JVM with the image's JVM_OPTS. Exit 0 on
 * success, 3 with the failure code on an S3 failure; anything thrown ends the JVM with exit 1.
 */
public final class MultipartProbe {
    private MultipartProbe() {}

    public static void main(String[] args) {
        S3Config cfg = new S3Config(args[0], "us-east-1", "bkt", "AKIAKEYS", "secret", 30, Optional.empty());
        try {
            S3.putFile(cfg, "malkkeum/uploads-probe.tar.enc", Path.of(args[1]), 0);
            System.out.println("ok");
        } catch (S3.Fail e) {
            System.out.println("fail " + e.code());
            System.exit(3);
        }
    }
}
