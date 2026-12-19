package org.moera.node.operations;

import java.util.UUID;
import jakarta.inject.Inject;

import org.moera.lib.node.exception.MoeraNodeException;
import org.moera.lib.node.types.MediaAttachment;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.RecommendedPostingInfo;
import org.moera.node.data.InitialRecommendation;
import org.moera.node.data.InitialRecommendationRepository;
import org.moera.node.media.MediaManager;
import org.moera.node.option.OptionsMetadata;
import org.moera.node.task.Job;
import org.moera.node.text.EntryLanguageDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ObjectUtils;
import tools.jackson.databind.ObjectMapper;

public class FetchInitialRecommendationsJob
        extends Job<FetchInitialRecommendationsJob.Parameters, FetchInitialRecommendationsJob.State> {

    public record Parameters(
        String language
    ) {
    }

    public static class State {

        private RecommendedPostingInfo[] recommendations;

        public State() {
        }

        public State(RecommendedPostingInfo[] recommendations) {
            this.recommendations = recommendations;
        }

        public RecommendedPostingInfo[] getRecommendations() {
            return recommendations;
        }

        public void setRecommendations(RecommendedPostingInfo[] recommendations) {
            this.recommendations = recommendations;
        }

    }

    private static final int BATCH_SIZE = 10;
    private static final int MAX_PER_LANGUAGE = 250;

    private static final Logger log = LoggerFactory.getLogger(FetchInitialRecommendationsJob.class);

    @Inject
    private OptionsMetadata optionsMetadata;

    @Inject
    private InitialRecommendationRepository initialRecommendationRepository;

    @Inject
    private MediaManager mediaManager;

    public FetchInitialRecommendationsJob() {
        state = new State();
        setMaxParallel(1); // different languages may return the same postings with unknown language
    }

    @Override
    protected void setParameters(String parameters, ObjectMapper objectMapper) {
        this.parameters = objectMapper.readValue(parameters, Parameters.class);
    }

    @Override
    protected void setState(String state, ObjectMapper objectMapper) {
        this.state = objectMapper.readValue(state, State.class);
    }

    @Override
    protected void execute() throws MoeraNodeException {
        if (parameters.language == null) {
            // Superseded by per-language jobs after upgrade.
            return;
        }

        if (state.recommendations == null) {
            String sourceNode = optionsMetadata.getDefaultString("recommendations.source");
            boolean safe = optionsMetadata.getDefaultBool("recommendations.safe");
            String sheriffName = safe ? optionsMetadata.getDefaultString("recommendations.sheriff") : null;
            state.recommendations = nodeApi
                .at(sourceNode)
                .getRecommendedPostings(null, sheriffName, BATCH_SIZE, parameters.language);
            if (ObjectUtils.isEmpty(state.recommendations)) {
                log.info("No recommendations received for {}", parameters.language);
                return;
            }
            checkpoint();
        }

        int maxSize = Math.min(
            optionsMetadata.getDefaultInt("media.max-size"),
            optionsMetadata.getDefaultInt("posting.media.max-size")
        );
        for (RecommendedPostingInfo recommendation : state.recommendations) {
            String nodeName = recommendation.getNodeName();
            String postingId = recommendation.getPostingId();
            String language = recommendation.getLanguage();
            log.info("Recommended posting {} at node {}", postingId, nodeName);

            InitialRecommendation existing = tx.executeRead(() ->
                initialRecommendationRepository
                    .findByNodeNameAndPostingId(nodeName, postingId)
                    .orElse(null)
            );
            if (existing != null) {
                if (language != null && !language.equals(existing.getLanguage())) {
                    save(existing, language);
                }
                continue;
            }

            PostingInfo postingInfo = nodeApi
                .at(nodeName)
                .getPosting(postingId, false);
            if (postingInfo.getMedia() != null) {
                for (MediaAttachment attach : postingInfo.getMedia()) {
                    mediaManager.downloadPrivateMediaForCaching(nodeName, null, attach.getMedia(), maxSize);
                }
            }

            var record = new InitialRecommendation();
            record.setId(UUID.randomUUID());
            record.setNodeName(nodeName);
            record.setPostingId(postingId);
            save(record, language);
        }
    }

    private void save(InitialRecommendation record, String language) {
        record.setLanguage(language);
        tx.executeWrite(() -> {
            initialRecommendationRepository.save(record);
            if (language != null) {
                initialRecommendationRepository.deleteExcess(language, MAX_PER_LANGUAGE);
            }
            var full = initialRecommendationRepository.findFullLanguages(MAX_PER_LANGUAGE);
            if (full.containsAll(EntryLanguageDetector.supportedLanguageCodes())) {
                initialRecommendationRepository.deleteExcess(null, MAX_PER_LANGUAGE);
            }
        });
    }

}
