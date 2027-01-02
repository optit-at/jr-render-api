package at.optit.jrrender;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;

/**
 * The container's health check: exits with 0 if the URL it is given answers 200, and
 * with 1 and the reason if it doesn't. The quadlet runs it in the container every few
 * seconds, in a JVM of its own, because the base image brings no HTTP client. It loads
 * as little as it can: no logging, and not the larger {@code java.net.http} client.
 */
public final class HealthCheck {

    // To connect and to read. Both together stay below the quadlet's HealthTimeout of
    // 5 seconds, so the reason gets printed.
    private static final int TIMEOUT_MILLIS = 2_000;

    private HealthCheck() {
    }

    public static void main(String[] args) {
        String problem = problem(URI.create(args[0]));
        if (problem != null) {
            System.err.println("unhealthy: " + problem);
            System.exit(1);
        }
    }

    /** What is wrong with the service at the URL, or null if it is healthy. */
    static String problem(URI url) {
        try {
            HttpURLConnection connection = (HttpURLConnection) url.toURL().openConnection(Proxy.NO_PROXY);
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            int status = connection.getResponseCode();
            return status == 200 ? null : "status " + status;
        } catch (IOException e) {
            return e.toString();
        }
    }
}
