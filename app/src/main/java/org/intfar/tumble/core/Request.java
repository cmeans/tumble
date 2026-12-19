package org.intfar.tumble.core;

import java.util.Map;

/** One parsed HTTP request. */
final class Request {
    final String method;
    final String path;
    final Map<String, String> headers;
    final String body;

    /** @param headers header values by lower-case name */
    Request(String method, String path, Map<String, String> headers, String body) {
        this.method = method;
        this.path = path;
        this.headers = headers;
        this.body = body;
    }
}
