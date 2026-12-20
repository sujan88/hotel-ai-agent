package com.example.hotelai.output;

/**
 * Applies {@link OutputMasker} to text that arrives in small pieces.
 *
 * A card number can be split across pieces ("4111 11" then "11 1111 1111"). So the last
 * {@value #HOLD} characters are held back until more text arrives, which is longer than the longest card
 * pattern (19 digits plus separators). Everything before that is safe to send on. Call
 * {@link #finish()} when the stream ends to release the held text.
 *
 * One instance per stream. Not thread safe: a stream delivers its pieces one at a time.
 */
public final class StreamingMasker {

    static final int HOLD = 40;

    private final StringBuilder held = new StringBuilder();
    private int cards;
    private int ssns;

    /** Adds a piece of text and returns the text that is now safe to send (possibly empty). */
    public String push(String piece) {
        held.append(piece);
        OutputMasker.Result masked = OutputMasker.mask(held.toString());
        cards += masked.cards();
        ssns += masked.ssns();
        String text = masked.text();
        held.setLength(0);
        int safeLength = text.length() - HOLD;
        if (safeLength <= 0) {
            held.append(text);
            return "";
        }
        held.append(text, safeLength, text.length());
        return text.substring(0, safeLength);
    }

    /** Releases whatever is still held. */
    public String finish() {
        OutputMasker.Result masked = OutputMasker.mask(held.toString());
        cards += masked.cards();
        ssns += masked.ssns();
        held.setLength(0);
        return masked.text();
    }

    /** Card numbers masked so far. */
    public int cardsMasked() {
        return cards;
    }

    /** Social security numbers masked so far. */
    public int ssnsMasked() {
        return ssns;
    }
}
