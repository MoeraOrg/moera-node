package org.moera.node.ui;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.principal.Principal;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.Posting;
import org.moera.node.data.PostingRepository;
import org.moera.node.data.PostingViewAccessData;
import org.moera.node.global.PageNotFoundException;
import org.moera.node.global.RequestContext;
import org.moera.node.global.VirtualPageInterceptor;
import org.moera.node.operations.EmailVerificationOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UiHeadTest {

    private final UUID nodeId = UUID.randomUUID();
    private final UUID postingId = UUID.randomUUID();
    private final RequestContext requestContext = mock(RequestContext.class);
    private final PostingRepository postingRepository = mock(PostingRepository.class);
    private final EmailVerificationOperations emailVerificationOperations = mock(EmailVerificationOperations.class);
    private final TitleBuilder titleBuilder = mock(TitleBuilder.class);
    private MockMvc mvc;

    @BeforeAll
    void setUpMvc() {
        var interceptor = new VirtualPageInterceptor();
        var advice = new GlobalsControllerAdvice();
        var timeline = new TimelineUiController();
        var moera = new MoeraUiController();
        for (Object bean : List.of(interceptor, advice, timeline, moera)) {
            ReflectionTestUtils.setField(bean, "requestContext", requestContext);
        }
        ReflectionTestUtils.setField(timeline, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(timeline, "titleBuilder", titleBuilder);
        ReflectionTestUtils.setField(moera, "emailVerificationOperations", emailVerificationOperations);
        ReflectionTestUtils.setField(moera, "titleBuilder", titleBuilder);
        mvc = MockMvcBuilders.standaloneSetup(
                new IndexUiController(), new PeopleUiController(), timeline, moera
            )
            .addInterceptors(interceptor)
            .setControllerAdvice(advice)
            .build();
    }

    @BeforeEach
    void setUp() {
        reset(requestContext, postingRepository, emailVerificationOperations, titleBuilder);
        when(requestContext.nodeId()).thenReturn(nodeId);
        when(requestContext.nodeName()).thenReturn("local_0");
        when(requestContext.getPublic()).thenReturn(requestContext);
        when(requestContext.getRedirectorUrl()).thenReturn("https://client.example/");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/timeline", "/timeline?before=12", "/profile", "/people/subscribers", "/people/subscriptions",
        "/moera/settings", "/moera/settings/profile", "/moera/people/friends", "/moera/complaints/1",
        "/moera/favorites", "/moera/read-later"
    })
    void htmlPagesSkipModelAndView(String path) throws Exception {
        when(requestContext.isAutoClient()).thenThrow(new PageNotFoundException());
        var result = mvc.perform(head(path))
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
            .andExpect(header().string("X-Moera", "name=local_0"))
            .andExpect(header().doesNotExist(HttpHeaders.CONTENT_LENGTH))
            .andExpect(content().contentType("text/html;charset=UTF-8"))
            .andExpect(content().string(""))
            .andReturn();

        assertNull(result.getModelAndView());
        verify(requestContext, never()).getPublic();
        verifyNoInteractions(titleBuilder, postingRepository);
    }

    @Test
    void getStillBuildsModelAndRendersPage() throws Exception {
        when(titleBuilder.build("Settings")).thenReturn("Settings");
        mvc.perform(get("/moera/settings"))
            .andExpect(view().name("client"))
            .andExpect(model().attribute("pageTitle", "Settings"))
            .andExpect(model().attribute("webClientUrl", "https://client.example/"));
    }

    @Test
    void headPreservesLocalRedirectsWithoutRedirectingToClient() throws Exception {
        when(requestContext.isAutoClient()).thenReturn(true);
        mvc.perform(head("/")).andExpect(redirectedUrl("/timeline"));
        mvc.perform(head("/moera/people/subscribers")).andExpect(redirectedUrl("/people/subscribers"));
        mvc.perform(head("/moera/timeline?before=12")).andExpect(redirectedUrl("/timeline?before=12"));
        verify(requestContext, never()).isAutoClient();
    }

    @Test
    void onlyGetRedirectsToClientUnlessDiscoveryRequested() throws Exception {
        when(requestContext.isAutoClient()).thenReturn(true);
        mvc.perform(get("/profile")).andExpect(redirectedUrl("https://client.example/"));
        mvc.perform(head("/profile"))
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
            .andExpect(header().string("X-Moera", "name=local_0"));
        mvc.perform(get("/profile").header("X-Accept-Moera", "true"))
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
            .andExpect(header().string("X-Moera", "name=local_0"));
        verify(requestContext, never()).getPublic();
    }

    @Test
    void validatesParametersBeforeLookingUpPosting() throws Exception {
        mvc.perform(head("/timeline?before=invalid")).andExpect(status().isBadRequest());
        mvc.perform(head("/post/{id}?before=invalid", postingId)).andExpect(status().isBadRequest());
        mvc.perform(head("/post/invalid")).andExpect(status().isNotFound());
        mvc.perform(head("/post/{id}?comment=invalid", postingId)).andExpect(status().isNotFound());
        mvc.perform(head("/post/{id}?media=invalid", postingId)).andExpect(status().isNotFound());
        verifyNoInteractions(postingRepository);
    }

    @Test
    void publicPostingChecksOnlyAccessAndBuildsVirtualPageUrl() throws Exception {
        when(requestContext.isAutoClient()).thenReturn(true);
        when(postingRepository.findViewAccessData(nodeId, postingId))
            .thenReturn(Optional.of(new PostingViewAccessData(null, Principal.PUBLIC)));
        String url = "/post/" + postingId + "?comment=" + UUID.randomUUID() + "&media=" + UUID.randomUUID();
        var result = mvc.perform(head(url).param("before", "10"))
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
            .andExpect(header().string("X-Moera", "name=local_0 page=" + url))
            .andExpect(header().doesNotExist(HttpHeaders.CONTENT_LENGTH))
            .andExpect(content().contentType("text/html;charset=UTF-8"))
            .andReturn();

        assertNull(result.getModelAndView());
        verify(requestContext, never()).getPublic();
        verify(postingRepository).findViewAccessData(nodeId, postingId);
        verifyNoMoreInteractions(postingRepository);
    }

    @Test
    void publicApplicationPostingIsAccessibleWithoutRenderingItsBodyAsHtml() throws Exception {
        var revision = new EntryRevision();
        revision.setBodyFormat(BodyFormat.APPLICATION.getValue());
        var posting = new Posting();
        posting.setCurrentRevision(revision);
        when(postingRepository.findViewAccessData(nodeId, postingId))
            .thenReturn(Optional.of(new PostingViewAccessData(posting)));
        when(postingRepository.findFullByNodeIdAndId(nodeId, postingId)).thenReturn(Optional.of(posting));

        mvc.perform(head("/post/{id}", postingId)).andExpect(status().isOk());
        verifyNoInteractions(titleBuilder);
        mvc.perform(get("/post/{id}", postingId))
            .andExpect(status().isOk())
            .andExpect(view().name("client"))
            .andExpect(model().attributeDoesNotExist("posting"));
    }

    private static List<PostingViewAccessData> hiddenPostings() {
        return List.of(
            new PostingViewAccessData(null, Principal.PRIVATE),
            new PostingViewAccessData(UUID.randomUUID(), Principal.PUBLIC)
        );
    }

    @ParameterizedTest
    @NullSource
    @MethodSource("hiddenPostings")
    void hidesMissingPrivateAndMediaPostings(PostingViewAccessData access) throws Exception {
        when(requestContext.isAutoClient()).thenReturn(true);
        when(postingRepository.findViewAccessData(nodeId, postingId)).thenReturn(Optional.ofNullable(access));
        mvc.perform(head("/post/{id}", postingId)).andExpect(status().isNotFound());
    }

    @Test
    void getRedirectsToClientBeforeLookingUpPosting() throws Exception {
        when(requestContext.isAutoClient()).thenReturn(true);
        mvc.perform(get("/post/{id}", postingId))
            .andExpect(redirectedUrl("https://client.example/"))
            .andExpect(header().string("X-Moera", "name=local_0 page=/post/" + postingId));
        verifyNoInteractions(postingRepository);
    }

    @Test
    void headNeverConsumesEmailVerificationToken() throws Exception {
        mvc.perform(head("/moera/profile/verify-email")).andExpect(content().contentType("text/html;charset=UTF-8"));
        mvc.perform(head("/moera/profile/verify-email?token=example"))
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist(HttpHeaders.LOCATION));
        verifyNoInteractions(emailVerificationOperations, titleBuilder);
    }

    @Test
    void htmlErrorsSkipTheErrorTemplate() throws Exception {
        var request = new MockHttpServletRequest("HEAD", "/post/invalid");
        var response = new MockHttpServletResponse();
        var error = new UiErrorViewResolver().resolveErrorView(request, HttpStatus.NOT_FOUND, Map.of());
        error.getView().render(error.getModel(), request, response);
        assertEquals("text/html;charset=UTF-8", response.getContentType());
        assertEquals("", response.getContentAsString());
    }

}
