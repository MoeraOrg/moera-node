package org.moera.node.api.node;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.moera.lib.http.RejectedHttpTargetException;
import org.moera.lib.node.exception.MoeraNodeConnectionException;
import org.moera.node.api.naming.NamingCache;
import org.moera.node.api.naming.RegisteredNameDetails;
import org.moera.node.config.Config;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NodeApiTest {

    private static final String NODE_NAME = "test-node_0";

    @Test
    void rejectsLocalNodeByDefault() throws Exception {
        var node = nodeApi(new Config(), "http://localhost:1").at(NODE_NAME);

        var failure = assertThrows(MoeraNodeConnectionException.class, node::whoAmI);

        assertInstanceOf(RejectedHttpTargetException.class, failure.getCause());
    }

    @Test
    void connectsToLocalNodeWhenAllowed() throws Exception {
        var properties = new MapConfigurationPropertySource(Map.of("node.debug.allow-local-nodes", true));
        var config = new Binder(properties).bind("node", Config.class).get();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/moera/api/whoami", exchange -> {
                try (exchange) {
                    byte[] body = "{\"nodeName\":\"test-node_0\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            String url = "http://127.0.0.1:" + server.getAddress().getPort();

            assertEquals(NODE_NAME, nodeApi(config, url).at(NODE_NAME).whoAmI().getNodeName());
        } finally {
            server.stop(0);
        }
    }

    private static NodeApi nodeApi(Config config, String url) {
        var namingCache = mock(NamingCache.class);
        when(namingCache.get(NODE_NAME)).thenReturn(new RegisteredNameDetails(NODE_NAME, url, null));
        var nodeApi = new NodeApi();
        ReflectionTestUtils.setField(nodeApi, "config", config);
        ReflectionTestUtils.setField(nodeApi, "namingCache", namingCache);
        return nodeApi;
    }

}
