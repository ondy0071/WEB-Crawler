package utb.fai;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

public class App {

    private static final Pattern WORD_PATTERN = Pattern.compile("[\\p{L}]+");
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) WebCrawler/1.0";
    private static final Object COMPLETION_LOCK = new Object();

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Chybi startovni URL.");
            return;
        }

        int maxDepth = 2;
        if (args.length > 1) {
            try {
                maxDepth = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                System.err.println("Spatna hloubka, pouzije se 2.");
            }
        }

        int debugLevel = 0;
        if (args.length > 2) {
            try {
                debugLevel = Integer.parseInt(args[2]);
            } catch (NumberFormatException e) {
                debugLevel = 0;
            }
        }

        URI startUri = normalizeUri(args[0].trim());
        if (startUri == null || !isHttpOrHttps(startUri)) {
            System.err.println("Neplatne URL: " + args[0]);
            return;
        }

        Set<URI> visited = ConcurrentHashMap.newKeySet();
        ConcurrentHashMap<String, AtomicInteger> wordCounts = new ConcurrentHashMap<>();
        AtomicInteger activeTasks = new AtomicInteger(0);

        if (visited.add(startUri)) {
            startUrlThread(visited, wordCounts, activeTasks, new URIinfo(startUri, 0), maxDepth, debugLevel);
        }

        synchronized (COMPLETION_LOCK) {
            while (activeTasks.get() > 0) {
                try {
                    COMPLETION_LOCK.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        printTopWords(wordCounts);
    }

    private static void startUrlThread(
            Set<URI> visited,
            ConcurrentHashMap<String, AtomicInteger> wordCounts,
            AtomicInteger activeTasks,
            URIinfo current,
            int maxDepth,
            int debugLevel
    ) {
        if (current == null || current.uri == null || current.depth > maxDepth) {
            return;
        }

        activeTasks.incrementAndGet();
        Thread worker = new Thread(() -> {
            try {
                if (debugLevel > 0) {
                    System.err.println("Analyzing " + current.uri + " at depth " + current.depth);
                }

                Document doc = Jsoup.connect(current.uri.toString())
                        .userAgent(USER_AGENT)
                        .timeout(5000)
                        .followRedirects(true)
                        .get();

                if (doc.body() != null) {
                    countWords(doc.body().text(), wordCounts);
                }

                if (current.depth < maxDepth) {
                    Elements links = doc.select("a[href], frame[src]");
                    for (Element el : links) {
                        String rawUrl = el.hasAttr("href") ? el.attr("abs:href") : el.attr("abs:src");
                        if (rawUrl == null || rawUrl.isBlank()) {
                            continue;
                        }
                        URI next = normalizeUri(rawUrl.trim());
                        if (next != null && isHttpOrHttps(next) && visited.add(next)) {
                            if (debugLevel > 0) {
                                System.err.println("Adding URI: " + next + " at depth " + (current.depth + 1));
                            }
                            startUrlThread(visited, wordCounts, activeTasks,
                                    new URIinfo(next, current.depth + 1), maxDepth, debugLevel);
                        }
                    }
                }
            } catch (Exception e) {
                if (debugLevel > 0) {
                    System.err.println("Chyba u " + current.uri + ": " + e.getMessage());
                }
            } finally {
                if (activeTasks.decrementAndGet() == 0) {
                    synchronized (COMPLETION_LOCK) {
                        COMPLETION_LOCK.notifyAll();
                    }
                }
            }
        });
        worker.setDaemon(false);
        worker.start();
    }

    private static URI normalizeUri(String raw) {
        try {
            URI uri = URI.create(raw);
            if (uri.isOpaque()) {
                return null;
            }
            return new URI(
                    uri.getScheme() != null ? uri.getScheme().toLowerCase() : null,
                    uri.getAuthority(),
                    uri.getPath(),
                    uri.getQuery(),
                    null
            );
        } catch (IllegalArgumentException | URISyntaxException e) {
            return null;
        }
    }

    private static boolean isHttpOrHttps(URI uri) {
        String scheme = uri.getScheme();
        return scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
    }

    private static void countWords(String text, ConcurrentHashMap<String, AtomicInteger> wordCounts) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher m = WORD_PATTERN.matcher(text);
        while (m.find()) {
            String w = m.group().toLowerCase();
            if (w.length() > 1) {
                wordCounts.computeIfAbsent(w, k -> new AtomicInteger(0)).incrementAndGet();
            }
        }
    }

    private static void printTopWords(ConcurrentHashMap<String, AtomicInteger> wordCounts) {
        var list = new ArrayList<>(wordCounts.entrySet());
        list.sort((a, b) -> {
            int diff = Integer.compare(b.getValue().get(), a.getValue().get());
            if (diff != 0) {
                return diff;
            }
            return a.getKey().compareTo(b.getKey());
        });

        int count = Math.min(20, list.size());
        for (int i = 0; i < count; i++) {
            var entry = list.get(i);
            System.out.println(entry.getKey() + ";" + entry.getValue().get());
        }
    }
}