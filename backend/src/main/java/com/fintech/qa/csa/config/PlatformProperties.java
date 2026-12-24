package com.fintech.qa.csa.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Infrastructure settings (from application.yml / environment variables). Business rules live in {@link PlatformConfig}.
 */
@ConfigurationProperties(prefix = "platform")
public class PlatformProperties {

    private Source source = new Source();
    /** Filesystem path of the business configuration YAML; classpath: prefix allowed. */
    private String configFile;
    private Security security = new Security();
    private Schedule schedule = new Schedule();
    private Ai ai = new Ai();

    public Ai getAi() { return ai; }
    public void setAi(Ai ai) { this.ai = ai; }

    /** AI assistance. Off by default: sending requirement text or masked exception evidence to an external model
     *  must be approved before enabling. The API key is read by the SDK from ANTHROPIC_API_KEY. */
    public static class Ai {
        private boolean enabled = false;
        private String model = "claude-opus-5-5";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
    }

    public Source getSource() { return source; }
    public void setSource(Source source) { this.source = source; }
    public String getConfigFile() { return configFile; }
    public void setConfigFile(String configFile) { this.configFile = configFile; }
    public Security getSecurity() { return security; }
    public void setSecurity(Security security) { this.security = security; }
    public Schedule getSchedule() { return schedule; }
    public void setSchedule(Schedule schedule) { this.schedule = schedule; }

    public static class Source {
        private String uri;
        private String database;
        private String username;
        private String password;
        /** Authentication database for MONGODB_USERNAME (MONGODB_AUTH_SOURCE). */
        private String authSource = "admin";
        /** Demo only: reuse the application MongoClient for the (synthetic) source database. */
        private boolean useApplicationClient = false;
        private int batchSize = 1000;
        private long queryTimeoutMs = 60_000;
        private int maxPoolSize = 10;

        /** PEM CA bundle and client certificate + key (the Java driver ignores tlsCAFile / tlsCertificateKeyFile). */
        private String caFile;
        private String clientCertificateKeyFile;
        public String getCaFile() { return caFile; }
        public void setCaFile(String v) { this.caFile = v; }
        public String getClientCertificateKeyFile() { return clientCertificateKeyFile; }
        public void setClientCertificateKeyFile(String v) { this.clientCertificateKeyFile = v; }
        public String getUri() { return uri; }
        public void setUri(String uri) { this.uri = uri; }
        public String getDatabase() { return database; }
        public void setDatabase(String database) { this.database = database; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public String getAuthSource() { return authSource; }
        public void setAuthSource(String authSource) { this.authSource = authSource; }
        public boolean isUseApplicationClient() { return useApplicationClient; }
        public void setUseApplicationClient(boolean v) { this.useApplicationClient = v; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public long getQueryTimeoutMs() { return queryTimeoutMs; }
        public void setQueryTimeoutMs(long queryTimeoutMs) { this.queryTimeoutMs = queryTimeoutMs; }
        public int getMaxPoolSize() { return maxPoolSize; }
        public void setMaxPoolSize(int maxPoolSize) { this.maxPoolSize = maxPoolSize; }
    }

    public static class User {
        private String username;
        /** Encoded password ({bcrypt}… in production; {noop}… is allowed only in the demo profile). */
        private String password;
        private List<String> roles = new ArrayList<>();

        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public List<String> getRoles() { return roles; }
        public void setRoles(List<String> roles) { this.roles = roles; }
    }

    public static class Security {
        private List<User> users = new ArrayList<>();

        public List<User> getUsers() { return users; }
        public void setUsers(List<User> users) { this.users = users; }
    }

    public static class Schedule {
        /** Spring cron; "-" disables scheduled execution. */
        private String cron = "-";
        /** Business date = today (business timezone) minus this many days. */
        private int businessDateOffsetDays = 1;

        public String getCron() { return cron; }
        public void setCron(String cron) { this.cron = cron; }
        public int getBusinessDateOffsetDays() { return businessDateOffsetDays; }
        public void setBusinessDateOffsetDays(int v) { this.businessDateOffsetDays = v; }
    }
}
