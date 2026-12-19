package org.intfar.tumble.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One HTTP response. */
final class Response {
    final int status;
    final String contentType;
    final byte[] body;
    final Map<String, String> headers;

    private Response(int status, String type, byte[] body, Map<String, String> headers) {
        this.status = status;
        this.contentType = type;
        this.body = body;
        this.headers = headers;
    }

    static Response json(JSONObject json) {
        return text(200, "application/json", json.toString());
    }

    static Response json(JSONArray json) {
        return text(200, "application/json", json.toString());
    }

    static Response csv(byte[] csv) {
        return new Response(200, "text/csv; charset=utf-8", csv,
                Collections.<String, String>emptyMap());
    }

    static Response error(int status, String message) {
        try {
            return text(status, "application/json",
                    new JSONObject().put("error", message).toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Response text(int status, String type, String body) {
        return new Response(status, type, body.getBytes(Text.UTF_8),
                Collections.<String, String>emptyMap());
    }

    Response withHeader(String name, String value) {
        Map<String, String> more = new LinkedHashMap<>(headers);
        more.put(name, value);
        return new Response(status, contentType, body, more);
    }

    String reason() {
        switch (status) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 408: return "Request Timeout";
            case 411: return "Length Required";
            case 413: return "Content Too Large";
            case 431: return "Request Header Fields Too Large";
            case 503: return "Service Unavailable";
            default: return "Internal Server Error";
        }
    }
}
