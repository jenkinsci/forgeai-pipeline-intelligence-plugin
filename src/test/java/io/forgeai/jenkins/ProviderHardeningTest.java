package io.forgeai.jenkins;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hudson.util.FormValidation;
import io.forgeai.jenkins.llm.AnthropicProvider;
import io.forgeai.jenkins.llm.LLMException;
import io.forgeai.jenkins.llm.LLMProvider;
import io.forgeai.jenkins.llm.OllamaProvider;
import io.forgeai.jenkins.llm.OpenAICompatibleProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * How the providers treat an endpoint that misbehaves: they do not follow redirects (the request carries
 * the API key), quote only the start of an error body, and report a non-API response as a readable error.
 */
@WithJenkins
class ProviderHardeningTest {

    private HttpServer server;
    private String base;
    private final List<String> followed = new CopyOnWriteArrayList<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private JenkinsRule j;

    @BeforeEach
    void startServer(JenkinsRule rule) throws IOException {
        j = rule;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", base + "/elsewhere" + exchange.getRequestURI().getPath());
            respond(exchange, 307, "");
        });
        server.createContext("/elsewhere", exchange -> {
            followed.add(exchange.getRequestURI().getPath());
            respond(exchange, 200, "{\"choices\":[{\"message\":{\"content\":\"followed\"}}],"
                    + "\"content\":[{\"type\":\"text\",\"text\":\"followed\"}],\"response\":\"followed\"}");
        });
        server.createContext("/echo", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}],"
                    + "\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],\"response\":\"ok\"}");
        });
        server.createContext("/huge", exchange -> respond(exchange, 200, "x".repeat(17 * 1024 * 1024)));
        server.createContext("/verbose", exchange -> respond(exchange, 400, "x".repeat(5_000)));
        server.createContext("/html", exchange -> respond(exchange, 200, "<html><body>Sign in</body></html>"));
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void redirectsAreNotFollowed() {
        for (LLMProvider p : providers("/redirect/")) {
            LLMException e = assertThrows(LLMException.class, () -> p.complete("system", "user", 10));
            assertTrue(e.getMessage().contains("Redirects are not followed"), e.getMessage());
        }
        assertTrue(followed.isEmpty(), "a request that carries the API key must not be sent on to a redirect target");
    }

    @Test
    void errorResponsesAreQuotedOnlyInPart() {
        for (LLMProvider p : providers("/verbose/")) {
            LLMException e = assertThrows(LLMException.class, () -> p.complete("system", "user", 10));
            assertTrue(e.getMessage().contains("HTTP 400"), e.getMessage());
            assertTrue(e.getMessage().endsWith("[truncated]"), "the 5,000-character body is cut");
            assertTrue(e.getMessage().length() < 700, "length was " + e.getMessage().length());
        }
    }

    @Test
    void aSuccessfulResponseThatIsNotAnApiResultIsAReadableError() {
        for (LLMProvider p : providers("/html/")) {
            LLMException e = assertThrows(LLMException.class, () -> p.complete("system", "user", 10));
            assertTrue(e.getMessage().contains("returned a response that is not a"), e.getMessage());
        }
    }

    @Test
    void ollamaIsAskedForJson() throws Exception {
        OllamaProvider p = new OllamaProvider();
        p.setEndpoint(base + "/echo/");

        assertEquals("ok", p.complete("system", "user", 10));
        assertTrue(requests.get(0).contains("\"format\":\"json\""), requests.get(0));
    }

    @Test
    void openAiIsAskedForJsonOnlyWhenTurnedOn() throws Exception {
        OpenAICompatibleProvider p = new OpenAICompatibleProvider();
        p.setEndpoint(base + "/echo/");

        assertEquals("ok", p.complete("system", "user", 10));
        assertFalse(requests.get(0).contains("response_format"), "off by default: not every server accepts it");

        p.setJsonResponseFormat(true);
        assertEquals("ok", p.complete("system", "user", 10));
        assertTrue(requests.get(1).contains("\"response_format\":{\"type\":\"json_object\"}"), requests.get(1));

        assertTrue(p.healthCheck());
        assertFalse(requests.get(2).contains("response_format"),
                "the connection test does not ask for JSON, which OpenAI would reject for this prompt");
    }

    @Test
    void aResponseOverTheSizeLimitIsRefused() {
        OpenAICompatibleProvider p = new OpenAICompatibleProvider();
        p.setEndpoint(base + "/huge/");

        LLMException e = assertThrows(LLMException.class, () -> p.complete("system", "user", 10));
        assertTrue(e.getMessage().contains("larger than 16 MiB"), e.getMessage());
    }

    @Test
    void endpointCheckWarnsWhenAnApiKeyWouldTravelUnencrypted() {
        OpenAICompatibleProvider.DescriptorImpl d =
                j.jenkins.getDescriptorByType(OpenAICompatibleProvider.DescriptorImpl.class);

        assertEquals(FormValidation.Kind.WARNING, d.doCheckEndpoint("http://llm.example.com/", "openai-key").kind);
        assertEquals(FormValidation.Kind.OK, d.doCheckEndpoint("https://llm.example.com/", "openai-key").kind);
        assertEquals(FormValidation.Kind.OK, d.doCheckEndpoint("http://localhost:1234/", "openai-key").kind);
        assertEquals(FormValidation.Kind.OK, d.doCheckEndpoint("http://127.0.0.1:1234/", "openai-key").kind);
        assertEquals(FormValidation.Kind.OK, d.doCheckEndpoint("http://llm.internal:8000/", "").kind,
                "no key is sent, so there is nothing to warn about");
        assertEquals(FormValidation.Kind.ERROR, d.doCheckEndpoint("llm.example.com", "").kind);
        assertEquals(FormValidation.Kind.ERROR, d.doCheckEndpoint("ftp://llm.example.com/", "").kind);
        assertEquals(FormValidation.Kind.ERROR, d.doCheckEndpoint(" ", "").kind);
    }

    private List<LLMProvider> providers(String path) {
        OpenAICompatibleProvider openAi = new OpenAICompatibleProvider();
        AnthropicProvider anthropic = new AnthropicProvider();
        OllamaProvider ollama = new OllamaProvider();
        List<LLMProvider> all = List.of(openAi, anthropic, ollama);
        for (LLMProvider p : all) {
            p.setEndpoint(base + path);
        }
        return all;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
        exchange.close();
    }
}
