package ua.obs.payroll.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
public class RequestBodyLimit {
    private static final int MAX_BYTES = 1048576;
    @Bean FilterRegistrationBean<OncePerRequestFilter> payrollBodyLimit() {
        FilterRegistrationBean<OncePerRequestFilter> registration = new FilterRegistrationBean<>();
        registration.setOrder(Ordered.LOWEST_PRECEDENCE - 100);
        registration.setFilter(new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                if (!java.util.Set.of("POST","PUT","PATCH").contains(request.getMethod())
                        || request.getContentType()!=null && request.getContentType().startsWith("multipart/form-data")) { chain.doFilter(request, response); return; }
                if (request.getContentLengthLong() > MAX_BYTES) { oversized(response); return; }
                byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
                if (body.length > MAX_BYTES) { oversized(response); return; }
                chain.doFilter(new HttpServletRequestWrapper(request) {
                    @Override public ServletInputStream getInputStream() {
                        ByteArrayInputStream data = new ByteArrayInputStream(body);
                        return new ServletInputStream() {
                            @Override public int read() { return data.read(); }
                            @Override public int read(byte[] bytes, int offset, int length) { return data.read(bytes, offset, length); }
                            @Override public boolean isFinished() { return data.available() == 0; }
                            @Override public boolean isReady() { return true; }
                            @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
                        };
                    }
                }, response);
            }
        });
        return registration;
    }
    private static void oversized(HttpServletResponse response) throws IOException {
        response.setStatus(413); response.setContentType("application/json"); response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"code\":\"REQUEST_TOO_LARGE\"}");
    }
}
