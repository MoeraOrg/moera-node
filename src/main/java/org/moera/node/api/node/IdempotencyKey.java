package org.moera.node.api.node;

import java.util.regex.Pattern;

import org.moera.lib.node.types.validate.ValidationUtil;
import org.springframework.http.HttpHeaders;

public class IdempotencyKey {

    public static final String HEADER = "Idempotency-Key";

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~-]{1,128}");

    public static String parse(HttpHeaders headers) {
        var values = headers.get(HEADER);
        if (values == null) {
            return null;
        }
        ValidationUtil.assertion(
            values.size() == 1 && TOKEN.matcher(values.getFirst()).matches(),
            "idempotency-key.invalid"
        );
        return values.getFirst();
    }

}
