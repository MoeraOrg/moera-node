package org.moera.node.text;

import java.io.CharArrayReader;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.apache.commons.io.input.SequenceReader;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.parser.StreamParser;
import org.jsoup.select.NodeFilter;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

public record HtmlFragment<F extends NodeFilter>(Element body, F filter) {

    private static final int FIRST_BATCH = 16;
    private static final int SAMPLE_LENGTH = 8192;

    static void forEachElement(String html, Consumer<Element> action) {
        try (var parser = new StreamParser(Parser.htmlParser())) {
            parser.parseFragment(html, new Element("body"), "");
            var elements = parser.iterator();
            NodeVisitor visitor = (node, depth) -> {
                if (node instanceof Element element) {
                    action.accept(element);
                }
            };
            while (elements.hasNext()) {
                // Children are emitted first. HTML error recovery can also move nodes into the
                // completed subtree without emitting them individually.
                elements.next().traverse(visitor);
                elements.remove();
            }
        }
    }

    public static <F extends NodeFilter> HtmlFragment<F> parseUntil(
        Reader input, int textLength, Supplier<F> newFilter
    ) {
        if (textLength <= SAMPLE_LENGTH) {
            return parseStream(input, newFilter);
        }

        // jsoup emits a single text node for a whole paragraph. Try a bounded sample when
        // the first buffer ends in a long run of text, and accept it only if the filter stops.
        try (input) {
            char[] sample = new char[SAMPLE_LENGTH];
            int count = Math.max(0, input.read(sample));
            if (count == sample.length && endsInText(sample)) {
                Element body = new Element("body");
                body.appendChildren(Parser.htmlParser().parseFragmentInput(new CharArrayReader(sample), body, ""));
                F filter = newFilter.get();
                if (NodeTraversor.filter(filter, body) == NodeFilter.FilterResult.STOP) {
                    return new HtmlFragment<>(body, filter);
                }
            }
            return parseStream(new SequenceReader(new CharArrayReader(sample, 0, count), input), newFilter);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean endsInText(char[] sample) {
        for (int i = sample.length / 2; i < sample.length; i++) {
            if (sample[i] == '<' || sample[i] == '>' || sample[i] == '&') {
                return false;
            }
        }
        return true;
    }

    private static <F extends NodeFilter> HtmlFragment<F> parseStream(Reader input, Supplier<F> newFilter) {
        Parser htmlParser = Parser.htmlParser().setTrackErrors(1);
        try (var parser = new StreamParser(htmlParser)) {
            parser.parseFragment(input, new Element("body"), "");
            Element body = parser.document().firstElementChild();
            var elements = parser.iterator();
            // Check progressively larger prefixes in document order. If jsoup is repairing
            // malformed markup, wait for it to finish moving nodes before choosing a cut.
            for (int batch = FIRST_BATCH; ; batch *= 2) {
                for (int i = 0; i < batch && elements.hasNext(); i++) {
                    elements.next();
                }
                if (!htmlParser.getErrors().isEmpty() && elements.hasNext()) {
                    continue;
                }
                F filter = newFilter.get();
                if (NodeTraversor.filter(filter, body) == NodeFilter.FilterResult.STOP || !elements.hasNext()) {
                    return new HtmlFragment<>(body, filter);
                }
            }
        }
    }

}
