package org.moera.node.text;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import com.github.pemistahl.lingua.api.Language;
import com.github.pemistahl.lingua.api.LanguageDetector;
import com.github.pemistahl.lingua.api.LanguageDetectorBuilder;
import org.jsoup.nodes.Entities;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.BodyMappingException;
import org.moera.node.util.Util;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class EntryLanguageDetector {

    private static final int SAMPLE_LENGTH = 8192;

    private static final Language[] SUPPORTED_LANGUAGES = {
        Language.ENGLISH,
        Language.HEBREW,
        Language.POLISH,
        Language.RUSSIAN,
        Language.UKRAINIAN
    };

    private final LanguageDetector detector = LanguageDetectorBuilder.fromLanguages(SUPPORTED_LANGUAGES).build();

    public static List<String> supportedLanguageCodes() {
        return Arrays.stream(SUPPORTED_LANGUAGES).map(Language::getIsoCode639_1).map(Object::toString).toList();
    }

    public String detectEncoded(String encodedBody) {
        if (!StringUtils.hasText(encodedBody)) {
            return null;
        }

        Body body;
        try {
            body = new Body(encodedBody);
        } catch (BodyMappingException | NullPointerException e) {
            return null;
        }

        return detect(body);
    }

    public String detect(Body body) {
        if (body == null) {
            return null;
        }

        String subject = Objects.toString(body.getSubject(), "");
        String sample;
        if (subject.length() >= SAMPLE_LENGTH) {
            sample = subject.substring(0, SAMPLE_LENGTH);
        } else {
            String html = Objects.toString(body.getText(), "");
            String text = Util.clearTags(html, SAMPLE_LENGTH - subject.length() - 1);
            sample = subject + " " + Entities.unescape(text);
        }

        Language language = detector.detectLanguageOf(sample);
        return language != Language.UNKNOWN ? language.getIsoCode639_1().toString() : null;
    }

}
