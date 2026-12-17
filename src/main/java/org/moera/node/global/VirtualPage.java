package org.moera.node.global;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface VirtualPage {

    String value() default "";

    /** Allow the interceptor to answer HEAD without running controller validation or choosing a redirect. */
    boolean immediateHead() default false;

}
