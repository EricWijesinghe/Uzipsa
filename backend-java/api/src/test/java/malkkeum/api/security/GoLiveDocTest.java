package malkkeum.api.security;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Every server switch has a place in the owner's go-live guide and a row on the developer console's switch card, so a
 * new switch cannot ship that the owner cannot read about or the developer cannot turn on.
 */
class GoLiveDocTest {
    private static final Path REPO = Path.of(System.getProperty("repo.root", "../.."));

    private static List<String> missing(Path file, String before, String after) throws Exception {
        String text = Files.readString(REPO.resolve(file));
        return Features.NAMES.stream().filter(n -> !text.contains(before + n + after)).toList();
    }

    @Test
    void everySwitchIsInTheGoLiveGuide() throws Exception {
        assertEquals(List.of(), missing(Path.of("docs", "GO-LIVE.md"), "`", "`"), "add each switch to docs/GO-LIVE.md as `name`");
    }

    @Test
    void everySwitchIsOnTheDeveloperSwitchCard() throws Exception {
        assertEquals(List.of(), missing(Path.of("apps-expo", "apps", "console", "src", "sections", "dev", "index.tsx"), "['", "',"),
                "add each switch to SWITCHES in the developer console");
    }
}
