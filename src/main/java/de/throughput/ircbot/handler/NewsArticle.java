package de.throughput.ircbot.handler;

import java.time.Instant;

/** A dated, source-attributed article in a bounded news snapshot. */
public record NewsArticle(String id, String source, String category, String title,
                          String description, Instant publishedAt, String url) { }
