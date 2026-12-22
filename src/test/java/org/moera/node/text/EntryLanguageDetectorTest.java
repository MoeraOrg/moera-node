package org.moera.node.text;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.node.types.body.Body;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EntryLanguageDetectorTest {

    private final EntryLanguageDetector entryLanguageDetector = new EntryLanguageDetector();

    @ParameterizedTest
    @CsvSource({
        "en, The weather was lovely and we spent the afternoon walking through the park.",
        "he, השמש זרחה כל היום ויצאנו לטייל עם הילדים ליד הים.",
        "pl, Wczoraj poszliśmy na długi spacer po lesie i znaleźliśmy mnóstwo grzybów.",
        "ru, Вчера мы гуляли по лесу и нашли много грибов недалеко от тропинки.",
        "uk, Учора ми пішли на прогулянку до лісу і знайшли багато грибів біля стежки."
    })
    void detectsTheLanguageOfRenderedText(String language, String text) {
        var body = new Body();
        body.setText("<p><a href=\"https://example.org/english-only-path\">" + text + "</a></p>");

        assertEquals(language, entryLanguageDetector.detect(body));
        assertEquals(language, entryLanguageDetector.detectEncoded(body.getEncoded()));
    }

    @Test
    void detectsSubjectWhenTheBodyHasOnlyMedia() {
        var body = new Body();
        body.setSubject("פגישה עם החברים הוותיקים בשבת בבוקר");
        body.setText("<img src=\"https://example.org/image.jpg\">");

        assertEquals("he", entryLanguageDetector.detect(body));
    }

    @Test
    void samplesReadableTextAfterLongMarkupWithoutIncludingTheEntirePost() {
        var body = new Body();
        body.setText(
            "<img alt=\"" + "An image of trees. ".repeat(1000) + "\">"
                + "<p>Солнце скрылось за лесом, и мы пошли домой по тропинке вдоль реки.</p>".repeat(200)
                + "<p>The weather was lovely and we spent the afternoon walking through the park.</p>".repeat(1000)
        );

        assertEquals("ru", entryLanguageDetector.detectEncoded(body.getEncoded()));
    }

    @Test
    void includesTheSubjectInTheSampleLimit() {
        var body = new Body();
        body.setSubject("Солнце скрылось за лесом, и мы пошли домой по тропинке вдоль реки. ".repeat(200));
        body.setText("The weather was lovely and we spent the afternoon walking through the park. ".repeat(1000));

        assertEquals("ru", entryLanguageDetector.detect(body));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "<img src=\"https://example.org/image.jpg\"> 42 &nbsp; 🌻",
        "<script>const message = 'This text is hidden from the reader.';</script>"
            + "<style>p { content: 'Decorative text should be ignored.'; }</style>"
            + "<iframe>Fallback text for an embedded page.</iframe>"
    })
    void skipsBodiesWithoutReadableText(String text) {
        var body = new Body();
        body.setText(text);

        assertNull(entryLanguageDetector.detect(body));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "null", "{\"linkPreviews\":[null]}"})
    void skipsAnInvalidStoredBody(String body) {
        assertNull(entryLanguageDetector.detectEncoded(body));
    }

}
