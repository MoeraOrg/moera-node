package org.moera.node.text;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;

import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.node.types.body.Body;
import org.moera.node.text.shorten.Shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class HtmlFragmentTest {

    @ParameterizedTest
    @ValueSource(strings = {"<p>text</p>", "long words "})
    void stopsInsideAnOpenWrapperWithoutReadingTheRestOfThePost(String repeated) {
        String html = "<article>Before <b>bold</b> after <i>next</i>" + repeated.repeat(50000);
        var input = new StringReader(html) {
            private int read;

            @Override
            public int read(char[] chars, int offset, int length) throws IOException {
                int count = super.read(chars, offset, length);
                read += count;
                if (read > 131072) {
                    throw new AssertionError("Read past the useful prefix");
                }
                return count;
            }
        };
        var text = new StringBuilder();
        HtmlFragment.parseUntil(input, html.length(), () -> new NodeFilter() {
            @Override
            public FilterResult head(Node node, int depth) {
                if (node instanceof TextNode part) {
                    text.append(part.getWholeText());
                }
                return text.length() >= 17 ? FilterResult.STOP : FilterResult.CONTINUE;
            }
        });

        assertEquals("Before bold after ", text.toString());
    }

    @Test
    void readsPastLongCommentsAndHiddenTextBeforeChoosingAHeading() {
        var body = new Body();
        body.setText("<!--" + "comment ".repeat(4000) + "--><blockquote>" + "hidden ".repeat(4000)
            + "</blockquote>Visible");
        assertEquals("📜 Visible", HeadingExtractor.extractHeading(body, List.of(), true));
    }

    @Test
    void previewsKeepNestedMarkupAndUseTheGalleryCut() {
        var body = new Body();
        String paragraph = "<p>word <b>next</b> tail</p>";
        body.setText("  <div>before " + paragraph.repeat(24) + "</div>\n");

        String expected = "<div>\n before\n" + (" " + paragraph + "\n").repeat(5) + "</div>";
        assertEquals(expected, Shortener.shorten(body, true).getText());
        assertFalse(Shortener.shorten(body, false).getText().contains("…"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<p>abc</p>", "<blockquote>quote</blockquote>"})
    void trailingTextDeterminesWhetherTheLastLineFits(String nextBlock) {
        var body = new Body();
        body.setText("<p>abc</p>".repeat(8) + nextBlock.repeat(2));
        assertNull(Shortener.shorten(body, false));

        body.setText(body.getText() + "tail");
        assertEquals("<p>abc</p>\n".repeat(7) + "<p>abc</p>", Shortener.shorten(body, false).getText());
    }

    @Test
    void previewStopsBeforeTheNextListItem() {
        var body = new Body();
        String item = "<li><b>item</b></li>";
        body.setText("<ol>" + item.repeat(12) + "</ol>");

        String expected = "<ol>\n" + (" " + item + "\n").repeat(8) + "</ol>";
        assertEquals(expected, Shortener.shorten(body, false).getText());
    }

}
