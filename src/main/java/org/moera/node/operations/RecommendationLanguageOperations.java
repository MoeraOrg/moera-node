package org.moera.node.operations;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import jakarta.inject.Inject;

import org.moera.lib.node.types.body.Body;
import org.moera.node.domain.Domains;
import org.moera.node.option.OptionHook;
import org.moera.node.option.OptionValueChange;
import org.moera.node.option.Options;
import org.moera.node.text.EntryLanguageDetector;
import org.moera.node.util.Transaction;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class RecommendationLanguageOperations {

    private static final Pattern LANGUAGE_TAG = Pattern.compile("[a-zA-Z]{2,8}(?:-[a-zA-Z0-9]{1,8})*");

    @Inject
    private Domains domains;

    @Inject
    private EntryLanguageDetector entryLanguageDetector;

    @Inject
    private Transaction tx;

    @OptionHook("email.language")
    public void emailLanguageChanged(OptionValueChange change) {
        include(change.getNodeId(), Collections.singletonList((String) change.getNewValue()), true);
    }

    public void scan(UUID nodeId, Body body) {
        if (body != null) {
            scan(nodeId, () -> entryLanguageDetector.detect(body));
        }
    }

    public void scan(UUID nodeId, String encodedBody) {
        scan(nodeId, () -> entryLanguageDetector.detectEncoded(encodedBody));
    }

    private void scan(UUID nodeId, Supplier<String> detectLanguage) {
        Options options = domains.getDomainOptions(nodeId);
        if (options == null) {
            return;
        }
        String language = detectLanguage.get();
        if (language != null && !acceptedLanguages(options).contains(language)) {
            include(options, List.of(language), false);
        }
    }

    public void include(UUID nodeId, Collection<String> languages, boolean syncPreferred) {
        Options options = domains.getDomainOptions(nodeId);
        if (options == null) {
            return;
        }
        include(options, languages, syncPreferred);
    }

    private void include(Options options, Collection<String> languages, boolean syncPreferred) {
        // Serialize read/merge/write for this node and publish the cached values only after the database commit.
        options.runInWriteTransaction(tx, opt -> {
            String preferred = syncPreferred ? opt.getString("email.language") : null;
            merge(opt, languages, syncPreferred, preferred);
        });
    }

    private static void merge(Options options, Collection<String> languages, boolean syncPreferred, String preferred) {
        Set<String> accepted = acceptedLanguages(options);
        int previousSize = accepted.size();
        languages.forEach(language -> addLanguage(accepted, language));
        if (syncPreferred) {
            if (!Objects.equals(options.getString("recommendations.language.preferred"), preferred)) {
                options.set("recommendations.language.preferred", preferred);
            }
            addLanguage(accepted, preferred);
        }
        if (accepted.size() != previousSize) {
            String value = String.join(",", accepted);
            if (value.length() <= Options.MAX_VALUE_LENGTH) {
                options.set("recommendations.language.accepted", value);
            }
        }
    }

    static Set<String> acceptedLanguages(Options options) {
        return new LinkedHashSet<>(
            Arrays.asList(
                StringUtils.tokenizeToStringArray(options.getString("recommendations.language.accepted"), ",")
            )
        );
    }

    private static void addLanguage(Set<String> accepted, String language) {
        String tag = Objects.toString(language, "").trim();
        if (tag.length() <= 255 && LANGUAGE_TAG.matcher(tag).matches()) {
            accepted.add(tag);
        }
    }

}
