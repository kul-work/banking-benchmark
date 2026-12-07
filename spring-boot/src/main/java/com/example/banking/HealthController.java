package com.example.banking;

import org.springframework.boot.SpringBootVersion;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.LinkedHashMap;

import java.time.Instant;
import java.time.format.DateTimeFormatter;

@RestController
public class HealthController {

    @GetMapping("/health")
    public Map<String, String> health() {

        long millis = System.currentTimeMillis();

        String rfc3339 = DateTimeFormatter.ISO_INSTANT.format(
            Instant.ofEpochMilli(millis)
        );

        Map<String, String> response = new LinkedHashMap<>();
        response.put("status", "healthy");
        response.put("timestamp", rfc3339);

        return response;
    }
}
