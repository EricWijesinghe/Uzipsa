package malkkeum.api.security;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import malkkeum.api.core.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * M10.4 company vault keys. Each item has its own 256-bit DEK; its fields are AES-256-GCM under that DEK with the AAD
 * {@code vault_items:<id>:<field>}, and the DEK is stored wrapped by the vault key of the item's {@code key_version}
 * ({@link Crypto#vaultKek}). Not zero-knowledge: the server (and so an admin) can always open an item, which is what
 * lets an admin recover a forgotten shared password. Losing DATA_KEY loses the vault.
 */
public final class Vault {
    /** One lock for "which key version is current": item creation and rotation take it, so no item is left on a retired version. */
    private static final String KEY_LOCK = "vault_keys";

    private Vault() {}

    /** A field sealed under the item's DEK (v1 text format). */
    public static String sealField(byte[] dek, UUID item, String field, String plain) {
        return Crypto.encrypt(dek, Crypto.vaultAad(item, field), plain);
    }

    /** Only the AAD-bound v1 format opens: a legacy or moved value is absent, never read without its binding. */
    public static Optional<String> openField(byte[] dek, UUID item, String field, String sealed) {
        if (sealed == null || !sealed.startsWith("v1:")) return Optional.empty();
        return Crypto.decrypt(dek, Crypto.vaultAad(item, field), sealed);
    }

    /** The item's DEK, or an exception: a key that does not open is damage, never "no secret". */
    public static byte[] dek(byte[] dataKey, UUID item, String wrapped, int version) {
        return Crypto.unwrapDek(Crypto.vaultKek(dataKey, version), item, wrapped)
                .orElseThrow(() -> new IllegalStateException("vault item key does not open: " + item));
    }

    /** The same DEK wrapped under another key version. Fails (and so rolls the rotation back) rather than lose a key. */
    public static String rewrap(byte[] dataKey, UUID item, String wrapped, int from, int to) {
        return Crypto.wrapDek(Crypto.vaultKek(dataKey, to), item, dek(dataKey, item, wrapped, from));
    }

    /** The current key version under the key lock; call inside the transaction that writes the item. */
    public static int currentVersionLocked(JdbcClient tx) {
        lock(tx);
        return Sql.on(tx, "SELECT max(version) FROM vault_keys WHERE retired_at IS NULL").query(Integer.class).single();
    }

    private static void lock(JdbcClient tx) { Sql.on(tx, "SELECT pg_advisory_xact_lock(hashtext($1))", KEY_LOCK).query((rs, n) -> 0).single(); }

    public record Rotated(int version, int items) {}

    private record Wrapped(UUID id, String wrapped, int version) {}

    /**
     * Adds the next key version, rewraps every live item's DEK under it and retires the older versions, all in the
     * caller's transaction: one DEK that fails to open rolls everything back.
     */
    public static Rotated rotateTx(JdbcClient tx, byte[] dataKey) {
        lock(tx);
        int next = Sql.on(tx, "SELECT max(version) + 1 FROM vault_keys").query(Integer.class).single();
        Sql.on(tx, "INSERT INTO vault_keys (version) VALUES ($1)", next).update();
        List<Wrapped> rows = Sql.on(tx, "SELECT id, dek_wrapped, key_version FROM vault_items WHERE dek_wrapped IS NOT NULL ORDER BY id FOR UPDATE")
                .query((rs, n) -> new Wrapped(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3))).list();
        for (Wrapped w : rows) {
            Sql.on(tx, "UPDATE vault_items SET dek_wrapped = $2, key_version = $3 WHERE id = $1",
                    w.id(), rewrap(dataKey, w.id(), w.wrapped(), w.version(), next), next).update();
        }
        Sql.on(tx, "UPDATE vault_keys SET retired_at = now() WHERE version < $1 AND retired_at IS NULL", next).update();
        return new Rotated(next, rows.size());
    }
}
