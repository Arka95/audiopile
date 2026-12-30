package com.audiopile.core.importing;
/**
 * One typed step of the import workflow: it reads an input stage, does its work and returns the
 * output stage that the next step consumes. Steps are chained with {@code andThen} so a mismatch
 * between one step's output and the next step's input fails at compile time.
 */
@FunctionalInterface
public interface IImportAction<I, O> {
    O execute(I input) throws Exception;

    /** Composes two steps into one that feeds this step's output into {@code next}; failures propagate unchanged. */
    default <N> IImportAction<I, N> andThen(IImportAction<O, N> next) {
        return input -> next.execute(execute(input));
    }
}
