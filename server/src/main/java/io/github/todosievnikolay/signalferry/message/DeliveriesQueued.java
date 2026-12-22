package io.github.todosievnikolay.signalferry.message;

/** Published after new work is stored, so the dispatcher of this node starts at once instead of at the next poll. */
public record DeliveriesQueued(int count) {
}
