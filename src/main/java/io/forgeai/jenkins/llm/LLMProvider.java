package io.forgeai.jenkins.llm;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import hudson.DescriptorExtensionList;
import hudson.ExtensionPoint;
import hudson.model.Describable;
import hudson.model.Descriptor;
import hudson.security.ACL;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.okhttp.api.JenkinsOkHttpClient;
import jenkins.model.Jenkins;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.jenkinsci.plugins.plaincredentials.StringCredentials;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

import java.io.IOException;
import java.io.Serializable;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * Extension point for LLM backends. Implement this interface (plus a Descriptor) to add a new
 * provider — even from a separate plugin — without modifying ForgeAI itself.
 */
public abstract class LLMProvider implements ExtensionPoint, Describable<LLMProvider>, Serializable {

    private static final long serialVersionUID = 1L;

    /** Shared base client so all providers reuse one connection pool. */
    private static final OkHttpClient BASE_CLIENT = new OkHttpClient();

    /** Longest part of a provider response quoted in an error message. */
    private static final int MAX_ERROR_BODY_CHARS = 500;

    /** Longest wait between retries. */
    private static final long MAX_RETRY_WAIT_MILLIS = 60_000L;

    /**
     * Largest provider response read into memory. An analysis is a few kilobytes; the limit stops an endpoint
     * that sends far more from exhausting the controller's heap.
     */
    private static final long MAX_RESPONSE_BYTES = 16L * 1024 * 1024;

    protected String endpoint;
    protected String modelId;
    private String apiKeyCredentialId = "";

    public abstract String complete(String systemPrompt, String userPrompt, int maxTokens) throws LLMException;

    public abstract boolean healthCheck();

    public abstract String displayName();

    /**
     * How many analyzer requests this provider handles well at once, used when the global
     * "Parallel LLM requests" setting is left at 0 (automatic).
     */
    public int defaultParallelism() { return 4; }

