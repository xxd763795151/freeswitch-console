package io.github.xxd763795151.fsconsole.system.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标注需要审计的操作。node / target / detail 为 SpEL 表达式，可引用方法参数名（如 "#nodeId"）。
 * 方法内部可通过 {@link AuditContext} 补充或覆盖目标、详情和结果。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {

    /** 操作类型，例如 CALL_HANGUP。 */
    String value();

    String node() default "";

    String target() default "";

    String detail() default "";
}
