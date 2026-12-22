package org.moera.node.text;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.moera.lib.naming.NodeName;
import org.moera.lib.naming.NodeNameParsingException;
import org.moera.lib.node.types.body.Body;

public class MentionsExtractor {

    private static final Pattern NODE_NAME = Pattern.compile("data-nodename", Pattern.CASE_INSENSITIVE);

    public static Set<String> extract(Body body) {
        String html = body.getText();
        if (html == null || !NODE_NAME.matcher(html).find()) {
            return Collections.emptySet();
        }

        Set<String> names = new HashSet<>();
        HtmlFragment.forEachElement(html, element -> {
            String nodeName = element.attr("data-nodename");
            if (!nodeName.isBlank() && !nodeName.equals(":") && NodeName.isLengthValid(nodeName)) {
                try {
                    names.add(NodeName.expand(nodeName));
                } catch (NodeNameParsingException | IndexOutOfBoundsException ignored) {
                    // A malformed mention must not prevent processing the other mentions in the entry.
                }
            }
        });
        return names;
    }

}
