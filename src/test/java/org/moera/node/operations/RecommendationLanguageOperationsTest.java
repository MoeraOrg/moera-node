package org.moera.node.operations;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.moera.lib.node.types.FeedPopulation;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.SettingDescriptor;
import org.moera.lib.node.types.SettingInfo;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.validate.ValidationFailure;
import org.moera.node.data.Option;
import org.moera.node.data.OptionRepository;
import org.moera.node.domain.Domains;
import org.moera.node.global.RequestContext;
import org.moera.node.option.OptionHookManager;
import org.moera.node.option.OptionValueChange;
import org.moera.node.option.Options;
import org.moera.node.option.OptionsMetadata;
import org.moera.node.option.type.StringOptionType;
import org.moera.node.rest.FeedController;
import org.moera.node.rest.SettingsController;
import org.moera.node.task.Jobs;
import org.moera.node.text.EntryLanguageDetector;
import org.moera.node.util.Transaction;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.moera.node.util.MediaTransactionTestSupport.transaction;

class RecommendationLanguageOperationsTest {

    private static final String EMAIL = "email.language";
    private static final String PREFERRED = "recommendations.language.preferred";
    private static final String ACCEPTED = "recommendations.language.accepted";
    private static final UUID NODE_ID = UUID.randomUUID();

    private final RecommendationLanguageOperations operations = new RecommendationLanguageOperations();
    private final InitialRecommendationOperations initial = new InitialRecommendationOperations();
    private final Domains domains = mock(Domains.class);
    private final OptionsMetadata optionsMetadata = mock(OptionsMetadata.class);
    private final OptionHookManager optionHookManager = mock(OptionHookManager.class);
    private final OptionRepository optionRepository = mock(OptionRepository.class);
    private final RequestContext requestContext = mock(RequestContext.class);
    private final Jobs jobs = mock(Jobs.class);
    private final FeedController feedController = new FeedController();
    private final Map<String, Option> stored = new HashMap<>();
    private Options options;

    @BeforeEach
    void setUp() throws Exception {
        var descriptors = List.of(descriptor(EMAIL), descriptor(PREFERRED), descriptor(ACCEPTED));
        when(optionsMetadata.getDescriptors()).thenReturn(descriptors);
        for (SettingDescriptor descriptor : descriptors) {
            when(optionsMetadata.getDescriptor(descriptor.getName())).thenReturn(descriptor);
        }
        var stringType = new StringOptionType();
        when(optionsMetadata.getType("string")).thenReturn(stringType);
        when(optionsMetadata.getOptionType(anyString())).thenReturn(stringType);
        when(optionRepository.findByNodeIdAndName(eq(NODE_ID), anyString()))
            .thenAnswer(call -> Optional.ofNullable(stored.get(call.getArgument(1))));
        when(optionRepository.saveAndFlush(any(Option.class))).thenAnswer(call -> {
            Option option = call.getArgument(0);
            stored.put(option.getName(), option);
            return option;
        });
        options = new Options(NODE_ID, optionsMetadata, optionRepository, optionHookManager);
        when(domains.getDomainOptions(NODE_ID)).thenReturn(options);

        ReflectionTestUtils.setField(operations, "domains", domains);
        ReflectionTestUtils.setField(operations, "entryLanguageDetector", new EntryLanguageDetector());
        ReflectionTestUtils.setField(operations, "tx", transaction());

        when(requestContext.getOptions()).thenReturn(options);
        ReflectionTestUtils.setField(initial, "domains", domains);
        ReflectionTestUtils.setField(initial, "tx", transaction());
        ReflectionTestUtils.setField(initial, "jobs", jobs);
        ReflectionTestUtils.setField(feedController, "requestContext", requestContext);
        ReflectionTestUtils.setField(feedController, "initialRecommendationOperations", initial);
    }

