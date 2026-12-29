package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fintech.qa.csa.core.Masking;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Works out what the coded fields of a C&S collection (e.g. toucands.cs001) mean, from data only: the same transactions
 * are read from the C&S API (named fields) and from the collection (coded fields) by id, and each named field is paired
 * with the coded fields holding the same value. Returns field names and match rates only – never values.
 */
@Service
public class FieldMatchService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final CandsApiService api;
    private final ReadOnlyMongoGateway gateway;

    public FieldMatchService(CandsApiService api, ReadOnlyMongoGateway gateway) {
        this.api = api;
        this.gateway = gateway;
    }

    public Map<String, Object> match(String database, String collection, LocalDate from, LocalDate to, int limit) {
        if (!database.matches("[A-Za-z0-9_-]{1,64}") || !collection.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Invalid name");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, JsonNode> byRrn = api.byRrn(from, to);
        if (byRrn == null) {
            out.put("state", "LOADING");
            out.put("message", "C&S transactions for these dates are still loading – call again in a moment");
            return out;
        }
        String coll = database + ReadOnlyMongoGateway.DB_SEPARATOR + collection;
        int compared = 0, notFound = 0;
        // named field -> coded path -> [equal, comparable]
        Map<String, Map<String, int[]>> score = new LinkedHashMap<>();
        Map<String, Integer> namedSeen = new HashMap<>();
        for (JsonNode row : byRrn.values()) {
            if (compared >= limit) break;
            String id = row.path("id").asText("");
            int colon = id.indexOf(':');                 // the C&S API id is "<collection>:<_id>", e.g. cs001:6b23…
            if (colon > 0) {
                if (!id.substring(0, colon).equals(collection)) continue;
                id = id.substring(colon + 1);
            }
            if (!id.matches("[0-9a-fA-F]{24}")) continue;
            List<Document> docs = gateway.find(coll, new Document("_id", new ObjectId(id)), 1);
            if (docs.isEmpty()) docs = gateway.find(coll, new Document("_id", id), 1);
            if (docs.isEmpty()) {
                notFound++;
                continue;
            }
            compared++;
            Map<String, String> coded = new LinkedHashMap<>();
            flatten("", docs.get(0), coded, 0);
            Map<String, String> named = new LinkedHashMap<>();
            row.fields().forEachRemaining(e -> {
                if (e.getValue().isObject()) e.getValue().fields().forEachRemaining(x -> put(named, e.getKey() + "." + x.getKey(), x.getValue()));
                else put(named, e.getKey(), e.getValue());
            });
            for (var n : named.entrySet()) {
                if (n.getKey().equals("id")) continue;
                namedSeen.merge(n.getKey(), 1, Integer::sum);
                Map<String, int[]> s = score.computeIfAbsent(n.getKey(), k -> new LinkedHashMap<>());
                for (var c : coded.entrySet()) {
                    int[] v = s.computeIfAbsent(c.getKey(), k -> new int[2]);
                    v[1]++;
                    if (same(n.getValue(), c.getValue())) v[0]++;
                }
            }
        }
        List<Map<String, Object>> fields = new ArrayList<>();
        for (var e : score.entrySet()) {
            int seen = namedSeen.getOrDefault(e.getKey(), 0);
            List<Map<String, Object>> best = new ArrayList<>();
            e.getValue().entrySet().stream()
                    .filter(c -> c.getValue()[0] > 0 && seen > 0 && c.getValue()[0] >= 0.9 * seen)
                    .sorted((a, b) -> Integer.compare(b.getValue()[0], a.getValue()[0]))
                    .limit(4)
                    .forEach(c -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("codedField", c.getKey());
                        m.put("matched", c.getValue()[0]);
                        m.put("of", seen);
                        best.add(m);
                    });
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("apiField", e.getKey());
            f.put("rows", seen);
            f.put("candidates", best);
            fields.add(f);
        }
        out.put("state", "READY");
        out.put("collection", coll);
        out.put("compared", compared);
        out.put("notFoundById", notFound);
        out.put("fields", fields);
        return out;
    }

    private static void put(Map<String, String> m, String k, JsonNode v) {
        if (v == null || v.isNull() || v.isContainerNode()) return;
        String s = v.asText();
        if (!s.isBlank()) m.put(k, s.trim());
    }

    private static void flatten(String prefix, Object v, Map<String, String> out, int depth) {
        if (v instanceof Document d) {
            if (depth > 3) return;
            d.forEach((k, x) -> {
                if (Masking.isSensitiveKey(k)) return;
                flatten(prefix.isEmpty() ? k : prefix + "." + k, x, out, depth + 1);
            });
        } else if (v instanceof Date dt) {
            out.put(prefix, LOCAL.format(dt.toInstant().atZone(IST)));
        } else if (v != null && !(v instanceof List)) {
            String s = String.valueOf(v).trim();
            if (!s.isBlank()) out.put(prefix, s);
        }
    }

    /** Equal text, equal numbers (443.00 = 443), or the same local date-time to the second. */
    static boolean same(String a, String b) {
        if (a.equalsIgnoreCase(b)) return true;
        if (a.length() >= 19 && b.length() >= 19 && a.charAt(10) == 'T' && b.charAt(10) == 'T') {
            return a.substring(0, 19).equals(b.substring(0, 19));
        }
        try {
            return new BigDecimal(a).compareTo(new BigDecimal(b)) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
