package de.splunklogger;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

@AutoConfiguration
public class SplunkLoggerAutoConfiguration {

    private static final String ENABLED = "splunk.anonymization.enabled";

    @Bean
    @Lazy(false)
    @ConditionalOnBooleanProperty(name = ENABLED)
    LogAnonymizer maskingLogAnonymizer(AnonymizationRules rules) {
        return new DefaultLogAnonymizer(rules);
    }

    @Bean
    @ConditionalOnBooleanProperty(name = ENABLED, havingValue = false, matchIfMissing = true)
    LogAnonymizer passThroughLogAnonymizer() {
        return event -> event;
    }

    @Bean
    @ConditionalOnClass(name = "ch.qos.logback.classic.spi.IThrowableProxy")
    LogbackAnonymizer logbackAnonymizer(LogAnonymizer anonymizer,
                                       @Value("${" + ENABLED + ":false}") boolean enabled) {
        return new LogbackAnonymizer(anonymizer, enabled);
    }
}
