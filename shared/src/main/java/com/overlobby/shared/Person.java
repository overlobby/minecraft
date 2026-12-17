package com.overlobby.shared;

import java.util.UUID;

/** An account. The name is only for reading; the id decides. */
public record Person(UUID id, String name) {
    public Person {
        name = Words.clean(name, 16);
    }
}