    /**
     * Builds an HTTP client that honours the Jenkins proxy settings
     * (Manage Jenkins → System → HTTP Proxy Configuration), including no-proxy hosts and proxy credentials.
     */
    protected static OkHttpClient httpClient(long connectTimeoutSeconds, long readTimeoutSeconds) {
        return JenkinsOkHttpClient.newClientBuilder(BASE_CLIENT)
                .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
                // The read timeout restarts with every byte, so a response that trickles in could hold a
                // build forever. This bounds the whole call; no request that works gets near it.
                .callTimeout(connectTimeoutSeconds + 2 * readTimeoutSeconds, TimeUnit.SECONDS)
                // Requests carry the API key in a header, and OkHttp removes only "Authorization" when a
                // redirect changes host. LLM APIs do not redirect, so never follow one to wherever it points.
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    /**
     * Reads the response body, refusing one larger than 16 MiB.
     *
     * @throws IOException when the body cannot be read or is over the limit
     */
    protected static String readBody(Response response) throws IOException {
        ResponseBody body = response.peekBody(MAX_RESPONSE_BYTES + 1);
        if (body.contentLength() > MAX_RESPONSE_BYTES) {
            throw new IOException("the response is larger than " + (MAX_RESPONSE_BYTES >> 20) + " MiB");
        }
        return body.string();
    }

    /**
     * Describes an unsuccessful response for an error message. The body is provider-controlled and the
     * message ends up in the build log, so only its start is quoted.
     */
    protected static String describeFailure(Response response, String body) {
        int code = response.code();
        if (code >= 300 && code < 400) {
            String location = response.header("Location");
            return "HTTP " + code + ": the endpoint redirects" + (location != null ? " to " + location : "")
                    + ". Redirects are not followed; set the endpoint to the final URL.";
        }
        return "HTTP " + code + ": " + abbreviate(body);
    }

    /** The start of a provider response, short enough to quote in the build log. */
    protected static String abbreviate(String body) {
        if (body == null) return "";
        String s = body.strip();
        return s.length() <= MAX_ERROR_BODY_CHARS ? s : s.substring(0, MAX_ERROR_BODY_CHARS) + "... [truncated]";
    }

    /**
     * How long to wait before retrying: what the provider's {@code Retry-After} header asks for, else
     * 1s then 2s, and never more than a minute, whatever the header says.
     */
    protected static long retryWaitMillis(String retryAfterHeader, int attempt) {
        long wait = (1L << attempt) * 1000L;
        if (retryAfterHeader != null) {
            try {
                wait = Long.parseLong(retryAfterHeader.strip()) * 1000L;
            } catch (NumberFormatException ignored) {
                // an HTTP date: keep the backoff
            }
        }
        return Math.max(0L, Math.min(wait, MAX_RETRY_WAIT_MILLIS));
    }

    public String getEndpoint() { return endpoint; }
    @DataBoundSetter public void setEndpoint(String v) { this.endpoint = v; }

    public String getModelId() { return modelId; }
    @DataBoundSetter public void setModelId(String v) { this.modelId = v; }

    public String getApiKeyCredentialId() { return apiKeyCredentialId; }
    @DataBoundSetter public void setApiKeyCredentialId(String v) { this.apiKeyCredentialId = v; }

    protected String resolveApiKey() {
        if (apiKeyCredentialId == null || apiKeyCredentialId.isBlank()) return "";
        StringCredentials cred = CredentialsMatchers.firstOrNull(
                CredentialsProvider.lookupCredentialsInItemGroup(
                        StringCredentials.class, Jenkins.get(), ACL.SYSTEM2,
                        Collections.<DomainRequirement>emptyList()),
                CredentialsMatchers.withId(apiKeyCredentialId));
        return cred != null ? cred.getSecret().getPlainText() : "";
    }

    @Override
    public LLMProviderDescriptor getDescriptor() {
        return (LLMProviderDescriptor) Jenkins.get().getDescriptorOrDie(getClass());
    }

    public static DescriptorExtensionList<LLMProvider, LLMProviderDescriptor> all() {
        return Jenkins.get().getDescriptorList(LLMProvider.class);
    }

    public abstract static class LLMProviderDescriptor extends Descriptor<LLMProvider> {

        @POST
        public ListBoxModel doFillApiKeyCredentialIdItems(@QueryParameter String apiKeyCredentialId) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return new StandardListBoxModel().includeCurrentValue(apiKeyCredentialId);
            }
            return new StandardListBoxModel()
                    .includeEmptyValue()
                    .includeMatchingAs(ACL.SYSTEM2, Jenkins.get(), StringCredentials.class,
                            Collections.<DomainRequirement>emptyList(), CredentialsMatchers.always())
                    .includeCurrentValue(apiKeyCredentialId);
        }

        @POST
        public hudson.util.FormValidation doCheckEndpoint(@QueryParameter String value,
                                                          @QueryParameter String apiKeyCredentialId) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            if (value == null || value.isBlank()) return hudson.util.FormValidation.error("Endpoint is required");
            HttpUrl url = HttpUrl.parse(value.strip());
            if (url == null) return hudson.util.FormValidation.error("Must be a valid http:// or https:// URL");
            boolean sendsKey = apiKeyCredentialId != null && !apiKeyCredentialId.isBlank();
            if (sendsKey && !url.isHttps() && !isLoopback(url.host())) {
                return hudson.util.FormValidation.warning(
                        "This endpoint is not HTTPS, so the API key and the analyzed source are sent unencrypted.");
            }
            return hudson.util.FormValidation.ok();
        }

        private static boolean isLoopback(String host) {
            return "localhost".equalsIgnoreCase(host) || host.endsWith(".localhost")
                    || host.matches("127(\\.\\d{1,3}){3}") || "::1".equals(host);
        }

        @POST
        public hudson.util.FormValidation doCheckModelId(@QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            if (value == null || value.isBlank()) return hudson.util.FormValidation.error("Model ID is required");
            return hudson.util.FormValidation.ok();
        }
    }
}
