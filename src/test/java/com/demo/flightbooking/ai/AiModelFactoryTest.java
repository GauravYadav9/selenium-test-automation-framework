package com.demo.flightbooking.ai;

import dev.langchain4j.model.openai.OpenAiChatModel;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.time.Duration;

/**
 * Unit tests for AI model factory configuration.
 */
public class AiModelFactoryTest {

    @Test
    public void testConfigureOpenAiBuilderSetsTimeout() {
        RecordingOpenAiChatModelBuilder builder = new RecordingOpenAiChatModelBuilder();

        OpenAiChatModel.OpenAiChatModelBuilder result =
                AiModelFactory.configureOpenAiBuilder(builder, "test-key", "gpt-4o", 0.2);

        Assert.assertSame(result, builder, "Helper should return the same builder instance");
        Assert.assertEquals(builder.recordedTimeout(), Duration.ofSeconds(300),
                "OpenAI builder should receive the 300-second timeout");
    }

    private static final class RecordingOpenAiChatModelBuilder
            extends OpenAiChatModel.OpenAiChatModelBuilder {

        private Duration recordedTimeout;

        @Override
        public OpenAiChatModel.OpenAiChatModelBuilder timeout(Duration timeout) {
            recordedTimeout = timeout;
            return super.timeout(timeout);
        }

        private Duration recordedTimeout() {
            return recordedTimeout;
        }
    }
}
