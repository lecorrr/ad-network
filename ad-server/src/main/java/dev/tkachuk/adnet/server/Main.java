package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.service.Startup;
import java.io.IOException;

/** Starts an ad server with settings from the environment. */
public final class Main {

    private Main() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        Settings settings = Startup.begin(Main.class, "ad-server", Settings::from);
        AdServer server = new AdServer(settings, System::currentTimeMillis);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "stop"));
        server.serve();
        Startup.watch(server::deaths);
    }
}
