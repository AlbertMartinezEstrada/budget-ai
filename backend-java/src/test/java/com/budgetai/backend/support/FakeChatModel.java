package com.budgetai.backend.support;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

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

    @Override
    public ChatResponse call(Prompt prompt) {
        prompts.add(prompt);
        return new ChatResponse(List.of(new Generation(answer.apply(prompt))));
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
