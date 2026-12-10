package org.moera.node.rest.task.upgrade;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import jakarta.inject.Inject;

import org.moera.node.data.DomainUpgrade;
import org.moera.node.data.DomainUpgradeRepository;
import org.moera.node.data.Feed;
import org.moera.node.data.StoryRepository;
import org.moera.node.data.UpgradeType;
import org.moera.node.operations.RecommendationLanguageOperations;
import org.moera.node.task.Job;
import org.moera.node.text.EntryLanguageDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.ObjectMapper;

public class BackfillRecommendationLanguagesJob extends Job<BackfillRecommendationLanguagesJob.Parameters, Object> {

    private static final Logger log = LoggerFactory.getLogger(BackfillRecommendationLanguagesJob.class);

    private static final int PAGE_SIZE = 250;
    private static final UpgradeType TYPE = UpgradeType.RECOMMENDATION_LANGUAGES;

    public record Parameters() {
    }

    @Inject
    private DomainUpgradeRepository domainUpgradeRepository;

    @Inject
    private StoryRepository storyRepository;

    @Inject
    private RecommendationLanguageOperations recommendationLanguageOperations;

    @Inject
    private EntryLanguageDetector entryLanguageDetector;

    @Override
    protected void setParameters(String parameters, ObjectMapper objectMapper) {
        this.parameters = objectMapper.readValue(parameters, Parameters.class);
    }

    @Override
    protected void setState(String state, ObjectMapper objectMapper) {
        this.state = null;
    }

    @Override
    protected void execute() {
        for (DomainUpgrade upgrade : tx.executeRead(() -> domainUpgradeRepository.findPending(TYPE))) {
            UUID nodeId = upgrade.getNodeId();
            log.info("Detecting languages of Timeline postings for node {}", nodeId);
            recommendationLanguageOperations.include(nodeId, detectLanguages(nodeId), false);
            tx.executeWrite(() -> domainUpgradeRepository.deleteByTypeAndNode(TYPE, nodeId));
        }
    }

    private Set<String> detectLanguages(UUID nodeId) {
        Set<String> languages = new LinkedHashSet<>();
        var page = PageRequest.of(0, PAGE_SIZE);
        long cursor = Long.MIN_VALUE;
        while (true) {
            long afterMoment = cursor;
            List<StoryRepository.PostingBody> postings = tx.executeRead(
                () -> storyRepository.findFeedPostingBodies(nodeId, Feed.TIMELINE, afterMoment, page)
            );
            if (postings.isEmpty()) {
                return languages;
            }
            postings.stream()
                .map(StoryRepository.PostingBody::body)
                .map(entryLanguageDetector::detectEncoded)
                .filter(Objects::nonNull)
                .forEach(languages::add);
            cursor = postings.getLast().moment();
        }
    }

    @Override
    protected void handleException(Throwable e) {
        if (e instanceof TransientDataAccessException || e instanceof TransactionException) {
            recover(e);
        } else {
            super.handleException(e);
        }
    }

}
