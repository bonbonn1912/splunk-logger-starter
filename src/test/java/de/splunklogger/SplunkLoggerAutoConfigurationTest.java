package de.splunklogger;

import java.util.Map;

import ch.qos.logback.classic.spi.ThrowableProxy;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class SplunkLoggerAutoConfigurationTest {

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withUserConfiguration(Application.class);

    @Test
    void passesEventsThroughByDefaultWithoutRules() {
        app.run(context -> {
            assertThat(context).hasSingleBean(LogAnonymizer.class).doesNotHaveBean(AnonymizationRules.class);
            String event = "firstName=Ada";
            assertThat(context.getBean(LogAnonymizer.class).anonymize(event)).isSameAs(event);
            var proxy = new ThrowableProxy(new RuntimeException(event));
            assertThat(context.getBean(LogbackAnonymizer.class).anonymizeThrowable(proxy)).isSameAs(proxy);
        });
    }

    @Test
    void logbackAdapterIsOptional() {
        app.withClassLoader(new FilteredClassLoader("ch.qos.logback"))
                .withUserConfiguration(LoggingRules.class)
                .withPropertyValues("splunk.anonymization.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(LogAnonymizer.class).doesNotHaveBean("logbackAnonymizer");
                    assertThat(context.getBean(LogAnonymizer.class).anonymize("firstName=Ada"))
                            .isEqualTo("firstName=XXX");
                });
    }

    @Test
    void explicitFalseDisablesEvenConfiguredRules() {
        app.withUserConfiguration(LoggingRules.class)
                .withPropertyValues("splunk.anonymization.enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(LogAnonymizer.class);
                    assertThat(context.getBean(LogAnonymizer.class).anonymize("firstName=Ada"))
                            .isEqualTo("firstName=Ada");
                });
    }

    @Test
    void enablingWithoutRulesFailsAtStartup() {
        app.withPropertyValues("splunk.anonymization.enabled=true").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class)
                    .hasStackTraceContaining(AnonymizationRules.class.getName());
        });
    }

    @Test
    void disabledLoggerLeavesXmlAndMdcUntouched() {
        app.withUserConfiguration(LoggingRules.class).run(context -> {
            var anonymizer = context.getBean(LogAnonymizer.class);
            var mdc = Map.of("firstName", "Ada");
            assertThat(anonymizer.anonymizeMdc(mdc)).isSameAs(mdc);
            try (var ignored = MDC.putCloseable("firstName", "Ada")) {
                String xml = "<firstName>Ada</firstName>";
                anonymizer.log(xml, message -> {
                    assertThat(message).isSameAs(xml);
                    assertThat(MDC.get("firstName")).isEqualTo("Ada");
                });
            }
        });
    }

    @Test
    void discoversStarterAndAppliesApplicationRulesFromYamlSwitch() {
        app.withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.config.location=classpath:anonymization-enabled.yaml")
                .withUserConfiguration(LoggingRules.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(LogAnonymizer.class);
                    assertThat(context.getBean(LogAnonymizer.class).anonymize("firstName=Ada id=42"))
                            .isEqualTo("firstName=XXX id=42");
                    var proxy = new ThrowableProxy(new RuntimeException("firstName=Ada"));
                    assertThat(context.getBean(LogbackAnonymizer.class).anonymizeThrowable(proxy).getMessage())
                            .isEqualTo("firstName=XXX");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Application {
    }

    @Configuration(proxyBeanMethods = false)
    static class LoggingRules {

        @Bean
        AnonymizationRules anonymizationRules() {
            return AnonymizationRules.builder().keys("firstName").build();
        }
    }
}
