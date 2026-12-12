package dev.omniflow.omniflow

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AiZipEndpointTest {
    private fun config(base: String = "https://api.openai.com/v1",
                       model: String = "gpt-4.1-mini",
                       temperature: Double = 0.7,
                       tokens: Int = 1024,
                       seconds: Int = 60): JSONObject = JSONObject()
        .put("baseUrl", base).put("model", model)
        .put("temperature", temperature).put("maxTokens", tokens)
        .put("timeoutSeconds", seconds)

    @Test fun normalApiAndCompatibleCustomEndpoints() {
        val default = AiZipEndpoint.fromSettings(config())
        assertEquals("https://api.openai.com", default.origin)
        assertEquals("https://api.openai.com/v1/chat/completions", default.endpoint)
        val third = AiZipEndpoint.fromSettings(config(base =
            "https://example.net:8443/custom/chat/completions", model = "my-model"))
        assertEquals("https://example.net:8443", third.origin)
        assertEquals("my-model", third.model)
        assertEquals("https://example.net:8443/custom/chat/completions", third.endpoint)
    }

    @Test fun httpRedirectAndCredentialInjectionAreNotEndpoints() {
        for (endpoint in listOf(
            "http://example.com/v1", "https://user:pass@example.com/v1",
            "https://example.com/v1?forward=https://evil.example",
            "https://example.com/v1#token",
            "file:///sdcard/config", "https://"
        )) {
            assertThrows(AiZipFailure::class.java) {
                AiZipEndpoint.fromSettings(config(base = endpoint))
            }
        }
    }

    @Test fun modelAndBoundedParametersAreValidatedBeforeRequest() {
        for (settings in listOf(
            config(model = ""), config(model = "bad\nmodel"),
            config(temperature = -0.1), config(temperature = 2.1),
            config(tokens = 0), config(tokens = 32769),
            config(seconds = 4), config(seconds = 301)
        )) {
            assertThrows(AiZipFailure::class.java) { AiZipEndpoint.fromSettings(settings) }
        }
    }
}
