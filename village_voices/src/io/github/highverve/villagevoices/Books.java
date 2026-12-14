package io.github.highverve.villagevoices;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;

/**
 * The librarian's books (Villages: Rebuilt's "Request Book"): the model writes a short book, about three pages, on
 * the subject the player asked for, under a title of a few words.
 */
final class Books {
    private Books() {
    }

    /** Longest title kept as it is; a longer one is put to the model again for a few words. */
    private static final int TITLE = 32;

    /** Writes it; "title\fpage\fpage..." comes back on the client thread, or "" if it couldn't be written. */
    static boolean write(String author, String subject, Consumer<String> then) {
        if (!Ai.enabled()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        Ai.chat(List.of(new Ai.Msg("system", "You are " + author + ", the librarian of a village in a Minecraft world."
                + " A visitor asks for a book. Write a short book on what they ask for, in the voice of a book from this world:"
                + " lore, a story, a guide or a history, whichever suits the request. Reply in exactly this form: the first"
                + " line is the book's title, a succinct title of two to five words (never the visitor's request repeated),"
                + " then the text in three pages of about 250 characters each (a book page is small), with a line containing"
                + " only --- between pages. Plain text only: no markdown, no page numbers."),
                new Ai.Msg("user", "A book about: " + subject)), 900)
                .handle((r, e) -> e != null || r == null ? "" : shape(r))
                .thenCompose(v -> titled(v, subject))
                .thenAccept(v -> mc.execute(() -> then.accept(v)));
        return true;
    }

    /** A title too long for a book is asked for again, in a few words from what the player asked for. */
    private static CompletableFuture<String> titled(String book, String subject) {
        int ff = book.indexOf('\f');
        if (ff < 0 || ff <= TITLE) {
            return CompletableFuture.completedFuture(book);
        }
        String rest = book.substring(ff);
        return Ai.chat(List.of(new Ai.Msg("system", "Give a succinct book title of two to five words, at most 30 characters,"
                + " for a book on what the reader asked for. Reply with the title only."), new Ai.Msg("user", subject)), 20)
                .handle((r, e) -> {
                    String t = e != null || r == null ? "" : r.replace("\r", "").replaceAll("[*#_`]+", "").trim();
                    int nl = t.indexOf('\n');
                    t = (nl >= 0 ? t.substring(0, nl) : t).replaceFirst("(?i)^title\\s*:\\s*", "").replaceAll("^\"|\"$", "").trim();
                    return t.isEmpty() || t.length() > TITLE ? book : t + rest; // still too long: VR cuts it at a word
                });
    }

    /** The model's answer as "title\fpage\fpage..." ("" if there's no title or text). */
    static String shape(String r) {
        String t = r.replace("\r", "").replaceAll("[*#_`]+", "").trim();
        int nl = t.indexOf('\n');
        if (nl < 0) {
            return "";
        }
        String title = t.substring(0, nl).replaceFirst("(?i)^title\\s*:\\s*", "").replaceAll("^\"|\"$", "").trim();
        List<String> pages = new ArrayList<>();
        for (String pg : t.substring(nl + 1).split("\\n\\s*-{3,}\\s*\\n|\\n\\s*-{3,}\\s*$")) {
            String p = pg.trim();
            if (!p.isEmpty() && pages.size() < 3) {
                pages.add(p);
            }
        }
        if (title.isEmpty() || pages.isEmpty()) {
            return "";
        }
        return title + "\f" + String.join("\f", pages);
    }
}
