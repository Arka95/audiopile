package com.audiopile.core.importing;
/** Typed workflow operation whose output must match the next operation's input. */
@FunctionalInterface
public interface IImportAction<I, O> {
    O execute(I input) throws Exception;

    default <N> IImportAction<I, N> andThen(IImportAction<O, N> next) {
        return input -> next.execute(execute(input));
    }
}
