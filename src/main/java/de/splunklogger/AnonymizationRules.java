package de.splunklogger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;

/** Immutable rules configured once by the application. */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class AnonymizationRules {

    static final String MASK = "XXX";

    private final Set<String> keys;
    private final List<Pattern> keyPatterns;
    private final List<Pattern> patterns;

    public static Builder builder() {
        return new Builder();
    }

    boolean matchesKey(String key) {
        return keys.contains(key.toLowerCase(Locale.ROOT))
                || keyPatterns.stream().anyMatch(pattern -> pattern.matcher(key).matches());
    }

    String maskMatches(String text) {
        for (Pattern pattern : patterns) {
            text = pattern.matcher(text).replaceAll(MASK);
        }
        return text;
    }

    boolean matchesValue(String value) {
        return patterns.stream().anyMatch(pattern -> pattern.matcher(value).find());
    }

    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Builder {

        private final Set<String> keys = new HashSet<>();
        private final List<Pattern> keyPatterns = new ArrayList<>();
        private final List<Pattern> patterns = new ArrayList<>();

        /** Masks the entire value of each exact key, ignoring case. */
        public Builder keys(String... names) {
            for (String name : names) {
                keys.add(requireText(name).toLowerCase(Locale.ROOT));
            }
            return this;
        }

        /** Matches a complete key. Use (?i) for case-insensitive matching. */
        public Builder keyPattern(String regex) {
            keyPatterns.add(Pattern.compile(requireText(regex)));
            return this;
        }

        /** Masks each match in log text, MDC, JSON and XML values. */
        public Builder pattern(String regex) {
            patterns.add(Pattern.compile(requireText(regex)));
            return this;
        }

        public AnonymizationRules build() {
            if (keys.isEmpty() && keyPatterns.isEmpty() && patterns.isEmpty()) {
                throw new IllegalArgumentException("At least one anonymization rule is required");
            }
            return new AnonymizationRules(Set.copyOf(keys), List.copyOf(keyPatterns), List.copyOf(patterns));
        }

        private static String requireText(String value) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("Anonymization keys and patterns must not be blank");
            }
            return value;
        }
    }
}
