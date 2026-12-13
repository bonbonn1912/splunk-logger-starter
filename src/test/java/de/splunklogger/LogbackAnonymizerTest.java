package de.splunklogger;

import java.nio.charset.StandardCharsets;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.encoder.JsonEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.assertj.core.api.Assertions.assertThat;

class LogbackAnonymizerTest {

    private final LoggerContext context = new LoggerContext();
    private final ListAppender<ILoggingEvent> sink = new ListAppender<>();
    private final LogbackAnonymizer adapter = new LogbackAnonymizer(
            new DefaultLogAnonymizer(AnonymizationRules.builder()
                    .keys("firstName", "dateOfBirth")
                    .pattern("DE\\d{20}")
                    .build()), true);

    @BeforeEach
    void start() {
        context.setMDCAdapter(MDC.getMDCAdapter());
        context.start();
        sink.setContext(context);
        sink.start();
        context.getLogger("splunk").addAppender(sink);
    }

    @AfterEach
    void stop() {
        context.stop();
        MDC.clear();
    }

    private IllegalArgumentException failure() {
        var cause = new IllegalStateException("Bank DE89370400440532013000");
        var error = new IllegalArgumentException("Invalid firstName=AdaPrivat", cause);
        error.addSuppressed(new RuntimeException("dateOfBirth=1990-05-12"));
        return error;
    }

    @Test
    void logbackLayoutAndEncoderReceiveMaskedProxyAndNoRawArguments() {
        MDC.put("firstName", "Erika");
        var error = failure();
        context.getLogger("splunk").atError().setCause(error).addKeyValue("firstName", "Bea")
                .log("firstName={}", "Clara");

        var raw = sink.list.getFirst();
        var event = adapter.anonymizeEvent(raw);
        event.prepareForDeferredProcessing();
        var layout = new PatternLayout();
        layout.setContext(context);
        layout.setPattern("%X{firstName} %msg %kvp%n%ex");
        layout.start();
        assertThat(layout.doLayout(event))
                .contains("XXX firstName=XXX", "java.lang.IllegalArgumentException: Invalid firstName=XXX",
                        "Caused by: java.lang.IllegalStateException: Bank XXX",
                        "Suppressed: java.lang.RuntimeException: dateOfBirth=XXX",
                        "LogbackAnonymizerTest.failure")
                .doesNotContain("AdaPrivat", "1990-05-12", "DE8937", "Erika", "Bea", "Clara");

        var encoder = new JsonEncoder();
        encoder.setContext(context);
        encoder.start();
        assertThat(new String(encoder.encode(event), StandardCharsets.UTF_8))
                .contains("firstName=XXX", "Bank XXX", "dateOfBirth=XXX")
                .doesNotContain("AdaPrivat", "1990-05-12", "DE8937", "Erika", "Bea", "Clara");
        assertThat(event.getArgumentArray()).isNull();
        assertThat(event.getThrowableProxy().getCause().getCommonFrames())
                .isEqualTo(raw.getThrowableProxy().getCause().getCommonFrames());
        assertThat(raw.getThrowableProxy().getMessage()).isEqualTo("Invalid firstName=AdaPrivat");
        assertThat(raw.getFormattedMessage()).isEqualTo("firstName=Clara");
        assertThat(error.getSuppressed()[0].getMessage()).isEqualTo("dateOfBirth=1990-05-12");
    }

    @Test
    void masksOverridingMessageAndHandlesMissingAndCyclicCauses() {
        var error = new RuntimeException() {
            @Override
            public String toString() {
                return "Custom firstName=AdaPrivat";
            }
        };
        var cause = new IllegalArgumentException("firstName=Bob", error);
        error.initCause(cause);
        var proxy = adapter.anonymizeThrowable(new ThrowableProxy(error));
        assertThat(proxy.getMessage()).isNull();
        assertThat(proxy.getOverridingMessage()).isEqualTo("Custom firstName=XXX");
        assertThat(proxy.getCause().getCause().isCyclic()).isTrue();
        assertThat(ThrowableProxyUtil.asString(proxy)).contains("firstName=XXX").doesNotContain("AdaPrivat", "Bob");
        assertThat(adapter.anonymizeThrowable(null)).isNull();
    }

    @Test
    void slf4jCallRendersMaskedTraceOnceAndRestoresMdc() {
        MDC.put("firstName", "Erika");
        adapter.log("firstName=Clara", failure(), context.getLogger("splunk")::error);
        var event = sink.list.getFirst();
        assertThat(event.getFormattedMessage())
                .containsOnlyOnce("Invalid firstName=XXX")
                .contains("Bank XXX", "dateOfBirth=XXX")
                .doesNotContain("AdaPrivat", "Clara", "DE8937", "1990-05-12");
        assertThat(event.getThrowableProxy()).isNull();
        assertThat(MDC.get("firstName")).isEqualTo("Erika");
    }

    @Test
    void disabledAdapterPassesThroughOriginalEventAndException() {
        var disabled = new LogbackAnonymizer(event -> event, false);
        var error = failure();
        disabled.log("firstName=Clara", error, context.getLogger("splunk")::error);
        var event = sink.list.getFirst();
        assertThat(event.getMessage()).isEqualTo("firstName=Clara");
        assertThat(disabled.anonymizeEvent(event)).isSameAs(event);
        assertThat(disabled.anonymizeThrowable(event.getThrowableProxy())).isSameAs(event.getThrowableProxy());
        assertThat(((ThrowableProxy) event.getThrowableProxy()).getThrowable()).isSameAs(error);
    }
}
