package de.splunklogger;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Final step before writing an already formatted event to the log sink.
 * Implementations supplied by the starter are thread-safe.
 */
@FunctionalInterface
public interface LogAnonymizer {

    /** Returns the masked event, or the original input when disabled. Accepts null. */
    String anonymize(String event);

    /** Applies field-name rules before scanning an individual log value. */
    default String anonymizeValue(String key, String value) {
        return anonymize(value);
    }

    /** Masks an MDC snapshot without changing the caller's map. */
    default Map<String, String> anonymizeMdc(Map<String, String> mdc) {
        return mdc;
    }

    /** Writes the event synchronously with the corresponding SLF4J MDC. */
    default void log(String event, Consumer<String> sink) {
        sink.accept(anonymize(event));
    }
}
