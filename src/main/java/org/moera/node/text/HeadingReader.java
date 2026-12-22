package org.moera.node.text;

import java.io.Reader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Replace URLs before HTML entity decoding without rewriting the full post.
class HeadingReader extends Reader {

    private static final String LINK = HeadingExtractor.EMOJI_CHAIN;
    private static final Pattern URL = Pattern.compile(
        "https?://[-a-zA-Z0-9@:%._+~#=]{1,256}\\.[a-zA-Z0-9]{1,6}"
            + "\\b(?:[-a-zA-Z0-9()!@:%_+,.;~#?&/=]*[-a-zA-Z0-9@:%_+~#&/=])?",
        Pattern.CASE_INSENSITIVE
    );

    private final String text;
    private final Matcher url;
    private int position;
    private int linkPosition = LINK.length();

    HeadingReader(String text) {
        this.text = text;
        url = URL.matcher(text);
    }

    @Override
    public int read(char[] buffer, int offset, int length) {
        int count = 0;
        while (count < length) {
            if (linkPosition < LINK.length()) {
                buffer[offset + count++] = LINK.charAt(linkPosition++);
            } else if (position == text.length()) {
                break;
            } else {
                char c = text.charAt(position);
                if ((c == 'h' || c == 'H') && url.region(position, text.length()).lookingAt()) {
                    position = url.end();
                    linkPosition = 0;
                } else {
                    buffer[offset + count++] = c;
                    position++;
                }
            }
        }
        return count == 0 && length != 0 ? -1 : count;
    }

    @Override
    public void close() {
    }

}
