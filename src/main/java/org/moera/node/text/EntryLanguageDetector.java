package org.moera.node.text;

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

    private static final Language[] SUPPORTED_LANGUAGES = {
        Language.ENGLISH,
        Language.HEBREW,
        Language.POLISH,
        Language.RUSSIAN,
        Language.UKRAINIAN
    };

    private final LanguageDetector detector = LanguageDetectorBuilder.fromLanguages(SUPPORTED_LANGUAGES).build();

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
        String text = Entities.unescape(Util.clearTags(Objects.toString(body.getText(), "")));

        Language language = detector.detectLanguageOf(subject + " " + text);
        return language != Language.UNKNOWN ? language.getIsoCode639_1().toString() : null;
    }

}
