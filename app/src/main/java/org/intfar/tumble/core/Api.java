package org.intfar.tumble.core;

import java.io.IOException;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The REST API: which requests exist, who may make them, and what they answer. It
 * knows nothing about sockets or Android. See {@code docs/api.md}.
 */
public final class Api {
    /** What the API needs from the app. Called from several threads. */
    public interface Backend {
        Settings settings();

        void save(Map<Setting, String> changes);

        JSONObject status() throws JSONException;

        /** Every reading this phone offers, whether it's shared or not. */
        JSONArray sensors() throws JSONException;

        /** One shared reading, or null if it doesn't exist or isn't shared. */
        JSONObject sensor(String key) throws JSONException;

        byte[] log() throws IOException;

        void sendTest();

        void reset();
    }

    private static final String SENSOR = "/sensors/";
    /** Far more than settings need, as they have no lists or objects in them. */
    private static final int MAX_BRACKETS = 50;

    private final Backend backend;

    public Api(Backend backend) {
        this.backend = backend;
    }

    Response handle(Request request) {
        if (!authorized(request)) {
            return Response.error(401, "Send the token shown on the phone as: "
                    + "Authorization: Bearer <token>")
                    .withHeader("WWW-Authenticate", "Bearer");
        }
        try {
            return route(request);
        } catch (InvalidSettingException e) {
            return Response.error(400, e.getMessage());
        } catch (JSONException | IOException e) {
            return Response.error(500, "Something went wrong on the phone");
        }
    }

    private boolean authorized(Request request) {
        String token = backend.settings().restToken();
        String header = request.headers.get("authorization");
        String prefix = "bearer ";
        return !token.isEmpty()
                && header != null
                && header.regionMatches(true, 0, prefix, 0, prefix.length())
                && Text.sameSecret(token, header.substring(prefix.length()).trim());
    }

    private Response route(Request request)
            throws JSONException, IOException, InvalidSettingException {
        boolean get = "GET".equals(request.method);
        boolean post = "POST".equals(request.method);
        switch (request.path) {
            case "/status":
                return get ? Response.json(backend.status()) : notAllowed("GET");
            case "/settings":
                if ("PUT".equals(request.method)) {
                    backend.save(Settings.parseRemoteChanges(parse(request.body)));
                } else if (!get) {
                    return notAllowed("GET, PUT");
                }
                return Response.json(backend.settings().toRemoteJson());
            case "/sensors":
                return get ? Response.json(backend.sensors()) : notAllowed("GET");
            case "/log":
                return get ? Response.csv(backend.log()) : notAllowed("GET");
            case "/test":
                if (!post) {
                    return notAllowed("POST");
                }
                if (backend.settings().webhookUrl().isEmpty()) {
                    return Response.error(400, "Set webhook_url first: "
                            + "there's nowhere to send a test");
                }
                backend.sendTest();
                return Response.json(new JSONObject().put("queued", true));
            case "/reset":
                if (!post) {
                    return notAllowed("POST");
                }
                backend.reset();
                return Response.json(backend.status());
            default:
                return request.path.startsWith(SENSOR)
                        ? sensor(request, get)
                        : Response.error(404, "There is nothing at " + request.path);
        }
    }

    private Response sensor(Request request, boolean get) throws JSONException {
        if (!get) {
            return notAllowed("GET");
        }
        JSONObject sensor = backend.sensor(request.path.substring(SENSOR.length()));
        return sensor == null
                ? Response.error(404, "No shared sensor has that name. "
                        + "Choose what to share on the phone, under Sensors.")
                : Response.json(sensor);
    }

    private static JSONObject parse(String body) throws InvalidSettingException {
        int brackets = 0;
        for (int i = 0; i < body.length(); i++) {
            if (body.charAt(i) == '{' || body.charAt(i) == '[') {
                brackets++;
            }
        }
        if (brackets > MAX_BRACKETS) {
            throw new InvalidSettingException("The body must be a flat JSON object");
        }
        try {
            return new JSONObject(body);
        } catch (JSONException e) {
            throw new InvalidSettingException("The body must be a JSON object");
        }
    }

    private static Response notAllowed(String allowed) {
        return Response.error(405, "Use " + allowed).withHeader("Allow", allowed);
    }
}
