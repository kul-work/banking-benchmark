package com.example.banking;

import org.springframework.boot.SpringBootVersion;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;


import java.util.Map;
import java.util.LinkedHashMap;

import java.time.Instant;
import java.time.format.DateTimeFormatter;

import org.springframework.stereotype.Component;
import org.springframework.boot.info.BuildProperties;


@Component
@RestController
public class HealthController {

    private final BuildProperties buildProperties;

    public HealthController(BuildProperties buildProperties) {
        this.buildProperties = buildProperties;
    }        

    public String getVersion() {
        return buildProperties.getVersion(); // 0.0.1-SNAPSHOT
    }

    @GetMapping("/health")
    public Map<String, String> health() {

        long millis = System.currentTimeMillis();

        String rfc3339 = DateTimeFormatter.ISO_INSTANT.format(
            Instant.ofEpochMilli(millis)
        );

        Map<String, String> response = new LinkedHashMap<>();
        response.put("status", "healthy");
        response.put("timestamp", rfc3339);
        response.put("version", getVersion());

        return response;
    }
}
