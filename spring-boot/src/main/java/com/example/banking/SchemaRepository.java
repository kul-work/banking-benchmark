package com.example.banking;

import com.example.banking.accounts.Account;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

// Spring Data requires every repository to be anchored to an entity;
// Account is the anchor, the query itself reads the catalog schema.
public interface SchemaRepository extends Repository<Account, UUID> {

    @Query(value = """
            SELECT table_name
            FROM information_schema.tables
            WHERE table_schema = 'public'
              AND table_type = 'BASE TABLE'
            ORDER BY table_name
            """, nativeQuery = true)
    List<String> findPublicTableNames();
}
