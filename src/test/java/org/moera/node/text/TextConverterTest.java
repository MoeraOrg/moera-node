package org.moera.node.text;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.SourceFormat;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.LinkPreview;
import org.moera.node.data.EntryRevision;
import org.moera.node.global.UniversalContext;
import org.moera.node.text.shorten.Shortener;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class TextConverterTest {

    private final TextConverter converter = new TextConverter();

    @ParameterizedTest
    @EnumSource(value = SourceFormat.class, names = {"HTML", "HTML__VISUAL"})
    void htmlReusesTheEncodedSourceWithoutChangingItWhenGeneratingAPreview(SourceFormat format) {
        ReflectionTestUtils.setField(converter, "universalContext", mock(UniversalContext.class));
        var source = new Body();
        source.setSubject("Title");
        String html = "<p>Long paragraph</p>".repeat(100) + "<script>hidden()</script>";
        source.setText(html);
        String encoded = source.getEncoded();
        var revision = new EntryRevision();
        revision.setBodySrcFormat(format);

        converter.toRevision(source, null, null, null, false, List.of(), false, false, revision);

        assertSame(encoded, revision.getBodySrc());
        assertSame(encoded, revision.getBody());
        assertSame(encoded, source.getEncoded());
        assertEquals(html, source.getText());
        assertFalse(revision.getSaneBody().contains("hidden()"));
        var preview = new Body(revision.getBodyPreview());
        assertEquals("Title", preview.getSubject());
        assertTrue(preview.getText().length() < html.length());
    }

    @Test
    void conversionAndShorteningWithLinkPreviewsDoNotEncodeTheSource() {
        var source = new Body() {
            @Override
            public String getEncoded() {
                throw new AssertionError("The original body must not be serialized");
            }
        };
        source.setText("Long paragraph.\n".repeat(200));
        var link = new LinkPreview();
        link.setTitle("Original");
        source.setLinkPreviews(List.of(link));

        var converted = converter.toHtml(SourceFormat.PLAIN_TEXT, source);
        var preview = Shortener.shorten(source, false);

        assertEquals("Original", converted.getLinkPreviews().getFirst().getTitle());
        assertEquals("Original", preview.getLinkPreviews().getFirst().getTitle());
    }

    @Test
    void convertedTextAndPreviewKeepIndependentLinkPreviews() {
        var source = new Body("""
            {"subject":"Title","text":"<hello>","linkPreviews":[{"title":"Original"}]}
            """);
        var converted = converter.toHtml(SourceFormat.PLAIN_TEXT, source);
        assertNotSame(source, converted);
        assertEquals("<hello>", source.getText());
        assertEquals("<p>&lt;hello></p>", converted.getText());
        assertEquals("Title", converted.getSubject());
        assertNull(Shortener.shorten(converted, false));

        converted.setText("<p>Long paragraph</p>".repeat(100));
        var preview = Shortener.shorten(converted, false);
        preview.getLinkPreviews().getFirst().setTitle("Preview");
        assertEquals("Original", converted.getLinkPreviews().getFirst().getTitle());
        converted.getLinkPreviews().getFirst().setTitle("Converted");
        assertEquals("Original", source.getLinkPreviews().getFirst().getTitle());
    }

    @Test
    void shortTextOnlyNeedsAPreviewIfTheSubjectIsShortened() {
        var source = new Body();
        source.setSubject("A".repeat(101));
        source.setText("<p>Short</p>");
        assertNull(Shortener.shorten(source, false));

        source.setSubject("B".repeat(102));
        var preview = Shortener.shorten(source, false);
        assertEquals("B".repeat(100) + "…", preview.getSubject());
        assertNull(preview.getText());
        assertEquals("<p>Short</p>", source.getText());
    }

    @Test
    void aSignedRevisionPreservesTheSuppliedBodiesAndSanitizesBoth() {
        ReflectionTestUtils.setField(converter, "universalContext", mock(UniversalContext.class));
        var body = new Body("{ \"text\": \"<p>Signed</p><script>hidden()</script>\" }");
        var preview = new Body("{ \"text\": \"<p>Preview</p><script>hidden()</script>\" }");
        var revision = new EntryRevision();
        converter.toRevision(new Body(), body, BodyFormat.MESSAGE, preview, true, List.of(), false, false, revision);

        assertSame(body.getEncoded(), revision.getBody());
        assertSame(preview.getEncoded(), revision.getBodyPreview());
        assertFalse(revision.getSaneBody().contains("hidden()"));
        assertFalse(revision.getSaneBodyPreview().contains("hidden()"));
    }
}
