package com.fintech.qa.csa.audit;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.Map;

/** Append-only audit log in the application database. */
@Service
public class AuditService {

    private static final String COLLECTION = "audit_log";
    private final MongoTemplate app;

    public AuditService(MongoTemplate app) {
        this.app = app;
    }

    public void record(String user, String action, String target, Map<String, ?> details) {
        app.getCollection(COLLECTION).insertOne(new Document("at", new Date())
                .append("user", user == null ? "system" : user)
                .append("action", action)
                .append("target", target)
                .append("details", details == null ? null : new Document(details)));
    }

    public List<Document> recent(int limit) {
        return app.find(new Query().with(Sort.by(Sort.Direction.DESC, "at")).limit(limit), Document.class, COLLECTION);
    }
}
