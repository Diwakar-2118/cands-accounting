package com.fintech.qa.csa.modules.scheme;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Loads scheme specification rules from JSON files. */
public class SpecCatalog {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public static class SpecFile {
        public String scheme;
        public String document;
        public String version;
        public String note;
        public List<SpecRule> rules = new ArrayList<>();
    }

    public record LoadIssue(String file, String ruleId, String problem) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final List<SpecRule> rules = new ArrayList<>();
    private final List<LoadIssue> issues = new ArrayList<>();
    private final List<String> files = new ArrayList<>();

    public static SpecCatalog load(String directory) {
        SpecCatalog c = new SpecCatalog();
        if (directory == null || directory.isBlank()) {
            return c;
        }
        Path dir = Path.of(directory);
        if (!Files.isDirectory(dir)) {
            c.issues.add(new LoadIssue(directory, null, "specs directory does not exist"));
            return c;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.json")) {
            for (Path p : ds) {
                try (InputStream in = Files.newInputStream(p)) {
                    c.add(p.getFileName().toString(), JSON.readValue(in, SpecFile.class));
                } catch (IOException e) {
                    c.issues.add(new LoadIssue(p.getFileName().toString(), null, "unreadable: " + e.getMessage()));
                }
            }
        } catch (IOException e) {
            c.issues.add(new LoadIssue(directory, null, e.getMessage()));
        }
        return c;
    }

    public void add(String fileName, SpecFile f) {
        files.add(fileName);
        for (SpecRule r : f.rules) {
            if (r.scheme == null) r.scheme = f.scheme;
            if (r.source != null && r.source.document == null) r.source.document = f.document;
            if (r.source != null && r.source.version == null) r.source.version = f.version;
            String problem = r.definitionProblem();
            if (problem != null) {
                issues.add(new LoadIssue(fileName, r.id, problem));
                r.status = SpecRule.Status.NEEDS_CLARIFICATION;
                if (r.description == null) r.description = "Incomplete definition: " + problem;
            }
            rules.add(r);
        }
    }

    public List<SpecRule> rules() {
        return rules;
    }

    public List<LoadIssue> issues() {
        return issues;
    }

    public List<String> files() {
        return files;
    }

    public List<SpecRule> forScheme(String scheme) {
        return rules.stream().filter(r -> scheme.equalsIgnoreCase(r.scheme)).toList();
    }
}
