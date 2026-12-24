package dev.tkachuk.adnet.service;

import java.net.URI;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Reads the settings of one program from the environment variables that start with its prefix. One that is missing, wrong
 * or not known is an {@link IllegalArgumentException} that names it.
 */
public final class Environment {

    private final String prefix;
    private final Map<String, String> variables;
    private final Set<String> known = new HashSet<>();

    public Environment(String prefix, Map<String, String> variables) {
        this.prefix = prefix;
        this.variables = variables;
    }

    /**
     * Reads one variable.
     *
     * @param otherwise the value if there is none; null if there has to be one
     * @param parse throws IllegalArgumentException with the reason if the value cannot be right
     */
    public <T> T read(String name, @Nullable String otherwise, Function<String, T> parse) {
        String variable = prefix + name;
        known.add(variable);
        String value = variables.getOrDefault(variable, "");
        if (value.isBlank()) {
            if (otherwise == null) {
                throw new IllegalArgumentException(variable + " is not set");
            }
            value = otherwise;
        }
        try {
            return parse.apply(value.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(variable + " is wrong: " + e.getMessage(), e);
        }
    }

    public String text(String name, @Nullable String otherwise) {
        return read(name, otherwise, Function.identity());
    }

    /** A secret has no value of its own accord: one that everybody can look up protects nothing. */
    public Secret secret(String name) {
        return read(name, null, Secret::new);
    }

    public int number(String name, String otherwise, int least, int most) {
        return read(name, otherwise, value -> {
            int number = Integer.parseInt(value);
            if (number < least || number > most) {
                throw new IllegalArgumentException("it has to be " + least + " to " + most);
            }
            return number;
        });
    }

    public @Nullable Path path(String name) {
        String value = text(name, "");
        return value.isEmpty() ? null : Path.of(value);
    }

    /** The address of a web server, without a path. */
    public URI webAddress(String name) {
        return read(name, null, value -> {
            URI address = URI.create(value);
            boolean web = address.getHost() != null && Set.of("http", "https").contains(address.getScheme());
            if (!web || !value.equals(address.getScheme() + "://" + address.getRawAuthority())) {
                throw new IllegalArgumentException(
                        "it has to look like https://ads.example, without anything behind it");
            }
            return address;
        });
    }

    /** Called when everything is read: what is left with this prefix is a mistake in its name. */
    public void rejectOthers() {
        Set<String> others = new TreeSet<>(variables.keySet());
        others.removeIf(name -> !name.startsWith(prefix) || known.contains(name));
        if (!others.isEmpty()) {
            throw new IllegalArgumentException(
                    "nobody reads " + others + "; the names that are read are " + new TreeSet<>(known));
        }
    }
}
