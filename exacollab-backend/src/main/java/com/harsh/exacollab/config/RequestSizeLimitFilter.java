package com.harsh.exacollab.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Enforces a hard maximum request body byte size across REST endpoints before JSON deserialization.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestSizeLimitFilter extends OncePerRequestFilter {

    private final long maxRequestBytes;
    private final long maxDrawingRequestBytes;

    public RequestSizeLimitFilter(
            @Value("${app.limits.max-request-bytes:2097152}") long maxRequestBytes,
            @Value("${app.drawing.max-request-bytes:1310720}") long maxDrawingRequestBytes) {
        this.maxRequestBytes = Math.max(1024L, maxRequestBytes);
        this.maxDrawingRequestBytes = Math.max(1024L, maxDrawingRequestBytes);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        long effectiveLimit = resolveLimit(request);
        long contentLength = request.getContentLengthLong();
        if (contentLength > effectiveLimit) {
            writePayloadTooLarge(response, effectiveLimit);
            return;
        }

        BoundedBodyRequestWrapper wrappedRequest = new BoundedBodyRequestWrapper(request, effectiveLimit);
        try {
            filterChain.doFilter(wrappedRequest, response);
        } catch (ServletException ex) {
            if (containsRequestTooLarge(ex)) {
                writePayloadTooLarge(response, effectiveLimit);
                return;
            }
            throw ex;
        }
    }

    private long resolveLimit(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path != null && path.startsWith("/api/drawings")) {
            return Math.min(maxRequestBytes, maxDrawingRequestBytes);
        }
        return maxRequestBytes;
    }

    private static boolean containsRequestTooLarge(Throwable err) {
        Throwable cursor = err;
        int depth = 0;
        while (cursor != null && depth < 12) {
            if (cursor instanceof RequestBodyTooLargeException) {
                return true;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    private static void writePayloadTooLarge(HttpServletResponse response, long limitBytes) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(413);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"Request body exceeds maximum allowed size of " + limitBytes + " bytes\"}");
    }

    public static class RequestBodyTooLargeException extends IOException {
        public RequestBodyTooLargeException(long maxBytes) {
            super("Request body exceeds maximum allowed size of " + maxBytes + " bytes");
        }
    }

    private static final class BoundedBodyRequestWrapper extends HttpServletRequestWrapper {
        private final long maxBytes;

        private BoundedBodyRequestWrapper(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            ServletInputStream delegate = super.getInputStream();
            return new ServletInputStream() {
                private long bytesRead = 0;

                private void incrementAndCheck(long count) throws IOException {
                    if (count > 0) {
                        bytesRead += count;
                        if (bytesRead > maxBytes) {
                            throw new RequestBodyTooLargeException(maxBytes);
                        }
                    }
                }

                @Override
                public int read() throws IOException {
                    int b = delegate.read();
                    if (b != -1) {
                        incrementAndCheck(1);
                    }
                    return b;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    int n = delegate.read(b, off, len);
                    if (n > 0) {
                        incrementAndCheck(n);
                    }
                    return n;
                }

                @Override
                public boolean isFinished() {
                    return delegate.isFinished();
                }

                @Override
                public boolean isReady() {
                    return delegate.isReady();
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    delegate.setReadListener(readListener);
                }
            };
        }
    }
}

