package com.fintech.qa.csa.candsapi;

import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Read-only lookup of accounting entries for C&S transactions, in the accounting database of the active environment.
 * <p>
 * Collection and field names are the ones found in that database (touaccounting on UAT): every {@code ae<NNN>} collection
 * (and its {@code _arch} copy) holds accounting entries of class {@code com.toucan.model.AccountingHelper}; field
 * {@code ae001} carries the transaction RRN, {@code ae018} the entry description (as on the Accounting Entry screen),
 * {@code ae010} DEBIT / CREDIT, {@code ae019} the business line, {@code ae006}/{@code ae007} amounts ({@code v}, {@code c})
 * and {@code ae008} the posting time. Nothing is written.
 */
@Component
public class AccountingLookup {

    private static final Pattern ENTRY_COLLECTION = Pattern.compile("ae\\d{3}(_arch)?");
    private static final int CHUNK = 500;

    private final ReadOnlyMongoGateway gateway;
    private final String database;

    public AccountingLookup(ReadOnlyMongoGateway gateway, @Value("${platform.accounting.database:touaccounting}") String database) {
        this.gateway = gateway;
        this.database = database;
    }

    public record Entry(String rrn, String description, String side, String line, String amount, String currency,
                        Date postedAt, String collection) {
        Map<String, Object> view() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("description", description);
            m.put("side", side);
            m.put("line", line);
            m.put("amount", amount);
            m.put("currency", currency);
            m.put("postedAt", postedAt == null ? null : postedAt.toInstant().toString());
            m.put("collection", collection);
            return m;
        }
    }

    public record Result(Map<String, List<Entry>> byRrn, int collectionsScanned, long ms, String database) {
    }

    public boolean available() {
        return gateway.isConfigured();
    }

    public String database() {
        return database;
    }

    /** Accounting entries per RRN for the given RRNs; the {@code _arch} collections are searched only when asked. */
    public Result entriesFor(Collection<String> rrns, boolean includeArchives) {
        long start = System.currentTimeMillis();
        Map<String, List<Entry>> out = new LinkedHashMap<>();
        List<String> keys = rrns.stream().filter(r -> r != null && !r.isBlank()).distinct().toList();
        if (keys.isEmpty()) return new Result(out, 0, 0, database);
        List<String> collections = gateway.listCollectionNames(database).stream()
                .filter(n -> ENTRY_COLLECTION.matcher(n).matches())
                .filter(n -> includeArchives || !n.endsWith("_arch")).sorted().toList();
        int scanned = 0;
        for (String c : collections) {
            String qualified = database + ReadOnlyMongoGateway.DB_SEPARATOR + c;
            if (gateway.estimatedCount(qualified) == 0) continue;
            scanned++;
            for (int i = 0; i < keys.size(); i += CHUNK) {
                List<String> chunk = keys.subList(i, Math.min(keys.size(), i + CHUNK));
                for (Document d : gateway.find(qualified, new Document("ae001", new Document("$in", chunk)), 10_000)) {
                    Document amount = d.get("ae006", Document.class);
                    if (amount == null) amount = d.get("ae007", Document.class);
                    Entry e = new Entry(d.getString("ae001"), str(d.get("ae018")), str(d.get("ae010")), str(d.get("ae019")),
                            amount == null ? null : str(amount.get("v")), amount == null ? null : str(amount.get("c")),
                            d.get("ae008") instanceof Date t ? t : null, c);
                    out.computeIfAbsent(e.rrn(), k -> new ArrayList<>()).add(e);
                }
            }
        }
        return new Result(out, scanned, System.currentTimeMillis() - start, database);
    }

    /**
     * Every accounting entry posted (ae008) in [from, to), from every non-empty entry collection; {@code _arch}
     * collections only when asked. At most {@code limit} entries per collection.
     */
    public Result postedBetween(Date from, Date to, boolean includeArchives, int limit) {
        long start = System.currentTimeMillis();
        Map<String, List<Entry>> out = new LinkedHashMap<>();
        List<String> collections = gateway.listCollectionNames(database).stream()
                .filter(n -> ENTRY_COLLECTION.matcher(n).matches())
                .filter(n -> includeArchives || !n.endsWith("_arch")).sorted().toList();
        int scanned = 0;
        Document filter = new Document("ae008", new Document("$gte", from).append("$lt", to));
        for (String c : collections) {
            String qualified = database + ReadOnlyMongoGateway.DB_SEPARATOR + c;
            if (gateway.estimatedCount(qualified) == 0) continue;
            scanned++;
            for (Document d : gateway.find(qualified, filter, limit)) {
                Entry e = entry(d, c);
                out.computeIfAbsent(e.rrn() == null ? "" : e.rrn(), k -> new ArrayList<>()).add(e);
            }
        }
        return new Result(out, scanned, System.currentTimeMillis() - start, database);
    }

    private static Entry entry(Document d, String collection) {
        Document amount = d.get("ae006", Document.class);
        if (amount == null) amount = d.get("ae007", Document.class);
        return new Entry(str(d.get("ae001")), str(d.get("ae018")), str(d.get("ae010")), str(d.get("ae019")),
                amount == null ? null : str(amount.get("v")), amount == null ? null : str(amount.get("c")),
                d.get("ae008") instanceof Date t ? t : null, collection);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
