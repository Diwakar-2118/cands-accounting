package com.fintech.qa.csa.core;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import org.bson.Document;

/** Reads logical fields from a source document through its category mapping. */
public class RecordView {

    private final Document doc;
    private final CategoryMapping mapping;

    public RecordView(Document doc, CategoryMapping mapping) {
        this.doc = doc;
        this.mapping = mapping;
    }

    public Document doc() {
        return doc;
    }

    public CategoryMapping mapping() {
        return mapping;
    }

    public boolean mapped(String logical) {
        String p = mapping.path(logical);
        return p != null && !p.isBlank();
    }

    public Object raw(String logical) {
        String p = mapping.path(logical);
        return p == null ? null : FieldPaths.get(doc, p);
    }

    public String str(String logical) {
        Object v = raw(logical);
        if (v == null) {
            return null;
        }
        String s = v.toString().trim();
        return s.isEmpty() ? null : s;
    }

    public MoneyValue money(String logical) {
        return MoneyReader.read(raw(logical), mapping.minorUnits);
    }

    public String documentId() {
        return FieldPaths.asString(doc.get(mapping.idField == null ? "_id" : mapping.idField));
    }

    public String collection() {
        return mapping.collection;
    }
}
