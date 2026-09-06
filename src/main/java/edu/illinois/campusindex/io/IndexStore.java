package edu.illinois.campusindex.io;

import edu.illinois.campusindex.model.Document;
import edu.illinois.campusindex.search.InvertedIndex;
import edu.illinois.campusindex.search.Posting;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Versioned binary index storage with atomic replacement and SHA-256 verification. */
public final class IndexStore {
    private static final int MAGIC = 0x43494458; // CIDX
    private static final int VERSION = 2;
    private static final int CHECKSUM_BYTES = 32;
    private static final int MINIMUM_FILE_BYTES = 4 + 4 + 8 + 8 + 8 + 4 + 4 + CHECKSUM_BYTES;
    private static final int MAX_STRING_BYTES = 16 * 1024 * 1024;
    private static final int MAX_DOCUMENTS = 20_000_000;
    private static final int MAX_TERMS = 50_000_000;

    private IndexStore() {}

    public static void save(InvertedIndex index, Path target) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temporary = Files.createTempFile(parent, absolute.getFileName() + ".", ".tmp");
        try {
            MessageDigest digest = sha256Digest();
            try (OutputStream file = Files.newOutputStream(
                    temporary,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
                 BufferedOutputStream buffered = new BufferedOutputStream(file);
                 DigestOutputStream digested = new DigestOutputStream(buffered, digest);
                 DataOutputStream output = new DataOutputStream(digested)) {
                writeIndex(index, output);
                output.flush();
                digested.on(false);
                output.write(digest.digest());
            }
            moveAtomically(temporary, absolute);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static InvertedIndex load(Path source) throws IOException {
        Path absolute = source.toAbsolutePath();
        if (!Files.isRegularFile(absolute)) {
            throw new IOException("Index does not exist: " + absolute);
        }
        MessageDigest digest = sha256Digest();
        try (FileChannel channel = FileChannel.open(absolute, StandardOpenOption.READ)) {
            verifyEmbeddedChecksum(channel);
            channel.position(0L);
            try (InputStream file = Channels.newInputStream(channel);
             BufferedInputStream buffered = new BufferedInputStream(file);
             DigestInputStream digested = new DigestInputStream(buffered, digest);
             DataInputStream input = new DataInputStream(digested)) {
            try {
                if (input.readInt() != MAGIC) {
                    throw new IOException("Not a CampusIndex file (magic mismatch)");
                }
                int version = input.readInt();
                if (version != VERSION) {
                    throw new IOException("Unsupported index version " + version + "; expected " + VERSION);
                }
                double k1 = input.readDouble();
                double b = input.readDouble();
                long totalTerms = input.readLong();
                int documentCount = checkedCount(input.readInt(), MAX_DOCUMENTS, "document");
                List<Document> documents = new ArrayList<>(documentCount);
                int[] lengths = new int[documentCount];
                for (int i = 0; i < documentCount; i++) {
                    documents.add(new Document(
                            readString(input), readString(input), readString(input), input.readLong()));
                    lengths[i] = input.readInt();
                    if (lengths[i] < 0) {
                        throw new IOException("Negative document length at document " + i);
                    }
                }

                int termCount = checkedCount(input.readInt(), MAX_TERMS, "term");
                Map<String, List<Posting>> postings = new LinkedHashMap<>(hashCapacity(termCount));
                Map<String, Long> frequencies = new LinkedHashMap<>(hashCapacity(termCount));
                String previousTerm = null;
                for (int termIndex = 0; termIndex < termCount; termIndex++) {
                    String term = readString(input);
                    if (term.isEmpty() || (previousTerm != null && term.compareTo(previousTerm) <= 0)) {
                        throw new IOException("Index vocabulary is empty, duplicated, or out of order");
                    }
                    previousTerm = term;
                    long collectionFrequency = input.readLong();
                    if (collectionFrequency <= 0) {
                        throw new IOException("Invalid collection frequency for term " + term);
                    }
                    frequencies.put(term, collectionFrequency);
                    int postingCount = checkedCount(input.readInt(), documentCount, "posting");
                    List<Posting> termPostings = new ArrayList<>(postingCount);
                    int documentId = -1;
                    for (int postingIndex = 0; postingIndex < postingCount; postingIndex++) {
                        int delta = input.readInt();
                        int frequency = input.readInt();
                        if (delta <= 0 || frequency <= 0) {
                            throw new IOException("Invalid posting for term " + term);
                        }
                        documentId = Math.addExact(documentId, delta);
                        if (documentId < 0 || documentId >= documentCount) {
                            throw new IOException("Posting points outside the document table");
                        }
                        termPostings.add(new Posting(documentId, frequency));
                    }
                    postings.put(term, List.copyOf(termPostings));
                }
                digested.on(false);
                byte[] expectedChecksum = input.readNBytes(CHECKSUM_BYTES);
                if (expectedChecksum.length != CHECKSUM_BYTES) {
                    throw new IOException("Index is missing its embedded SHA-256 checksum");
                }
                if (!MessageDigest.isEqual(expectedChecksum, digest.digest())) {
                    throw new IOException("Index SHA-256 verification failed");
                }
                if (input.read() != -1) {
                    throw new IOException("Unexpected trailing bytes in index");
                }
                return InvertedIndex.restore(
                        documents, lengths, postings, frequencies, totalTerms, k1, b);
            } catch (EOFException exception) {
                throw new IOException("Index is truncated", exception);
            } catch (ArithmeticException | IllegalArgumentException exception) {
                throw new IOException("Index is corrupt: " + exception.getMessage(), exception);
            }
            }
        }
    }

    private static void writeIndex(InvertedIndex index, DataOutputStream output) throws IOException {
        InvertedIndex.Stats stats = index.stats();
        output.writeInt(MAGIC);
        output.writeInt(VERSION);
        output.writeDouble(stats.k1());
        output.writeDouble(stats.b());
        output.writeLong(stats.totalTerms());
        List<Document> documents = index.documents();
        int[] lengths = index.documentLengths();
        output.writeInt(documents.size());
        for (int i = 0; i < documents.size(); i++) {
            Document document = documents.get(i);
            writeString(output, document.url());
            writeString(output, document.title());
            writeString(output, document.text());
            output.writeLong(document.fetchedAtEpochMillis());
            output.writeInt(lengths[i]);
        }

        List<String> terms = index.postings().keySet().stream().sorted().toList();
        output.writeInt(terms.size());
        for (String term : terms) {
            writeString(output, term);
            output.writeLong(index.collectionFrequencies().get(term));
            List<Posting> termPostings = index.postings().get(term);
            output.writeInt(termPostings.size());
            int previousDocumentId = -1;
            for (Posting posting : termPostings) {
                output.writeInt(posting.documentId() - previousDocumentId);
                output.writeInt(posting.termFrequency());
                previousDocumentId = posting.documentId();
            }
        }
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) {
            throw new IOException("String exceeds the " + MAX_STRING_BYTES + " byte storage limit");
        }
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static String readString(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > MAX_STRING_BYTES) {
            throw new IOException("Invalid stored string length: " + length);
        }
        byte[] bytes = input.readNBytes(length);
        if (bytes.length != length) {
            throw new EOFException("String data is truncated");
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException("Stored string is not valid UTF-8", exception);
        }
    }

    private static int checkedCount(int count, int maximum, String label) throws IOException {
        if (count < 0 || count > maximum) {
            throw new IOException("Invalid " + label + " count: " + count);
        }
        return count;
    }

    private static int hashCapacity(int entries) {
        return entries < 3 ? 4 : (int) Math.min(Integer.MAX_VALUE - 8L, (long) (entries / 0.75f) + 1L);
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void verifyEmbeddedChecksum(FileChannel channel) throws IOException {
        long size = channel.size();
        if (size < MINIMUM_FILE_BYTES) {
            throw new IOException("Index is too short to contain a complete header and checksum");
        }
        long payloadBytes = size - CHECKSUM_BYTES;
        MessageDigest digest = sha256Digest();
        ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
        long remaining = payloadBytes;
        channel.position(0L);
        while (remaining > 0) {
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), remaining));
            int read = channel.read(buffer);
            if (read < 0) {
                throw new EOFException("Index ended before its checksum");
            }
            if (read == 0) {
                continue;
            }
            remaining -= read;
            buffer.flip();
            digest.update(buffer);
        }
        ByteBuffer expected = ByteBuffer.allocate(CHECKSUM_BYTES);
        while (expected.hasRemaining()) {
            if (channel.read(expected) < 0) {
                throw new EOFException("Index checksum is truncated");
            }
        }
        if (!MessageDigest.isEqual(expected.array(), digest.digest())) {
            throw new IOException("Index SHA-256 verification failed");
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
