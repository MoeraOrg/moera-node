package org.moera.node.operations;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.UUID;
import jakarta.inject.Inject;

import org.moera.node.data.InitialRecommendationRepository;
import org.moera.node.domain.Domains;
import org.moera.node.global.RequestCounter;
import org.moera.node.option.Options;
import org.moera.node.task.Jobs;
import org.moera.node.text.EntryLanguageDetector;
import org.moera.node.util.Transaction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class InitialRecommendationOperations {

    private static final Logger log = LoggerFactory.getLogger(InitialRecommendationOperations.class);

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private Domains domains;

    @Inject
    private InitialRecommendationRepository initialRecommendationRepository;

    @Inject
    private Transaction tx;

    @Inject
    private Jobs jobs;

    public void populateFeeds(UUID nodeId) {
        try {
            jobs.waitReady();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }

        var languages = RecommendationLanguageOperations.acceptedLanguages(domains.getDomainOptionsOrDefault(nodeId));
        jobs.run(PopulateFeedsJob.class, new PopulateFeedsJob.Parameters(languages, true), nodeId);
    }

    public void populateFeeds(Options options, Collection<String> languages) {
        var supported = EntryLanguageDetector.supportedLanguageCodes();
        var accepted = new LinkedHashSet<String>();
        for (String language : languages) {
            if (language != null && supported.contains(language)) {
                accepted.add(language);
            }
        }
        if (accepted.isEmpty()) {
            accepted.add("en");
        }

        options.runInWriteTransaction(tx, opt -> {
            var previous = RecommendationLanguageOperations.acceptedLanguages(opt);
            opt.set("recommendations.language.accepted", String.join(",", accepted));
            var added = accepted.stream().filter(language -> !previous.contains(language)).toList();
            if (!added.isEmpty()) {
                var parameters = new PopulateFeedsJob.Parameters(added, false);
                jobs.runAfterCommit(PopulateFeedsJob.class, parameters, opt.nodeId());
            }
        });
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void refresh() {
        if (!jobs.isReady()) {
            return;
        }

        try (var ignored = requestCounter.allot()) {
            log.info("Refreshing initial recommendations");
            Timestamp since = Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS));
            var fresh = tx.executeRead(() -> initialRecommendationRepository.findFreshLanguages(since));
            for (String language : EntryLanguageDetector.supportedLanguageCodes()) {
                if (fresh.contains(language)) {
                    continue;
                }
                var parameters = new FetchInitialRecommendationsJob.Parameters(language);
                if (!jobs.isRunning(FetchInitialRecommendationsJob.class, parameters::equals)) {
                    jobs.run(FetchInitialRecommendationsJob.class, parameters);
                }
            }
        }
    }

}
