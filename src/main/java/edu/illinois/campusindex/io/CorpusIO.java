package edu.illinois.campusindex.io;

import edu.illinois.campusindex.model.Document;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** UTF-8 JSON Lines corpus serialization. */
public final class CorpusIO {
    private CorpusIO() {}

    public static List<Document> read(Path path) throws IOException {
        List<Document> documents = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) {
                    continue;
                }
                try {
                    Map<String, Object> object = Json.parseObject(line);
                    documents.add(new Document(
                            requiredString(object, "url"),
                            requiredString(object, "title"),
                            requiredString(object, "text"),
                            optionalLong(object, "fetchedAtEpochMillis", 0L)));
                } catch (RuntimeException exception) {
                    throw new IOException("Invalid corpus JSON on line " + lineNumber + ": "
                            + exception.getMessage(), exception);
                }
            }
        }
        return List.copyOf(documents);
    }

    public static Writer openWriter(Path path) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        return new Writer(Files.newBufferedWriter(
                path,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE));
    }

    private static String requiredString(Map<String, Object> object, String field) {
        Object value = object.get(field);
        if (!(value instanceof String string)) {
            throw new IllegalArgumentException("Missing string field '" + field + "'");
        }
        return string;
    }

    private static long optionalLong(Map<String, Object> object, String field, long fallback) {
        Object value = object.get(field);
        return value instanceof Number number ? number.longValue() : fallback;
    }

    public static final class Writer implements AutoCloseable {
        private final BufferedWriter writer;

        private Writer(BufferedWriter writer) {
            this.writer = writer;
        }

        public synchronized void write(Document document) throws IOException {
            Map<String, Object> object = new LinkedHashMap<>();
            object.put("url", document.url());
            object.put("title", document.title());
            object.put("text", document.text());
            object.put("fetchedAtEpochMillis", document.fetchedAtEpochMillis());
            writer.write(Json.stringify(object));
            writer.newLine();
        }

        @Override
        public void close() throws IOException {
            writer.close();
        }
    }
}
