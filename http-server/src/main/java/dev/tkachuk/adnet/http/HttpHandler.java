package dev.tkachuk.adnet.http;

import dev.tkachuk.adnet.loop.EventLoop;

/**
 * Answers requests. It has to answer before it returns and must not wait for anything: it runs on the loop, and while it
 * runs all other connections of the loop wait.
 */
public interface HttpHandler {

    void handle(HttpRequest request, HttpResponse response);

    /** Makes one handler for each loop, so a handler can keep buffers and counters without sharing them. */
    interface Factory {
        HttpHandler create(EventLoop loop);
    }
}
