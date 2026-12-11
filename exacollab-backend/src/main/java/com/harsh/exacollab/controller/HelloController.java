package com.harsh.exacollab.controller;

import com.harsh.exacollab.dto.HelloRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@Profile("!prod & !production")
@ConditionalOnExpression(
        "'${app.dev.endpoints-enabled:false}'.equalsIgnoreCase('true') "
        + "&& !'${app.security.production-mode:false}'.equalsIgnoreCase('true') "
        + "&& !'${app.security.require-https:false}'.equalsIgnoreCase('true')"
)
public class HelloController {

    private static String normalizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Developer";
        }
        String trimmed = raw.trim();
        return trimmed.length() > 50 ? trimmed.substring(0, 50) : trimmed;
    }

    @GetMapping("/api/hello")
    public Map<String, String> hello(
            @RequestParam(defaultValue = "Developer") String name) {
        return Map.of(
                "message", "Hello, " + normalizeName(name) + "!"
        );
    }

    @PostMapping("/api/hello")
    public ResponseEntity<Map<String, String>> receiveData(
            @RequestBody(required = false) HelloRequest request) {
        String name = normalizeName(request != null ? request.getName() : null);
        return ResponseEntity.ok(
                Map.of(
                        "message", "POST request received successfully",
                        "greeting", "Hello, " + name + "!"
                )
        );
    }
}
