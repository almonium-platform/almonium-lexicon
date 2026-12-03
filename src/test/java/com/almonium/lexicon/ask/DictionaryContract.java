package com.almonium.lexicon.ask;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The questions of the dictionary written out as text: each method with its types, then every record and enum an
 * argument or an answer is made of, by simple name. The backend and the dictionary service each keep a copy of the
 * interface in a package of their own; both render theirs with this class and compare it with the same file, so the
 * two cannot drift apart unnoticed. The file is the same in both repositories.
 */
final class DictionaryContract {
    private final Map<String, Class<?>> shapes = new TreeMap<>();
    private final Deque<Class<?>> unwritten = new ArrayDeque<>();

    private DictionaryContract() {}

    static String of(Class<?> dictionary) {
        DictionaryContract contract = new DictionaryContract();
        List<String> lines = new ArrayList<>();
        Arrays.stream(dictionary.getMethods())
                .sorted(Comparator.comparing(Method::getName))
                .forEach(method -> lines.add(method.getName()
                        + Arrays.stream(method.getGenericParameterTypes())
                                .map(contract::name)
                                .collect(Collectors.joining(", ", "(", ")"))
                        + ": " + contract.name(method.getGenericReturnType())));
        lines.add("");
        Map<String, String> written = new TreeMap<>();
        while (!contract.unwritten.isEmpty()) {
            Class<?> shape = contract.unwritten.pop();
            written.put(shape.getSimpleName(), contract.shape(shape));
        }
        lines.addAll(written.values());
        return String.join("\n", lines) + "\n";
    }

    private String shape(Class<?> shape) {
        if (shape.isEnum()) {
            return "enum " + shape.getSimpleName()
                    + Arrays.stream(shape.getEnumConstants())
                            .map(constant -> ((Enum<?>) constant).name())
                            .collect(Collectors.joining(", ", " {", "}"));
        }
        return "record " + shape.getSimpleName()
                + Arrays.stream(shape.getRecordComponents())
                        .map(this::component)
                        .collect(Collectors.joining(", ", "(", ")"));
    }

    private String component(RecordComponent component) {
        return component.getName() + ": " + name(component.getGenericType());
    }

    private String name(Type type) {
        if (type instanceof ParameterizedType generic) {
            return name(generic.getRawType())
                    + Arrays.stream(generic.getActualTypeArguments())
                            .map(this::name)
                            .collect(Collectors.joining(", ", "<", ">"));
        }
        if (type instanceof Class<?> raw) {
            if (raw.isRecord() || raw.isEnum()) {
                Class<?> known = shapes.putIfAbsent(raw.getSimpleName(), raw);
                if (known == null) {
                    unwritten.push(raw);
                } else if (known != raw) {
                    throw new IllegalStateException(
                            "Two shapes of the dictionary are both named " + raw.getSimpleName());
                }
            }
            return raw.getSimpleName();
        }
        return type.getTypeName();
    }
}
