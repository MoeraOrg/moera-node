package org.moera.node.model.event;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.moera.lib.node.types.AvatarImage;
import org.moera.lib.node.types.ReadLaterInfo;
import org.moera.lib.node.types.Scope;
import org.moera.lib.node.types.StoryInfo;
import org.moera.lib.node.types.StorySummaryData;
import org.moera.lib.node.types.StoryType;
import org.moera.lib.node.types.principal.AccessCheckers;
import org.moera.lib.node.types.principal.Principal;
import org.moera.lib.util.LogUtil;
import org.moera.node.media.DirectServeOperations;
import org.moera.node.data.EntryType;
import org.moera.node.data.Story;
import org.moera.node.event.EventSubscriber;
import org.moera.node.model.StoryInfoUtil;
import org.moera.node.util.Util;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class StoryEvent extends Event {

    private String id;
    private StoryType storyType;
    private String feedName;
    private long publishedAt;
    private boolean pinned;
    private long moment;
    private String postingId;
    private String commentId;
    private Boolean viewed;
    private Boolean read;
    private Boolean satisfied;
    private Boolean enableReminders;
    private ReadLaterInfo readLater;
    private String summaryNodeName;
    private String summaryFullName;
    private String summarySourceUri;
    private AvatarImage summaryAvatar;
    private String summary;
    private StorySummaryData summaryData;
    private String remoteNodeName;
    private String remoteFullName;
    private String remoteSourceUri;
    private Long remoteStoryMoment;
    private String remotePostingId;
    private String remoteCommentId;
    private List<String> externalSourceUri;
    private Map<String, Principal> operations;

    protected StoryEvent(EventType type) {
        super(type, Scope.VIEW_FEEDS);
    }

    protected StoryEvent(EventType type, Story story, boolean isAdmin, DirectServeOperations directServe) {
        super(
            type,
            Scope.VIEW_FEEDS,
            isAdmin ? Principal.ADMIN : story.viewPrincipalFilter().a().andNot(Principal.ADMIN)
        );
        StoryInfo storyInfo = StoryInfoUtil.build(story, AccessCheckers.ADMIN, st -> null, directServe);
        id = story.getId().toString();
        storyType = story.getStoryType();
        feedName = story.getFeedName();
        publishedAt = Util.toEpochSecond(story.getPublishedAt());
        pinned = story.isPinned();
        moment = story.getMoment();
        postingId = story.getEntry() != null && story.getEntry().getEntryType() == EntryType.POSTING
            ? story.getEntry().getId().toString()
            : storyInfo.getPostingId();
        commentId = storyInfo.getCommentId();
        if (isAdmin) {
            viewed = story.isViewed();
            read = story.isRead();
            satisfied = story.isSatisfied();
            enableReminders = storyInfo.getEnableReminders();
            readLater = storyInfo.getReadLater();
        }
        remoteNodeName = storyInfo.getRemoteNodeName();
        remoteFullName = storyInfo.getRemoteFullName();
        remoteSourceUri = storyInfo.getRemoteSourceUri();
        remoteStoryMoment = storyInfo.getRemoteStoryMoment();
        remotePostingId = storyInfo.getRemotePostingId();
        remoteCommentId = storyInfo.getRemoteCommentId();
        externalSourceUri = storyInfo.getExternalSourceUri();
        summaryNodeName = storyInfo.getSummaryNodeName();
        summaryFullName = storyInfo.getSummaryFullName();
        summarySourceUri = storyInfo.getSummarySourceUri();
        summaryAvatar = storyInfo.getSummaryAvatar();
        summaryData = storyInfo.getSummaryData();
        summary = storyInfo.getSummary();
        operations = new HashMap<>();
        operations.put("view", story.getViewPrincipal());
        operations.put("edit", Principal.ADMIN);
        operations.put("delete", Principal.ADMIN);
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public StoryType getStoryType() {
        return storyType;
    }

    public void setStoryType(StoryType storyType) {
        this.storyType = storyType;
    }

    public String getFeedName() {
        return feedName;
    }

    public void setFeedName(String feedName) {
        this.feedName = feedName;
    }

    public long getPublishedAt() {
        return publishedAt;
    }

    public void setPublishedAt(long publishedAt) {
        this.publishedAt = publishedAt;
    }

    public boolean isPinned() {
        return pinned;
    }

    public void setPinned(boolean pinned) {
        this.pinned = pinned;
    }

    public long getMoment() {
        return moment;
    }

    public void setMoment(long moment) {
        this.moment = moment;
    }

    public String getPostingId() {
        return postingId;
    }

    public void setPostingId(String postingId) {
        this.postingId = postingId;
    }

    public String getCommentId() {
        return commentId;
    }

    public void setCommentId(String commentId) {
        this.commentId = commentId;
    }

    public Boolean getViewed() {
        return viewed;
    }

    public void setViewed(Boolean viewed) {
        this.viewed = viewed;
    }

    public Boolean getRead() {
        return read;
    }

    public void setRead(Boolean read) {
        this.read = read;
    }

    public Boolean getSatisfied() {
        return satisfied;
    }

    public void setSatisfied(Boolean satisfied) {
        this.satisfied = satisfied;
    }

    public Boolean getEnableReminders() {
        return enableReminders;
    }

    public void setEnableReminders(Boolean enableReminders) {
        this.enableReminders = enableReminders;
    }

    public ReadLaterInfo getReadLater() {
        return readLater;
    }

    public void setReadLater(ReadLaterInfo readLater) {
        this.readLater = readLater;
    }

    public String getSummaryNodeName() {
        return summaryNodeName;
    }

    public void setSummaryNodeName(String summaryNodeName) {
        this.summaryNodeName = summaryNodeName;
    }

    public String getSummaryFullName() {
        return summaryFullName;
    }

    public void setSummaryFullName(String summaryFullName) {
        this.summaryFullName = summaryFullName;
    }

    public String getSummarySourceUri() {
        return summarySourceUri;
    }

    public void setSummarySourceUri(String summarySourceUri) {
        this.summarySourceUri = summarySourceUri;
    }

    public AvatarImage getSummaryAvatar() {
        return summaryAvatar;
    }

    public void setSummaryAvatar(AvatarImage summaryAvatar) {
        this.summaryAvatar = summaryAvatar;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public StorySummaryData getSummaryData() {
        return summaryData;
    }

    public void setSummaryData(StorySummaryData summaryData) {
        this.summaryData = summaryData;
    }

    public String getRemoteNodeName() {
        return remoteNodeName;
    }

    public void setRemoteNodeName(String remoteNodeName) {
        this.remoteNodeName = remoteNodeName;
    }

    public String getRemoteFullName() {
        return remoteFullName;
    }

    public void setRemoteFullName(String remoteFullName) {
        this.remoteFullName = remoteFullName;
    }

    public String getRemoteSourceUri() {
        return remoteSourceUri;
    }

    public void setRemoteSourceUri(String remoteSourceUri) {
        this.remoteSourceUri = remoteSourceUri;
    }

    public Long getRemoteStoryMoment() {
        return remoteStoryMoment;
    }

    public void setRemoteStoryMoment(Long remoteStoryMoment) {
        this.remoteStoryMoment = remoteStoryMoment;
    }

    public String getRemotePostingId() {
        return remotePostingId;
    }

    public void setRemotePostingId(String remotePostingId) {
        this.remotePostingId = remotePostingId;
    }

    public String getRemoteCommentId() {
        return remoteCommentId;
    }

    public void setRemoteCommentId(String remoteCommentId) {
        this.remoteCommentId = remoteCommentId;
    }

    public List<String> getExternalSourceUri() {
        return externalSourceUri;
    }

    public void setExternalSourceUri(List<String> externalSourceUri) {
        this.externalSourceUri = externalSourceUri;
    }

    public Map<String, Principal> getOperations() {
        return operations;
    }

    public void setOperations(Map<String, Principal> operations) {
        this.operations = operations;
    }

    @Override
    public void protect(EventSubscriber eventSubscriber) {
        if (!eventSubscriber.isAdmin(Scope.VIEW_CONTENT)) {
            externalSourceUri = null;
        }
    }

    @Override
    public void logParameters(List<LogParameter> parameters) {
        super.logParameters(parameters);
        parameters.add(new LogParameter("storyType", LogUtil.format(storyType.toString())));
        parameters.add(new LogParameter("feedName", LogUtil.format(feedName)));
        parameters.add(new LogParameter("pinned", LogUtil.format(pinned)));
        parameters.add(new LogParameter("moment", LogUtil.format(moment)));
        parameters.add(new LogParameter("postingId", LogUtil.format(postingId)));
        parameters.add(new LogParameter("commentId", LogUtil.format(commentId)));
        parameters.add(new LogParameter("viewed", LogUtil.format(viewed)));
        parameters.add(new LogParameter("read", LogUtil.format(read)));
        parameters.add(new LogParameter("satisfied", LogUtil.format(satisfied)));
        parameters.add(new LogParameter("summary", LogUtil.format(summary)));
        parameters.add(new LogParameter("remoteNodeName", LogUtil.format(remoteNodeName)));
        parameters.add(new LogParameter("remoteSourceUri", LogUtil.format(remoteSourceUri)));
        parameters.add(new LogParameter("remoteStoryMoment", LogUtil.format(remoteStoryMoment)));
        parameters.add(new LogParameter("remotePostingId", LogUtil.format(remotePostingId)));
        parameters.add(new LogParameter("remoteCommentId", LogUtil.format(remoteCommentId)));
    }

}
