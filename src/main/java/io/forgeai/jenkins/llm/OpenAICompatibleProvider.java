package io.forgeai.jenkins.llm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import hudson.Extension;
import hudson.util.Secret;
import io.forgeai.jenkins.config.ForgeAIGlobalConfiguration;
import okhttp3.*;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

import java.io.IOException;

/**
 * OpenAI-compatible provider. Works with OpenAI, Azure OpenAI, LM Studio, vLLM, LocalAI, and any
 * server exposing the /v1/chat/completions endpoint.
 */
public class OpenAICompatibleProvider extends LLMProvider {

    private static final long serialVersionUID = 1L;
    private static final String DEFAULT_ENDPOINT = "https://api.openai.com/";
    private static final MediaType JSON_MEDIA = MediaType.get("application/json; charset=utf-8");
    private static final Gson GSON = new Gson();
    private static final int MAX_RETRIES = 2;

    private boolean jsonResponseFormat;

    @DataBoundConstructor
    public OpenAICompatibleProvider() {
        this.endpoint = DEFAULT_ENDPOINT;
        this.modelId = "gpt-4o";
    }

    /** Whether analysis requests ask for {@code response_format: json_object}. */
    public boolean isJsonResponseFormat() { return jsonResponseFormat; }
    @DataBoundSetter public void setJsonResponseFormat(boolean v) { this.jsonResponseFormat = v; }

    @Override
    public String complete(String systemPrompt, String userPrompt, int maxTokens) throws LLMException {
        return complete(systemPrompt, userPrompt, maxTokens, jsonResponseFormat);
    }

    private String complete(String systemPrompt, String userPrompt, int maxTokens, boolean jsonMode) throws LLMException {
        ForgeAIGlobalConfiguration cfg = ForgeAIGlobalConfiguration.get();
        Secret apiKey = Secret.fromString(resolveApiKey());
        String ep = (endpoint == null || endpoint.isBlank()) ? DEFAULT_ENDPOINT
                : (endpoint.endsWith("/") ? endpoint : endpoint + "/");

        OkHttpClient client = httpClient(cfg.getTimeoutSeconds(), cfg.getTimeoutSeconds() * 2L);

        JsonObject body = new JsonObject();
        body.addProperty("model", modelId);
        body.addProperty("max_tokens", maxTokens);
        body.addProperty("temperature", cfg.getTemperature());
        if (jsonMode) {
            // Guarantees syntactically valid JSON. Not every compatible server accepts it, so it is opt-in.
            JsonObject format = new JsonObject();
            format.addProperty("type", "json_object");
            body.add("response_format", format);
        }

        JsonArray messages = new JsonArray();
        JsonObject sysMsg = new JsonObject();
        sysMsg.addProperty("role", "system");
        sysMsg.addProperty("content", systemPrompt);
        messages.add(sysMsg);
        JsonObject userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        userMsg.addProperty("content", userPrompt);
        messages.add(userMsg);
        body.add("messages", messages);

        Request.Builder reqBuilder = new Request.Builder()
                .url(ep + "v1/chat/completions")
                .post(RequestBody.create(body.toString(), JSON_MEDIA))
                .addHeader("Content-Type", "application/json");

        String apiKeyPlain = Secret.toString(apiKey);
        if (apiKeyPlain != null && !apiKeyPlain.isBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer " + apiKeyPlain);
        }

        Request request = reqBuilder.build();
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try (Response response = client.newCall(request).execute()) {
                String responseBody = readBody(response);
                int code = response.code();
                if (code == 429 || (code >= 500 && code <= 599)) {
                    if (attempt == MAX_RETRIES) {
                        throw new LLMException("API returned HTTP " + code + " after " + (MAX_RETRIES + 1) + " attempts: " + abbreviate(responseBody), code, displayName());
                    }
                    long waitMs = retryWaitMillis(response.header("Retry-After"), attempt);
                    try { Thread.sleep(waitMs); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new LLMException("Interrupted during retry backoff", ie, displayName());
                    }
                    continue;
                }
                if (!response.isSuccessful()) {
                    throw new LLMException("API returned " + describeFailure(response, responseBody), code, displayName());
                }
                try {
                    JsonObject json = GSON.fromJson(responseBody, JsonObject.class);
                    return json.getAsJsonArray("choices").get(0).getAsJsonObject()
                            .getAsJsonObject("message").get("content").getAsString();
                } catch (RuntimeException e) {
                    // e.g. an HTML page from a gateway or login portal answering with HTTP 200
                    throw new LLMException("API returned a response that is not a chat completion: "
                            + abbreviate(responseBody), code, displayName());
                }
            } catch (IOException e) {
                throw new LLMException("Network error: " + e.getMessage(), e, displayName());
            }
        }
        throw new LLMException("Retry exhausted without result", 0, displayName());
    }

    @Override
    public boolean healthCheck() {
        try {
            // Never in JSON mode: OpenAI rejects it unless the prompt itself asks for JSON
            complete("You are a health-check bot.", "Reply OK", 10, false);
            return true;
        } catch (LLMException e) {
            return false;
        }
    }

    @Override
    public String displayName() { return "OpenAI-Compatible (" + modelId + ")"; }

    @Extension
    @Symbol("openai")
    public static class DescriptorImpl extends LLMProviderDescriptor {

        @Override
        public String getDisplayName() { return "OpenAI / OpenAI-Compatible (LM Studio, vLLM, LocalAI)"; }

        @POST
        public hudson.util.FormValidation doTestConnection(
                @QueryParameter String endpoint,
                @QueryParameter String modelId,
                @QueryParameter String apiKeyCredentialId) {
            jenkins.model.Jenkins.get().checkPermission(jenkins.model.Jenkins.ADMINISTER);
            try {
                OpenAICompatibleProvider p = new OpenAICompatibleProvider();
                p.setEndpoint(endpoint);
                p.setModelId(modelId);
                p.setApiKeyCredentialId(apiKeyCredentialId);
                return p.healthCheck()
                        ? hudson.util.FormValidation.ok("Connection successful — endpoint reachable.")
                        : hudson.util.FormValidation.error("Health-check failed. Verify endpoint, API key, and model.");
            } catch (Exception e) {
                return hudson.util.FormValidation.error("Connection test failed: " + e.getMessage());
            }
        }
    }
}
