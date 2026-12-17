package org.moera.node.operations;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.moera.lib.node.MoeraNode;
import org.moera.lib.node.exception.MoeraNodeException;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.RecommendedPostingInfo;
import org.moera.node.api.node.NodeApi;
import org.moera.node.data.Feed;
import org.moera.node.data.InitialRecommendation;
import org.moera.node.data.InitialRecommendationRepository;
import org.moera.node.data.Pick;
import org.moera.node.global.RequestCounter;
import org.moera.node.global.UniversalContext;
import org.moera.node.option.Options;
import org.moera.node.option.OptionsMetadata;
import org.moera.node.picker.PickerPool;
import org.moera.node.task.Jobs;
import org.moera.node.util.Transaction;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InitialRecommendationOperationsTest {

    private final InitialRecommendationRepository repository = mock(InitialRecommendationRepository.class);
    private final Jobs jobs = mock(Jobs.class);

    @Test
    void refreshSchedulesEachSupportedLanguageUnlessFreshOrPending() {
        var operations = new InitialRecommendationOperations();
        ReflectionTestUtils.setField(operations, "requestCounter", new RequestCounter());
        ReflectionTestUtils.setField(operations, "initialRecommendationRepository", repository);
        ReflectionTestUtils.setField(operations, "tx", new Transaction());
        ReflectionTestUtils.setField(operations, "jobs", jobs);
        when(jobs.isReady()).thenReturn(true);
        when(repository.findFreshLanguages(any())).thenReturn(Set.of("he"));
        var pending = new FetchInitialRecommendationsJob.Parameters("uk");
        when(jobs.isRunning(
            eq(FetchInitialRecommendationsJob.class),
            argThat((Predicate<FetchInitialRecommendationsJob.Parameters> filter) -> filter.test(pending))
        )).thenReturn(true);

        operations.refresh();

        var requests = ArgumentCaptor.forClass(FetchInitialRecommendationsJob.Parameters.class);
        verify(jobs, times(3)).run(eq(FetchInitialRecommendationsJob.class), requests.capture());
        assertThat(requests.getAllValues()).extracting(FetchInitialRecommendationsJob.Parameters::language)
            .containsExactlyInAnyOrder("en", "pl", "ru");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void trimsUnknownOnlyAfterTheLastSupportedLanguageFillsUp(boolean fillsUp) throws MoeraNodeException {
        var job = new FetchInitialRecommendationsJob();
        var options = mock(OptionsMetadata.class);
        var nodeApi = mock(NodeApi.class);
        var search = mock(MoeraNode.class);
        var author = mock(MoeraNode.class);
        when(options.getDefaultString("recommendations.source")).thenReturn("search_0");
        when(nodeApi.at("search_0")).thenReturn(search);
        when(nodeApi.at("author_0")).thenReturn(author);
        when(search.getRecommendedPostings(null, null, 10, "pl")).thenReturn(new RecommendedPostingInfo[] {
            recommendation("known", "pl"), recommendation("unknown", null), recommendation("legacy", "pl")
        });
        when(author.getPosting(any(), eq(false))).thenReturn(new PostingInfo());
        var legacy = new InitialRecommendation();
        legacy.setPostingId("legacy");
        when(repository.findByNodeNameAndPostingId("author_0", "legacy")).thenReturn(Optional.of(legacy));
        var missingPolish = Set.of("en", "he", "ru", "uk", "fr");
        var allSupported = Set.of("en", "he", "pl", "ru", "uk");
        when(repository.findFullLanguages(250))
            .thenReturn(missingPolish)
            .thenReturn(missingPolish)
            .thenReturn(fillsUp ? allSupported : missingPolish);
        ReflectionTestUtils.setField(job, "parameters", new FetchInitialRecommendationsJob.Parameters("pl"));
        ReflectionTestUtils.setField(job, "initialRecommendationRepository", repository);
        ReflectionTestUtils.setField(job, "tx", new Transaction());
        ReflectionTestUtils.setField(job, "jobs", jobs);
        ReflectionTestUtils.setField(job, "optionsMetadata", options);
        ReflectionTestUtils.setField(job, "nodeApi", nodeApi);

        job.execute();

        var saved = ArgumentCaptor.forClass(InitialRecommendation.class);
        verify(repository, times(3)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(InitialRecommendation::getLanguage).containsExactly("pl", null, "pl");
        verify(repository, times(2)).deleteExcess("pl", 250);
        verify(repository, times(fillsUp ? 1 : 0)).deleteExcess(null, 250);
        verify(author, never()).getPosting("legacy", false);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void populatesBothFeedsUsingThePersistedLanguages(boolean includeUnknown) throws MoeraNodeException {
        var job = new PopulateFeedsJob();
        var mapper = new ObjectMapper();
        var parameters = new PopulateFeedsJob.Parameters(List.of("uk"), includeUnknown);
        job.setParameters(mapper.writeValueAsString(parameters), mapper);
        var context = mock(UniversalContext.class);
        var options = mock(Options.class);
        var pickerPool = mock(PickerPool.class);
        when(context.nodeName()).thenReturn("reader_0");
        when(context.getOptions()).thenReturn(options);
        when(options.getString("naming.operation.status")).thenReturn("succeeded");
        var record = new InitialRecommendation();
        record.setNodeName("author_0");
        record.setPostingId("posting");
        when(repository.findAllBackwards(List.of("uk"), includeUnknown)).thenReturn(List.of(record));
        ReflectionTestUtils.setField(job, "tx", new Transaction());
        ReflectionTestUtils.setField(job, "universalContext", context);
        ReflectionTestUtils.setField(job, "initialRecommendationRepository", repository);
        ReflectionTestUtils.setField(job, "pickerPool", pickerPool);

        job.execute();

        var picks = ArgumentCaptor.forClass(Pick.class);
        verify(options, never()).getString("recommendations.language.accepted");
        verify(pickerPool, times(2)).pick(picks.capture());
        assertThat(picks.getAllValues()).extracting(Pick::getFeedName).containsExactly(Feed.NEWS, Feed.EXPLORE);
    }

    private static RecommendedPostingInfo recommendation(String postingId, String language) {
        var info = new RecommendedPostingInfo();
        info.setNodeName("author_0");
        info.setPostingId(postingId);
        info.setLanguage(language);
        return info;
    }

}
