package org.moera.node.text.sanitizer;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.body.Body;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HtmlSanitizerTest {

    @Test
    void appliesTextDirectionsToFullBodyAndPreview() {
        Body body = new Body();
        body.setText("""
            <p dir="ltr">שלום</p><h2>English</h2>
            <ol type="a"><li>שלום<ul dir="ltr"><li>English</li></ul></li><li>English</li></ol>
            <blockquote><ul><li>English</li></ul></blockquote>
            <blockquote dir="ltr"><p>שלום</p><blockquote>English</blockquote></blockquote>
            <figure><img src="https://example.com/image.png" alt=""><figcaption>שלום</figcaption></figure>
            <details><summary><strong>שלום</strong></summary></details>
            <pre dir="rtl"><code>שלום</code></pre>
            """);

        for (boolean preview : new boolean[]{false, true}) {
            String html = HtmlSanitizer.sanitizeIfNeeded(body, preview, null, false, null);
            var document = Jsoup.parseBodyFragment(html);
            assertEquals(2, document.select("p[dir=auto]").size());
            assertEquals(1, document.select((preview ? "b" : "h2") + "[dir=auto]").size());
            assertEquals(2, document.select("ol[type=a][dir=auto], blockquote > ul[dir=auto]").size());
            assertEquals(0, document.select("ol ul[dir], li[dir]").size());
            assertEquals(3, document.select("blockquote[dir=auto]").size());
            assertEquals(1, document.select("figure figcaption[dir=auto]").size());
            assertEquals(1, document.select("details summary[dir=auto] strong").size());
            assertEquals(1, document.select("pre[dir=ltr] code").size());
        }
    }

}
