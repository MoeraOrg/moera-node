package org.moera.node.text.shorten;

import org.apache.commons.io.input.CharSequenceReader;
import org.jsoup.nodes.Document;
import org.moera.lib.node.types.body.Body;
import org.moera.node.model.BodyUtil;
import org.moera.node.text.HtmlFragment;
import org.moera.node.util.Util;

public class Shortener {

    private static final int SHORT_TITLE_MAX = 100;

    public static Body shorten(Body body, boolean withGallery) {
        String subject = Util.ellipsize(body.getSubject(), SHORT_TITLE_MAX);
        String text = shorten(body.getText(), withGallery);
        if (text == null && (subject == null || subject.length() == body.getSubject().length())) {
            return null;
        }

        Body shortBody = BodyUtil.cloneWithoutText(body);
        shortBody.setSubject(subject);
        shortBody.setText(text);
        return shortBody;
    }

    private static String shorten(String html, boolean withGallery) {
        if (html == null) {
            return null;
        }

        // Match String.trim() without copying the entire post when it ends in whitespace.
        int start = 0;
        int end = html.length();
        while (start < end && html.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && html.charAt(end - 1) <= ' ') {
            end--;
        }
        var prefix = HtmlFragment.parseUntil(
            new CharSequenceReader(html, start, end),
            end - start,
            () -> new Measurer(withGallery)
        );
        Measurer measurer = prefix.filter();

        if (measurer.isTextShort()) {
            return null;
        }

        Document result = Document.createShell("");
        Cutter cutter = new Cutter(measurer.getCut(), measurer.needsEllipsis(), result.body());
        prefix.body().filter(cutter);
        return result.body().html();
    }

}
