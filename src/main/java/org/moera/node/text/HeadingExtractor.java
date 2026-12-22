package org.moera.node.text;

import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.apache.commons.io.input.SequenceReader;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeFilter;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.LinkPreview;
import org.moera.node.data.MediaFile;
import org.moera.node.data.MediaFileOwner;
import org.moera.node.data.RemoteMediaFile;
import org.moera.node.media.LocalRemoteMedia;
import org.moera.node.media.MimeUtil;
import org.moera.node.util.Util;
import org.springframework.util.ObjectUtils;

public class HeadingExtractor {

    public static final String EMOJI_PICTURE = Character.toString(0x1f5bc);
    public static final String EMOJI_SCROLL = Character.toString(0x1f4dc);
    public static final String EMOJI_CHAIN = Character.toString(0x1f517);
    public static final String EMOJI_MOVIE = Character.toString(0x1f4fd);
    public static final String EMOJI_FILE = Character.toString(0x1f4c4);

    private static final int HEADING_LENGTH = 80;
    private static final int DESCRIPTION_LENGTH = 200;

    public record Summary(String heading, String description) {
    }

    public static String extractHeading(Body body, List<LocalRemoteMedia> media, boolean collapseQuotations) {
        return extract(body, media, collapseQuotations, false).heading();
    }

    public static Summary extract(Body body, List<LocalRemoteMedia> media, boolean collapseQuotations) {
        return extract(body, media, collapseQuotations, true);
    }

    private static Summary extract(
        Body body, List<LocalRemoteMedia> media, boolean collapseQuotations, boolean withDescription
    ) {
        boolean hasSubject = !ObjectUtils.isEmpty(body.getSubject());
        String heading = Util.ellipsize(body.getSubject(), HEADING_LENGTH);
        if (!withDescription && hasSubject) {
            return new Summary(heading, "");
        }

        int length = (withDescription ? DESCRIPTION_LENGTH : 0) + (hasSubject ? 0 : HEADING_LENGTH);
        Extractor extractor = read(body, length, collapseQuotations);
        if (!hasSubject) {
            String text = extractor == null ? "" : extractor.heading();
            heading = withGalleryText(text, body, media, HEADING_LENGTH);
        }
        if (!withDescription || extractor == null) {
            return new Summary(heading, "");
        }

        int start = hasSubject ? 0 : headingLength(heading);
        String description = withGalleryText(extractor.result.toString(), body, media, DESCRIPTION_LENGTH + start);
        description = start < description.length() - 1 ? description.substring(start) : "";
        if (start != 0 && !description.isEmpty()) {
            description = '…' + description;
        }
        return new Summary(heading, description);
    }

    private static String withGalleryText(String text, Body body, List<LocalRemoteMedia> media, int length) {
        if (text.length() >= length) {
            return text;
        }
        String galleryText = extractGalleryTexts(body, media, length - text.length() - 1);
        if (galleryText.isEmpty()) {
            return text;
        }
        return text.isEmpty() ? galleryText : text + ' ' + galleryText;
    }

    private static int headingLength(String heading) {
        return heading.endsWith("\u2026") ? heading.length() - 1 : heading.length();
    }

    // Feed the same parts as Body.getAllText() to the parser without concatenating the full post.
    private static Extractor read(Body body, int length, boolean collapseQuotations) {
        List<Reader> input = new ArrayList<>();
        append(input, body.getText());
        for (LinkPreview preview : body.getLinkPreviews()) {
            append(input, preview.getTitle());
            append(input, preview.getDescription());
        }
        if (input.isEmpty()) {
            return null;
        }
        var fragment = HtmlFragment.parseUntil(
            new SequenceReader(input),
            body.getText() != null ? body.getText().length() : 0,
            () -> new Extractor(length, collapseQuotations)
        );
        return fragment.filter();
    }

    private static void append(List<Reader> input, String text) {
        if (!ObjectUtils.isEmpty(text)) {
            if (!input.isEmpty()) {
                input.add(new StringReader(" "));
            }
            input.add(new HeadingReader(text));
        }
    }

    private static class Extractor implements NodeFilter {

        private final StringBuilder result = new StringBuilder();
        private int length;
        private final boolean collapseQuotations;
        private String heading;
        private Element ignored;

        Extractor(int length, boolean collapseQuotations) {
            this.length = length;
            this.collapseQuotations = collapseQuotations;
        }

        String heading() {
            return heading != null ? heading : result.toString();
        }

