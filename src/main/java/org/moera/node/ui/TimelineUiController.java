package org.moera.node.ui;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.transaction.Transactional;

import com.github.jknack.handlebars.springmvc.HandlebarsViewResolver;
import org.moera.lib.UniversalLocation;
import org.moera.lib.node.types.AvatarImage;
import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.PrivateMediaFileInfo;
import org.moera.lib.node.types.StoryInfo;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.principal.AccessCheckers;
import org.moera.lib.util.LogUtil;
import org.moera.node.api.naming.NamingCache;
import org.moera.node.data.Comment;
import org.moera.node.data.CommentRepository;
import org.moera.node.data.Entry;
import org.moera.node.data.Feed;
import org.moera.node.data.Posting;
import org.moera.node.data.PostingViewAccessData;
import org.moera.node.data.PostingRepository;
import org.moera.node.data.PublicPage;
import org.moera.node.data.PublicPageRepository;
import org.moera.node.data.Story;
import org.moera.node.data.StoryRepository;
import org.moera.node.global.PageNotFoundException;
import org.moera.node.global.RequestContext;
import org.moera.node.global.UiController;
import org.moera.node.global.VirtualPage;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.media.LocalRemoteMediaInfo;
import org.moera.node.media.MediaUtil;
import org.moera.node.media.MimeUtil;
import org.moera.node.model.AvatarImageUtil;
import org.moera.node.model.CommentInfoUtil;
import org.moera.node.model.CommentUiInfo;
import org.moera.node.model.PostingInfoUtil;
import org.moera.node.model.StoryInfoUtil;
import org.moera.node.operations.publicpages.CommentPublicPageOperations;
import org.moera.node.operations.EntryOperations;
import org.moera.node.operations.publicpages.TimelinePublicPageOperations;
import org.moera.node.util.Util;
import org.moera.node.util.VirtualPageHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.ui.Model;
import org.springframework.util.ObjectUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

@UiController
public class TimelineUiController {

    private static final Logger log = LoggerFactory.getLogger(TimelineUiController.class);

    @Inject
    private DirectServeOperations directServeOperations;

    @Inject
    private RequestContext requestContext;

    @Inject
    private TitleBuilder titleBuilder;

    @Inject
    private PublicPageRepository publicPageRepository;

    @Inject
    private StoryRepository storyRepository;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private CommentRepository commentRepository;

    @Inject
    private EntryOperations entryOperations;

    @Inject
    private TimelinePublicPageOperations timelinePublicPageOperations;

    @Inject
    private CommentPublicPageOperations commentPublicPageOperations;

    @Inject
    private NamingCache namingCache;

    @RequestMapping(method = RequestMethod.HEAD, path = "/timeline", produces = "text/html")
    @VirtualPage
    public void headTimeline(@RequestParam(required = false) Long before, HttpServletResponse response) {
        response.setContentType(HandlebarsViewResolver.DEFAULT_CONTENT_TYPE);
    }

    @GetMapping(path = "/timeline", produces = "text/html")
    @VirtualPage
    @Transactional
    public String timeline(@RequestParam(required = false) Long before, Model model) {
        log.info("UI /timeline (before = {})", LogUtil.format(before));

        String canonicalUrl = "/timeline" + (before != null ? "?before=" + before : "");

        before = before != null ? before : Long.MAX_VALUE;
        List<StoryInfo> stories = Collections.emptyList();
        PublicPage publicPage = publicPageRepository.findContaining(requestContext.nodeId(), before);
        if (publicPage != null) {
            var foundStories = storyRepository.findInRange(
                requestContext.nodeId(), Feed.TIMELINE, publicPage.getAfterMoment(), publicPage.getBeforeMoment()
            )
                .stream()
                .filter(t -> t.getEntry() != null)
                .filter(t -> t.getEntry().isMessage())
                .filter(t -> AccessCheckers.PUBLIC.isPrincipal(t.viewPrincipalFilter(), Scope.VIEW_CONTENT))
                .filter(t -> t.getEntry().getViewCompound().isPublic())
                .toList();
            var mediaAttachments = entryOperations.prepareMediaAttachments(
                foundStories.stream().map(Story::getEntry).map(Entry::getCurrentRevision).toList()
            );
            stories = foundStories.stream()
                .map(s -> StoryInfoUtil.build(
                    s,
                    AccessCheckers.PUBLIC,
                    t -> PostingInfoUtil.buildForUi(
                        t.getEntry(), mediaAttachments, directServeOperations
                    ),
                    directServeOperations
                ))
                .sorted(Comparator.comparing(StoryInfo::getMoment).reversed())
                .toList();
        }

        model.addAttribute("pageTitle", titleBuilder.build("Timeline"));
        model.addAttribute("menuIndex", "timeline");
        model.addAttribute("canonicalUrl", canonicalUrl);
        model.addAttribute("anchor", "m" + before);
        model.addAttribute("stories", stories);
        model.addAttribute("pagination", timelinePublicPageOperations.createPagination(publicPage));

        model.addAttribute("ogUrl", requestContext.getSiteUrl());

        model.addAttribute("noIndex", true);

        return "timeline";
    }

