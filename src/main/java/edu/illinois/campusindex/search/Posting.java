package edu.illinois.campusindex.search;

/** A compact logical entry in a postings list. */
public record Posting(int documentId, int termFrequency) {
    public Posting {
        if (documentId < 0 || termFrequency <= 0) {
            throw new IllegalArgumentException("Invalid posting");
        }
    }
}