    @Test
    void schedulesInitialPopulationWithTheCurrentAcceptedLanguages() {
        when(domains.getDomainOptionsOrDefault(NODE_ID)).thenReturn(options);
        options.set(ACCEPTED, "en, pl");

        initial.populateFeeds(NODE_ID);

        var parameters = ArgumentCaptor.forClass(PopulateFeedsJob.Parameters.class);
        verify(jobs).run(eq(PopulateFeedsJob.class), parameters.capture(), eq(NODE_ID));
        assertThat(parameters.getValue().languages()).containsExactlyInAnyOrder("en", "pl");
        assertThat(parameters.getValue().includeUnknown()).isTrue();
    }

    @Test
    void replacesAcceptedLanguagesAndPopulatesOnlyNewSupportedLanguages() {
        options.set(ACCEPTED, "en, ru");
        options.set(PREFERRED, "he");

        populate(List.of("uk", "fr", "ru", "pl", "uk"));

        assertEquals("uk,ru,pl", options.getString(ACCEPTED));
        assertEquals("uk,ru,pl", stored.get(ACCEPTED).getValue());
        assertEquals("he", options.getString(PREFERRED));
        verifyPopulation("uk", "pl");
        verifyNoMoreInteractions(jobs);
    }

    @Test
    void schedulesSeparateJobsForSuccessiveAdditionsButNoneForRemovalsOrReordering() {
        populate(List.of("en", "he"));
        populate(List.of("en", "he", "pl"));
        populate(List.of("pl", "he", "en"));
        populate(List.of("pl"));

        assertEquals("pl", options.getString(ACCEPTED));
        verifyPopulation("he");
        verifyPopulation("pl");
        verifyNoMoreInteractions(jobs);
    }

    @Test
    void emptyAndUnsupportedListsUseEnglishAndOnlyPopulateItOnce() {
        options.set(ACCEPTED, "pl");
        populate(List.of("fr", "auto", ""));
        assertEquals("en", options.getString(ACCEPTED));
        populate(List.of());
        assertEquals("en", options.getString(ACCEPTED));
        verifyPopulation("en");
        verifyNoMoreInteractions(jobs);
    }

    @Test
    void requiresTheLanguagesField() {
        var failure = assertThrows(ValidationFailure.class, () -> populate(null));
        assertEquals("feed-population.languages.missing", failure.getErrorCode());
        verifyNoInteractions(jobs);
    }

    private void populate(List<String> languages) {
        var population = new FeedPopulation();
        population.setLanguages(languages);
        feedController.populate(population);
    }

    private void verifyPopulation(String... languages) {
        verify(jobs).runAfterCommit(
            PopulateFeedsJob.class,
            new PopulateFeedsJob.Parameters(List.of(languages), false),
            NODE_ID
        );
    }

    @Test
    void learnsLanguagesWithoutDuplicatesAndPreservesThePreferredLanguage() {
        options.set(PREFERRED, "he");
        options.set(ACCEPTED, "en, ru");

        operations.include(NODE_ID, List.of("ru", "pl", "uk", "pl"), false);
        operations.include(NODE_ID, List.of("pl"), false);

        assertEquals("he", options.getString(PREFERRED));
        assertEquals("en,ru,pl,uk", options.getString(ACCEPTED));
        assertEquals("en,ru,pl,uk", stored.get(ACCEPTED).getValue());
    }

    @Test
    void leavesOptionsAccessibleWhileWaitingForADatabaseConnection() throws Exception {
        Transaction database = transaction();
        Transaction delayed = mock(Transaction.class);
        doAnswer(call -> {
            var read = CompletableFuture.supplyAsync(() -> options.getString(ACCEPTED));
            assertEquals("en", read.get(2, TimeUnit.SECONDS));
            database.executeWrite(call.<Runnable>getArgument(0));
            return null;
        }).when(delayed).executeWrite(any(Runnable.class));
        ReflectionTestUtils.setField(operations, "tx", delayed);

        operations.include(NODE_ID, List.of("pl"), false);

        assertEquals("en,pl", options.getString(ACCEPTED));
    }

    @Test
    void preservesPreviouslyAcceptedEmailLanguages() {
        options.set(EMAIL, "he");

        options.set(ACCEPTED, "en,pl");

        operations.emailLanguageChanged(new OptionValueChange(NODE_ID, EMAIL, "pl", "he"));

        assertEquals("he", options.getString(PREFERRED));
        assertEquals("en,pl,he", options.getString(ACCEPTED));
    }

