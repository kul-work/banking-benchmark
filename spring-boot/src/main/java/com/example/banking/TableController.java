package com.example.banking;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class TableController {

    private final SchemaRepository schema;

    public TableController(SchemaRepository schema) {
        this.schema = schema;
    }

    @GetMapping("/tables")
    public List<String> tables() {
        return schema.findPublicTableNames();
    }
}