package com.locallife.common.controller;

import com.locallife.common.api.R;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/health")
@RequiredArgsConstructor
public class HealthController {

    private final DataSource dataSource;

    @GetMapping
    public R<Map<String, Object>> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("service", "locallife-server");
        try (Connection c = dataSource.getConnection()) {
            m.put("db", c.isValid(2) ? "UP" : "DOWN");
        } catch (Exception e) {
            m.put("db", "DOWN");
        }
        return R.ok(m);
    }
}