    private record PostingLocation(UUID postingId, UUID commentId, UUID mediaId, String canonicalUrl) {
    }

    private PostingLocation postingLocation(String id, String commentId, String mediaId, HttpServletResponse response) {
        UUID postingId = Util.uuid(id).orElseThrow(PageNotFoundException::new);
        UUID commentUuid = Util.uuidOrNull(commentId, PageNotFoundException::new);
        UUID mediaUuid = Util.uuidOrNull(mediaId, PageNotFoundException::new);
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/post/" + postingId);
        if (commentUuid != null) {
            builder = builder.queryParam("comment", commentUuid);
        }
        String canonicalUrl = builder.build().toUriString();
        if (mediaUuid != null) {
            builder = builder.queryParam("media", mediaUuid);
        }
        VirtualPageHeader.put(response, requestContext.nodeName(), builder.build().toUriString());
        return new PostingLocation(postingId, commentUuid, mediaUuid, canonicalUrl);
    }

    @RequestMapping(method = RequestMethod.HEAD, path = "/post/{id}", produces = "text/html")
    public ResponseEntity<Void> headPosting(
        @PathVariable String id,
        @RequestParam(required = false) Long before,
        @RequestParam(name = "comment", required = false) String commentId,
        @RequestParam(name = "media", required = false) String mediaId,
        HttpServletResponse response
    ) {
        PostingLocation location = postingLocation(id, commentId, mediaId, response);
        if (postingRepository.findViewAccessData(requestContext.nodeId(), location.postingId())
            .filter(PostingViewAccessData::isPublic).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, HandlebarsViewResolver.DEFAULT_CONTENT_TYPE).build();
    }

