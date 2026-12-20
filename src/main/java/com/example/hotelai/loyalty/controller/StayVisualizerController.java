package com.example.hotelai.loyalty.controller;

import org.springframework.ai.image.ImageModel;
import org.springframework.ai.image.ImagePrompt;
import org.springframework.ai.image.ImageResponse;
import org.springframework.ai.openai.OpenAiImageOptions;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Base64;

/**
 * "Stay Visualizer" — generates a tasteful promotional image of an offer, room, or
 * stay scene for the loyalty concierge. Same Spring AI ImageModel pattern as the
 * course ImageController, with a hotel-brand style wrapper and a safety preamble
 * (no real/identifiable people, no text/logos).
 *
 * The chat does not embed image bytes; loyalty-chat.html requests this endpoint when
 * Lumen emits an [[IMAGE: ...]] marker, and renders the PNG inline.
 *
 * Try: /api/loyalty/image?prompt=a neon-lit poker lounge in a luxury casino resort at night
 */
@RestController
public class StayVisualizerController {

    private final ImageModel imageModel;

    public StayVisualizerController(ImageModel imageModel) {
        this.imageModel = imageModel;
    }

    @GetMapping(value = "/api/loyalty/image", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> image(@RequestParam("prompt") String prompt) {
        String styled = "Tasteful, photorealistic promotional image for a luxury casino-resort hotel. "
                + "No text, no logos, no watermarks, and no real or identifiable people. "
                + "Cinematic, warm, inviting. Scene: " + prompt;

        ImageResponse response = imageModel.call(new ImagePrompt(styled,
                OpenAiImageOptions.builder()
                        .N(1)
                        .model("gpt-image-1")
                        .build()));

        byte[] bytes = Base64.getDecoder().decode(response.getResult().getOutput().getB64Json());
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(bytes);
    }
}
