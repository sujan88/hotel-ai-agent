package com.example.hotelai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;

/**
 * Hotel AI Lab — a personal Spring AI learning sandbox.
 *
 * It re-creates the shape of the real the company product (availability search,
 * reservation, loyalty/casino player search, offer search, loyalty redeem)
 * as in-memory mock services, then exposes them to an LLM as tools so you can
 * practise every Spring AI capability against a familiar domain before
 * touching production code.
 */
@SpringBootApplication
public class HotelAiLabApplication {

    private static final Logger log = LoggerFactory.getLogger(HotelAiLabApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(HotelAiLabApplication.class, args);
    }

    /**
     * Opens the loyalty chat UI in the default browser once the server is ready.
     */
    @EventListener
    public void onServerReady(WebServerInitializedEvent event) {
        int port = event.getWebServer().getPort();
        String url = "http://localhost:" + port + "/loyalty-chat.html";
        log.info("Server started — opening browser: {}", url);
        try {
            String os = System.getProperty("os.name").toLowerCase();
            if (os.contains("mac")) {
                Runtime.getRuntime().exec(new String[]{"open", url});
            } else if (os.contains("win")) {
                Runtime.getRuntime().exec(new String[]{"cmd", "/c", "start", url});
            } else {
                Runtime.getRuntime().exec(new String[]{"xdg-open", url});
            }
        } catch (Exception e) {
            log.warn("Could not open browser automatically: {}", e.getMessage());
        }
    }
}
