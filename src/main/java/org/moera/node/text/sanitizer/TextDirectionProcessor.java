package org.moera.node.text.sanitizer;

import java.util.ArrayList;
import java.util.List;

import org.owasp.html.HtmlStreamEventReceiver;
import org.owasp.html.HtmlStreamEventReceiverWrapper;

class TextDirectionProcessor extends HtmlStreamEventReceiverWrapper {

    private int listDepth;

    TextDirectionProcessor(HtmlStreamEventReceiver underlying) {
        super(underlying);
    }

    @Override
    public void openTag(String elementName, List<String> attrs) {
        switch (elementName) {
            case "p", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "figcaption", "summary" ->
                super.openTag(elementName, withDirection(attrs, "auto"));
            case "pre" -> super.openTag(elementName, withDirection(attrs, "ltr"));
            case "ol", "ul" -> {
                super.openTag(elementName, withDirection(attrs, listDepth == 0 ? "auto" : null));
                listDepth++;
            }
            default -> super.openTag(elementName, attrs);
        }
    }

    @Override
    public void closeTag(String elementName) {
        if (elementName.equals("ol") || elementName.equals("ul")) {
            listDepth--;
        }
        super.closeTag(elementName);
    }

    static List<String> withDirection(List<String> attrs, String direction) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < attrs.size(); i += 2) {
            if (!attrs.get(i).equalsIgnoreCase("dir")) {
                result.add(attrs.get(i));
                result.add(attrs.get(i + 1));
            }
        }
        if (direction != null) {
            result.add("dir");
            result.add(direction);
        }
        return result;
    }

}
