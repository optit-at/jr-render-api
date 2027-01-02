package at.optit.jrrender;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

class HealthCheckTest {

    @Test
    void onlyA200IsHealthy() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        for (int status : new int[] {200, 204, 302, 503}) {
            server.createContext("/" + status, exchange -> {
                exchange.getResponseHeaders().set("Location", "/200");
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
            });
        }
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        try {
            assertNull(HealthCheck.problem(base.resolve("/200")));
            assertEquals("status 204", HealthCheck.problem(base.resolve("/204")));
            assertEquals("status 302", HealthCheck.problem(base.resolve("/302")));
            assertEquals("status 503", HealthCheck.problem(base.resolve("/503")));
        } finally {
            server.stop(0);
        }
        assertNotNull(HealthCheck.problem(base.resolve("/200")), "nobody listens any more");
    }
}
