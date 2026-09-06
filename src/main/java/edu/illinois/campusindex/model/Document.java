package edu.illinois.campusindex.model;

import java.util.Objects;

/** A public web document stored in the search index. */
public record Document(String url, String title, String text, long fetchedAtEpochMillis) {
    public Document {
        url = Objects.requireNonNull(url, "url").strip();
        title = Objects.requireNonNull(title, "title").strip();
        text = Objects.requireNonNull(text, "text").strip();
        if (url.isEmpty()) {
            throw new IllegalArgumentException("Document URL cannot be empty");
        }
        if (title.isEmpty()) {
            title = url;
        }
    }
}
