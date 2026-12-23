package io.github.todosievnikolay.signalferry.web;

/** All messages of this month are used up. Another attempt a second later would not help, so this is not a 429. */
public class MonthlyLimitException extends RuntimeException {

    public MonthlyLimitException(String message) {
        super(message);
    }
}
