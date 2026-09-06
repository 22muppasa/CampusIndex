package edu.illinois.campusindex.search;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared Unicode-aware analysis for both documents and queries. */
public final class Tokenizer {
    private static final Pattern TOKEN = Pattern.compile(
            "[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final int MAX_TOKEN_CODE_POINTS = 64;

    public List<String> tokenize(String input) {
        if (input == null || input.isBlank()) {
            return List.of();
        }

        String normalized = Normalizer.normalize(input, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        Matcher matcher = TOKEN.matcher(normalized);
        List<String> tokens = new ArrayList<>();
        while (matcher.find()) {
            String token = matcher.group().replace('’', '\'');
            if (token.codePointCount(0, token.length()) <= MAX_TOKEN_CODE_POINTS) {
                tokens.add(token);
            }
        }
        return List.copyOf(tokens);
    }

    public String normalizePrefix(String input) {
        List<String> tokens = tokenize(input);
        return tokens.isEmpty() ? "" : tokens.get(tokens.size() - 1);
    }
}