    @Test
    void updatesPreferredFromTheEmailDefaultAfterReset() {
        options.set(PREFERRED, "pl");
        options.set(ACCEPTED, "pl");

        operations.include(NODE_ID, List.of("en"), true);

        assertEquals("en", options.getString(PREFERRED));
        assertEquals("pl,en", options.getString(ACCEPTED));
    }

    @Test
    void copiesMalformedLegacyEmailSettingsWithoutAppendingThemAsLanguages() {
        String value = "pl," + "x".repeat(4093);
        options.set(EMAIL, value);

        operations.include(NODE_ID, List.of(value), true);

        assertEquals(value, options.getString(PREFERRED));
        assertEquals("en", options.getString(ACCEPTED));
    }

    @Test
    void recordsTheLanguageOfAnEntryWithoutEncodingItsBody() {
        var source = spy(body());

        operations.scan(NODE_ID, source);

        verify(source, never()).getEncoded();
        assertEquals("en,pl", options.getString(ACCEPTED));
    }

    @Test
    void skipsAnEntryWithoutABody() {
        operations.scan(NODE_ID, (Body) null);

        assertEquals("en", options.getString(ACCEPTED));
    }

    @Test
    void discardsTheLearnedLanguageWhenTheWriteRollsBack() throws Exception {
        Transaction database = transaction();
        assertThrows(IllegalStateException.class, () -> database.executeWrite(() -> {
            operations.scan(NODE_ID, body().getEncoded());
            assertEquals("en,pl", options.getString(ACCEPTED));
            throw new IllegalStateException("rollback");
        }));

        assertEquals("en", options.getString(ACCEPTED));
    }

    @Test
    void skipsAlreadyAcceptedLanguages() {
        options.set(ACCEPTED, "en, pl");

        operations.scan(NODE_ID, body().getEncoded());

        assertEquals("en, pl", options.getString(ACCEPTED));
    }

    @Test
    void skipsAnEntryWhenTheLocalNodeWasRemoved() {
        operations.scan(UUID.randomUUID(), body().getEncoded());

        assertEquals("en", options.getString(ACCEPTED));
    }

    @Test
    void updatesPreferredAndAcceptedWhenEmailLanguageChanges() {
        options.set(EMAIL, "uk");

        operations.emailLanguageChanged(new OptionValueChange(NODE_ID, EMAIL, "en", "uk"));

        assertEquals("uk", options.getString(PREFERRED));
        assertEquals("en,uk", options.getString(ACCEPTED));
    }

    @Test
    void recordsTheEmailLanguageAfterTheSettingsTransactionCompletes() throws Exception {
        when(requestContext.isAdmin(Scope.UPDATE_SETTINGS)).thenReturn(true);
        doAnswer(call -> {
            OptionValueChange change = call.getArgument(0);
            if (EMAIL.equals(change.getName())) {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                operations.emailLanguageChanged(change);
            }
            return null;
        }).when(optionHookManager).invoke(any());
        var controller = new SettingsController();
        ReflectionTestUtils.setField(controller, "requestContext", requestContext);
        ReflectionTestUtils.setField(controller, "optionsMetadata", optionsMetadata);
        ReflectionTestUtils.setField(controller, "tx", transaction());
        var email = new SettingInfo();
        email.setName(EMAIL);
        email.setValue("uk");

        controller.put(List.of(email));

        assertEquals("uk", options.getString(PREFERRED));
        assertEquals("en,uk", options.getString(ACCEPTED));
    }

    private static Body body() {
        var body = new Body();
        body.setText("<p>Dzisiaj jest bardzo ładna pogoda i wybieramy się na spacer po mieście.</p>");
        return body;
    }

    private static SettingDescriptor descriptor(String name) {
        var descriptor = new SettingDescriptor();
        descriptor.setName(name);
        descriptor.setDefaultValue("en");
        descriptor.setType("string");
        return descriptor;
    }

}
