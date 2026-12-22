package org.moera.node.text;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.LinkPreview;
import org.moera.node.data.EntryRevision;
import org.moera.node.data.MediaFile;
import org.moera.node.data.MediaFileOwner;
import org.moera.node.data.RemoteMediaFile;
import org.moera.node.media.LocalRemoteMedia;

public class HeadingExtractorTest {

    @Test
    void longEntriesDoNotRequireAnAggregateCopyOfTheTextAndPreviews() {
        var body = new Body() {
            @Override
            public String getAllText() {
                throw new AssertionError("A heading must not require a copy of the entire post");
            }
        };
        body.setText("<div><p>" + "a".repeat(80) + "</p><p>" + "b".repeat(210) + "</p>"
            + "<p>More</p>".repeat(10000) + "</div>");
        var link = new LinkPreview();
        link.setTitle("Last link");
        body.setLinkPreviews(List.of(link));
        var revision = new EntryRevision();

        TextConverter.headingToRevision(body, List.of(), false, revision);

        Assertions.assertEquals("a".repeat(80), revision.getHeading());
        Assertions.assertEquals("… " + "b".repeat(199) + "…", revision.getDescription());
        Assertions.assertEquals(revision.getHeading(), HeadingExtractor.extractHeading(body, null, true));
    }

    @Test
    void subjectLeavesTheWholeTextForTheDescriptionIncludingLinkPreviews() {
        var body = new Body();
        body.setSubject("Subject");
        body.setText("Hello &amp; <em>goodbye</em> https://example.org/path.");
        var link = new LinkPreview();
        link.setTitle("Page");
        link.setDescription("Summary");
        body.setLinkPreviews(List.of(link));
        var revision = new EntryRevision();

        TextConverter.headingToRevision(body, List.of(), false, revision);

        Assertions.assertEquals("Subject", revision.getHeading());
        Assertions.assertEquals("Hello & goodbye 🔗. Page Summary", revision.getDescription());
    }

    @Test
    void nestedHiddenContentIsExcludedUntilTheOuterElementEnds() {
        var body = new Body();
        body.setText("""
            Before <blockquote><p>Quoted</p><mr-spoiler>Hidden</mr-spoiler>Still quoted</blockquote>
            <mr-spoiler-block title="Secret"><video></video>Still hidden</mr-spoiler-block>
            <img><object>Fallback</object> After
            """);

        Assertions.assertEquals("Before 📜 [Secret] 🖼 📽 After", HeadingExtractor.extractHeading(body, null, true));
    }

    @Test
    void preservesTextMovedBeforeATableByHtmlErrorRecovery() {
        var body = new Body();
        body.setText("<table><tr><td>first</td></tr>outside<tr><td>last</td></tr></table>");
        Assertions.assertEquals("outside first last", HeadingExtractor.extractHeading(body, null, false));
    }

    @Test
    void replacesUrlsBeforeDecodingEntities() {
        var body = new Body();
        body.setText("https://example.org/abc&copy; 👋");
        Assertions.assertEquals("🔗; 👋", HeadingExtractor.extractHeading(body, null, false));
    }

    @Test
    void preservesTheDescriptionLimitAfterAnEllipsisInTheOriginalHeading() {
        var body = new Body();
        body.setText("<p>" + "a".repeat(79) + "…</p><p>" + "b".repeat(300) + "</p>");

        var summary = HeadingExtractor.extract(body, null, false);
        Assertions.assertEquals("a".repeat(79) + "…", summary.heading());
        Assertions.assertEquals("…… " + "b".repeat(198) + "…", summary.description());
    }

    @Test
    void aLongSpaceInsideOneTextNodeDoesNotHideTheEllipsis() {
        var body = new Body();
        body.setText("<p>" + "a".repeat(280) + " ".repeat(16000) + "last</p>");

        var summary = HeadingExtractor.extract(body, null, false);
        Assertions.assertEquals("…" + "a".repeat(200) + "…", summary.description());
    }

    @Test
    void collapsesNewlinesInCdata() {
        var body = new Body();
        body.setText("<svg><![CDATA[hello\nworld]]></svg>");
        Assertions.assertEquals("hello world", HeadingExtractor.extractHeading(body, null, false));
    }

    @Test
    void recognizedTextIsTakenFromRemoteMedia() {
        RemoteMediaFile remoteMediaFile = new RemoteMediaFile();
        remoteMediaFile.setMimeType("image/jpeg");
        remoteMediaFile.setRecognizedText("recognized remote text");

        String heading = HeadingExtractor.extractHeading(
            new Body(), List.of(new LocalRemoteMedia(null, remoteMediaFile)), false
        );

        Assertions.assertEquals("recognized remote text", heading);
    }

    @Test
    void localMediaTakesPrecedenceOverRemoteMedia() {
        MediaFile mediaFile = new MediaFile();
        mediaFile.setId("local-hash");
        mediaFile.setMimeType("image/jpeg");
        MediaFileOwner mediaFileOwner = new MediaFileOwner();
        mediaFileOwner.setId(UUID.randomUUID());
        mediaFileOwner.setMediaFile(mediaFile);

        RemoteMediaFile remoteMediaFile = new RemoteMediaFile();
        remoteMediaFile.setMimeType("image/jpeg");
        remoteMediaFile.setRecognizedText("recognized remote text");

        String heading = HeadingExtractor.extractHeading(
            new Body(), List.of(new LocalRemoteMedia(mediaFileOwner, remoteMediaFile)), false
        );

        Assertions.assertEquals(HeadingExtractor.EMOJI_PICTURE, heading);
    }

}
