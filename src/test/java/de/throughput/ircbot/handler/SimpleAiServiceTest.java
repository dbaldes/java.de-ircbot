package de.throughput.ircbot.handler;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.openai.client.OpenAIClient;
import com.openai.core.JsonValue;
import com.openai.models.ChatModel;
import com.openai.models.ReasoningEffort;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SimpleAiServiceTest {
    private final OpenAIClient client = mock(OpenAIClient.class, RETURNS_DEEP_STUBS);
    private final SimpleAiService service = new SimpleAiService(client);

    @Test
    void queryNewsRequestsStrictSchemaWithSeparateRolesAndReturnsRawJson() {
        String json = " {\"items\":[]}\n";
        when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
                .thenReturn(completion(ChatCompletionMessage.builder().content(json).refusal(Optional.empty()).build(),
                        ChatCompletion.Choice.FinishReason.STOP));

        assertThat(service.queryNews("trusted instructions", "untrusted article text")).isEqualTo(json);

        ArgumentCaptor<ChatCompletionCreateParams> requestCaptor = ArgumentCaptor.forClass(ChatCompletionCreateParams.class);
        verify(client.chat().completions()).create(requestCaptor.capture());
        ChatCompletionCreateParams request = requestCaptor.getValue();
        assertThat(request.model()).isEqualTo(ChatModel.of("gpt-5.6-luna"));
        assertThat(request.reasoningEffort()).contains(ReasoningEffort.NONE);
        assertThat(request.maxCompletionTokens()).contains(1200L);
        assertThat(request.store()).contains(false);
        assertThat(request.messages()).hasSize(2);
        assertThat(request.messages().get(0).asSystem().content().asText()).isEqualTo("trusted instructions");
        assertThat(request.messages().get(1).asUser().content().asText()).isEqualTo("untrusted article text");
        var format = request.responseFormat().orElseThrow().asJsonSchema();
        var schema = format.jsonSchema();
        assertThat(schema.strict()).contains(true);
        assertThat(schema.name()).isNotBlank();
        assertThat(schema.schema().orElseThrow()._additionalProperties()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "type", JsonValue.from("object"),
                "required", JsonValue.from(List.of("items")),
                "additionalProperties", JsonValue.from(false),
                "properties", JsonValue.from(Map.of("items", Map.of(
                        "type", "array",
                        "items", Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "articleId", Map.of("type", "string"),
                                        "summary", Map.of("type", "string"),
                                        "whyItMatters", Map.of("type", "string")),
                                "required", List.of("articleId", "summary", "whyItMatters"),
                                "additionalProperties", false))))));
    }

    @Test
    void queryNewsRejectsRefusalEvenWhenContentIsPresent() {
        when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
                .thenReturn(completion(ChatCompletionMessage.builder().content("{\"items\":[]}")
                        .refusal("sensitive refusal text").build(), ChatCompletion.Choice.FinishReason.STOP));

        assertThat(service.queryNews("instructions", "input")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"length", "content_filter", "tool_calls", "function_call", "unknown"})
    void queryNewsRejectsNonStopFinish(String reason) {
        when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
                .thenReturn(completion(ChatCompletionMessage.builder().content("partial or unexpected content")
                        .refusal(Optional.empty()).build(), ChatCompletion.Choice.FinishReason.of(reason)));

        assertThat(service.queryNews("instructions", "input")).isEmpty();
    }

    @Test
    void queryNewsReturnsEmptyOnExceptionWithoutLoggingSensitiveDetails() {
        var logger = (Logger) LoggerFactory.getLogger(SimpleAiService.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
                    .thenThrow(new IllegalStateException("secret-key raw article response"));

            assertThat(service.queryNews("private instructions", "private input")).isEmpty();
            assertThat(appender.list).isNotEmpty().allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain("secret-key", "raw article", "response",
                        "private instructions", "private input");
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void queryNewsReturnsEmptyWhenContentIsMissing() {
        when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
                .thenReturn(completion(ChatCompletionMessage.builder().content(Optional.empty())
                        .refusal(Optional.empty()).build(), ChatCompletion.Choice.FinishReason.STOP));

        assertThat(service.queryNews("instructions", "input")).isEmpty();
    }

    @Test
    void queryNewsReturnsEmptyWhenChoicesAreMissing() {
        when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
                .thenReturn(ChatCompletion.builder().id("empty").created(0).model("test-model")
                        .choices(List.of()).build());

        assertThat(service.queryNews("instructions", "input")).isEmpty();
    }

    @Test
    void queryStillUsesItsOriginalUnstructuredRequest() {
        when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
                .thenReturn(completion(ChatCompletionMessage.builder().content("original output")
                        .refusal(Optional.empty()).build(), ChatCompletion.Choice.FinishReason.STOP));

        assertThat(service.query("original prompt")).isEqualTo("original output");
        var captor = ArgumentCaptor.forClass(ChatCompletionCreateParams.class);
        verify(client.chat().completions()).create(captor.capture());
        assertThat(captor.getValue().messages()).hasSize(1);
        assertThat(captor.getValue().messages().get(0).asUser().content().asText()).isEqualTo("original prompt");
        assertThat(captor.getValue().maxCompletionTokens()).contains(500L);
        assertThat(captor.getValue().responseFormat()).isEmpty();
        assertThat(captor.getValue().store()).isEmpty();
    }

    private ChatCompletion completion(ChatCompletionMessage message, ChatCompletion.Choice.FinishReason reason) {
        return ChatCompletion.builder().id("test-completion").created(0).model("test-model")
                .addChoice(ChatCompletion.Choice.builder().index(0).logprobs(Optional.empty()).message(message).finishReason(reason).build())
                .build();
    }
}
