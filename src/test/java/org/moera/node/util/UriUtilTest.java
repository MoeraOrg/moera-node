package org.moera.node.util;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

public class UriUtilTest {

    @Test
    void fileNameReturnsLastPathComponent() {
        Assertions.assertEquals("file.txt", UriUtil.fileName("https://example.org/media/path/file.txt"));
        Assertions.assertEquals("file.txt", UriUtil.fileName("/media/path/file.txt"));
        Assertions.assertEquals("file.txt", UriUtil.fileName("file.txt"));
    }

    @ParameterizedTest
    @CsvSource({
        "https://cdn.example.org/file.txt?x=1#details, https://cdn.example.org/file.txt?x=1#details",
        "file.txt, https://example.org/media/path/file.txt",
        "/media/file.txt, https://example.org/media/file.txt",
        "//cdn.example.org/media/file.txt, https://cdn.example.org/media/file.txt",
        ","
    })
    void resolvesUriAgainstBase(String uri, String expected) {
        Assertions.assertEquals(expected, UriUtil.resolve(uri, "https://example.org/media/path/"));
    }

    @Test
    void fileNameIgnoresQueryAndFragment() {
        Assertions.assertEquals("file.txt", UriUtil.fileName("https://example.org/media/file.txt?download=true#details"));
    }

    @Test
    void fileNameIgnoresTrailingSlash() {
        Assertions.assertEquals("path", UriUtil.fileName("https://example.org/media/path/"));
        Assertions.assertEquals("path", UriUtil.fileName("https://example.org/media/path//"));
    }

    @Test
    void fileNameAcceptsNull() {
        Assertions.assertNull(UriUtil.fileName(null));
    }

    @Test
    void queryReturnsRawQuery() {
        Assertions.assertEquals(
            "exp=1&fn=hello%20world.md",
            UriUtil.query("stored-name.legacy?exp=1&fn=hello%20world.md")
        );
    }

    @Test
    void queryAcceptsMissingQueryAndNull() {
        Assertions.assertNull(UriUtil.query("stored-name.legacy"));
        Assertions.assertNull(UriUtil.query(null));
    }

    @Test
    void stripQueryAndFragmentReturnsInitialUriPart() {
        Assertions.assertEquals(
            "stored-name.legacy",
            UriUtil.stripQueryAndFragment("stored-name.legacy?exp=1&fn=hello%20world.md")
        );
        Assertions.assertEquals(
            "stored-name.legacy",
            UriUtil.stripQueryAndFragment("stored-name.legacy?exp=1#fragment")
        );
        Assertions.assertEquals("stored-name.legacy", UriUtil.stripQueryAndFragment("stored-name.legacy#fragment"));
    }

    @Test
    void stripQueryAndFragmentAcceptsMissingSuffixAndNull() {
        Assertions.assertEquals("stored-name.legacy", UriUtil.stripQueryAndFragment("stored-name.legacy"));
        Assertions.assertNull(UriUtil.stripQueryAndFragment(null));
    }

    @Test
    void stripSchemeAndHostReturnsPathQueryAndFragment() {
        Assertions.assertEquals(
            "/media/file%20name.txt?download=true#details",
            UriUtil.stripSchemeAndHost(
                "https://user@example.org:8443/media/file%20name.txt?download=true#details"
            )
        );
    }

    @Test
    void stripSchemeAndHostAcceptsRelativeUriAndNull() {
        Assertions.assertEquals(
            "/media/file.txt?download=true#details",
            UriUtil.stripSchemeAndHost("/media/file.txt?download=true#details")
        );
        Assertions.assertNull(UriUtil.stripSchemeAndHost(null));
    }

    @Test
    void queryParameterReturnsDecodedValue() {
        Assertions.assertEquals("hello world.md", UriUtil.queryParameter("exp=1&fn=hello%20world.md", "fn"));
        Assertions.assertNull(UriUtil.queryParameter("exp=1", "fn"));
    }

    @Test
    void encodedQueryParameterReturnsEncodedValue() {
        Assertions.assertEquals("hello%20world.md", UriUtil.encodedQueryParameter("exp=1&fn=hello%20world.md", "fn"));
        Assertions.assertEquals("value", UriUtil.encodedQueryParameter("parameter%20name=value", "parameter name"));
        Assertions.assertNull(UriUtil.encodedQueryParameter("exp=1", "fn"));
    }

}
