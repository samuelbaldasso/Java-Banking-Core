package com.sbaldasso.java_banking_core.domain;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DomainDependencyTest {

    private static final Path DOMAIN = Path.of("src/main/java/com/sbaldasso/java_banking_core/domain");

    @Test
    void domainShouldImportOnlyTheJdkAndItself() throws IOException {
        List<Path> sources;
        try (Stream<Path> files = Files.walk(DOMAIN)) {
            sources = files.filter(file -> file.toString().endsWith(".java")).toList();
        }
        assertFalse(sources.isEmpty());

        for (Path source : sources) {
            List<String> forbidden = Files.readAllLines(source).stream()
                    .filter(line -> line.startsWith("import "))
                    .map(line -> line.replaceFirst("^import (static )?", ""))
                    .filter(name -> !name.startsWith("java.")
                            && !name.startsWith("com.sbaldasso.java_banking_core.domain."))
                    .toList();
            assertEquals(List.of(), forbidden, source.toString());
        }
    }
}
