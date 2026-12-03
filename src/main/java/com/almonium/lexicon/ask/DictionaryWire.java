package com.almonium.lexicon.ask;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * How a question to the dictionary travels between two backends: {@code {"ask": "lookup", "with": ["en", "walked"]}}
 * one way, the answer as JSON the other, {@code null} for an empty {@link Optional}. A question is a method of
 * {@link Dictionary} by name and its arguments in order, read by the method's own types, so the asking and the
 * answering side cannot come to disagree about one, and a method added to the interface travels at once.
 */
@Component
@RequiredArgsConstructor
public class DictionaryWire {
    private static final Map<String, Method> QUESTIONS = Arrays.stream(Dictionary.class.getMethods())
            .collect(Collectors.toMap(Method::getName, Function.identity()));

    private final ObjectMapper objectMapper;

    static Optional<Method> question(String name) {
        return Optional.ofNullable(QUESTIONS.get(name));
    }

    byte[] ask(String question, Object[] arguments) {
        return objectMapper.writeValueAsBytes(Map.of("ask", question, "with", arguments));
    }

    /** The name of the question in a body; empty when the body is not a question at all. */
    Optional<String> asked(JsonNode body) {
        JsonNode name = body.path("ask");
        return name.isString() && body.path("with").isArray() ? Optional.of(name.asString()) : Optional.empty();
    }

    /** The arguments of a question as the method takes them; empty when they are not the method's. */
    Optional<Object[]> arguments(Method question, JsonNode body) {
        JsonNode given = body.path("with");
        Type[] types = question.getGenericParameterTypes();
        if (given.size() != types.length) {
            return Optional.empty();
        }
        Object[] arguments = new Object[types.length];
        try {
            for (int i = 0; i < types.length; i++) {
                arguments[i] = read(given.get(i), types[i]);
            }
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
        return Optional.of(arguments);
    }

    byte[] answer(Object result) {
        return objectMapper.writeValueAsBytes(result instanceof Optional<?> optional ? optional.orElse(null) : result);
    }

    Object answered(Method question, byte[] answer) {
        Type type = question.getGenericReturnType();
        if (question.getReturnType() == Optional.class) {
            Type held = ((ParameterizedType) type).getActualTypeArguments()[0];
            return Optional.ofNullable(objectMapper.readValue(answer, objectMapper.constructType(held)));
        }
        return objectMapper.readValue(answer, objectMapper.constructType(type));
    }

    /** A body as sent, a decimal kept to the digit; fails as Jackson does when it is not JSON. */
    JsonNode sent(byte[] body) {
        return objectMapper
                .reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(body);
    }

    private Object read(JsonNode node, Type type) {
        if (node == null || node.isNull()) {
            if (type instanceof Class<?> raw && raw.isPrimitive()) {
                throw new IllegalArgumentException("A number is required");
            }
            return null;
        }
        return objectMapper.treeToValue(node, objectMapper.constructType(type));
    }
}
