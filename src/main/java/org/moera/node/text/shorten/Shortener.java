package org.moera.node.text.shorten;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.moera.lib.node.types.body.Body;
import org.moera.node.model.BodyUtil;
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

        Document document = Jsoup.parseBodyFragment(html.trim());
        Measurer measurer = new Measurer(withGallery);
        document.body().filter(measurer);

        if (measurer.isTextShort()) {
            return null;
        }

        Document result = Document.createShell("");
        Cutter cutter = new Cutter(measurer.getCut(), measurer.needsEllipsis(), result.body());
        document.body().filter(cutter);
        return result.body().html();
    }

}
