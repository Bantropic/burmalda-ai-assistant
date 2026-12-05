package burmalda.service;

final class ContextWindowExceededException extends RuntimeException {
    ContextWindowExceededException() {
        super("Контекст переполнен");
    }
}
