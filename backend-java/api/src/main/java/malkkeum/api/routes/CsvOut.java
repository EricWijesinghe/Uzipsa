package malkkeum.api.routes;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import malkkeum.domain.finance.Finance;
import malkkeum.domain.finance.Finance.Cell;

/**
 * A CSV document written row by row as UTF-8 bytes, byte-equal to {@link Finance#csvDocument}: the export holds one copy
 * of its output (as Rust holds one String) instead of the cell lists, a UTF-16 String and the bytes at once.
 */
final class CsvOut {
    private static final int START_BYTES = 64 * 1024;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream(START_BYTES);

    CsvOut() { out.writeBytes(Finance.CSV_BOM.getBytes(StandardCharsets.UTF_8)); }

    CsvOut row(List<Cell> cells) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) line.append(',');
            line.append(switch (cells.get(i)) {
                case Cell.Text t -> Finance.csvText(t.value());
                case Cell.Number n -> Long.toString(n.value());
            });
        }
        out.writeBytes(line.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
        return this;
    }

    CsvOut rows(List<List<Cell>> rows) {
        rows.forEach(this::row);
        return this;
    }

    byte[] bytes() { return out.toByteArray(); }
}
