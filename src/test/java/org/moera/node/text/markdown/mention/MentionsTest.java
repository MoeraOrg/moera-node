package org.moera.node.text.markdown.mention;

import java.util.List;

import com.vladsch.flexmark.html.HtmlRenderer;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.test.util.TestUtils;
import com.vladsch.flexmark.util.data.DataHolder;
import com.vladsch.flexmark.util.data.MutableDataSet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.moera.node.text.markdown.spoiler.SpoilerExtension;

class MentionsTest {

    private static final DataHolder OPTIONS = new MutableDataSet()
            .set(TestUtils.NO_FILE_EOL, false)
            .set(Parser.EXTENSIONS, List.of(MentionsExtension.create(), SpoilerExtension.create()));
    private static final Parser PARSER = Parser.builder(OPTIONS).build();
    private static final HtmlRenderer RENDERER = HtmlRenderer.builder(OPTIONS).build();

    private static final String SIMPLE_MENTION = "<a href=\"https://moera.page/@simple-username/~/\""
        + " data-nodename=\"simple-username_0\">@simple-username</a>";

    @ParameterizedTest
    @CsvSource({
        "@simple-username, " + SIMPLE_MENTION,
        "not so@simple-username, not so@simple-username",
        "not so \\@simple-username, not so @simple-username",
        "not so @simple-username after all, not so " + SIMPLE_MENTION + " after all",
        "||not so||@simple-username after all, <mr-spoiler>not so</mr-spoiler>" + SIMPLE_MENTION + " after all",
        "very @-!!.weird**UsErNamEE-- indeed, very <a href=\"https://moera.page/@-!!.weird**UsErNamEE--/~/\""
            + " data-nodename=\"-!!.weird**UsErNamEE--_0\">@-!!.weird**UsErNamEE--</a> indeed",
        "mention just @username., mention just <a href=\"https://moera.page/@username/~/\""
            + " data-nodename=\"username_0\">@username</a>.",
        "only one generation of @username_123., only one generation of <a href=\"https://moera.page/@username_123/~/\""
            + " data-nodename=\"username_123\">@username_123</a>."
    })
    void rendersMentionsInContext(String input, String expected) {
        Assertions.assertEquals("<p>" + expected + "</p>\n", RENDERER.render(PARSER.parse(input)));
    }

}
