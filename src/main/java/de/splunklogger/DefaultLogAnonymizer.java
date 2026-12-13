package de.splunklogger;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import tools.jackson.core.JacksonException;

import static de.splunklogger.AnonymizationRules.MASK;

@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class DefaultLogAnonymizer implements LogAnonymizer {

    private final AnonymizationRules rules;

    @Override
    public String anonymizeValue(String key, String value) {
        return key != null && rules.matchesKey(key) ? MASK : anonymize(value);
    }

    @Override
    public Map<String, String> anonymizeMdc(Map<String, String> mdc) {
        if (mdc == null || mdc.isEmpty()) {
            return mdc;
        }
        var masked = new LinkedHashMap<>(mdc);
        masked.replaceAll(this::anonymizeValue);
        return masked;
    }

    @Override
    public void log(String event, Consumer<String> sink) {
        String masked = anonymize(event);
        var original = MDC.getCopyOfContextMap();
        if (original == null || original.isEmpty()) {
            sink.accept(masked);
            return;
        }
        try {
            MDC.setContextMap(anonymizeMdc(original));
            sink.accept(masked);
        } finally {
            MDC.setContextMap(original);
        }
    }

    @Override
    public String anonymize(String event) {
        if (event == null || event.isEmpty()) {
            return event;
        }
        try {
            return new EventMasker(event, rules, 0).mask();
        } catch (JacksonException | IllegalArgumentException ex) {
            // Bei unvollständigen Daten nie die unmaskierte Nachricht ausgeben.
            return MASK;
        }
    }
}
