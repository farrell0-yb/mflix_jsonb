package com.mongodb.samplemflix.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Reads the database target for the current HTTP request.
 *
 * <p>The value is stored as a servlet request attribute by
 * {@link DataTargetFilter} from the {@code X-Data-Target} header sent
 * by the client. Service methods call {@link #isYugabyteDB()} to decide
 * whether to execute MongoDB or YugabyteDB code.
 *
 * <p>Defaults to {@code "mongodb"} when no header is present.
 *
 * <p>This is a plain singleton component that reads from the current
 * request's attributes, avoiding all request-scope lifecycle issues
 * that arise when filters run before Spring's request scope is active.
 */
@Component
public class DataTargetContext {

    static final String REQUEST_ATTR = "mflix.dataTarget";

    public String getTarget() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            HttpServletRequest request = attrs.getRequest();
            Object value = request.getAttribute(REQUEST_ATTR);
            if (value instanceof String s && !s.isBlank()) {
                return s;
            }
        }
        return "mongodb";
    }

    public void setTarget(String target) {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            attrs.getRequest().setAttribute(REQUEST_ATTR, target);
        }
    }

    public boolean isYugabyteDB() {
        return "yugabytedb".equals(getTarget());
    }
}
