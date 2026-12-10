package org.moera.node.rest.task.upgrade;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.body.Body;
import org.moera.node.data.DomainUpgrade;
import org.moera.node.data.DomainUpgradeRepository;
import org.moera.node.data.Feed;
import org.moera.node.data.StoryRepository;
import org.moera.node.data.UpgradeType;
import org.moera.node.operations.RecommendationLanguageOperations;
import org.moera.node.text.EntryLanguageDetector;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.moera.node.util.MediaTransactionTestSupport.transaction;

class BackfillRecommendationLanguagesJobTest {

    private static final UUID NODE_ID = UUID.randomUUID();
    private static final UpgradeType TYPE = UpgradeType.RECOMMENDATION_LANGUAGES;

    private final BackfillRecommendationLanguagesJob job = new BackfillRecommendationLanguagesJob();
    private final DomainUpgradeRepository domainUpgradeRepository = mock(DomainUpgradeRepository.class);
    private final StoryRepository storyRepository = mock(StoryRepository.class);
    private final RecommendationLanguageOperations operations = mock(RecommendationLanguageOperations.class);

    @BeforeEach
    void setUp() throws Exception {
        var upgrade = new DomainUpgrade();
        upgrade.setNodeId(NODE_ID);
        when(domainUpgradeRepository.findPending(TYPE)).thenReturn(Set.of(upgrade));
        ReflectionTestUtils.setField(job, "domainUpgradeRepository", domainUpgradeRepository);
        ReflectionTestUtils.setField(job, "storyRepository", storyRepository);
        ReflectionTestUtils.setField(job, "recommendationLanguageOperations", operations);
        ReflectionTestUtils.setField(job, "entryLanguageDetector", new EntryLanguageDetector());
        ReflectionTestUtils.setField(job, "tx", transaction());
    }

    @Test
    void collectsLanguagesAcrossPagesBeforeCompletingTheUpgrade() {
        long first = 100;
        long second = 200;
        var page = PageRequest.of(0, 250);
        when(storyRepository.findFeedPostingBodies(NODE_ID, Feed.TIMELINE, Long.MIN_VALUE, page))
            .thenReturn(List.of(
                posting(first, "Wczoraj poszliśmy na długi spacer po lesie i znaleźliśmy mnóstwo grzybów.")
            ));
        when(storyRepository.findFeedPostingBodies(NODE_ID, Feed.TIMELINE, first, page))
            .thenReturn(List.of(
                posting(second, "Учора ми пішли на прогулянку до лісу і знайшли багато грибів біля стежки.")
            ));

        job.execute();

        var order = inOrder(operations, domainUpgradeRepository);
        order.verify(operations).include(NODE_ID, Set.of("pl", "uk"), false);
        order.verify(domainUpgradeRepository).deleteByTypeAndNode(TYPE, NODE_ID);
    }

    @Test
    void leavesTheUpgradePendingIfStoringLanguagesFails() {
        doThrow(IllegalStateException.class).when(operations).include(NODE_ID, Set.of(), false);

        assertThrows(IllegalStateException.class, job::execute);

        verify(domainUpgradeRepository, never()).deleteByTypeAndNode(TYPE, NODE_ID);
    }

    private static StoryRepository.PostingBody posting(long moment, String text) {
        Body body = new Body();
        body.setText(text);
        return new StoryRepository.PostingBody(moment, body.getEncoded());
    }

}
