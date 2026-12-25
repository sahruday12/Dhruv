package com.sahruday.dhruv.proxy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Web search from free, keyless sources: Wikipedia (facts), DuckDuckGo instant answers, and Google News RSS
 * (recent events). The phone's model reads the results and summarizes them with their sources.
 */
@Component
public class FreeSearch {
    public record Result(String title, String snippet, String url, String source) {}

    private static final String UA = "DhruvAssistant/1.0 (personal assistant)";
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public FreeSearch(ObjectMapper json) {
        this.json = json;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private CompletableFuture<String> get(String url) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).header("User-Agent", UA).GET().build();
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .thenApply(r -> r.statusCode() == 200 ? r.body() : "")
                .exceptionally(e -> "");
    }

    /** All three sources in parallel; any that fail are skipped. */
    public List<Result> search(String query) {
        var wiki = get("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=3&srsearch=" + enc(query))
                .thenApply(this::wikipedia);
        var ddg = get("https://api.duckduckgo.com/?format=json&no_html=1&skip_disambig=1&q=" + enc(query))
                .thenApply(this::duckDuckGo);
        var news = get("https://news.google.com/rss/search?hl=en-IN&gl=IN&ceid=IN:en&q=" + enc(query))
                .thenApply(this::news);
        List<Result> out = new ArrayList<>();
        out.addAll(ddg.join());
        out.addAll(news.join());
        out.addAll(wiki.join());
        return out;
    }

    List<Result> wikipedia(String body) {
        List<Result> out = new ArrayList<>();
        try {
            for (JsonNode hit : json.readTree(body).path("query").path("search")) {
                String title = hit.path("title").asText();
                String snippet = hit.path("snippet").asText().replaceAll("<[^>]+>", "").replace("&quot;", "\"").replace("&amp;", "&");
                out.add(new Result(title, snippet, "https://en.wikipedia.org/wiki/" + enc(title.replace(' ', '_')), "Wikipedia"));
            }
        } catch (Exception ignored) {
            // Source unavailable: skip it.
        }
        return out;
    }

    List<Result> duckDuckGo(String body) {
        List<Result> out = new ArrayList<>();
        try {
            JsonNode n = json.readTree(body);
            String answer = n.path("Answer").asText("");
            if (!answer.isBlank()) out.add(new Result("Instant answer", answer, "https://duckduckgo.com/", "DuckDuckGo"));
            String text = n.path("AbstractText").asText("");
            if (!text.isBlank()) {
                out.add(new Result(n.path("Heading").asText(""), text, n.path("AbstractURL").asText(""), n.path("AbstractSource").asText("DuckDuckGo")));
            }
        } catch (Exception ignored) {
            // Source unavailable: skip it.
        }
        return out;
    }

    List<Result> news(String body) {
        List<Result> out = new ArrayList<>();
        if (body.isBlank()) return out;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
            NodeList items = f.newDocumentBuilder().parse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))
                    .getElementsByTagName("item");
            for (int i = 0; i < Math.min(5, items.getLength()); i++) {
                Element item = (Element) items.item(i);
                String title = text(item, "title");
                String date = text(item, "pubDate");
                String source = text(item, "source");
                out.add(new Result(title, date.isEmpty() ? "" : "Published " + date, text(item, "link"), source.isEmpty() ? "Google News" : source));
            }
        } catch (Exception ignored) {
            // Source unavailable: skip it.
        }
        return out;
    }

    private static String text(Element e, String tag) {
        NodeList l = e.getElementsByTagName(tag);
        return l.getLength() == 0 ? "" : l.item(0).getTextContent().trim();
    }

    static Map<String, Object> asResponse(String query, List<Result> results) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", query);
        m.put("results", results);
        m.put("note", results.isEmpty()
                ? "No results from the free sources. Say so, and answer from your own knowledge only if you are sure."
                : "Free sources: news headlines, Wikipedia and DuckDuckGo. Summarize briefly and name the sources you used.");
        return m;
    }
}
