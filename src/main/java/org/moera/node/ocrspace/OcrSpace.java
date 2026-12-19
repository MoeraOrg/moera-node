package org.moera.node.ocrspace;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import jakarta.inject.Inject;

import com.github.pemistahl.lingua.api.Language;
import com.github.pemistahl.lingua.api.LanguageDetector;
import com.github.pemistahl.lingua.api.LanguageDetectorBuilder;
import com.ibm.icu.text.UnicodeSet;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.languagetool.JLanguageTool;
import org.languagetool.rules.Rule;
import org.languagetool.rules.RuleMatch;
import org.moera.node.config.Config;
import org.moera.node.data.MediaFile;
import org.moera.node.data.RecognitionStatus;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.media.MediaFileNotAvailableException;
import org.moera.node.media.MediaOperations;
import org.moera.node.media.MimeUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.util.ObjectUtils;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

@Service
public class OcrSpace {

    public enum Engine {

        V2("2"), V3("3");

        private final String version;

        Engine(String version) {
            this.version = version;
        }

    }

    public record FilterResult(RecognitionStatus status, String text, Double errorRatio) {
    }

    public static final long MAX_FILE_SIZE = 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(OcrSpace.class);

    private static final String API_ENDPOINT = "https://api.ocr.space/parse/image";
    private static final Language[] SUPPORTED_LANGUAGES = { Language.ENGLISH, Language.RUSSIAN, Language.UKRAINIAN };
    private static final UnicodeSet EMOJIS = new UnicodeSet("[[:Emoji:]]").freeze();

    private final OkHttpClient client = new OkHttpClient();

    private final LanguageDetector detector;
    private final Map<Language, JLanguageTool> languageTools;

    @Inject
    private Config config;

    @Inject
    private MediaOperations mediaOperations;

    @Inject
    private DirectServeOperations directServeOperations;

    @Inject
    private ObjectMapper objectMapper;

    public OcrSpace() {
        detector = LanguageDetectorBuilder.fromLanguages(SUPPORTED_LANGUAGES).build();
        languageTools = Map.of(
            Language.ENGLISH, createLanguageTool("en-US"),
            Language.RUSSIAN, createLanguageTool("ru-RU"),
            Language.UKRAINIAN, createLanguageTool("uk-UA")
        );
    }

    private static JLanguageTool createLanguageTool(String lang) {
        JLanguageTool langTool = new JLanguageTool(org.languagetool.Languages.getLanguageForShortCode(lang));
        langTool.getAllRules().stream()
            .filter(rule -> !rule.isDictionaryBasedSpellingRule())
            .map(Rule::getId)
            .forEach(langTool::disableRule);
        return langTool;
    }

    public String recognize(MediaFile mediaFile, Engine engine) throws MediaFileNotAvailableException {
        if (
            !Objects.equals(config.getMedia().getOcrService(), "ocrspace")
            || ObjectUtils.isEmpty(config.getMedia().getOcrServiceKey())
        ) {
            log.warn("OCR service is not configured, skipping recognition");
            return null;
        }

        var body = new MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("apikey", config.getMedia().getOcrServiceKey())
            .addFormDataPart("language", "auto")
            .addFormDataPart("OCREngine", engine.version);

        String directUrl = directServeOperations.directUrl(mediaFile);
        if (!ObjectUtils.isEmpty(directUrl)) {
            return recognize(body.addFormDataPart("url", directUrl).build());
        }

        try (var content = mediaOperations.openContent(mediaFile)) {
            RequestBody fileBody = RequestBody.create(content.path().toFile(), MediaType.parse(mediaFile.getMimeType()));
            body.addFormDataPart("file", MimeUtil.fileName(mediaFile.getId(), mediaFile.getMimeType()), fileBody);
            return recognize(body.build());
        } catch (IOException e) {
            throw new MediaFileNotAvailableException(mediaFile.getId(), e);
        }
    }

    private String recognize(MultipartBody multipartBody) {
        Request request = new Request.Builder()
            .post(multipartBody)
            .addHeader(HttpHeaders.ACCEPT, "application/json")
            .addHeader(HttpHeaders.USER_AGENT, config.getUserAgent())
            .url(API_ENDPOINT)
            .build();

        try {
            try (Response response = client.newCall(request).execute()) {
                try {
                    ResponseBody body = response.body();
                    if (body == null) {
                        throw new OcrSpaceInvalidResponseException();
                    }
                    OcrResult result = objectMapper.readValue(body.string(), OcrResult.class);
                    if (result.getOcrExitCode() == 1) {
                        if (ObjectUtils.isEmpty(result.getParsedResults())) {
                            return null;
                        }
                        ParsedResult parsedResult = result.getParsedResults().getFirst();
                        if (parsedResult.getFileParseExitCode() == 1) {
                            return parsedResult.getParsedText();
                        }
                    }
                    throw new OcrSpaceRecognitionException(result);
                } catch (IOException e) {
                    throw new OcrSpaceInvalidResponseException(e);
                }
            }
        } catch (IOException e) {
            log.debug("OCR service connection error", e);
            throw new OcrSpaceConnectionException(e);
        }
    }

    public FilterResult filterGibberish(String text) {
        if (!StringUtils.hasText(text)) {
            return new FilterResult(RecognitionStatus.EMPTY, null, null);
        }

        text = text.trim().replaceAll("\\s+", " ");
        log.debug("Recognized text: {}", text);

        if (!isGoodScript(text)) {
            log.debug("Bad script, skipping");
            return new FilterResult(RecognitionStatus.BAD_SCRIPT, null, null);
        }

        Language language = detector.detectLanguageOf(text);
        if (!Arrays.asList(SUPPORTED_LANGUAGES).contains(language)) {
            log.debug("Unknown language, skipping");
            return new FilterResult(RecognitionStatus.UNRECOGNIZED_LANGUAGE, null, null);
        }

        List<RuleMatch> matches;
        try {
            matches = languageTools.get(language).check(text);
        } catch (IOException e) {
            throw new OcrSpaceInvalidResponseException(e);
        }
        int count = 0;
        if (!matches.isEmpty()) {
            for (RuleMatch match : matches) {
                count += match.getToPos() - match.getFromPos();
            }
        }
        double ratio = (double) count / text.length();
        log.debug("Error ratio = {}, the text is {}", ratio, ratio >= 0.2 ? "gibberish" : "normal");

        return ratio < 0.2
            ? new FilterResult(RecognitionStatus.GOOD, text, ratio)
            : new FilterResult(RecognitionStatus.GIBBERISH, null, ratio);
    }

    private boolean isGoodScript(String text) {
        for (int i = 0; i < text.length();) {
            final int cp = text.codePointAt(i);
            i += Character.charCount(cp);

            if (Character.isDigit(cp)) {
                continue;
            }

            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.LATIN || script == Character.UnicodeScript.CYRILLIC) {
                continue;
            }

            switch (Character.getType(cp)) {
                case Character.CONNECTOR_PUNCTUATION:
                case Character.DASH_PUNCTUATION:
                case Character.START_PUNCTUATION:
                case Character.END_PUNCTUATION:
                case Character.INITIAL_QUOTE_PUNCTUATION:
                case Character.FINAL_QUOTE_PUNCTUATION:
                case Character.OTHER_PUNCTUATION:
                case Character.MATH_SYMBOL:
                case Character.OTHER_NUMBER:
                    continue;
            }

            if (Character.isWhitespace(cp)) {
                continue;
            }

            if (EMOJIS.contains(cp)) {
                continue;
            }

            return false;
        }

        return true;
    }

}
