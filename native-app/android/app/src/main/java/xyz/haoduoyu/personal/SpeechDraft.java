package xyz.haoduoyu.personal;

import java.nio.charset.StandardCharsets;

/** The selection belongs to the draft that was visible when the microphone was tapped. */
final class SpeechDraft {
    final String original;
    final int start, end;
    final boolean todo;

    SpeechDraft(String text, int anchor, int cursor, boolean todo) {
        this.original = text;
        this.todo = todo;
        boolean valid = anchor >= 0 && anchor <= text.length() && cursor >= 0 && cursor <= text.length();
        start = valid ? Math.min(anchor, cursor) : text.length();
        end = valid ? Math.max(anchor, cursor) : text.length();
    }

    String insertion(String current, String transcript) {
        if (!original.equals(current)) return null;
        String spoken = transcript.trim();
        if (todo) spoken = spoken.replaceFirst("。+$", "");
        if (spoken.isEmpty()) return null;
        if (start > 0 && asciiWord(original.charAt(start - 1)) && asciiWord(spoken.charAt(0)))
            spoken = " " + spoken;
        String candidate = original.substring(0, start) + spoken + original.substring(end);
        if (todo && candidate.length() > 500 || candidate.getBytes(StandardCharsets.UTF_8).length > 65536)
            return null;
        return spoken;
    }

    private static boolean asciiWord(char ch) {
        return ch >= '0' && ch <= '9' || ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z';
    }
}
