package org.moera.node.rest;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.StoryType;
import org.moera.node.auth.AuthenticationInterceptor;
import org.moera.node.auth.AuthenticationManager;
import org.moera.node.config.Config;
import org.moera.node.data.Feed;
import org.moera.node.data.Story;
import org.moera.node.data.StoryRepository;
import org.moera.node.global.RequestContextImpl;
import org.moera.node.operations.EntryOperations;
import org.moera.node.operations.PostingInfoOperations;
import org.moera.node.operations.ReadLaterOperations;
import org.moera.node.operations.StoryOperations;
import org.moera.node.option.Options;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StoryControllerExternalSourceTest {

    private final UUID nodeId = UUID.randomUUID();
    private final RequestContextImpl requestContext = new RequestContextImpl();

    @Mock
    private Options options;

    @Mock
    private AuthenticationManager authenticationManager;

    @Mock
    private StoryRepository storyRepository;

    @Mock
    private StoryOperations storyOperations;

    @Mock
    private ReadLaterOperations readLaterOperations;

    @Mock
    private EntryOperations entryOperations;

    @Mock
    private PostingInfoOperations postingInfoOperations;

    @InjectMocks
    private final StoryController storyController = new StoryController();

    @InjectMocks
    private final AuthenticationInterceptor interceptor = new AuthenticationInterceptor();

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(storyController).addInterceptors(interceptor).build();

    @BeforeEach
    void setUp() {
        when(options.nodeId()).thenReturn(nodeId);
        requestContext.setOptions(options);
        requestContext.setAdminScope(Scope.VIEW_CONTENT.getMask() | Scope.VIEW_FEEDS.getMask());
        var config = new Config();
        config.setRootSecret("unused-test-root-secret");
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        ReflectionTestUtils.setField(interceptor, "config", config);
        ReflectionTestUtils.setField(interceptor, "messageSource", messages);
        ReflectionTestUtils.setField(interceptor, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(interceptor, "requestContext", requestContext);
        ReflectionTestUtils.setField(storyController, "requestContext", requestContext);
    }

    @ParameterizedTest
    @EnumSource(value = Scope.class, names = {"NONE", "VIEW_CONTENT", "VIEW_FEEDS"})
    void externalSourceLookupRejectsIncompleteScopeBeforeReadingStories(Scope granted) throws Exception {
        requestContext.setAdminScope(granted.getMask());

        mvc.perform(get("/moera/api/stories").param("external", "https://source.example/story"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.errorCode").value("authentication.required"));
        verifyNoInteractions(storyRepository);
    }

    @Test
    void readLaterSettingsUseSeparateFeedScopes() throws Exception {
        var story = new Story(UUID.randomUUID(), nodeId, StoryType.POSTING_ADDED);
        story.setFeedName(Feed.READ_LATER);
        String url = "/moera/api/stories/" + story.getId() + "/read-later";
        var update = put(url).contentType(MediaType.APPLICATION_JSON).content("{\"enableReminders\":false}");

        requestContext.setAdminScope(Scope.VIEW_CONTENT.getMask());
        mvc.perform(get(url)).andExpect(status().isForbidden());
        requestContext.setAdminScope(Scope.VIEW_FEEDS.getMask());
        mvc.perform(update).andExpect(status().isForbidden());
        verifyNoInteractions(storyRepository, readLaterOperations);

        when(storyRepository.findByNodeIdAndId(nodeId, story.getId())).thenReturn(Optional.of(story));
        mvc.perform(get(url))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$.enableReminders").value(true));

        requestContext.setAdminScope(Scope.UPDATE_FEEDS.getMask());
        when(storyRepository.findByNodeIdAndIdForUpdate(nodeId, story.getId())).thenReturn(Optional.of(story));
        mvc.perform(update).andExpect(status().isOk()).andExpect(jsonPath("$.errorCode").value("ok"));
        verify(readLaterOperations).updateReminders(story, false);
    }

    @Test
    void deletingStoriesStillRequiresOnlyUpdateFeeds() throws Exception {
        String postingId = UUID.randomUUID().toString();
        mvc.perform(delete("/moera/api/stories").param("postingid", postingId))
            .andExpect(status().isForbidden());
        verifyNoInteractions(storyOperations);

        requestContext.setAdminScope(Scope.UPDATE_FEEDS.getMask());
        mvc.perform(delete("/moera/api/stories").param("postingid", postingId))
            .andExpect(status().isOk());
    }

    @Test
    void getByExternalSourceReturnsAllMatchingStoriesWithProtectedMetadata() throws Exception {
        String external = "https://source.example/story?item=1&lang=ru";
        Story first = new Story(UUID.randomUUID(), nodeId, StoryType.SUBSCRIBER_ADDED);
        first.setFeedName(Feed.INSTANT);
        first.setMoment(42L);
        first.setRemoteNodeName("alice");
        first.setViewed(true);
        first.setExternalSourceUri(new String[]{external, "https://other.example/story"});
        Story second = new Story(UUID.randomUUID(), nodeId, StoryType.FRIEND_ADDED);
        second.setFeedName(Feed.INSTANT);
        second.setMoment(41L);
        second.setRemoteNodeName("bob");
        second.setExternalSourceUri(new String[]{external});
        when(storyRepository.findByExternalSourceUri(nodeId, external)).thenReturn(List.of(first, second));

        mvc.perform(get("/moera/api/stories").param("external", external))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].id").value(first.getId().toString()))
            .andExpect(jsonPath("$[0].remoteNodeName").value("alice"))
            .andExpect(jsonPath("$[0].externalSourceUri[0]").value(external))
            .andExpect(jsonPath("$[0].externalSourceUri[1]").value("https://other.example/story"))
            .andExpect(jsonPath("$[0].viewed").value(true))
            .andExpect(jsonPath("$[1].id").value(second.getId().toString()))
            .andExpect(jsonPath("$[1].remoteNodeName").value("bob"));
    }

    @Test
    void getByExternalSourceReturnsAnEmptyArrayWhenNoStoriesMatch() throws Exception {
        String external = "https://source.example/missing";
        when(storyRepository.findByExternalSourceUri(nodeId, external)).thenReturn(List.of());

        mvc.perform(get("/moera/api/stories").param("external", external))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$").isEmpty());
    }

}
