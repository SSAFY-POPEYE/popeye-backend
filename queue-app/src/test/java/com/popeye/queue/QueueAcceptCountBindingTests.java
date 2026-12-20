package com.popeye.queue;

import java.util.Map;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.WebProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.tomcat.autoconfigure.TomcatServerProperties;
import org.springframework.boot.tomcat.autoconfigure.TomcatWebServerFactoryCustomizer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

/** REQ-QUEUE-PERF-003 / #89: production YAML -> environment placeholder -> Boot binder -> real Tomcat connector. */
class QueueAcceptCountBindingTests {
    @Test void queueAcceptCountEnvironmentOverridesTheConnectorWhileDefaultRemains100() throws Exception {
        // Given / When: do not set server.tomcat.accept-count directly, which would pass without the new YAML.
        int defaultCount = connectorAcceptCount(Map.of());
        int configuredCount = connectorAcceptCount(Map.of("QUEUE_ACCEPT_COUNT", "2000"));
        // Then
        assertEquals(100, defaultCount);
        assertEquals(2000, configuredCount, "QUEUE_ACCEPT_COUNT must reach the Tomcat protocol handler through application.yaml");
    }

    private static int connectorAcceptCount(Map<String, Object> variables) throws Exception {
        var environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource("fixture-environment", variables));
        for (var source : new YamlPropertySourceLoader().load("queue-application", new ClassPathResource("application.yaml"))) {
            environment.getPropertySources().addLast(source);
        }
        var tomcat = Binder.get(environment).bind("server.tomcat", TomcatServerProperties.class)
                .orElseGet(TomcatServerProperties::new);
        var factory = new TomcatServletWebServerFactory();
        new TomcatWebServerFactoryCustomizer(environment, new ServerProperties(), tomcat, new WebProperties()).customize(factory);
        var connector = new Connector();
        for (var customizer : factory.getConnectorCustomizers()) customizer.customize(connector);
        return assertInstanceOf(AbstractProtocol.class, connector.getProtocolHandler()).getAcceptCount();
    }
}
