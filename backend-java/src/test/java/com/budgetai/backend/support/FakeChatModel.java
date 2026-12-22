package com.budgetai.backend.support;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Un model de xat que respon el que digui el test i es guarda què li han
 * demanat: el CI no crida Google ni necessita cap clau.
 */
public final class FakeChatModel implements ChatModel {

    private final Function<Prompt, AssistantMessage> answer;
    private final List<Prompt> prompts = new ArrayList<>();

    public FakeChatModel(Function<Prompt, AssistantMessage> answer) {
        this.answer = answer;
    }

    public static FakeChatModel answering(String text) {
        return new FakeChatModel(prompt -> new AssistantMessage(text));
    }

    public static FakeChatModel failing(String reason) {
        return new FakeChatModel(prompt -> {
            throw new IllegalStateException(reason);
        });
    }

    /** Demana una eina i, quan en té el resultat, respon. */
    public static FakeChatModel askingFor(String toolName, String arguments, String finalAnswer) {
        return new FakeChatModel(prompt -> toolResultIn(prompt).isEmpty()
                ? AssistantMessage.builder().content("")
                        .toolCalls(List.of(new AssistantMessage.ToolCall("crida-1", "function", toolName, arguments)))
                        .build()
                : new AssistantMessage(finalAnswer));
    }

    /** El que han tornat les eines, tal com li arriba al model; buit si encara no n'hi ha cap. */
    public static String toolResultIn(Prompt prompt) {
        return prompt.getInstructions().stream()
                .filter(ToolResponseMessage.class::isInstance)
                .flatMap(message -> ((ToolResponseMessage) message).getResponses().stream())
                .map(ToolResponseMessage.ToolResponse::responseData)
                .collect(Collectors.joining("\n"));
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        prompts.add(prompt);
        return new ChatResponse(List.of(new Generation(answer.apply(prompt))));
    }

    /** Com Gemini: sense opcions d'eines, el ChatClient no n'executaria cap. */
    @Override
    public ChatOptions getOptions() {
        return ToolCallingChatOptions.builder().model("model-fals").build();
    }

    public List<Prompt> prompts() {
        return prompts;
    }

    /** Com el rep un servei; amb null, com quan no hi ha clau. */
    public static ObjectProvider<ChatModel> provide(ChatModel chatModel) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (chatModel != null) beans.addBean("chatModel", chatModel);
        return beans.getBeanProvider(ChatModel.class);
    }
}
