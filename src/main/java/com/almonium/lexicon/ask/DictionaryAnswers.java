package com.almonium.lexicon.ask;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** Answers a question another backend sent over the wire from this backend's dictionary. */
@Service
@RequiredArgsConstructor
public class DictionaryAnswers {
    private final Dictionary dictionary;
    private final DictionaryWire wire;

    public byte[] to(byte[] body) {
        JsonNode asked;
        try {
            asked = wire.sent(body);
        } catch (JacksonException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed question", exception);
        }
        Method question = wire.asked(asked)
                .flatMap(DictionaryWire::question)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "No such question"));
        Object[] arguments = wire.arguments(question, asked)
                .orElseThrow(
                        () -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not this question's arguments"));
        try {
            return wire.answer(question.invoke(dictionary, arguments));
        } catch (InvocationTargetException exception) {
            if (exception.getCause() instanceof RuntimeException thrown) {
                throw thrown;
            }
            throw new IllegalStateException(exception.getCause());
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