        @Override
        public FilterResult head(Node node, int depth) {
            // At an exact boundary, wait for the next node. A bounded sample might
            // otherwise end inside whitespace that belongs to a longer text node.
            if (result.length() >= length) {
                return FilterResult.STOP;
            }
            if (ignored != null) {
                return FilterResult.CONTINUE;
            }
            String text = null;
            if (node instanceof TextNode textNode) {
                text = textNode.text().trim().replace('\n', ' ').replace("\r", "");
            } else if (node instanceof Element element) {
                switch (element.normalName()) {
                    case "mr-spoiler", "mr-spoiler-block" -> {
                        ignored = element;
                        text = "[" + (element.hasAttr("title") ? element.attr("title") : "spoiler!") + "]";
                    }
                    case "img" -> text = EMOJI_PICTURE;
                    case "blockquote" -> {
                        if (collapseQuotations) {
                            text = EMOJI_SCROLL;
                            ignored = element;
                        }
                    }
                    case "iframe", "object", "video" -> {
                        text = EMOJI_MOVIE;
                        ignored = element;
                    }
                }
            }
            if (!ObjectUtils.isEmpty(text)) {
                if (!result.isEmpty()) {
                    result.append(' ');
                }
                result.append(text, 0, Math.min(text.length(), length + 1 - result.length()));
                // A node ending exactly at the heading limit does not need an ellipsis.
                if (heading == null && result.length() >= HEADING_LENGTH) {
                    heading = Util.ellipsize(result.toString(), HEADING_LENGTH);
                    if (length == HEADING_LENGTH + DESCRIPTION_LENGTH) {
                        length = headingLength(heading) + DESCRIPTION_LENGTH;
                    }
                }
                if (result.length() > length) {
                    Util.ellipsize(result, length);
                    return FilterResult.STOP;
                }
            }
            return FilterResult.CONTINUE;
        }

        @Override
        public FilterResult tail(Node node, int depth) {
            if (node == ignored) {
                ignored = null;
            }
            return FilterResult.CONTINUE;
        }

    }

    private static String extractGalleryTexts(Body body, List<LocalRemoteMedia> media, int len) {
        if (ObjectUtils.isEmpty(media)) {
            return "";
        }

        StringBuilder heading = new StringBuilder();
        boolean hasGallery = false;
        boolean hasVideo = false;
        boolean hasAttachedFiles = false;
        Set<String> linkIds = MediaExtractor.extractMediaFileIds(body.getLinkPreviews());
        for (LocalRemoteMedia localRemoteMedia : media) {
            MediaFileOwner mediaFileOwner = localRemoteMedia.mediaFileOwner();
            MediaFile mediaFile = mediaFileOwner != null ? mediaFileOwner.getMediaFile() : null;
            RemoteMediaFile remoteMediaFile = mediaFile == null ? localRemoteMedia.remoteMediaFile() : null;
            if (mediaFile == null && remoteMediaFile == null) {
                continue;
            }
            String hash = mediaFile != null ? mediaFile.getId() : remoteMediaFile.getHash();
            if (linkIds.contains(hash)) {
                continue;
            }
            String mimeType = mediaFile != null ? mediaFile.getMimeType() : remoteMediaFile.getMimeType();
            String recognizedText = mediaFile != null
                ? mediaFile.getRecognizedText()
                : remoteMediaFile.getRecognizedText();
            String title = mediaFile != null ? mediaFileOwner.getTitle() : remoteMediaFile.getTitle();
            boolean image = MimeUtil.isSupportedImage(mimeType);
            if (image) {
                if (ObjectUtils.isEmpty(recognizedText)) {
                    hasGallery = true;
                    continue;
                }
            } else if (MimeUtil.isSupportedVideo(mimeType)) {
                hasVideo = true;
                continue;
            } else {
                if (ObjectUtils.isEmpty(title)) {
                    hasAttachedFiles = true;
                    continue;
                }
            }
            if (!heading.isEmpty()) {
                heading.append(' ');
            }
            if (image) {
                heading.append(recognizedText);
            } else {
                heading.append(title);
                heading.append('.');
                heading.append(MimeUtil.extension(mimeType));
            }
            if (heading.length() >= len) {
                Util.ellipsize(heading, len);
                break;
            }
        }
        if (heading.length() < len && hasGallery) {
            heading.append(EMOJI_PICTURE);
        }
        if (heading.length() < len && hasVideo) {
            heading.append(EMOJI_MOVIE);
        }
        if (heading.length() < len && hasAttachedFiles) {
            heading.append(EMOJI_FILE);
        }
        return heading.toString();
    }

}
