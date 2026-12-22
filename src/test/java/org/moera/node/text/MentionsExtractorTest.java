package org.moera.node.text;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.body.Body;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MentionsExtractorTest {

    @Test
    void findsMentionsOnNestedAndUnclosedElementsInTheWholeFragment() {
        var body = new Body();
        body.setText("<div DATA-NODENAME='alice'><span data-nodename='bob&#95;1'>name</span></div>"
            + "<p>text</p>".repeat(10000)
            + "<i data-nodename=':'></i><em data-nodename='alice_0'></em><strong data-nodename='eve'>");
        assertEquals(Set.of("alice_0", "bob_1", "eve_0"), MentionsExtractor.extract(body));
    }

    @Test
    void ignoresAttributeNamesInRawTextCommentsAndEscapedMarkup() {
        var body = new Body();
        body.setText("""
            <script>let value = '<a data-nodename="one">'</script>
            <!-- <span data-nodename="two"> -->
            &lt;a data-nodename='three'&gt;
            <p title="data-nodename='four'">data-nodename</p>
            """);
        assertTrue(MentionsExtractor.extract(body).isEmpty());
    }

}
