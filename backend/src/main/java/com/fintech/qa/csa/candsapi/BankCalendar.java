package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bank days from cands/bank-holidays.yml: weekly offs, the 2nd / 4th Saturday rule and the listed holidays. */
public final class BankCalendar {

    public static class Holiday {
        public LocalDate date;
        public String name;
    }

    public static class Config {
        public List<DayOfWeek> weeklyOff = new ArrayList<>();
        public List<Integer> offSaturdays = new ArrayList<>();
        public List<Holiday> holidays = new ArrayList<>();
    }

    private final Config config;
    private final Map<LocalDate, String> holidays = new LinkedHashMap<>();

    BankCalendar(Config config) {
        this.config = config;
        for (Holiday h : config.holidays) if (h.date != null) holidays.put(h.date, h.name == null ? "Bank holiday" : h.name);
    }

    static BankCalendar load() {
        ClassPathResource r = new ClassPathResource("cands/bank-holidays.yml");
        try (InputStream in = r.getInputStream()) {
            return new BankCalendar(new ObjectMapper(new YAMLFactory()).registerModule(new JavaTimeModule())
                    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true).readValue(in, Config.class));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read " + r.getPath() + ": " + e.getMessage(), e);
        }
    }

    /** Why the day is not a bank day, or null for a bank day. */
    public String closed(LocalDate d) {
        if (holidays.containsKey(d)) return holidays.get(d);
        if (config.weeklyOff.contains(d.getDayOfWeek())) return "Weekly off (" + d.getDayOfWeek().toString().charAt(0)
                + d.getDayOfWeek().toString().substring(1).toLowerCase() + ")";
        if (d.getDayOfWeek() == DayOfWeek.SATURDAY) {
            int nth = (d.getDayOfMonth() - 1) / 7 + 1;
            if (config.offSaturdays.contains(nth)) return nth + (nth == 2 ? "nd" : nth == 4 ? "th" : nth == 1 ? "st" : nth == 3 ? "rd" : "th") + " Saturday";
        }
        return null;
    }

    public boolean bankDay(LocalDate d) {
        return closed(d) == null;
    }
}
