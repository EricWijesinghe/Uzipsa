package malkkeum.api.routes;

import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;
import malkkeum.domain.finance.Finance;
import malkkeum.domain.finance.Finance.Cell;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A CSV document written row by row as UTF-8 bytes, byte-equal to {@link Finance#csvDocument}. A download streams
 * each row to the response as it is read, so an export never holds the whole document (Rust builds one String; the
 * Java image runs under a 512 MB cap with a 208 MB heap).
 */
final class CsvOut {
    private static final Logger LOG = LoggerFactory.getLogger(CsvOut.class);
    private final OutputStream out;
    /** The client went away: the rest is not written, but the export's transaction still commits (as Rust's would). */
    private boolean gone;

    /** A document held in memory, for tests and small callers that need the bytes. */
    CsvOut() { this(new ByteArrayOutputStream()); }

    CsvOut(OutputStream out) {
        this.out = out;
        write(Finance.CSV_BOM.getBytes(StandardCharsets.UTF_8));
    }

    private void write(byte[] bytes) {
        if (gone) return;
        try {
            out.write(bytes);
        } catch (IOException e) {
            gone = true;
            LOG.info("csv download ended by the client error={}", e.toString());
        }
    }

    CsvOut row(List<Cell> cells) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) line.append(',');
            line.append(switch (cells.get(i)) {
                case Cell.Text t -> Finance.csvText(t.value());
                case Cell.Number n -> Long.toString(n.value());
            });
        }
        write(line.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
        return this;
    }

    CsvOut rows(List<List<Cell>> rows) {
        rows.forEach(this::row);
        return this;
    }

    /** The document so far; only for an in-memory CsvOut. */
    byte[] bytes() { return ((ByteArrayOutputStream) out).toByteArray(); }

    /**
     * Streams a CSV download (rust: finance.rs::csv_response, never cached). {@code fill} writes the rows, usually inside
     * the export's transaction. A failure before the first buffer went out becomes the usual error answer; after that
     * the response is cut short.
     */
    static void download(HttpServletResponse res, String name, Consumer<CsvOut> fill) throws IOException {
        res.setStatus(200);
        res.setContentType("text/csv; charset=utf-8");
        res.setHeader("cache-control", "no-store");
        res.setHeader("content-disposition", "attachment; filename=\"" + name + ".csv\"");
        CsvOut csv = new CsvOut(res.getOutputStream());
        try {
            fill.accept(csv);
        } catch (RuntimeException e) {
            if (!res.isCommitted()) res.reset();
            throw e;
        }
        // Not flushed here: a document that fits the container's buffer goes out with its Content-Length, as Rust's does.
    }
}