    @GetMapping(path = "/post/{id}", produces = "text/html")
    @Transactional
    public String posting(
        @PathVariable String id,
        @RequestParam(required = false) Long before,
        @RequestParam(name = "comment", required = false) String commentId,
        @RequestParam(name = "media", required = false) String mediaId,
        HttpServletResponse response,
        Model model
    ) {
        PostingLocation location = postingLocation(id, commentId, mediaId, response);
        if (requestContext.isAutoClient()) {
            return "redirect:" + requestContext.getRedirectorUrl();
        }

        log.info(
            "UI /post/{id} (id = {}, before = {}, comment = {}, media = {})",
            LogUtil.format(id), LogUtil.format(before), LogUtil.format(commentId), LogUtil.format(mediaId)
        );

        UUID postingId = location.postingId();
        UUID commentUuid = location.commentId();
        Posting posting = postingRepository.findFullByNodeIdAndId(requestContext.nodeId(), postingId).orElse(null);
        if (
            posting == null
            || posting.getCurrentRevision() == null
            || !new PostingViewAccessData(posting).isPublic()
        ) {
            throw new PageNotFoundException();
        }
        if (BodyFormat.APPLICATION.getValue().equals(posting.getCurrentRevision().getBodyFormat())) {
            model.addAttribute("pageTitle", titleBuilder.build("Posting"));
            return "client";
        }
        List<Story> stories = storyRepository.findByEntryId(requestContext.nodeId(), postingId);

        model.addAttribute("pageTitle", titleBuilder.build(posting.getCurrentRevision().getHeading()));
        model.addAttribute("menuIndex", "timeline");
        model.addAttribute(
            "posting",
            PostingInfoUtil.buildForUi(
                posting, stories, entryOperations, directServeOperations
            )
        );
        model.addAttribute("canonicalUrl", location.canonicalUrl());
        model.addAttribute("openComments", commentUuid != null || before != null);
        model.addAttribute("openMediaPostingId", postingId.toString());
        model.addAttribute("openMediaCommentId", Objects.toString(commentUuid, null));
        model.addAttribute("openMediaId", Objects.toString(location.mediaId(), null));

        Comment comment = commentUuid != null && posting.isOriginal()
            ? commentRepository.findFullByNodeIdAndId(requestContext.nodeId(), commentUuid).orElse(null)
            : null;
        if (posting.isOriginal()) {
            if (posting.getViewCommentsCompound().isPublic()) {
                before = comment != null ? comment.getMoment() : before;
                before = before != null ? before : Long.MIN_VALUE + 1;
                List<CommentUiInfo> comments = Collections.emptyList();
                PublicPage publicPage = publicPageRepository.findContainingForEntry(
                    requestContext.nodeId(), postingId, before
                );
                if (publicPage != null && posting.getViewCommentsCompound().isPublic()) {
                    var foundComments = commentRepository.findInRange(
                        requestContext.nodeId(), postingId, publicPage.getAfterMoment(), publicPage.getBeforeMoment()
                    )
                        .stream()
                        .filter(Comment::isMessage)
                        .filter(c -> c.getViewCompound().isPublic())
                        .toList();
                    var mediaAttachments = entryOperations.prepareMediaAttachments(
                        foundComments.stream().map(Comment::getCurrentRevision).toList()
                    );
                    comments = foundComments.stream()
                        .map(c -> CommentInfoUtil.buildForUi(
                            c, mediaAttachments, directServeOperations
                        ))
                        .sorted(Comparator.comparing(CommentInfo::getMoment))
                        .collect(Collectors.toList());
                }

                if (commentUuid != null) {
                    model.addAttribute("anchor", "comment-" + commentUuid);
                }
                model.addAttribute("comments", comments);
                model.addAttribute("commentId", Objects.toString(commentId, null));
                model.addAttribute("pagination", commentPublicPageOperations.createPagination(publicPage));
            } else {
                model.addAttribute("comments", Collections.emptyList());
            }
        } else {
            model.addAttribute("noIndex", true);
            model.addAttribute(
                "originalHref",
                entryLocation(posting.getReceiverName(), null, posting.getReceiverEntryId(), null)
            );
            model.addAttribute(
                "commentsHref",
                entryLocation(posting.getReceiverName(), null, posting.getReceiverEntryId(), commentId)
            );
        }

        model.addAttribute(
            "ogUrl",
            entryLocation(requestContext.nodeName(), requestContext.getSiteUrl(), posting.getId(), commentId)
        );
        model.addAttribute("ogType", "article");
        Entry entry = comment != null ? comment : posting;
        String heading = entry.getCurrentRevision().getHeading();
        model.addAttribute("ogTitle", !ObjectUtils.isEmpty(heading) ? heading : "(no title)");
        PrivateMediaFileInfo image = entryOperations.getMediaAttachments(entry.getCurrentRevision(), null)
            .stream()
            .map(LocalRemoteMediaInfo::new)
            .filter(lr -> MimeUtil.isSupportedImageOrVideo(lr.mimeType()))
            .map(LocalRemoteMediaInfo::local) // TODO support remote images
            .findFirst()
            .orElse(null);
        if (image != null) {
            model.addAttribute(
                "ogImage",
                requestContext.getSiteUrl() + MediaUtil.mediaUrl(MediaUtil.privatePath(image, 900, null))
            );
            model.addAttribute("ogImageType", image.getMimeType());
            model.addAttribute("ogImageWidth", image.getWidth());
            model.addAttribute("ogImageHeight", image.getHeight());
        } else if (entry.getOwnerAvatarMediaFile() != null) {
            AvatarImage avatarImage = AvatarImageUtil.build(
                entry.getOwnerAvatarMediaFile(), entry.getOwnerAvatarShape(), directServeOperations
            );
            model.addAttribute("ogImage", requestContext.getSiteUrl() + MediaUtil.mediaUrl(avatarImage.getPath()));
            model.addAttribute("ogImageType", AvatarImageUtil.getMediaFile(avatarImage).getMimeType());
            model.addAttribute("ogImageWidth", avatarImage.getWidth());
            model.addAttribute("ogImageHeight", avatarImage.getHeight());
        }
        String description = entry.getCurrentRevision().getDescription();
        description = !ObjectUtils.isEmpty(description) ? description : entry.getCurrentRevision().getHeading();
        model.addAttribute("ogDescription", description);
        stories.stream()
            .filter(story -> Feed.TIMELINE.equals(story.getFeedName()))
            .map(Story::getPublishedAt)
            .min(Comparator.naturalOrder())
            .ifPresent(publishedAt -> model.addAttribute("ogArticlePublishedTime", publishedAt.toInstant().toString()));
        if (entry.getEditedAt() != null) {
            var editedAt = entry.getReceiverEditedAt() != null ? entry.getReceiverEditedAt() : entry.getEditedAt();
            model.addAttribute("ogArticleModifiedTime", editedAt.toInstant().toString());
        }

        return "posting";
    }

    private String entryLocation(String nodeName, String nodeUrl, Object postingId, Object commentId) {
        nodeUrl = nodeUrl != null ? nodeUrl : namingCache.getFast(nodeName).nodeUri();
        String query = commentId != null ? "?comment=" + commentId : null;
        return UniversalLocation.redirectTo(nodeName, nodeUrl, "/post/" + postingId, query, null);
    }

}
