package com.audiopile.app.importing;

/** Typed workflow operation whose output must match the next operation's input. */
@FunctionalInterface
public interface ImportAction<I, O> {
    O execute(I input) throws Exception;

    default <N> ImportAction<I, N> andThen(ImportAction<O, N> next) {
        return input -> next.execute(execute(input));
    }
}
