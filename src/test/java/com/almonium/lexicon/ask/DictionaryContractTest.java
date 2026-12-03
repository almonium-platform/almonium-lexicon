package com.almonium.lexicon.ask;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * {@link Dictionary} is kept twice: here and in the other repository (almonium-be asks, almonium-lexicon answers).
 * Both check theirs against lexicon/dictionary-contract.txt, the same file in both. When a question is added or a
 * shape gains a field, this fails; the interface as it is now is written to target/dictionary-contract.txt. Make the
 * same change in the other repository, and copy that file over src/test/resources/lexicon/dictionary-contract.txt
 * in both. Add, do not change: the service is released before the backends that ask the new question.
 */
class DictionaryContractTest {
    @Test
    void theDictionaryIsTheOneBothRepositoriesAgreedOn() throws IOException {
        String now = DictionaryContract.of(Dictionary.class);
        Path written = Path.of("target", "dictionary-contract.txt");
        Files.createDirectories(written.getParent());
        Files.writeString(written, now);

        String agreed;
        try (InputStream file = getClass().getResourceAsStream("/lexicon/dictionary-contract.txt")) {
            assertThat(file)
                    .as("src/test/resources/lexicon/dictionary-contract.txt")
                    .isNotNull();
            agreed = new String(file.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(now)
                .as("Dictionary differs from the agreed contract; see this test's comment for what to do")
                .isEqualTo(agreed);
    }
}
