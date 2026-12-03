package de.throughput.ircbot.handler;

import com.openai.client.OpenAIClient;
import com.openai.core.JsonValue;
import com.openai.models.ResponseFormatJsonSchema;
import com.openai.models.chat.completions.ChatCompletionSystemMessageParam;
import com.openai.models.ChatModel;
import com.openai.models.ReasoningEffort;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessageParam;
import com.openai.models.chat.completions.ChatCompletionUserMessageParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Sends queries to AI and returns the response.
 */
@Service
public class SimpleAiService {

    private static final Logger LOG = LoggerFactory.getLogger(SimpleAiService.class);

    private static final ChatModel MODEL = ChatModel.of("gpt-5.6-luna");
    private static final int MAX_TOKENS = 500;

    private final OpenAIClient openAiClient;

    public SimpleAiService(OpenAIClient openAiClient) {
        this.openAiClient = openAiClient;
    }

    /**
     * Request a structured news briefing; response validation belongs to the caller.
     */
    public String queryNews(String instructions, String input) {
        try {
            var schema = ResponseFormatJsonSchema.JsonSchema.Schema.builder()
                    .putAdditionalProperty("type", JsonValue.from("object"))
                    .putAdditionalProperty("required", JsonValue.from(List.of("items")))
                    .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                    .putAdditionalProperty("properties", JsonValue.from(Map.of("items", Map.of(
                            "type", "array",
                            "items", Map.of(
                                    "type", "object",
                                    "properties", Map.of(
                                            "articleId", Map.of("type", "string"),
                                            "summary", Map.of("type", "string"),
                                            "whyItMatters", Map.of("type", "string")),
                                    "required", List.of("articleId", "summary", "whyItMatters"),
                                    "additionalProperties", false)))))
                    .build();
            ChatCompletionCreateParams request = ChatCompletionCreateParams.builder()
                    .model(MODEL)
                    .reasoningEffort(ReasoningEffort.NONE)
                    .maxCompletionTokens(1200L)
                    .store(false)
                    .addMessage(ChatCompletionSystemMessageParam.builder().content(instructions).build())
                    .addMessage(ChatCompletionUserMessageParam.builder().content(input).build())
                    .responseFormat(ResponseFormatJsonSchema.builder()
                            .jsonSchema(ResponseFormatJsonSchema.JsonSchema.builder()
                                    .name("news_briefing").strict(true).schema(schema).build())
                            .build())
                    .build();
            ChatCompletion.Choice choice = openAiClient.chat().completions().create(request).choices().get(0);
            if (!ChatCompletion.Choice.FinishReason.STOP.equals(choice.finishReason())) {
                LOG.warn("News briefing did not finish normally");
                return "";
            }
            if (choice.message().refusal().isPresent()) {
                LOG.warn("News briefing request was refused");
                return "";
            }
            return choice.message().content().orElse("");
        } catch (Exception e) {
            // SDK exception messages and causes may contain request/response bodies or credentials.
            LOG.warn("News briefing request failed ({})", e.getClass().getSimpleName());
            return "";
        }
    }

    /**
     * Send the prompt o AI and get the response.
     */
    public String query(String prompt) {
        try {
            ChatCompletionUserMessageParam userMessage = ChatCompletionUserMessageParam.builder()
                    .content(prompt)
                    .build();

            ChatCompletionCreateParams request = ChatCompletionCreateParams.builder()
                    .model(MODEL)
                    .maxCompletionTokens((long) MAX_TOKENS)
                    .reasoningEffort(ReasoningEffort.NONE)
                    .messages(List.of(ChatCompletionMessageParam.ofUser(userMessage)))
                    .build();

            ChatCompletion result = openAiClient.chat().completions().create(request);

            return result.choices()
                    .stream()
                    .findFirst()
                    .flatMap(choice -> choice.message().content())
                    .orElse("");

        } catch (Exception e) {
            LOG.error(e.getMessage(), e);
            return "An error occurred while processing your request: " + e.getClass().getSimpleName();
        }
    }
}
