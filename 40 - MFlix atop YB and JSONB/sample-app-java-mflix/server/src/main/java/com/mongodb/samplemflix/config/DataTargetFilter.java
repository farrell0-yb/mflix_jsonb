package com.mongodb.samplemflix.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet filter that reads the {@code X-Data-Target} header from every
 * incoming request and stores it as a servlet request attribute.
 *
 * <p>The header is sent by the Next.js client based on the radio-button
 * selection in the navigation bar. Valid values are {@code "mongodb"}
 * (default) and {@code "yugabytedb"}.
 *
 * <p>The attribute is later read by {@link DataTargetContext} which
 * service-layer code accesses via normal dependency injection.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class DataTargetFilter extends OncePerRequestFilter {

    private static final String HEADER_NAME = "X-Data-Target";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        String header = request.getHeader(HEADER_NAME);
        if (header != null && !header.isBlank()) {
            request.setAttribute(DataTargetContext.REQUEST_ATTR, header);
        }

        filterChain.doFilter(request, response);
    }
}
