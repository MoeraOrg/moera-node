package org.moera.node.rest;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jsoup.parser.Parser;
import org.moera.node.config.Config;
import org.moera.node.linkpreviewnet.LinkPreviewNet;
import org.moera.node.linkpreviewnet.LinkPreviewNetInfo;
import org.moera.node.media.MediaDownloadOperations;
import org.moera.node.media.MediaManager;
import org.moera.node.model.ObjectNotFoundFailure;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LinkPreviewControllerTest {

    private final AtomicInteger localRequests = new AtomicInteger();

    private HttpServer server;
    private String localUrl;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                localRequests.incrementAndGet();
                byte[] body = "<title>Local page</title>".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        localUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void parsesHeadWithoutReadingLargeBody() throws Exception {
        String html = "<head><meta charset=windows-1251><title>Заголовок</title></head><body>"
            + "x".repeat(1024 * 1024) + "</body>";
        var input = new ByteArrayInputStream(html.getBytes(Charset.forName("windows-1251")));

        var head = LinkPreviewController.parseHead(input, null, localUrl, Parser.htmlParser());

        assertEquals("Заголовок", head.selectFirst("title").text());
        assertTrue(input.available() > 1024 * 1024 - 64 * 1024);
    }

    @Test
    void rejectsLocalPageEvenWhenLocalNodesAreAllowed() {
        var config = new Config();
        config.getDebug().setAllowLocalNodes(true);
        var controller = new LinkPreviewController();
        ReflectionTestUtils.setField(controller, "config", config);

        var failure = assertThrows(ObjectNotFoundFailure.class, () -> controller.createLinkPreview(localUrl));

        assertEquals("link-preview.resource-not-found", failure.getErrorCode());
        assertEquals(0, localRequests.get());
    }

    @Test
    void keepsPreviewWithoutLocalImageFromProvider() throws Exception {
        String url = "https://example.org/post";
        var config = new Config();
        config.getLinkPreview().setDomains(new String[]{"example\\.org"});
        config.getLinkPreview().setService("linkpreviewnet");
        var provider = mock(LinkPreviewNet.class);
        var info = new LinkPreviewNetInfo();
        info.setUrl(url);
        info.setTitle("Page title");
        info.setImage(localUrl + "/image.png");
        when(provider.query(url)).thenReturn(info);
        var mediaDownloadOperations = new MediaDownloadOperations();
        ReflectionTestUtils.setField(mediaDownloadOperations, "config", config);
        var mediaManager = new MediaManager();
        ReflectionTestUtils.setField(mediaManager, "mediaDownloadOperations", mediaDownloadOperations);
        var controller = new LinkPreviewController();
        ReflectionTestUtils.setField(controller, "config", config);
        ReflectionTestUtils.setField(controller, "linkPreviewNet", provider);
        ReflectionTestUtils.setField(controller, "mediaManager", mediaManager);

        var preview = controller.createLinkPreview(url);

        assertEquals("Page title", preview.getTitle());
        assertNull(preview.getImage());
        assertEquals(0, localRequests.get());
    }

}
