package io.github.xxd763795151.fsconsole.system.audit;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Aspect
@Component
public class AuditAspect {

    private final AuditService auditService;
    private final ExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer names = new DefaultParameterNameDiscoverer();
    private final Map<String, Expression> expressions = new ConcurrentHashMap<>();

    public AuditAspect(AuditService auditService) {
        this.auditService = auditService;
    }

    @Around("@annotation(audited)")
    public Object around(ProceedingJoinPoint pjp, Audited audited) throws Throwable {
        MethodSignature signature = (MethodSignature) pjp.getSignature();
        MethodBasedEvaluationContext ctx = new MethodBasedEvaluationContext(
                pjp.getTarget(), signature.getMethod(), pjp.getArgs(), names);
        AuditContext.Entry entry = AuditContext.begin();
        long start = System.nanoTime();
        boolean success = false;
        boolean skip = false;
        String error = null;
        try {
            Object result = pjp.proceed();
            success = true;
            return result;
        } catch (BizException e) {
            if (e.getCode() == CommandAuthorizer.CONFIRM_REQUIRED) {
                // 待用户二次确认，尚未执行，不记审计
                skip = true;
                throw e;
            }
            error = e.getMessage();
            throw e;
        } catch (Throwable t) {
            error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            throw t;
        } finally {
            if (skip) {
                AuditContext.end();
            } else {
                long durationMs = (System.nanoTime() - start) / 1_000_000;
                Long nodeId = entry.nodeId != null ? entry.nodeId : asLong(eval(audited.node(), ctx));
                String target = entry.target != null ? entry.target : asString(eval(audited.target(), ctx));
                String detail = entry.detail != null ? entry.detail : asString(eval(audited.detail(), ctx));
                String result = success ? (entry.result != null ? entry.result : "成功") : error;
                AuditContext.end();
                auditService.record(audited.value(), nodeId, target, detail, success, result, durationMs);
            }
        }
    }

    private Object eval(String expression, MethodBasedEvaluationContext ctx) {
        if (expression == null || expression.isEmpty()) {
            return null;
        }
        try {
            return expressions.computeIfAbsent(expression, parser::parseExpression).getValue(ctx);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Long asLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return null;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
