package com.fintech.qa.csa.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.fintech.qa.csa.config.PlatformProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.stream.Collectors;

/**
 * Thin wrapper over the Anthropic Java SDK. Advisory only: its output is labelled AI-generated, is never written to
 * business systems and never overrides a deterministic validation result. Disabled unless platform.ai.enabled=true.
 * Credentials are resolved by the SDK (ANTHROPIC_API_KEY or an `ant auth login` profile) – never stored here.
 */
@Component
public class ClaudeAssistant {

    private static final Logger log = LoggerFactory.getLogger(ClaudeAssistant.class);

    private final PlatformProperties.Ai cfg;
    private volatile AnthropicClient client;
    private volatile String initError;

    public record Reply(boolean ok, String text, String error, String model) {
    }

    public ClaudeAssistant(PlatformProperties props) {
        this.cfg = props.getAi();
    }

    public boolean enabled() {
        return cfg.isEnabled();
    }

    public String model() {
        return cfg.getModel();
    }

    public String status() {
        if (!cfg.isEnabled()) return "DISABLED (set PLATFORM_AI_ENABLED=true after approval)";
        return initError == null ? "ENABLED" : "ERROR: " + initError;
    }

    private AnthropicClient client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    try {
                        client = AnthropicOkHttpClient.fromEnv();
                        initError = null;
                    } catch (RuntimeException e) {
                        initError = e.getClass().getSimpleName() + ": " + e.getMessage();
                        throw e;
                    }
                }
            }
        }
        return client;
    }

    public Reply complete(String system, String user) {
        if (!cfg.isEnabled()) {
            return new Reply(false, null, "AI assistance is disabled", cfg.getModel());
        }
        try {
            MessageCreateParams params = MessageCreateParams.builder()
                    .model(cfg.getModel())
                    .maxTokens(16000L)
                    .system(system)
                    .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.HIGH).build())
                    .addUserMessage(user)
                    .build();
            Message response = client().messages().create(params);
            if (response.stopReason().filter(StopReason.REFUSAL::equals).isPresent()) {
                return new Reply(false, null, "The model declined this request", cfg.getModel());
            }
            String text = response.content().stream()
                    .flatMap(b -> b.text().stream())
                    .map(t -> t.text())
                    .collect(Collectors.joining("\n"));
            return new Reply(true, text, null, cfg.getModel());
        } catch (AnthropicServiceException e) {
            log.warn("AI request failed: status={} type={}", e.statusCode(), e.errorType().orElse(null));
            return new Reply(false, null, "AI request failed (HTTP " + e.statusCode() + ")", cfg.getModel());
        } catch (RuntimeException e) {
            log.warn("AI request failed: {}", e.getClass().getSimpleName());
            return new Reply(false, null, "AI request failed: " + e.getClass().getSimpleName(), cfg.getModel());
        }
    }
}
