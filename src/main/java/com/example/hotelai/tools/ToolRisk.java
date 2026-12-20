package com.example.hotelai.tools;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the risk level of an LLM tool. Put it on every {@code @Tool} method.
 *
 * ToolGuard refuses to start the app if a wrapped {@code @Tool} method has no
 * {@code @ToolRisk}, so a new tool cannot reach the model without a risk level.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ToolRisk {
    ToolRiskLevel value();
}
