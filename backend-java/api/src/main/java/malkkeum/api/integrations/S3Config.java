package malkkeum.api.integrations;

import java.util.Optional;

/**
 * S3-compatible offsite backup target (AWS S3, Cloudflare R2, Naver Cloud Object Storage, Backblaze B2).
 * {@code instanceRole} is set for the AWS template's bucket: credentials come from the instance metadata service at that
 * base URL (IMDSv2) and the role cannot delete, so old copies go by the bucket's lifecycle; the key fields stay empty.
 * rust: integrations.rs::S3Config.
 */
public record S3Config(String endpoint, String region, String bucket, String accessKey, String secretKey, int retentionDays,
        Optional<String> instanceRole) {
    public static final int RETENTION_DEFAULT = 30;
    /** EC2 instance metadata service (IMDSv2). The AWS template sets the hop limit to 2 so the API container reaches it. */
    public static final String IMDS_BASE = "http://169.254.169.254";

    /** The AWS template's bucket, written to by the server's own role. Empty for a malformed bucket or region. */
    public static Optional<S3Config> instanceRole(String bucket, String region) {
        boolean bucketOk = validBucket(bucket);
        boolean regionOk = !region.isEmpty() && region.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-');
        if (!bucketOk || !regionOk) return Optional.empty();
        return Optional.of(new S3Config("https://s3." + region + ".amazonaws.com", region, bucket, "", "", RETENTION_DEFAULT, Optional.of(IMDS_BASE)));
    }

    static boolean validBucket(String bucket) {
        return bucket.length() >= 3 && bucket.length() <= 63
                && bucket.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.');
    }

    /** Never prints the secret key. */
    @Override
    public String toString() {
        return "S3Config[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket + ", retentionDays=" + retentionDays
                + ", instanceRole=" + instanceRole.isPresent() + "]";
    }
}
